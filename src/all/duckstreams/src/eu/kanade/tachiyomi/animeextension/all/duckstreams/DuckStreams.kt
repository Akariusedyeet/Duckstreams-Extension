package eu.kanade.tachiyomi.animeextension.all.duckstreams

import android.content.SharedPreferences
import android.text.InputType
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.AddonManager
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonResource
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.CatalogDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ExtraType
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import keiyoushi.network.get
import keiyoushi.utils.Source
import keiyoushi.utils.addEditTextPreference
import keiyoushi.utils.delegate
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.TimeUnit

@Suppress("unused")
@keiyoushi.annotation.Source
abstract class DuckStreams : Source() {
    override val supportsLatest = false

    override val client = network.client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    // ============================== Search ===============================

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
                    .filter { it.url.substringAfter('|').startsWith("tt") }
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

        val primary = catalogs.flatMap { fetchCatalog(manifestUrl, it, null) }
        if (primary.isNotEmpty()) {
            return primary
        }

        return CINEMETA_CATALOGS.flatMap { fetchCatalog(CINEMETA_MANIFEST, it, null) }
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

        val rawPrimary = if (manifestUrl == CINEMETA_MANIFEST) {
            emptyList()
        } else {
            searchableCatalogs.flatMap { fetchCatalog(manifestUrl, it, query) }
        }

        // Some addons advertise a search extra but ignore the query and return their popular list.
        val primary = rawPrimary.filter { it.matchesQuery(query) }

        val cinemeta = CINEMETA_CATALOGS
            .flatMap { fetchCatalog(CINEMETA_MANIFEST, it, query) }
            .filter { it.matchesQuery(query) }

        return rankByQuery(mergeByTypeAndId(primary, cinemeta), query)
    }

    private fun SAnime.matchesQuery(query: String): Boolean = title.matchesTitleQuery(query)

    private fun mergeByTypeAndId(vararg groups: List<SAnime>): List<SAnime> {
        val merged = LinkedHashMap<String, SAnime>()
        for (anime in groups.asSequence().flatten()) {
            val existing = merged[anime.url]
            if (existing == null) {
                merged[anime.url] = anime
            } else if (!existing.hasPoster() && anime.hasPoster()) {
                merged[anime.url] = anime
            }
        }
        return merged.values.toList()
    }

    private fun SAnime.hasPoster(): Boolean = !thumbnail_url.isNullOrBlank()

    private fun rankByQuery(animes: List<SAnime>, query: String): List<SAnime> {
        val normalizedQuery = query.normalizedTitle()
        val rank: (SAnime) -> Int = { anime ->
            val title = anime.title.normalizedTitle()
            when {
                title == normalizedQuery -> 0
                title.startsWith("$normalizedQuery ") -> 1
                title.contains(" $normalizedQuery ") -> 2
                else -> 3
            }
        }
        return animes.sortedWith(compareBy(rank))
    }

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
                    val type = meta.type.ifBlank { catalog.type }.lowercase(Locale.US)
                    if (!type.isMediaType()) {
                        return@mapNotNull null
                    }

                    // Stream ids must be IMDb ids for Cinemeta meta lookups.
                    val id = meta.id.takeIf { IMDB_ID_REGEX.matches(it) }
                        ?: meta.imdbId?.takeIf { IMDB_ID_REGEX.matches(it) }
                    if (id == null) {
                        return@mapNotNull null
                    }

                    SAnime.create().apply {
                        title = meta.name.ifBlank { id }
                        this.url = "$type|$id"
                        thumbnail_url = meta.poster
                        description = meta.releaseInfo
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

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val media = resolveMediaUrl(anime) ?: return anime

        return try {
            val meta = getPreferredMeta(media.type, media.baseId) ?: return anime
            anime.apply {
                if (title.isBlank()) title = meta.name
                meta.description?.let { description = it }
                meta.genres?.takeIf { it.isNotEmpty() }?.let { genre = it.joinToString() }
                meta.poster?.let { thumbnail_url = it }
                (meta.background ?: meta.poster)?.let { background_url = it }
                meta.releaseInfo?.takeIf { it.isNotBlank() }?.let {
                    description = buildString {
                        append(description.orEmpty())
                        if (!description.orEmpty().contains(it)) {
                            append("\n\nRelease: ")
                            append(it)
                        }
                    }.trim()
                }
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
            val meta = getPreferredMeta(current.type, current.baseId)
            if (meta != null) {
                val matchingType = meta.type.isBlank() || meta.type.equals(current.type, ignoreCase = true)
                val matchingTitle = anime.title.isBlank() || meta.name.isBlank() ||
                    meta.name.normalizedTitle() == anime.title.normalizedTitle()
                if (matchingType && matchingTitle) return current
                metadataMismatch = true
            }
        }

        val query = anime.title.trim()
        if (query.isBlank()) return current.takeUnless { metadataMismatch }

        val exactMatch = getSearchEntries(query).firstOrNull {
            it.title.normalizedTitle() == query.normalizedTitle()
        } ?: return current.takeUnless { metadataMismatch }
        val resolved = parseMediaUrl(exactMatch.url) ?: return current.takeUnless { metadataMismatch }
        anime.url = exactMatch.url
        return resolved
    }

    private suspend fun getPreferredMeta(type: String, id: String): MetaDto? {
        val primary = getMeta(metadataManifestUrl(), type, id)
        if (primary != null) {
            return primary
        }
        if (metadataManifestUrl() == CINEMETA_MANIFEST) {
            return null
        }
        return getMeta(CINEMETA_MANIFEST, type, id)
    }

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

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val media = resolveMediaUrl(anime)
            ?: throw IllegalStateException("This title has no playable metadata id. Try searching for it again.")

        if (media.type == "movie") {
            return listOf(
                SEpisode.create().apply {
                    name = "Movie"
                    url = "movie|${media.baseId}"
                    episode_number = 1F
                },
            )
        }

        val videos = seriesVideos(media.baseId)
            .filter { (it.season ?: 0) > 0 && it.episode != null }

        if (videos.isEmpty()) {
            throw IllegalStateException("No episodes found for this series.")
        }

        return videos
            .distinctBy { "${it.season ?: 0}:${it.episode ?: 0}" }
            .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
            .map { video ->
                val season = video.season ?: 0
                val episode = video.episode ?: 0
                val episodeTitle = video.title?.takeIf { it.isNotBlank() }
                    ?: video.name?.takeIf { it.isNotBlank() }

                SEpisode.create().apply {
                    name = buildString {
                        append(String.format(Locale.US, "S%02dE%02d", season, episode))
                        if (episodeTitle != null) {
                            append(" - ")
                            append(episodeTitle)
                        }
                    }
                    url = "series|${media.baseId}:$season:$episode"
                    episode_number = episode.toFloat()
                    summary = video.overview ?: video.description
                    preview_url = video.thumbnail
                }
            }
    }

    private suspend fun seriesVideos(baseId: String): List<VideoDto> {
        val primary = getPreferredMeta("series", baseId)?.videos.orEmpty()
        if (primary.any { (it.season ?: 0) > 0 && it.episode != null }) {
            return primary
        }

        if (metadataManifestUrl() == CINEMETA_MANIFEST) {
            return emptyList()
        }

        return getMeta(CINEMETA_MANIFEST, "series", baseId)?.videos.orEmpty()
    }

    // ============================== Streams ==============================

    suspend fun getVideoList(episode: SEpisode): List<Video> {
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
        val candidates = streams.mapNotNull { it.toCandidate(addon.manifest.name) }

        val unique = dedupe(candidates)
            .sortedWith(
                compareByDescending<StreamCandidate> { it.video.preferred }
                    .thenByDescending { it.resolution }
                    .thenByDescending { it.bitrateMbps ?: 0.0 }
                    .thenByDescending { it.sizeBytes ?: 0L },
            )
            .take(MAX_STREAMS)

        if (unique.isEmpty()) {
            throw IllegalStateException(NO_DIRECT_LINKS_ERROR)
        }

        val subtitles = fetchSubtitles(addons, media, preferences.preferredLanguage)
        val preferredFlags = preferredFallbackFlags(
            preferences.preferredLanguage,
            unique.map { it.video.preferred },
        )
        return unique.mapIndexed { index, candidate ->
            candidate.video.copy(preferred = preferredFlags[index], subtitleTracks = subtitles)
        }
    }

    private suspend fun fetchSubtitles(addons: List<AddonDto>, media: MediaUrl, language: String): List<Track> {
        val tracks = mutableListOf<Track>()
        for (addon in addons) {
            if (!addon.manifest.supports(AddonResource.SUBTITLES, media.type, media.streamId)) continue

            val url = addon.getTransportUrl().newBuilder()
                .addPathSegment("subtitles")
                .addPathSegment(media.type)
                .addPathSegment("${media.streamId}.json")
                .build()

            try {
                val subtitles = client.get(url, headers).parseAs<SubtitleResultDto>().subtitles
                subtitles.mapNotNullTo(tracks) { subtitle ->
                    val subtitleUrl = subtitle.url.toHttpUrlOrNull()?.takeIf {
                        it.scheme == "https" || it.scheme == "http"
                    } ?: return@mapNotNullTo null
                    subtitle.lang.takeIf { it.isNotBlank() }?.let {
                        Track(subtitleUrl.toString(), it)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A subtitle addon can fail without making a playable stream unavailable.
            }
        }

        return tracks.distinctBy { it.url to it.lang.lowercase(Locale.US) }
            .sortedBy { if (it.lang.matchesLanguage(language)) 0 else 1 }
    }

    private suspend fun fetchStreams(addon: AddonDto, media: MediaUrl): List<StreamDto> {
        val url = addon.getTransportUrl().newBuilder()
            .addPathSegment("stream")
            .addPathSegment(media.type)
            .addPathSegment("${media.streamId}.json")
            .build()

        return try {
            client.get(url, headers)
                .parseAs<StreamResultDto>()
                .streams
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun StreamDto.toCandidate(addonName: String): StreamCandidate? {
        val videoUrl = url?.trim()?.takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        } ?: return null

        val streamText = listOfNotNull(name, title, description, behaviorHints?.filename).joinToString(" ")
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
        val sourceLabel = name?.trim()?.takeIf {
            it.isNotBlank() &&
                !it.equals(addonName, ignoreCase = true) &&
                detectResolutionLabel(it) == null &&
                FORMAT_REGEX.find(it) == null
        }
        val qualityLabel = resolutionLabel?.let(::toDisplayQuality)
        val bitrateLabel = bitrateMbps?.let { String.format(Locale.US, "%.1f Mbps", it) }
        val formatLabel = FORMAT_REGEX.find(streamText)?.groupValues?.get(1)?.uppercase(Locale.US)
            ?: videoUrl.toHttpUrlOrNull()?.encodedPath?.substringAfterLast('.', "")
                ?.takeIf { it.matches(FORMAT_EXTENSION_REGEX) }
                ?.uppercase(Locale.US)
        val videoTitle = listOfNotNull(
            sourceLabel,
            qualityLabel,
            bitrateLabel,
            sizeBytes?.takeIf { it > 0 }?.toReadableSize(),
            formatLabel,
            addonName.takeIf { it.isNotBlank() },
        ).joinToString(" • ").ifBlank { "Video" }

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
                preferred = preferredLanguage.isNotBlank() && streamText.matchesLanguage(preferredLanguage),
            ),
            infoHash = infoHash,
            resolution = resolution,
            bitrateMbps = bitrateMbps,
            sizeBytes = sizeBytes,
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

    private fun String.matchesLanguage(language: String): Boolean {
        val preferred = language.toLanguageCode()
        if (preferred.isBlank()) return false
        return LANGUAGE_TOKEN_REGEX.findAll(this).any { it.value.toLanguageCode() == preferred }
    }

    private fun String.toLanguageCode(): String {
        val code = trim().substringBefore('-').substringBefore('_').lowercase(Locale.US)
        return LANGUAGE_ALIASES[code] ?: code
    }

    private fun dedupe(candidates: List<StreamCandidate>): List<StreamCandidate> = candidates
        .groupBy {
            Triple(
                it.video.videoUrl.lowercase(Locale.US),
                it.infoHash?.lowercase(Locale.US),
                it.resolution,
            )
        }
        .values
        .map { duplicates ->
            duplicates.maxWithOrNull(
                compareBy<StreamCandidate> { it.bitrateMbps ?: 0.0 }
                    .thenBy { it.sizeBytes ?: 0L },
            )!!
        }

    // ============================= Utilities =============================

    private fun metadataManifestUrl(): String = normalizeManifestUrl(preferences.metaManifest) ?: CINEMETA_MANIFEST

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

    private fun parseMediaUrl(raw: String): MediaUrl? {
        val separator = raw.indexOf('|')
        if (separator <= 0) return null

        val rawType = raw.substring(0, separator)
        val type = when (rawType) {
            "movie" -> "movie"
            "series" -> "series"
            else -> return null
        }

        val idParts = raw.substring(separator + 1).split(':')
        val baseId = idParts.firstOrNull().orEmpty()
        if (!IMDB_ID_REGEX.matches(baseId)) return null

        if (type == "movie") {
            if (idParts.size != 1) return null
            return MediaUrl(type = type, baseId = baseId, streamId = baseId)
        }

        if (idParts.size == 1) {
            return MediaUrl(type = type, baseId = baseId, streamId = baseId)
        }
        if (idParts.size != 3) return null

        val season = idParts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val episode = idParts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return MediaUrl(type = type, baseId = baseId, streamId = "$baseId:$season:$episode")
    }

    private fun String.isMediaType(): Boolean = equals("movie", ignoreCase = true) || equals("series", ignoreCase = true)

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
            dialogMessage = "One https://.../manifest.json URL per line. The first supplies streams; all are checked for subtitles.",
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

        screen.addEditTextPreference(
            key = PREF_META_KEY,
            default = DEFAULT_META_MANIFEST,
            title = "Metadata manifest URL",
            summary = "Using Cinemeta",
            getSummary = {
                if (it.isBlank() || it.trim() == DEFAULT_META_MANIFEST) "Using Cinemeta" else "Configured"
            },
            dialogMessage = "Leave blank for the built-in Cinemeta fallback. Only https://.../manifest.json URLs are accepted.",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            validate = isValidManifest,
            validationMessage = {
                "Enter an https://.../manifest.json URL or leave blank for Cinemeta."
            },
            allowBlank = true,
        ) {
            clearSessionCaches()
        }
    }

    private data class MediaUrl(
        val type: String,
        val baseId: String,
        val streamId: String,
    )

    private data class StreamCandidate(
        val video: Video,
        val infoHash: String?,
        val resolution: Int,
        val bitrateMbps: Double?,
        val sizeBytes: Long?,
    )

    companion object {
        private const val PREF_STREAMS_KEY = "pref_streams"
        private const val PREF_META_KEY = "pref_meta"
        private const val PREF_LANGUAGE_KEY = "pref_language"
        private const val DEFAULT_META_MANIFEST = "https://v3-cinemeta.strem.io/manifest.json"
        private const val CINEMETA_MANIFEST = DEFAULT_META_MANIFEST
        private const val MAX_RESULTS = 40
        private const val MAX_STREAMS = 100

        private const val NO_MANIFEST_ERROR =
            "Could not load the stream addon manifest. Check the URL and your connection."
        private const val NO_DIRECT_LINKS_ERROR =
            "No cached direct links found. In AIOStreams enable 'Cached only' and disable torrent results."

        private val CINEMETA_CATALOGS = listOf(
            CatalogDto(id = "top", type = "movie"),
            CatalogDto(id = "top", type = "series"),
        )

        private val RESOLUTION_PRIORITY = listOf("4320p", "2160p", "1440p", "1080p", "720p", "480p")
        private val IMDB_ID_REGEX = Regex("tt\\d+")

        private val RESOLUTION_REGEX = Regex(
            """(?i)(?<![a-z0-9])(4320p|2160p|4k|uhd|1440p|1080p|720p|480p)(?![a-z0-9])""",
        )
        private val FORMAT_REGEX = Regex("(?i)\\b(mkv|mp4|webm|avi|mov|m3u8)\\b")
        private val FORMAT_EXTENSION_REGEX = Regex("(?i)(mkv|mp4|webm|avi|mov|m3u8)")
        private val LANGUAGE_TAG_REGEX = Regex("(?i)^[a-z]{2,3}(?:[-_][a-z0-9]{2,8})*$")
        private val LANGUAGE_TOKEN_REGEX = Regex(
            "(?i)(?<![a-z])([a-z]{2,3}|english|japanese|spanish|french|german|" +
                "italian|portuguese|korean|chinese|russian|arabic|hindi)(?![a-z])",
        )
        private val LANGUAGE_ALIASES = mapOf(
            "en" to "en",
            "eng" to "en",
            "english" to "en",
            "ja" to "ja",
            "jpn" to "ja",
            "japanese" to "ja",
            "es" to "es",
            "spa" to "es",
            "spanish" to "es",
            "fr" to "fr",
            "fra" to "fr",
            "fre" to "fr",
            "french" to "fr",
            "de" to "de",
            "deu" to "de",
            "ger" to "de",
            "german" to "de",
            "it" to "it",
            "ita" to "it",
            "italian" to "it",
            "pt" to "pt",
            "por" to "pt",
            "portuguese" to "pt",
            "ko" to "ko",
            "kor" to "ko",
            "korean" to "ko",
            "zh" to "zh",
            "zho" to "zh",
            "chi" to "zh",
            "chinese" to "zh",
            "ru" to "ru",
            "rus" to "ru",
            "russian" to "ru",
            "ar" to "ar",
            "ara" to "ar",
            "arabic" to "ar",
            "hi" to "hi",
            "hin" to "hi",
            "hindi" to "hi",
        )

        private val SIZE_REGEX = Regex(
            """(?i)\b(\d+(?:\.\d+)?)\s*(GB|MB)\b""",
        )

        private val BITRATE_REGEX = Regex(
            """(?i)\b(\d+(?:\.\d+)?)\s*(Mbps|Mb/s|kbps)\b""",
        )
    }
}
