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
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.VideoDto
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import keiyoushi.network.get
import keiyoushi.utils.Source
import keiyoushi.utils.addEditTextPreference
import keiyoushi.utils.addSwitchPreference
import keiyoushi.utils.delegate
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CancellationException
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
        val catalog = getManifest(manifestUrl)
            ?.catalogs
            ?.firstOrNull {
                it.type.isMediaType() && !it.hasRequiredExtras()
            }

        val primary = catalog?.let { fetchCatalog(manifestUrl, it, null) }.orEmpty()
        if (primary.isNotEmpty()) {
            return primary
        }

        return CINEMETA_CATALOGS.flatMap { fetchCatalog(CINEMETA_MANIFEST, it, null) }
    }

    private suspend fun getSearchEntries(query: String): List<SAnime> {
        val manifestUrl = metadataManifestUrl()
        val manifest = getManifest(manifestUrl)
        val searchableCatalog = manifest
            ?.catalogs
            ?.firstOrNull {
                it.type.isMediaType() && it.extra.orEmpty().any { extra -> extra.type == ExtraType.SEARCH }
            }

        val rawPrimary = if (manifestUrl == CINEMETA_MANIFEST) {
            emptyList()
        } else {
            searchableCatalog?.let { fetchCatalog(manifestUrl, it, query) }.orEmpty()
        }

        // Some addons advertise a search extra but ignore the query and return their popular list.
        val primary = rawPrimary.filter { it.matchesQuery(query) }

        val cinemeta = CINEMETA_CATALOGS
            .flatMap { fetchCatalog(CINEMETA_MANIFEST, it, query) }
            .filter { it.matchesQuery(query) }

        return rankByQuery(mergeByTypeAndId(primary, cinemeta), query)
    }

    private fun SAnime.matchesQuery(query: String): Boolean {
        val titleTokens = title.titleTokens()
        if (titleTokens.isEmpty()) return false
        return query.titleTokens().any { it in titleTokens }
    }

    private fun String.titleTokens(): Set<String> = split(TITLE_SEPARATOR)
        .filter { it.isNotBlank() && it !in TITLE_STOP_WORDS }
        .toSet()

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
        val normalizedQuery = query.trim().lowercase(Locale.US)
        val rank: (SAnime) -> Int = { anime ->
            val title = anime.title.lowercase(Locale.US)
            when {
                title == normalizedQuery -> 0
                title.startsWith(normalizedQuery) -> 1
                normalizedQuery in title -> 2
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
        val catalogPath = if (query.isNullOrBlank()) {
            "${catalog.id}.json"
        } else {
            "search=${query.trim()}.json"
        }
        val url = base.newBuilder()
            .addPathSegment("catalog")
            .addPathSegment(catalog.type)
            .addPathSegment(catalogPath)
            .build()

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
                    val id = meta.id.takeIf { it.startsWith("tt") } ?: meta.imdbId?.takeIf { it.startsWith("tt") }
                    if (id.isNullOrBlank()) {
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
        val media = parseMediaUrl(anime.url) ?: return anime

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
        val media = parseMediaUrl(anime.url)
            ?: throw IllegalStateException("This title has no playable metadata id.")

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
                compareByDescending<StreamCandidate> { it.resolution }
                    .thenByDescending { it.sizeBytes ?: 0L },
            )
            .take(MAX_STREAMS)

        if (unique.isEmpty()) {
            throw IllegalStateException(NO_DIRECT_LINKS_ERROR)
        }

        return unique.map { it.video }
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

        val searchableText = listOfNotNull(
            name,
            title,
            description,
            behaviorHints?.filename,
        ).joinToString(" ")

        val resolutionLabel = detectResolutionLabel(searchableText)

        val resolution = when (resolutionLabel) {
            "2160p" -> 2160
            "1080p" -> 1080
            "720p" -> 720
            "480p" -> 480
            "360p" -> 360
            else -> 0
        }

        val sizeBytes = behaviorHints?.videoSize ?: SIZE_REGEX.find(searchableText)?.let {
            val value = it.groupValues[1].toDoubleOrNull() ?: return@let null
            val multiplier = if (it.groupValues[2].equals("GB", ignoreCase = true)) {
                1_000_000_000.0
            } else {
                1_000_000.0
            }
            (value * multiplier).toLong()
        }

        val videoTitle = listOfNotNull(
            addonName.takeIf { it.isNotBlank() },
            resolutionLabel,
            sizeBytes?.toReadableSize()?.takeIf { it.isNotBlank() },
            behaviorHints?.filename?.takeIf { it.isNotBlank() },
        ).joinToString(" • ").ifBlank { addonName.ifBlank { "Direct stream" } }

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
            ),
            infoHash = infoHash,
            resolution = resolution,
            sizeBytes = sizeBytes,
        )
    }

    private fun detectResolutionLabel(text: String): String? {
        val found = RESOLUTION_REGEX.findAll(text)
            .map { it.groupValues[1].lowercase(Locale.US) }
            .map { if (it == "4k") "2160p" else it }
            .toList()

        if (found.isEmpty()) {
            return null
        }

        return found.maxByOrNull { RESOLUTION_PRIORITY.indexOf(it) }
    }

    private fun dedupe(candidates: List<StreamCandidate>): List<StreamCandidate> {
        val seenUrls = mutableSetOf<String>()
        val seenHashes = mutableSetOf<String>()
        val seenTitles = mutableSetOf<String>()

        return candidates.filter { candidate ->
            val urlKey = candidate.video.videoUrl.lowercase(Locale.US)
            val hash = candidate.infoHash?.lowercase(Locale.US)
            val titleKey = "${candidate.video.videoTitle}|${candidate.sizeBytes ?: 0L}".lowercase(Locale.US)

            val urlIsNew = seenUrls.add(urlKey)
            val hashIsNew = hash.isNullOrBlank() || seenHashes.add(hash)
            val titleIsNew = seenTitles.add(titleKey)

            urlIsNew && hashIsNew && titleIsNew
        }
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

        val rawType = raw.substring(0, separator).lowercase(Locale.US)
        val type = when (rawType) {
            "movie" -> "movie"
            "series", "tv", "anime" -> "series"
            else -> return null
        }

        val idParts = raw.substring(separator + 1).split(':')
        val baseId = idParts.firstOrNull()?.trim().orEmpty()
        if (baseId.isBlank()) return null

        if (type == "movie") {
            return MediaUrl(type = type, baseId = baseId, streamId = baseId)
        }

        val season = idParts.getOrNull(1)?.toIntOrNull()
        val episode = idParts.getOrNull(2)?.toIntOrNull()
        if (season == null || episode == null) return null

        return MediaUrl(
            type = type,
            baseId = baseId,
            streamId = "$baseId:$season:$episode",
        )
    }

    private fun String.isMediaType(): Boolean = equals("movie", ignoreCase = true) || equals("series", ignoreCase = true)

    private fun Long.toReadableSize(): String = when {
        this >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", this / 1_000_000_000.0)
        this >= 1_000_000L -> String.format(Locale.US, "%.0f MB", this / 1_000_000.0)
        else -> ""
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

    private var SharedPreferences.cachedOnly by preferences.delegate(
        PREF_CACHED_ONLY_KEY,
        PREF_CACHED_ONLY_DEFAULT,
    )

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
            dialogMessage = "One https://.../manifest.json URL per line. Only line 1 is used in Phase 1.",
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

        screen.addSwitchPreference(
            key = PREF_CACHED_ONLY_KEY,
            default = PREF_CACHED_ONLY_DEFAULT,
            title = "Cached / direct links only",
            summary = "Phase 1 only returns direct links, so this is always on.",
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
        val sizeBytes: Long?,
    )

    companion object {
        private const val PREF_STREAMS_KEY = "pref_streams"
        private const val PREF_META_KEY = "pref_meta"
        private const val PREF_CACHED_ONLY_KEY = "pref_cached_only"
        private const val PREF_CACHED_ONLY_DEFAULT = true

        private const val DEFAULT_META_MANIFEST = "https://v3-cinemeta.strem.io/manifest.json"
        private const val CINEMETA_MANIFEST = DEFAULT_META_MANIFEST
        private const val MAX_RESULTS = 40
        private const val MAX_STREAMS = 25

        private const val NO_MANIFEST_ERROR =
            "Could not load the stream addon manifest. Check the URL and your connection."
        private const val NO_DIRECT_LINKS_ERROR =
            "No cached direct links found. In AIOStreams enable 'Cached only' and disable torrent results."

        private val TITLE_SEPARATOR = Regex("""[^\p{L}\p{N}]+""")

        private val TITLE_STOP_WORDS = setOf(
            "the", "a", "an", "of", "and", "or", "to", "in", "on", "at", "for", "with",
        )

        private val CINEMETA_CATALOGS = listOf(
            CatalogDto(id = "top", type = "movie"),
            CatalogDto(id = "top", type = "series"),
        )

        private val RESOLUTION_PRIORITY = listOf("2160p", "1080p", "720p", "480p", "360p")

        private val RESOLUTION_REGEX = Regex(
            """(?i)(?<![a-z0-9])(2160p|4k|1080p|720p|480p|360p)(?![a-z0-9])""",
        )

        private val SIZE_REGEX = Regex(
            """(?i)\b(\d+(?:\.\d+)?)\s*(GB|MB)\b""",
        )
    }
}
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
import eu.kanade.tachiyomi.animesource.model.Video
import keiyoushi.network.get
import keiyoushi.utils.Source
import keiyoushi.utils.addEditTextPreference
import keiyoushi.utils.addSwitchPreference
import keiyoushi.utils.delegate
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CancellationException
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
                    .distinctBy { it.url.substringAfter('|') }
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
        val catalog = getManifest(manifestUrl)
            ?.catalogs
            ?.firstOrNull {
                it.type.isMediaType() && !it.hasRequiredExtras()
            }

        val primary = catalog?.let { fetchCatalog(manifestUrl, it, null) }.orEmpty()
        if (primary.isNotEmpty()) {
            return primary
        }

        return CINEMETA_CATALOGS.flatMap { fetchCatalog(CINEMETA_MANIFEST, it, null) }
    }

    private suspend fun getSearchEntries(query: String): List<SAnime> {
        val manifestUrl = metadataManifestUrl()
        val manifest = getManifest(manifestUrl)
        val searchableCatalog = manifest
            ?.catalogs
            ?.firstOrNull {
                it.type.isMediaType() && it.extra.orEmpty().any { extra -> extra.type == ExtraType.SEARCH }
            }

        val primary = if (manifestUrl == CINEMETA_MANIFEST) {
            emptyList()
        } else {
            searchableCatalog?.let { fetchCatalog(manifestUrl, it, query) }.orEmpty()
        }

        val cinemeta = CINEMETA_CATALOGS.flatMap { fetchCatalog(CINEMETA_MANIFEST, it, query) }
        return primary + cinemeta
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
        val catalogPath = if (query.isNullOrBlank()) {
            "${catalog.id}.json"
        } else {
            "search=$query.json"
        }
        val url = base.newBuilder()
            .addPathSegment("catalog")
            .addPathSegment(catalog.type)
            .addPathSegment(catalogPath)
            .build()

        return try {
            client.get(url, headers)
                .parseAs<CatalogListDto>()
                .metas
                .orEmpty()
                .mapNotNull { meta ->
                    val type = meta.type.ifBlank { catalog.type }.lowercase(Locale.US)
                    if (!type.isMediaType() || meta.id.isBlank() || !meta.id.startsWith("tt")) {
                        return@mapNotNull null
                    }

                    SAnime.create().apply {
                        title = meta.name.ifBlank { meta.id }
                        this.url = "$type|${meta.id}"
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
        val media = parseMediaUrl(anime.url) ?: return anime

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
        val media = parseMediaUrl(anime.url)
            ?: throw IllegalStateException("This title has no playable metadata id.")

        if (media.type == "movie") {
            return listOf(
                SEpisode.create().apply {
                    name = "Movie"
                    url = "movie|${media.baseId}"
                    episode_number = 1F
                },
            )
        }

        val meta = getPreferredMeta("series", media.baseId)
        val videos = meta?.videos.orEmpty()
            .filter { (it.season ?: 0) > 0 && it.episode != null }

        val episodes = if (videos.isNotEmpty()) {
            videos
        } else if (metadataManifestUrl() != CINEMETA_MANIFEST) {
            getMeta(CINEMETA_MANIFEST, "series", media.baseId)
                ?.videos
                .orEmpty()
                .filter { (it.season ?: 0) > 0 && it.episode != null }
        } else {
            emptyList()
        }

        if (episodes.isEmpty()) {
            throw IllegalStateException("Metadata addon returned no episodes. Set a metadata addon URL.")
        }

        return episodes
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
            ?: throw IllegalStateException("Set your Duck Streams manifest URL in DuckStreams settings.")

        if (!addon.manifest.supports(AddonResource.STREAM, media.type, media.streamId)) {
            throw IllegalStateException(
                "No direct streams found for ${media.type} from ${addon.manifest.name}. " +
                    "The addon does not list streams for this type.",
            )
        }

        val streams = fetchStreams(addon, media)
        val candidates = streams.mapNotNull { it.toCandidate(addon.manifest.name) }

        val unique = dedupe(candidates)
            .sortedWith(
                compareByDescending<StreamCandidate> { it.resolution }
                    .thenByDescending { it.sizeBytes ?: 0L },
            )
            .take(MAX_STREAMS)

        if (unique.isEmpty()) {
            throw IllegalStateException(
                "No direct streams found for ${media.type} from ${addon.manifest.name}. " +
                    "Check that the addon returns cached TorBox links and that Cached / direct links only is enabled.",
            )
        }

        return unique.map { it.video }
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

        val searchableText = listOfNotNull(
            name,
            description,
            title,
            behaviorHints?.filename,
        ).joinToString(" ")

        val resolutionLabel = RESOLUTION_REGEX.find(searchableText)?.groupValues?.get(1)
            ?.lowercase(Locale.US)
            ?.let {
                when (it) {
                    "4k" -> "2160p"
                    else -> it
                }
            }

        val resolution = when (resolutionLabel) {
            "2160p" -> 2160
            "1080p" -> 1080
            "720p" -> 720
            "480p" -> 480
            "360p" -> 360
            else -> 0
        }

        val sizeBytes = behaviorHints?.videoSize ?: SIZE_REGEX.find(searchableText)?.let {
            val value = it.groupValues[1].toDoubleOrNull() ?: return@let null
            val multiplier = if (it.groupValues[2].equals("GB", ignoreCase = true)) {
                1_000_000_000.0
            } else {
                1_000_000.0
            }
            (value * multiplier).toLong()
        }

        val videoTitle = listOfNotNull(
            addonName.takeIf { it.isNotBlank() },
            resolutionLabel,
            sizeBytes?.toReadableSize(),
        ).joinToString(" • ").ifBlank { addonName.ifBlank { "Direct stream" } }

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
            ),
            infoHash = infoHash,
            resolution = resolution,
            sizeBytes = sizeBytes,
        )
    }

    private fun dedupe(candidates: List<StreamCandidate>): List<StreamCandidate> {
        val seenUrls = mutableSetOf<String>()
        val seenHashes = mutableSetOf<String>()

        return candidates.filter { candidate ->
            val urlIsNew = seenUrls.add(candidate.video.videoUrl.lowercase(Locale.US))
            val hash = candidate.infoHash?.lowercase(Locale.US)
            val hashIsNew = hash.isNullOrBlank() || seenHashes.add(hash)
            urlIsNew && hashIsNew
        }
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

        val rawType = raw.substring(0, separator).lowercase(Locale.US)
        val type = when (rawType) {
            "movie" -> "movie"
            "series", "tv", "anime" -> "series"
            else -> return null
        }

        val idParts = raw.substring(separator + 1).split(':')
        val baseId = idParts.firstOrNull()?.trim().orEmpty()
        if (baseId.isBlank()) return null

        if (type == "movie") {
            return MediaUrl(type = type, baseId = baseId, streamId = baseId)
        }

        val season = idParts.getOrNull(1)?.toIntOrNull()
        val episode = idParts.getOrNull(2)?.toIntOrNull()
        if (season == null || episode == null) return null

        return MediaUrl(
            type = type,
            baseId = baseId,
            streamId = "$baseId:$season:$episode",
        )
    }

    private fun String.isMediaType(): Boolean = equals("movie", ignoreCase = true) || equals("series", ignoreCase = true)

    private fun Long.toReadableSize(): String = when {
        this >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", this / 1_000_000_000.0)
        this >= 1_000_000L -> String.format(Locale.US, "%.0f MB", this / 1_000_000.0)
        else -> ""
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

    private var SharedPreferences.cachedOnly by preferences.delegate(
        PREF_CACHED_ONLY_KEY,
        PREF_CACHED_ONLY_DEFAULT,
    )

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
            summary = "Line 1 is Duck Streams / AIOStreams. Phase 1 uses the first URL only.",
            dialogMessage = "One https://.../manifest.json URL per line. Phase 1 uses line 1.",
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
            key = PREF_META_KEY,
            default = DEFAULT_META_MANIFEST,
            title = "Metadata manifest URL",
            summary = "Leave empty to use the built-in Cinemeta fallback.",
            dialogMessage = "Default: $DEFAULT_META_MANIFEST",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            validate = isValidManifest,
            validationMessage = {
                "Enter an https://.../manifest.json URL or leave blank for Cinemeta."
            },
            allowBlank = true,
        ) {
            clearSessionCaches()
        }

        screen.addSwitchPreference(
            key = PREF_CACHED_ONLY_KEY,
            default = PREF_CACHED_ONLY_DEFAULT,
            title = "Cached / direct links only",
            summary = "Hide magnet and TorrServer results. Recommended.",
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
        val sizeBytes: Long?,
    )

    companion object {
        private const val PREF_STREAMS_KEY = "pref_streams"
        private const val PREF_META_KEY = "pref_meta"
        private const val PREF_CACHED_ONLY_KEY = "pref_cached_only"
        private const val PREF_CACHED_ONLY_DEFAULT = true

        private const val DEFAULT_META_MANIFEST = "https://v3-cinemeta.strem.io/manifest.json"
        private const val CINEMETA_MANIFEST = DEFAULT_META_MANIFEST
        private const val MAX_RESULTS = 40
        private const val MAX_STREAMS = 25

        private val CINEMETA_CATALOGS = listOf(
            CatalogDto(id = "top", type = "movie"),
            CatalogDto(id = "top", type = "series"),
        )

        private val RESOLUTION_REGEX = Regex(
            """(?i)\b(2160p|4k|1080p|720p|480p|360p)\b""",
        )

        private val SIZE_REGEX = Regex(
            """(?i)\b(\d+(?:\.\d+)?)\s*(GB|MB)\b""",
        )
    }
}
