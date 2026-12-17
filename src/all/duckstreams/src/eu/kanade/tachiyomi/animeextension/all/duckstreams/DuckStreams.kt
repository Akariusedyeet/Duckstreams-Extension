package eu.kanade.tachiyomi.animeextension.all.duckstreams

import android.content.SharedPreferences
import android.text.InputType
import android.util.Log
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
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
import keiyoushi.source.AniSource
import keiyoushi.source.model.SAnimeSeasonUpdate
import keiyoushi.source.model.SAnimeUpdate
import keiyoushi.utils.addEditTextPreference
import keiyoushi.utils.addListPreference
import keiyoushi.utils.delegate
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

@Suppress("unused")
@keiyoushi.annotation.Source
abstract class DuckStreams :
    AniSource(),
    ConfigurableAnimeSource {
    override val supportsLatest = false

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = this
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)

    private val preferences by getPreferencesLazy()

    // ============================== Search ===============================

    override suspend fun getPopularAnime(page: Int): AnimesPage {
        if (page > 1) return AnimesPage(emptyList(), false)

        return try {
            AnimesPage(getPopularEntries().distinctBy { it.url }.take(MAX_RESULTS), false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AnimesPage(emptyList(), false)
        }
    }

    override suspend fun getSearchAnime(
        page: Int,
        query: String,
        filters: AnimeFilterList,
    ): AnimesPage {
        if (page > 1) {
            return AnimesPage(emptyList(), false)
        }

        return try {
            val entries = if (query.isBlank()) {
                getPopularEntries()
            } else {
                getSearchEntries(query)
            }

            AnimesPage(
                entries
                    .distinctBy { it.url }
                    .take(MAX_RESULTS),
                false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AnimesPage(emptyList(), false)
        }
    }

    private suspend fun getPopularEntries(): List<SAnime> {
        val manifestUrl = metadataManifestUrl()
        val catalogs = getManifest(manifestUrl)
            ?.catalogs
            .orEmpty()
            .filter { it.type.isMediaType() && !it.hasRequiredExtras() }

        return catalogs.flatMap { fetchCatalog(manifestUrl, it, null) }
    }

    private suspend fun getSearchEntries(query: String): List<SAnime> {
        val manifestUrl = metadataManifestUrl()
        val manifest = getManifest(manifestUrl)
        val searchableCatalogs = manifest
            ?.catalogs
            .orEmpty()
            .filter {
                it.type.isMediaType() && it.extra.orEmpty().any { extra -> extra.type == ExtraType.SEARCH }
            }
            .distinctBy { "${it.type.lowercase(Locale.US)}:${it.id}" }

        // Some addons advertise a search extra but ignore the query and return their popular list.
        val rawResults = searchableCatalogs.flatMap { fetchCatalog(manifestUrl, it, query) }
        val strictResults = rawResults.filter { it.matchesQuery(query) }

        // Providers resolve romaji/synonym queries to localized titles ("Boku no Hero Academia" -> "My Hero Academia").
        // Prefer strict matches, but keep ranked provider results when none match word-for-word.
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

    private suspend fun fetchCatalog(
        manifestUrl: String,
        catalog: CatalogDto,
        query: String?,
    ): List<SAnime> {
        val manifest = getManifest(manifestUrl) ?: return emptyList()
        if (manifest.types.none { it.equals(catalog.type, ignoreCase = true) }) {
            return emptyList()
        }

        val base = manifestBaseUrl(manifestUrl) ?: return emptyList()
        val url = catalogRequestUrl(base, catalog.type, catalog.id, query)

        return try {
            client.get(url, headers)
                .parseAs<CatalogListDto>()
                .metas
                .orEmpty()
                .mapNotNull { meta ->
                    val metadataType = meta.type.ifBlank { catalog.type }
                    val type = normalizeCatalogMediaType(metadataType)
                        ?: normalizeCatalogMediaType(catalog.type)
                        ?: return@mapNotNull null
                    val id = meta.id.ifBlank { meta.resolvedImdbId.orEmpty() }
                    if (id.isBlank()) return@mapNotNull null

                    SAnime.create().apply {
                        title = meta.name.ifBlank { id }
                        this.url = mediaUrl(MediaUrl(type, metadataType, id))
                        thumbnail_url = meta.poster
                        description = metadataDescription(meta.description, meta.releaseInfo, meta.imdbRating)
                        fetch_type = FetchType.Episodes
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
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

        return try {
            client.get(url, headers)
                .parseAs<MetaResultDto>()
                .meta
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
        return buildEpisodeList(meta, episodeMedia).ifEmpty {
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
        var httpCount = 0
        var httpMismatchDropped = 0
        var p2pKept = 0
        var p2pDropped = 0
        val subtitleBaseUrl = subtitleBaseDirectory(addon.getTransportUrl())
        val candidates = streams.mapNotNull { stream ->
            val candidate = stream.toCandidate(expected, media.type == "movie", subtitleBaseUrl)
            if (candidate == null) {
                null
            } else if (!candidate.isTorrent &&
                (media.type == "movie" || stream.matchesExpectedEpisodeOrUnlabelled(expected))
            ) {
                httpCount++
                candidate
            } else if (!candidate.isTorrent) {
                httpMismatchDropped++
                null
            } else if (candidate.episodeMatch || preferences.showUnverifiedTorrents) {
                p2pKept++
                candidate
            } else {
                p2pDropped++
                null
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
                    "http-dropped-filename-mismatch=$httpMismatchDropped p2p-kept=$p2pKept " +
                    "p2p-dropped-filename-mismatch=$p2pDropped final=${unique.size}",
            )
        }

        if (unique.isEmpty()) {
            throw IllegalStateException(
                "No playable streams. raw=${streams.size} http=$httpCount http-episode-mismatch=$httpMismatchDropped " +
                    "p2p-kept=$p2pKept p2p-dropped=$p2pDropped",
            )
        }

        val imdbId = resolveImdbId(media)
        val requestIds = subtitleRequestIds(media, imdbId)
        val subtitleAddons = buildSubtitleAddons(addons, media, requestIds)
        val releaseExtrasKeys = unique.asSequence()
            .filter { it.attachedSubtitleTracks.isEmpty() }
            .mapNotNull { it.releaseExtras }
            .distinctBy { it.cacheKey() }
            .take(MAX_RELEASE_SUBTITLE_CANDIDATES)
            .toList()
        val language = preferences.preferredLanguage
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
        val preferredFlags = preferredFallbackFlags(
            language,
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
            candidate.video.copy(
                videoTitle = candidate.video.videoTitle + diagnostics,
                preferred = preferredFlags[index],
                subtitleTracks = mergeSubtitleTracks(streamSubtitles, subtitles, language),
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
        add(openSubtitlesV3Addon)
    }.distinctBy { it.transportUrl }

    private suspend fun fetchSubtitles(
        subtitleAddons: List<AddonDto>,
        mediaType: String,
        requestIds: List<String>,
        extras: ReleaseSubtitleExtras?,
    ): List<Track> {
        val normalizedExtras = extras?.normalizedOrNull()
        val tracks = mutableListOf<Track>()
        for (addon in subtitleAddons) {
            if (normalizedExtras != null && addon.transportUrl == openSubtitlesV3Addon.transportUrl) {
                // OpenSubtitles v3 ignores release extras; the shared fallback already queried it.
                continue
            }
            for (requestId in requestIds) {
                if (!addon.manifest.supports(AddonResource.SUBTITLES, mediaType, requestId)) continue

                val url = subtitleRequestUrl(
                    addonBaseUrl = addon.getTransportUrl(),
                    mediaType = mediaType,
                    requestId = requestId,
                    extras = normalizedExtras,
                )

                try {
                    val result = client.get(url, headers).parseAs<SubtitleResultDto>()
                    tracks += subtitleTracks(result, url)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A subtitle addon can fail without making a playable stream unavailable.
                }
            }
        }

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
        val response = try {
            client.get(url, streamHeaders)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message ?: e::class.simpleName ?: "unknown error"
            throw IllegalStateException(
                "AIOStreams stream request failed for ${media.type}/${media.streamId}: $reason",
                e,
            )
        }

        return try {
            response.parseAs<StreamResultDto>().streams
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message ?: e::class.simpleName ?: "unknown error"
            throw IllegalStateException(
                "AIOStreams stream response parse failed for ${media.type}/${media.streamId}: $reason",
                e,
            )
        }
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
        val sizeBytes = behaviorHints?.videoSize ?: SIZE_REGEX.find(streamText)?.let {
            val value = it.groupValues[1].toDoubleOrNull() ?: return@let null
            val multiplier = if (it.groupValues[2].equals("GB", ignoreCase = true)) {
                1_000_000_000.0
            } else {
                1_000_000.0
            }
            (value * multiplier).toLong()
        }
        val durationSeconds = duration?.asText()?.let(::parseDurationSeconds)
        val calculatedBitrate = sizeBytes?.takeIf { it > 0 }?.let { size ->
            durationSeconds?.takeIf { it > 0 }?.let { duration -> size * 8.0 / duration / 1_000_000.0 }
        }
        val bitrateMbps = calculatedBitrate ?: BITRATE_REGEX.find(streamText)?.let {
            val value = it.groupValues[1].toDoubleOrNull() ?: return@let null
            if (it.groupValues[2].startsWith("k", ignoreCase = true)) value / 1_000.0 else value
        }
        val releaseGroup = streamReleaseGroup(this)
        val indexer = streamIndexer(this)
        val qualityLabel = resolutionLabel?.let(::toDisplayQuality)
        val bitrateLabel = bitrateMbps?.let { String.format(Locale.US, "%.1f Mbps", it) }
        val formatLabel = FORMAT_REGEX.find(streamText)?.groupValues?.get(1)?.uppercase(Locale.US)
            ?: videoUrl.toHttpUrlOrNull()?.encodedPath?.substringAfterLast('.', "")
                ?.takeIf { it.matches(FORMAT_EXTENSION_REGEX) }
                ?.uppercase(Locale.US)
        val videoTitle = formatStreamVideoTitle(
            releaseGroup = releaseGroup,
            indexer = indexer,
            resolution = qualityLabel,
            bitrate = bitrateLabel,
            size = sizeBytes?.takeIf { it > 0 }?.toReadableSize(),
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

    private fun parseDurationSeconds(value: String): Double? {
        value.toDoubleOrNull()?.takeIf { it > 0 }?.let { return it }

        val parts = value.split(':').mapNotNull(String::toDoubleOrNull)
        if (parts.size != value.count { it == ':' } + 1 || parts.size !in 2..3) return null
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }?.takeIf { it > 0 }
    }

    private fun detectResolutionLabel(text: String): String? = RESOLUTION_REGEX.findAll(text)
        .map { it.groupValues[1].lowercase(Locale.US) }
        .map {
            when (it) {
                "4k", "uhd" -> "2160p"
                else -> it
            }
        }
        .maxByOrNull { RESOLUTION_PRIORITY.indexOf(it) }

    private fun toDisplayQuality(resolution: String): String = when (resolution) {
        "2160p" -> "2160p UHD"
        "1440p" -> "1440p QHD"
        "1080p" -> "1080p FHD"
        "720p" -> "720p HD"
        "480p" -> "480p SD"
        else -> resolution
    }

    private fun dedupe(candidates: List<StreamCandidate>): List<StreamCandidate> = candidates
        .groupBy {
            listOf(
                it.video.videoUrl.lowercase(Locale.US),
                it.infoHash?.lowercase(Locale.US).orEmpty(),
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

    private fun normalizeManifestUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val httpsUrl = when {
            trimmed.startsWith("stremio://", ignoreCase = true) ->
                "https://${trimmed.substring("stremio://".length)}"
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> return null
        }

        val parsed = httpsUrl.toHttpUrlOrNull() ?: return null
        if (!parsed.encodedPath.endsWith("/manifest.json")) return null

        return parsed.toString()
    }

    private fun manifestBaseUrl(manifestUrl: String): HttpUrl? {
        val url = manifestUrl.toHttpUrlOrNull() ?: return null
        if (url.pathSize == 0) return null

        return url.newBuilder()
            .fragment(null)
            .removePathSegment(url.pathSize - 1)
            .build()
    }

    private suspend fun getManifest(manifestUrl: String): ManifestDto? {
        manifestCache[manifestUrl]?.let { return it }

        return try {
            val manifest = client.get(manifestUrl, headers).parseAs<ManifestDto>()
            manifestCache[manifestUrl] = manifest
            manifest
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun Long.toReadableSize(): String = when {
        this >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", this / 1_000_000_000.0)
        else -> String.format(Locale.US, "%.1f MB", this / 1_000_000.0)
    }

    private fun clearSessionCaches() {
        manifestCache.clear()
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

    private var SharedPreferences.titleStyleName by preferences.delegate(PREF_TITLE_STYLE_KEY, TITLE_STYLE_MINIMAL)
    private val SharedPreferences.titleStyle: StreamTitleStyle
        get() = if (titleStyleName == TITLE_STYLE_EMOJI) StreamTitleStyle.EMOJI else StreamTitleStyle.MINIMAL
    private var SharedPreferences.showStreamDiagnostics by preferences.delegate(PREF_DIAGNOSTICS_KEY, false)

    private var SharedPreferences.showUnverifiedTorrents by preferences.delegate(PREF_UNVERIFIED_TORRENTS_KEY, false)

    private val manifestCache = mutableMapOf<String, ManifestDto>()

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val isValidManifestLines: (String) -> Boolean = { value ->
            value.isBlank() || value.lineSequence()
                .filter { it.isNotBlank() }
                .all { normalizeManifestUrl(it) != null }
        }
        val isValidManifest: (String) -> Boolean = { value ->
            value.isBlank() || normalizeManifestUrl(value) != null
        }

        screen.addEditTextPreference(
            key = PREF_STREAMS_KEY,
            default = "",
            title = "Duck Streams manifest URL",
            summary = "Not configured",
            getSummary = {
                if (it.isBlank()) "Not configured" else "Configured"
            },
            dialogMessage = "One https://.../manifest.json URL per line. The first supplies streams; all are checked for subtitles. OpenSubtitles is used as a fallback.",
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            validate = isValidManifestLines,
            validationMessage = {
                "Every line must be an https://.../manifest.json URL. stremio:// is also accepted."
            },
            allowBlank = true,
        ) {
            clearSessionCaches()
        }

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
            validate = { value -> value.isBlank() || LANGUAGE_TAG_REGEX.matches(value.trim()) },
            validationMessage = { "Enter a language code such as en, ja, or pt-BR." },
            allowBlank = true,
        )

        screen.addListPreference(
            key = PREF_TITLE_STYLE_KEY,
            default = TITLE_STYLE_MINIMAL,
            title = "Stream title style",
            summary = "%s",
            entries = listOf("Minimal (iOS-style)", "Emoji"),
            entryValues = listOf(TITLE_STYLE_MINIMAL, TITLE_STYLE_EMOJI),
        )

        screen.addPreference(
            SwitchPreferenceCompat(screen.context).apply {
                key = PREF_DIAGNOSTICS_KEY
                title = "Show stream diagnostics"
                setDefaultValue(false)
            },
        )

        screen.addPreference(
            SwitchPreferenceCompat(screen.context).apply {
                key = PREF_UNVERIFIED_TORRENTS_KEY
                title = "Show unverified torrents"
                setDefaultValue(false)
            },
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
        ) {
            clearSessionCaches()
        }
    }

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
        private const val PREF_TITLE_STYLE_KEY = "pref_title_style"
        private const val TITLE_STYLE_MINIMAL = "minimal"
        private const val TITLE_STYLE_EMOJI = "emoji"
        private const val PREF_DIAGNOSTICS_KEY = "pref_stream_diagnostics"
        private const val PREF_UNVERIFIED_TORRENTS_KEY = "pref_unverified_torrents"
        private const val DEFAULT_META_MANIFEST = "https://aiometadata.elfhosted.com/stremio/fd14ca8b-cb32-40ec-9752-35a2c561f51c/manifest.json"
        private const val LEGACY_CINEMETA_MANIFEST = "https://v3-cinemeta.strem.io/manifest.json"
        private const val MAX_RESULTS = 40
        private const val MAX_STREAMS = 300
        private const val MAX_RELEASE_SUBTITLE_CANDIDATES = 3

        private const val NO_MANIFEST_ERROR =
            "Could not load the stream addon manifest. Check the URL and your connection."
        private val RESOLUTION_PRIORITY = listOf("4320p", "2160p", "1440p", "1080p", "720p", "480p")

        private val RESOLUTION_REGEX = Regex(
            """(?i)(?<![a-z0-9])(4320p|2160p|4k|uhd|1440p|1080p|720p|480p)(?![a-z0-9])""",
        )
        private val FORMAT_REGEX = Regex("(?i)\\b(mkv|mp4|webm|avi|mov|m3u8)\\b")
        private val FORMAT_EXTENSION_REGEX = Regex("(?i)(mkv|mp4|webm|avi|mov|m3u8)")
        private val LANGUAGE_TAG_REGEX = Regex("(?i)^[a-z]{2,3}(?:[-_][a-z0-9]{2,8})*$")
        private val SIZE_REGEX = Regex(
            """(?i)\b(\d+(?:\.\d+)?)\s*(GB|MB)\b""",
        )

        private val BITRATE_REGEX = Regex(
            """(?i)\b(\d+(?:\.\d+)?)\s*(Mbps|Mb/s|kbps)\b""",
        )
    }
}
