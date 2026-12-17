package eu.kanade.tachiyomi.animeextension.all.duckstreams

import android.content.SharedPreferences
import android.text.InputType
import android.util.Log
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.AddonManager
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonResource
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.CatalogDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ExtraType
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.AniSource
import keiyoushi.source.model.SAnimeSeasonUpdate
import keiyoushi.source.model.SAnimeUpdate
import keiyoushi.utils.addEditTextPreference
import keiyoushi.utils.addListPreference
import keiyoushi.utils.addSwitchPreference
import keiyoushi.utils.delegate
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

@Suppress("unused")
@keiyoushi.annotation.Source
abstract class DuckStreams :
    AniSource(),
    ConfigurableAnimeSource {
    override val supportsLatest = true

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = this
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        // Be polite to addons and metadata providers: bursts of catalog/subtitle requests are
        // capped and smoothed instead of hammering the same hosts concurrently.
        .rateLimit(permits = 30, period = 1.seconds)

    private val preferences by getPreferencesLazy()

    // ============================== Search ===============================

    override suspend fun getPopularAnime(page: Int): AnimesPage = try {
        fetchCatalogListing(
            page = page,
            query = null,
            searchableOnly = false,
            filters = CatalogFilters(),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        AnimesPage(emptyList(), false)
    }

    override suspend fun getLatestUpdates(page: Int): AnimesPage = try {
        // Expose Latest using catalogs that advertise `lastVideos` (recently updated entries),
        // falling back to all catalogs when a metadata addon does not publish that hint.
        fetchCatalogListing(
            page = page,
            query = null,
            searchableOnly = false,
            filters = CatalogFilters(),
            preferRecentCatalogs = true,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        AnimesPage(emptyList(), false)
    }

    override fun getFilterList(): AnimeFilterList = catalogFilterList()

    override suspend fun getSearchAnime(
        page: Int,
        query: String,
        filters: AnimeFilterList,
    ): AnimesPage {
        val parsedFilters = try {
            parseCatalogFilters(filters)
        } catch (_: Exception) {
            CatalogFilters()
        }

        return try {
            fetchCatalogListing(
                page = page,
                query = query.trim().takeIf(String::isNotEmpty),
                searchableOnly = query.isNotBlank(),
                filters = parsedFilters,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AnimesPage(emptyList(), false)
        }
    }

    private fun selectCatalogs(
        manifest: ManifestDto,
        searchableOnly: Boolean,
        filters: CatalogFilters,
        preferRecentCatalogs: Boolean,
    ): List<CatalogDto> {
        val mediaCatalogs = manifest.catalogs
            .filter { catalog ->
                catalog.type.isMediaType() &&
                    (
                        if (searchableOnly) {
                            catalog.extra.orEmpty().any { extra -> extra.type == ExtraType.SEARCH }
                        } else {
                            !catalog.hasRequiredExtras()
                        }
                        ) &&
                    filters.matchesCatalog(catalog)
            }
            .distinctBy { "${it.type.lowercase(Locale.ROOT)}:${it.id}" }
        if (!preferRecentCatalogs) return mediaCatalogs
        val recent = mediaCatalogs.filter { !it.lastVideos.isNullOrEmpty() }
        return recent.ifEmpty { mediaCatalogs }
    }

    private suspend fun fetchCatalogListing(
        page: Int,
        query: String?,
        searchableOnly: Boolean,
        filters: CatalogFilters,
        preferRecentCatalogs: Boolean = false,
    ): AnimesPage {
        val manifestUrl = metadataManifestUrl()
        val manifest = getManifest(manifestUrl) ?: return AnimesPage(emptyList(), false)
        val catalogs = selectCatalogs(manifest, searchableOnly, filters, preferRecentCatalogs)
        if (catalogs.isEmpty()) return AnimesPage(emptyList(), false)
        val base = manifestBaseUrl(manifestUrl) ?: return AnimesPage(emptyList(), false)

        val skip = (page.coerceAtLeast(1) - 1) * PAGE_SIZE
        val pages = catalogs.mapBounded(MAX_CONCURRENT_CATALOGS) { catalog ->
            fetchCatalogPage(manifest, base, catalog, query, skip, filters)
        }
        val rawEntries = pages.flatMap { it.entries }
        val processed = if (query.isNullOrBlank()) {
            rawEntries.distinctBy { it.url }
        } else {
            // Some addons advertise a search extra but ignore the query and return their popular list.
            val strictResults = rawEntries.filter { it.matchesQuery(query) }
            // Providers resolve romaji/synonym queries to localized titles
            // ("Boku no Hero Academia" -> "My Hero Academia"). Prefer strict matches, but keep
            // ranked provider results when none match word-for-word.
            val chosen = strictResults.ifEmpty { rawEntries }
            rankByQuery(chosen, query)
                .distinctBy { it.title.compactTitle() to (parseMediaUrl(it.url)?.type ?: "") }
        }

        val entries = processed.take(PAGE_SIZE)
        val hasMore = pages.any { it.hasMore } || processed.size > PAGE_SIZE
        return AnimesPage(entries, hasMore)
    }

    private suspend fun getPopularEntries(): List<SAnime> {
        val manifestUrl = metadataManifestUrl()
        val manifest = getManifest(manifestUrl) ?: return emptyList()
        val catalogs = selectCatalogs(manifest, searchableOnly = false, filters = CatalogFilters(), preferRecentCatalogs = false)
        val base = manifestBaseUrl(manifestUrl) ?: return emptyList()
        return catalogs.mapBounded(MAX_CONCURRENT_CATALOGS) { catalog ->
            fetchCatalogPage(manifest, base, catalog, query = null, skip = 0, filters = CatalogFilters()).entries
        }.flatten().distinctBy { it.url }
    }

    private suspend fun getSearchEntries(query: String): List<SAnime> {
        val manifestUrl = metadataManifestUrl()
        val manifest = getManifest(manifestUrl) ?: return emptyList()
        val catalogs = selectCatalogs(manifest, searchableOnly = true, filters = CatalogFilters(), preferRecentCatalogs = false)
        val base = manifestBaseUrl(manifestUrl) ?: return emptyList()
        val rawResults = catalogs.mapBounded(MAX_CONCURRENT_CATALOGS) { catalog ->
            fetchCatalogPage(manifest, base, catalog, query, skip = 0, filters = CatalogFilters()).entries
        }.flatten()
        val strictResults = rawResults.filter { it.matchesQuery(query) }
        val results = strictResults.ifEmpty { rawResults }
        return rankByQuery(results, query)
            .distinctBy { it.title.compactTitle() to (parseMediaUrl(it.url)?.type ?: "") }
    }

    private fun SAnime.matchesQuery(query: String): Boolean = title.matchesTitleQuery(query)

    private fun rankByQuery(animes: List<SAnime>, query: String): List<SAnime> = animes.sortedWith(
        compareBy<SAnime> { titleMatchRank(it.title, query) }
            .thenByDescending { titleSimilarityScore(it.title, query) }
            .thenBy { if (ANIME_ID_PREFIX.containsMatchIn(parseMediaUrl(it.url)?.baseId.orEmpty())) 0 else 1 },
    )

    private suspend fun fetchCatalogPage(
        manifest: ManifestDto,
        base: HttpUrl,
        catalog: CatalogDto,
        query: String?,
        skip: Int,
        filters: CatalogFilters,
    ): CatalogPage {
        if (!filters.matchesCatalog(catalog)) return CatalogPage(emptyList(), false)
        if (manifest.types.none { it.equals(catalog.type, ignoreCase = true) }) {
            return CatalogPage(emptyList(), false)
        }

        val url = catalogRequestUrl(base, catalog.type, catalog.id, query, skip)
        return try {
            val dto = getCatalogResult(url)
            val metas = dto.metas.orEmpty()
            val entries = metas.mapNotNull { meta ->
                if (!filters.matchesMeta(meta, catalog)) return@mapNotNull null
                meta.toCatalogAnime(catalog)
            }
            CatalogPage(entries, dto.hasMore ?: (metas.size >= PAGE_SIZE))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CatalogPage(emptyList(), false)
        }
    }

    private fun MetaDto.toCatalogAnime(catalog: CatalogDto): SAnime? {
        val metadataType = type.ifBlank { catalog.type }
        val normalizedType = normalizeCatalogMediaType(metadataType)
            ?: normalizeCatalogMediaType(catalog.type)
            ?: return null
        val mediaId = id.ifBlank { resolvedImdbId.orEmpty() }
        if (mediaId.isBlank()) return null

        return SAnime.create().apply {
            title = name.ifBlank { mediaId }
            url = mediaUrl(MediaUrl(normalizedType, metadataType, mediaId))
            thumbnail_url = poster
            background_url = background ?: poster
            genre = genres?.takeIf { it.isNotEmpty() }?.joinToString()
            description = metadataDescription(description, releaseInfo, imdbRating)
            fetch_type = FetchType.Episodes
        }
    }

    private suspend fun getCatalogResult(url: HttpUrl): CatalogListDto {
        val key = url.toString()
        catalogCache.get(key)?.let { return it }
        val result = fetchJsonString(url).parseAs<CatalogListDto>()
        catalogCache.put(key, result)
        return result
    }

    // =========================== Anime Details ===========================

    override suspend fun fetchAnimeUpdate(
        anime: SAnime,
        episodes: List<SEpisode>,
        fetchDetails: Boolean,
        fetchEpisodes: Boolean,
    ): SAnimeUpdate {
        val updatedAnime = if (fetchDetails) fetchAnimeDetails(anime) else anime
        val updatedEpisodes = if (fetchEpisodes) fetchAnimeEpisodes(updatedAnime) else episodes
        return SAnimeUpdate(updatedAnime, updatedEpisodes)
    }

    override suspend fun fetchAnimeSeasonUpdate(
        anime: SAnime,
        seasons: List<SAnime>,
        fetchDetails: Boolean,
        fetchSeasons: Boolean,
    ): SAnimeSeasonUpdate {
        val updatedAnime = (if (fetchDetails) fetchAnimeDetails(anime) else anime).apply {
            fetch_type = FetchType.Episodes
        }
        return SAnimeSeasonUpdate(updatedAnime, emptyList())
    }

    private suspend fun fetchAnimeDetails(anime: SAnime): SAnime {
        val media = resolveMediaUrl(anime) ?: return anime

        return try {
            val meta = getPreferredMeta(media.metadataType, media.baseId) ?: return anime
            anime.apply {
                if (title.isBlank()) title = meta.name
                description = metadataDescription(meta.description ?: description, meta.releaseInfo, meta.imdbRating)
                meta.genres?.takeIf { it.isNotEmpty() }?.let { genre = it.joinToString() }
                meta.poster?.let { thumbnail_url = it }
                (meta.background ?: meta.poster)?.let { background_url = it }
                season_number = media.season?.toDouble() ?: season_number
                fetch_type = FetchType.Episodes
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            anime
        }
    }

    private suspend fun resolveMediaUrl(anime: SAnime): MediaUrl? {
        val current = parseMediaUrl(anime.url)
        var metadataMismatch = false
        if (current != null) {
            val meta = getPreferredMeta(current.metadataType, current.baseId)
            if (meta != null) {
                val metaStreamType = normalizeCatalogMediaType(meta.type)
                val matchingType = meta.type.isBlank() ||
                    meta.type.equals(current.metadataType, ignoreCase = true) || metaStreamType == current.type
                val matchingTitle = current.season != null || anime.title.isBlank() || meta.name.isBlank() ||
                    meta.name.matchesExactTitle(anime.title)
                if (matchingType && matchingTitle) return current
                metadataMismatch = true
            }
        }

        val query = anime.title.trim()
        if (query.isBlank()) return current.takeUnless { metadataMismatch }

        val exactMatch = getSearchEntries(query).firstOrNull {
            it.title.matchesExactTitle(query)
        } ?: return current.takeUnless { metadataMismatch }
        val resolved = parseMediaUrl(exactMatch.url) ?: return current.takeUnless { metadataMismatch }
        if (current != null && resolved.type != current.type) return current
        anime.url = exactMatch.url
        return resolved
    }

    private suspend fun getPreferredMeta(type: String, id: String): MetaDto? = getMeta(metadataManifestUrl(), type, id)

    private suspend fun getMeta(manifestUrl: String, type: String, id: String): MetaDto? {
        val manifest = getManifest(manifestUrl) ?: return null
        if (!manifest.supports(AddonResource.META, type, id)) {
            return null
        }

        val base = manifestBaseUrl(manifestUrl) ?: return null
        val url = base.newBuilder()
            .addPathSegment("meta")
            .addPathSegment(type)
            .addPathSegment("$id.json")
            .build()
        val key = url.toString()
        metaCache.get(key)?.let { return it }

        return try {
            val meta = fetchJsonString(url).parseAs<MetaResultDto>().meta
            if (meta != null) metaCache.put(key, meta)
            meta
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // ============================== Episodes ==============================

    private suspend fun fetchAnimeEpisodes(anime: SAnime): List<SEpisode> {
        val media = resolveMediaUrl(anime)
            ?: throw IllegalStateException("This title has no playable metadata id. Try searching for it again.")

        if (media.type == "movie") {
            return listOf(
                SEpisode.create().apply {
                    name = "Movie"
                    url = mediaUrl(media.copy(season = null, episode = null))
                    episode_number = 1F
                },
            )
        }

        var meta = seriesMeta(media.metadataType, media.baseId)
        var episodeMedia = media
        if (meta.needsAnimeNumbering(media)) {
            val animeEntry = findAnimeEntry(anime.title)
            val animeMeta = animeEntry?.let { seriesMeta(it.metadataType, it.baseId) }
            if (animeEntry != null && animeMeta?.hasAbsoluteAnimeIds() == true) {
                meta = animeMeta
                episodeMedia = animeEntry
            }
        }
        return buildEpisodeList(meta, episodeMedia, includeSpecials = preferences.showSpecials).ifEmpty {
            throw IllegalStateException("No episodes found for this series.")
        }
    }

    private suspend fun seriesMeta(type: String, baseId: String): MetaDto? = getMeta(metadataManifestUrl(), type, baseId)

    private suspend fun findAnimeEntry(title: String): MediaUrl? {
        if (title.isBlank()) return null
        return getSearchEntries(title).asSequence()
            .filter { it.title.matchesExactTitle(title) }
            .mapNotNull { parseMediaUrl(it.url) }
            .firstOrNull { ANIME_ID_PREFIX.containsMatchIn(it.baseId) }
    }

    // ============================== Streams ==============================

    override suspend fun fetchHosterList(episode: SEpisode): List<Hoster> = listOf(
        Hoster(
            hosterUrl = episode.url,
            hosterName = "Duck Streams",
            videoList = fetchEpisodeVideos(episode),
        ),
    )

    override suspend fun fetchVideoList(hoster: Hoster): List<Video> = hoster.videoList.orEmpty()

    private suspend fun fetchEpisodeVideos(episode: SEpisode): List<Video> {
        val media = parseMediaUrl(episode.url)
            ?: throw IllegalStateException("This episode has no playable stream id.")

        if (preferences.streamUrls.isBlank()) {
            throw IllegalStateException("Set your Duck Streams manifest URL in DuckStreams settings.")
        }

        val addons = try {
            streamManager.getAddons()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

        val addon = addons.firstOrNull()
            ?: throw IllegalStateException(NO_MANIFEST_ERROR)

        if (!addon.manifest.supports(AddonResource.STREAM, media.type, media.streamId)) {
            throw IllegalStateException("This addon does not provide streams for ${media.type}.")
        }

        val streams = fetchStreams(addon, media)
        val requestId = media.streamId
        val expected = expectedEpisode(media)
        val minResolution = preferences.minResolution
        val includeHttpStreams = preferences.includeHttpStreams
        var httpCount = 0
        var httpMismatchDropped = 0
        var httpHiddenDropped = 0
        var resolutionDropped = 0
        var p2pKept = 0
        var p2pDropped = 0
        val subtitleBaseUrl = subtitleBaseDirectory(addon.getTransportUrl())
        val candidates = streams.mapNotNull { stream ->
            val candidate = stream.toCandidate(expected, media.type == "movie", subtitleBaseUrl)
            when {
                candidate == null -> null
                !candidate.isTorrent && !includeHttpStreams -> {
                    httpHiddenDropped++
                    null
                }
                !candidate.isTorrent && minResolution > 0 &&
                    candidate.resolution in 1 until minResolution -> {
                    resolutionDropped++
                    null
                }
                !candidate.isTorrent &&
                    (media.type == "movie" || stream.matchesExpectedEpisodeOrUnlabelled(expected)) -> {
                    httpCount++
                    candidate
                }
                !candidate.isTorrent -> {
                    httpMismatchDropped++
                    null
                }
                minResolution > 0 && candidate.resolution in 1 until minResolution -> {
                    resolutionDropped++
                    null
                }
                candidate.episodeMatch || preferences.showUnverifiedTorrents -> {
                    p2pKept++
                    candidate
                }
                else -> {
                    p2pDropped++
                    null
                }
            }
        }

        val deduped = dedupe(candidates)
        val unique = deduped
            .sortedWith(
                compareBy<StreamCandidate> {
                    when {
                        !it.isTorrent -> 0
                        it.episodeMatch -> 1
                        else -> 2
                    }
                }
                    .thenByDescending { it.video.preferred }
                    .thenByDescending { it.resolution }
                    .thenByDescending { it.bitrateMbps ?: 0.0 }
                    .thenByDescending { it.sizeBytes ?: 0L },
            )
            .take(MAX_STREAMS)
        if (preferences.showStreamDiagnostics) {
            Log.d(
                "DuckStreams",
                "episode=${episode.episode_number} streamId=$requestId raw=${streams.size} http=$httpCount " +
                    "http-dropped-filename-mismatch=$httpMismatchDropped http-dropped-pref=$httpHiddenDropped " +
                    "resolution-dropped=$resolutionDropped p2p-kept=$p2pKept " +
                    "p2p-dropped-filename-mismatch=$p2pDropped final=${unique.size}",
            )
        }

        if (unique.isEmpty()) {
            throw IllegalStateException(
                "No playable streams. raw=${streams.size} http=$httpCount http-episode-mismatch=$httpMismatchDropped " +
                    "http-dropped-pref=$httpHiddenDropped resolution-dropped=$resolutionDropped " +
                    "p2p-kept=$p2pKept p2p-dropped=$p2pDropped",
            )
        }

        val imdbId = resolveImdbId(media)
        val requestIds = subtitleRequestIds(media, imdbId)
        val subtitleAddons = buildSubtitleAddons(addons, media, requestIds)
        val releaseExtrasKeys = if (preferences.releaseSubtitleRequests) {
            unique.asSequence()
                .filter { it.attachedSubtitleTracks.isEmpty() }
                .mapNotNull { it.releaseExtras }
                .distinctBy { it.cacheKey() }
                .take(MAX_RELEASE_SUBTITLE_CANDIDATES)
                .toList()
        } else {
            emptyList()
        }
        val streamLanguage = preferences.preferredLanguage
        val subtitleLanguage = preferences.preferredSubtitleLanguage.trim()
            .takeIf(String::isNotBlank) ?: streamLanguage
        val (subtitles, releaseSubtitles) = coroutineScope {
            val shared: Deferred<List<Track>> = async {
                fetchSubtitles(subtitleAddons, media.type, requestIds, null)
            }
            val targeted: Map<String, Deferred<List<Track>>> = releaseExtrasKeys.associate { extras ->
                extras.cacheKey() to async {
                    fetchSubtitles(subtitleAddons, media.type, requestIds, extras)
                }
            }
            val resolved: Map<String, List<Track>> = targeted.mapValues { (_, deferred) -> deferred.await() }
            shared.await() to resolved
        }
        if (preferences.showStreamDiagnostics) {
            val attachedCount = unique.sumOf { it.attachedSubtitleTracks.size }
            val targetedCount = releaseSubtitles.values.sumOf { it.size }
            Log.d(
                "DuckStreams",
                "subtitles streamId=$requestId addons=${subtitleAddons.size} attached=$attachedCount " +
                    "targeted=$targetedCount shared=${subtitles.size} language=$subtitleLanguage",
            )
        }
        val preferredFlags = preferredFallbackFlags(
            streamLanguage,
            unique.map { it.video.preferred },
        )
        val episodeLabel = if (media.season != null && media.episode != null) {
            "S${media.season.toString().padStart(2, '0')}E${media.episode.toString().padStart(2, '0')}"
        } else {
            episode.episode_number.takeIf { it % 1F == 0F }?.toInt()?.toString()
                ?: episode.episode_number.toString()
        }
        val absoluteLabel = expected.absolute?.let { " abs=$it" }.orEmpty()
        return unique.mapIndexed { index, candidate ->
            val diagnostics = if (preferences.showStreamDiagnostics) {
                if (preferences.titleStyle == StreamTitleStyle.EMOJI) {
                    "\n📊 $episodeLabel$absoluteLabel  •  id=$requestId"
                } else {
                    "\n$episodeLabel$absoluteLabel  ·  id=$requestId"
                }
            } else {
                ""
            }
            val streamSubtitles = buildList<Track> {
                addAll(candidate.attachedSubtitleTracks)
                candidate.releaseExtras?.let { releaseSubtitles[it.cacheKey()] }?.let { addAll(it) }
            }
            val mergedSubtitles = mergeSubtitleTracks(streamSubtitles, subtitles, subtitleLanguage)
            val subtitleIndicator = subtitleAvailabilityLabel(
                mergedSubtitles,
                subtitleLanguage,
                emoji = preferences.titleStyle == StreamTitleStyle.EMOJI,
            )
            val extraLabel = buildString {
                append(diagnostics)
                if (subtitleIndicator != null) {
                    append('\n')
                    append(subtitleIndicator)
                }
            }
            candidate.video.copy(
                videoTitle = candidate.video.videoTitle + extraLabel,
                preferred = preferredFlags[index],
                subtitleTracks = mergedSubtitles,
            )
        }
    }

    private suspend fun buildSubtitleAddons(
        addons: List<AddonDto>,
        media: MediaUrl,
        requestIds: List<String>,
    ): List<AddonDto> = buildList {
        addAll(addons)
        metadataSubtitleAddon(media, requestIds)?.let(::add)
        if (preferences.externalSubtitles) add(openSubtitlesV3Addon)
    }.distinctBy { it.transportUrl }

    private data class SubtitleRequest(
        val addonBaseUrl: HttpUrl,
        val requestId: String,
        val providerName: String,
    )

    private suspend fun fetchSubtitles(
        subtitleAddons: List<AddonDto>,
        mediaType: String,
        requestIds: List<String>,
        extras: ReleaseSubtitleExtras?,
    ): List<Track> {
        val normalizedExtras = extras?.normalizedOrNull()
        val requests = buildList {
            for (addon in subtitleAddons) {
                if (normalizedExtras != null && addon.transportUrl == openSubtitlesV3Addon.transportUrl) {
                    // OpenSubtitles v3 ignores release extras; the shared fallback already queried it.
                    continue
                }
                val addonBaseUrl = addon.getTransportUrl()
                for (requestId in requestIds) {
                    if (!addon.manifest.supports(AddonResource.SUBTITLES, mediaType, requestId)) continue
                    add(SubtitleRequest(addonBaseUrl, requestId, addon.manifest.name))
                }
            }
        }

        return requests.mapBounded(MAX_CONCURRENT_SUBTITLE_REQUESTS) { request ->
            val url = subtitleRequestUrl(
                addonBaseUrl = request.addonBaseUrl,
                mediaType = mediaType,
                requestId = request.requestId,
                extras = normalizedExtras,
            )
            try {
                getSubtitleTracksCached(url).map { it.withProvider(request.providerName) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A subtitle addon can fail without making a playable stream unavailable.
                if (preferences.showStreamDiagnostics) {
                    Log.w("DuckStreams", "subtitle request failed provider=${request.providerName}: ${e.message}")
                }
                emptyList()
            }
        }.flatten()
    }

    private fun Track.withProvider(provider: String): Track {
        val name = provider.trim().takeIf(String::isNotBlank) ?: return this
        if (lang.contains(name, ignoreCase = true)) return this
        val label = if (lang.endsWith("]")) {
            "${lang.dropLast(1)}, $name]"
        } else {
            "$lang [$name]"
        }
        return Track(url, label)
    }

    private suspend fun getSubtitleTracksCached(url: HttpUrl): List<Track> {
        val key = url.toString()
        subtitleCache.get(key)?.let { return it }
        val result = fetchJsonString(url).parseAs<SubtitleResultDto>()
        val tracks = subtitleTracks(result, url)
        subtitleCache.put(key, tracks)
        return tracks
    }

    private suspend fun resolveImdbId(media: MediaUrl): String? {
        normalizeImdbId(media.baseId)?.let { return it }
        normalizeImdbId(media.videoId)?.let { return it }

        return try {
            val meta = getPreferredMeta(media.metadataType, media.baseId)
            normalizeImdbId(meta?.resolvedImdbId) ?: normalizeImdbId(meta?.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun metadataSubtitleAddon(media: MediaUrl, requestIds: List<String>): AddonDto? {
        val manifestUrl = metadataManifestUrl()
        val manifest = getManifest(manifestUrl) ?: return null
        if (requestIds.none { manifest.supports(AddonResource.SUBTITLES, media.type, it) }) return null
        return AddonDto(transportUrl = manifestUrl, manifest = manifest)
    }

    private suspend fun fetchStreams(addon: AddonDto, media: MediaUrl): List<StreamDto> {
        val url = addon.getTransportUrl().newBuilder()
            .addPathSegment("stream")
            .addPathSegment(media.type)
            .addPathSegment("${media.streamId}.json")
            .build()

        val streamHeaders = headers.newBuilder()
            .set("User-Agent", "AIOStreams/DuckStreams")
            .build()
        val key = url.toString()
        streamCache.get(key)?.let { return it.streams }

        val result: StreamResultDto = try {
            val responseText = fetchJsonString(url, streamHeaders)
            try {
                responseText.parseAs<StreamResultDto>()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName ?: "unknown error"
                throw IllegalStateException(
                    "AIOStreams stream response parse failed for ${media.type}/${media.streamId}: $reason",
                    e,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message ?: e::class.simpleName ?: "unknown error"
            throw IllegalStateException(
                "AIOStreams stream request failed for ${media.type}/${media.streamId}: $reason",
                e,
            )
        }
        streamCache.put(key, result)
        return result.streams
    }

    private fun StreamDto.toCandidate(
        expected: ExpectedEpisode,
        isMovie: Boolean,
        subtitleBaseUrl: HttpUrl,
    ): StreamCandidate? {
        val videoUrl = toPlayableStreamUrl() ?: return null
        val isTorrent = !videoUrl.startsWith("http://", ignoreCase = true) &&
            !videoUrl.startsWith("https://", ignoreCase = true)
        val episodeMatch = isMovie || matchesExpectedEpisode(expected)

        val languageTexts = listOfNotNull(name, title, behaviorHints?.filename, description)
        val streamText = languageTexts.joinToString(" ")
        val detectedLanguages = detectStreamLanguages(languageTexts)
        val streamLanguageLabel = languageLabel(detectedLanguages, languageTexts, compact = true)
        val preferredLanguage = preferences.preferredLanguage
        val resolutionLabel = sequenceOf(
            quality?.asText(),
            behaviorHints?.filename,
            name,
            title,
            description,
        ).mapNotNull { it?.let(::detectResolutionLabel) }
            .firstOrNull()

        val resolution = resolutionLabel?.removeSuffix("p")?.toIntOrNull() ?: 0
        val sizeBytes = parseSizeBytes(streamText, behaviorHints?.videoSize)
        val durationSeconds = duration?.asText()?.let(::parseDurationSeconds)
        val calculatedBitrate = sizeBytes?.takeIf { it > 0 }?.let { size ->
            durationSeconds?.takeIf { it > 0 }?.let { duration -> size * 8.0 / duration / 1_000_000.0 }
        }
        val bitrateMbps = calculatedBitrate ?: parseBitrateMbps(streamText)
        val releaseGroup = streamReleaseGroup(this)
        val indexer = streamIndexer(this)
        val qualityLabel = resolutionLabel?.let(::displayQuality)
        val bitrateLabel = bitrateMbps?.let(::formatBitrateMbps)
        val formatLabel = FORMAT_REGEX.find(streamText)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
            ?: videoUrl.toHttpUrlOrNull()?.encodedPath?.substringAfterLast('.', "")
                ?.takeIf { it.matches(FORMAT_EXTENSION_REGEX) }
                ?.uppercase(Locale.ROOT)
        val videoTitle = formatStreamVideoTitle(
            releaseGroup = releaseGroup,
            indexer = indexer,
            resolution = qualityLabel,
            bitrate = bitrateLabel,
            size = sizeBytes?.takeIf { it > 0 }?.let(::formatReadableSize),
            format = formatLabel,
            language = streamLanguageLabel,
            isTorrent = isTorrent,
            style = preferences.titleStyle,
        ) + if (isTorrent && !episodeMatch && preferences.showUnverifiedTorrents) {
            if (preferences.titleStyle == StreamTitleStyle.EMOJI) "  •  ⚠️ Unverified" else "  ·  △ Unverified"
        } else {
            ""
        }

        val videoHeaders = try {
            behaviorHints?.proxyHeaders?.request?.toHeaders()
        } catch (_: Exception) {
            null
        }

        return StreamCandidate(
            video = Video(
                videoUrl = videoUrl,
                videoTitle = videoTitle,
                resolution = resolution.takeIf { it > 0 },
                headers = videoHeaders,
                preferred = preferredLanguage.isNotBlank() &&
                    preferredLanguageMatches(detectedLanguages, preferredLanguage),
            ),
            infoHash = infoHash,
            resolution = resolution,
            bitrateMbps = bitrateMbps,
            sizeBytes = sizeBytes,
            isTorrent = isTorrent,
            episodeMatch = episodeMatch,
            fileIdx = streamData?.torrent?.fileIdx ?: fileIdx,
            languageKey = detectedLanguages.joinToString(",") { it.code },
            attachedSubtitleTracks = subtitleTracks(subtitles, subtitleBaseUrl),
            releaseExtras = releaseSubtitleExtras(),
        )
    }

    private fun JsonElement.asText(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun dedupe(candidates: List<StreamCandidate>): List<StreamCandidate> = candidates
        .groupBy {
            listOf(
                it.video.videoUrl.lowercase(Locale.ROOT),
                it.infoHash?.lowercase(Locale.ROOT).orEmpty(),
                it.fileIdx?.toString().orEmpty(),
                it.resolution.toString(),
                it.languageKey,
            )
        }
        .values
        .map { duplicates ->
            duplicates.maxWithOrNull(
                compareBy<StreamCandidate> { it.bitrateMbps ?: 0.0 }
                    .thenBy { it.sizeBytes ?: 0L }
                    .thenBy { it.attachedSubtitleTracks.size }
                    .thenBy { if (it.releaseExtras != null) 1 else 0 },
            )!!
        }

    // ============================= Utilities =============================

    private fun metadataManifestUrl(): String = normalizeManifestUrl(preferences.metaManifest)
        ?.takeUnless { it == LEGACY_CINEMETA_MANIFEST }
        ?: DEFAULT_META_MANIFEST

    private fun manifestBaseUrl(manifestUrl: String): HttpUrl? {
        val url = manifestUrl.toHttpUrlOrNull() ?: return null
        if (url.pathSize == 0) return null

        return url.newBuilder()
            .fragment(null)
            .removePathSegment(url.pathSize - 1)
            .build()
    }

    private suspend fun fetchJsonString(url: HttpUrl): String = fetchJsonString(url, headers)

    /**
     * Fetches a JSON body with a bounded retry/backoff for transient DNS, connection, and 5xx
     * failures. The HTTP client still applies its default caching and rate limiting.
     */
    private suspend fun fetchJsonString(url: HttpUrl, requestHeaders: Headers): String {
        var lastFailure: Exception? = null
        for (attempt in 0 until REQUEST_ATTEMPTS) {
            try {
                return client.get(url, requestHeaders).use { it.body.string() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
                if (attempt + 1 < REQUEST_ATTEMPTS) {
                    delay(RETRY_BASE_DELAY_MS * (attempt + 1))
                }
            }
        }
        throw lastFailure ?: IllegalStateException("Request failed for ${url.host}")
    }

    private suspend fun getManifest(manifestUrl: String): ManifestDto? {
        manifestCache.get(manifestUrl)?.let { return it }
        val url = manifestUrl.toHttpUrlOrNull() ?: return null

        return try {
            val manifest = fetchJsonString(url).parseAs<ManifestDto>()
            manifestCache.put(manifestUrl, manifest)
            manifest
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // If the default metadata provider is unreachable, fall back to the built-in Cinemeta
            // manifest so title details and catalogs still work instead of leaving the source blank.
            if (manifestUrl == DEFAULT_META_MANIFEST) {
                fetchFallbackManifest(manifestUrl)
            } else {
                null
            }
        }
    }

    private suspend fun fetchFallbackManifest(manifestUrl: String): ManifestDto? = try {
        val fallbackUrl = LEGACY_CINEMETA_MANIFEST.toHttpUrlOrNull() ?: return null
        val fallback = fetchJsonString(fallbackUrl).parseAs<ManifestDto>()
        manifestCache.put(manifestUrl, fallback)
        fallback
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun clearSessionCaches() {
        manifestCache.clear()
        metaCache.clear()
        catalogCache.clear()
        streamCache.clear()
        subtitleCache.clear()
        streamManager.invalidate()
    }

    // ============================ Preferences ============================

    private val streamUrlsDelegate = preferences.delegate(PREF_STREAMS_KEY, "")
    private var SharedPreferences.streamUrls by streamUrlsDelegate

    private val streamManager by lazy { AddonManager(streamUrlsDelegate) }

    private var SharedPreferences.metaManifest by preferences.delegate(
        PREF_META_KEY,
        DEFAULT_META_MANIFEST,
    )

    private var SharedPreferences.preferredLanguage by preferences.delegate(PREF_LANGUAGE_KEY, "en")
    private var SharedPreferences.preferredSubtitleLanguage by preferences.delegate(PREF_SUBTITLE_LANGUAGE_KEY, "")

    private var SharedPreferences.titleStyleName by preferences.delegate(PREF_TITLE_STYLE_KEY, TITLE_STYLE_MINIMAL)
    private val SharedPreferences.titleStyle: StreamTitleStyle
        get() = if (titleStyleName == TITLE_STYLE_EMOJI) StreamTitleStyle.EMOJI else StreamTitleStyle.MINIMAL
    private var SharedPreferences.showStreamDiagnostics by preferences.delegate(PREF_DIAGNOSTICS_KEY, false)

    private var SharedPreferences.showUnverifiedTorrents by preferences.delegate(PREF_UNVERIFIED_TORRENTS_KEY, false)
    private var SharedPreferences.externalSubtitles by preferences.delegate(PREF_EXTERNAL_SUBTITLES_KEY, true)
    private var SharedPreferences.releaseSubtitleRequests by preferences.delegate(PREF_RELEASE_SUBTITLES_KEY, true)
    private var SharedPreferences.includeHttpStreams by preferences.delegate(PREF_INCLUDE_HTTP_KEY, true)
    private var SharedPreferences.showSpecials by preferences.delegate(PREF_SPECIALS_KEY, false)
    private var SharedPreferences.minResolutionName by preferences.delegate(PREF_MIN_RESOLUTION_KEY, MIN_RESOLUTION_ANY)
    private val SharedPreferences.minResolution: Int
        get() = minResolutionName.toIntOrNull() ?: 0

    private val manifestCache = TtlCache<String, ManifestDto>(MANIFEST_CACHE_TTL_MS, 16)
    private val metaCache = TtlCache<String, MetaDto>(META_CACHE_TTL_MS, 64)
    private val catalogCache = TtlCache<String, CatalogListDto>(CATALOG_CACHE_TTL_MS, 64)
    private val streamCache = TtlCache<String, StreamResultDto>(STREAM_CACHE_TTL_MS, 32)
    private val subtitleCache = TtlCache<String, List<Track>>(SUBTITLE_CACHE_TTL_MS, 128)

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val isValidManifestLines: (String) -> Boolean = { value ->
            value.isBlank() || value.lineSequence()
                .filter { it.isNotBlank() }
                .all { normalizeManifestUrl(it) != null }
        }
        val isValidManifest: (String) -> Boolean = { value ->
            value.isBlank() || normalizeManifestUrl(value) != null
        }
        val isValidLanguage: (String) -> Boolean = { value ->
            value.isBlank() || LANGUAGE_TAG_REGEX.matches(value.trim())
        }

        screen.addEditTextPreference(
            key = PREF_STREAMS_KEY,
            default = "",
            title = "Duck Streams manifest URL",
            summary = "Not configured",
            getSummary = {
                if (it.isBlank()) "Not configured" else "Configured"
            },
            dialogMessage = "One https://.../manifest.json URL per line. The first supplies streams; all are checked for subtitles. OpenSubtitles is used as a fallback when enabled.",
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            validate = isValidManifestLines,
            validationMessage = {
                "Every line must be an https://.../manifest.json URL. stremio:// is also accepted."
            },
            allowBlank = true,
            onComplete = { clearSessionCaches() },
        )

        screen.addEditTextPreference(
            key = PREF_LANGUAGE_KEY,
            default = "en",
            title = "Preferred language",
            summary = "English (en)",
            getSummary = { value ->
                value.trim().takeIf { it.isNotBlank() }?.let { "Prefer $it" } ?: "No language preference"
            },
            dialogMessage = "Enter a language code (en, ja, pt-BR). Matching streams and subtitles are prioritized. " +
                "Leave blank to disable language prioritization.",
            inputType = InputType.TYPE_CLASS_TEXT,
            validate = isValidLanguage,
            validationMessage = { "Enter a language code such as en, ja, or pt-BR." },
            allowBlank = true,
            onComplete = { clearSessionCaches() },
        )

        screen.addEditTextPreference(
            key = PREF_SUBTITLE_LANGUAGE_KEY,
            default = "",
            title = "Preferred subtitle language",
            summary = "Same as stream language",
            getSummary = { value ->
                value.trim().takeIf { it.isNotBlank() }?.let { "Prefer subtitles in $it" } ?: "Same as stream language"
            },
            dialogMessage = "Optional separate language preference for subtitles (en, ja, pt-BR). " +
                "Leave blank to use the stream language preference.",
            inputType = InputType.TYPE_CLASS_TEXT,
            validate = isValidLanguage,
            validationMessage = { "Enter a language code such as en, ja, or pt-BR." },
            allowBlank = true,
            onComplete = { clearSessionCaches() },
        )

        screen.addListPreference(
            key = PREF_TITLE_STYLE_KEY,
            default = TITLE_STYLE_MINIMAL,
            title = "Stream title style",
            summary = "%s",
            entries = listOf("Minimal (iOS-style)", "Emoji"),
            entryValues = listOf(TITLE_STYLE_MINIMAL, TITLE_STYLE_EMOJI),
            onComplete = { clearSessionCaches() },
        )

        screen.addSwitchPreference(
            key = PREF_DIAGNOSTICS_KEY,
            default = false,
            title = "Show stream diagnostics",
            summary = "Log stream/subtitle decisions and append episode ids to labels",
            onComplete = { clearSessionCaches() },
        )

        screen.addSwitchPreference(
            key = PREF_UNVERIFIED_TORRENTS_KEY,
            default = false,
            title = "Show unverified torrents",
            summary = "Include torrents whose filename does not confirm the selected episode",
            onComplete = { clearSessionCaches() },
        )

        screen.addSwitchPreference(
            key = PREF_EXTERNAL_SUBTITLES_KEY,
            default = true,
            title = "OpenSubtitles v3 fallback",
            summary = "Query OpenSubtitles when configured add-ons return subtitles",
            onComplete = { clearSessionCaches() },
        )

        screen.addSwitchPreference(
            key = PREF_RELEASE_SUBTITLES_KEY,
            default = true,
            title = "Release-specific subtitle requests",
            summary = "Send stream filename/hash/size to subtitle add-ons for closer matches",
            onComplete = { clearSessionCaches() },
        )

        screen.addSwitchPreference(
            key = PREF_INCLUDE_HTTP_KEY,
            default = true,
            title = "Show HTTP streams",
            summary = "Include direct HTTP/debrid streams alongside torrents",
            onComplete = { clearSessionCaches() },
        )

        screen.addListPreference(
            key = PREF_MIN_RESOLUTION_KEY,
            default = MIN_RESOLUTION_ANY,
            title = "Minimum stream resolution",
            summary = "%s",
            entries = listOf("Any resolution", "720p and above", "1080p and above", "2160p (4K) only"),
            entryValues = listOf(MIN_RESOLUTION_ANY, "720", "1080", "2160"),
            onComplete = { clearSessionCaches() },
        )

        screen.addSwitchPreference(
            key = PREF_SPECIALS_KEY,
            default = false,
            title = "Show anime specials",
            summary = "Append season-0 OVAs/specials after regular episodes",
            onComplete = { clearSessionCaches() },
        )

        screen.addEditTextPreference(
            key = PREF_META_KEY,
            default = DEFAULT_META_MANIFEST,
            title = "Metadata manifest URL",
            summary = "Using AIOMetadata",
            getSummary = {
                if (it.isBlank() || it.trim() == DEFAULT_META_MANIFEST) "Using AIOMetadata" else "Configured"
            },
            dialogMessage = "Leave blank to use AIOMetadata. Only https://.../manifest.json URLs are accepted.",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            validate = isValidManifest,
            validationMessage = {
                "Enter an https://.../manifest.json URL or leave blank for AIOMetadata."
            },
            allowBlank = true,
            onComplete = { clearSessionCaches() },
        )
    }

    private data class CatalogPage(
        val entries: List<SAnime>,
        val hasMore: Boolean,
    )

    private data class StreamCandidate(
        val video: Video,
        val infoHash: String?,
        val resolution: Int,
        val bitrateMbps: Double?,
        val sizeBytes: Long?,
        val isTorrent: Boolean,
        val episodeMatch: Boolean,
        val fileIdx: Int?,
        val languageKey: String,
        val attachedSubtitleTracks: List<Track>,
        val releaseExtras: ReleaseSubtitleExtras?,
    )

    companion object {
        private const val PREF_STREAMS_KEY = "pref_streams"
        private const val PREF_META_KEY = "pref_meta"
        private const val PREF_LANGUAGE_KEY = "pref_language"
        private const val PREF_SUBTITLE_LANGUAGE_KEY = "pref_subtitle_language"
        private const val PREF_TITLE_STYLE_KEY = "pref_title_style"
        private const val TITLE_STYLE_MINIMAL = "minimal"
        private const val TITLE_STYLE_EMOJI = "emoji"
        private const val PREF_DIAGNOSTICS_KEY = "pref_stream_diagnostics"
        private const val PREF_UNVERIFIED_TORRENTS_KEY = "pref_unverified_torrents"
        private const val PREF_EXTERNAL_SUBTITLES_KEY = "pref_external_subtitles"
        private const val PREF_RELEASE_SUBTITLES_KEY = "pref_release_subtitles"
        private const val PREF_INCLUDE_HTTP_KEY = "pref_include_http_streams"
        private const val PREF_SPECIALS_KEY = "pref_show_specials"
        private const val PREF_MIN_RESOLUTION_KEY = "pref_min_resolution"
        private const val MIN_RESOLUTION_ANY = "any"
        private const val DEFAULT_META_MANIFEST = "https://aiometadata.elfhosted.com/stremio/fd14ca8b-cb32-40ec-9752-35a2c561f51c/manifest.json"
        private const val LEGACY_CINEMETA_MANIFEST = "https://v3-cinemeta.strem.io/manifest.json"
        private const val PAGE_SIZE = 40
        private const val MAX_STREAMS = 300
        private const val MAX_RELEASE_SUBTITLE_CANDIDATES = 3
        private const val MAX_CONCURRENT_CATALOGS = 4
        private const val MAX_CONCURRENT_SUBTITLE_REQUESTS = 6
        private const val REQUEST_ATTEMPTS = 2
        private const val RETRY_BASE_DELAY_MS = 350L
        private const val MANIFEST_CACHE_TTL_MS = 15 * 60 * 1000L
        private const val META_CACHE_TTL_MS = 10 * 60 * 1000L
        private const val CATALOG_CACHE_TTL_MS = 5 * 60 * 1000L
        private const val STREAM_CACHE_TTL_MS = 2 * 60 * 1000L
        private const val SUBTITLE_CACHE_TTL_MS = 10 * 60 * 1000L

        private const val NO_MANIFEST_ERROR =
            "Could not load the stream addon manifest. Check the URL and your connection."

        private val FORMAT_REGEX = Regex("(?i)\\b(mkv|mp4|webm|avi|mov|m3u8)\\b")
        private val FORMAT_EXTENSION_REGEX = Regex("(?i)(mkv|mp4|webm|avi|mov|m3u8)")
        private val LANGUAGE_TAG_REGEX = Regex("(?i)^[a-z]{2,3}(?:[-_][a-z0-9]{2,8})*$")
    }
}
