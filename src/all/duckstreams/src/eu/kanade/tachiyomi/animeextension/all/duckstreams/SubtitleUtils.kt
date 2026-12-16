package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonResource
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ResourceDto
import eu.kanade.tachiyomi.animesource.model.Track
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

internal const val OPEN_SUBTITLES_V3_MANIFEST = "https://opensubtitles-v3.strem.io/manifest.json"

internal val openSubtitlesV3Addon: AddonDto = AddonDto(
    transportUrl = OPEN_SUBTITLES_V3_MANIFEST,
    manifest = ManifestDto(
        name = "OpenSubtitles v3",
        types = listOf("movie", "series"),
        resources = listOf(ResourceDto(name = AddonResource.SUBTITLES)),
        idPrefixes = listOf("tt"),
    ),
)

internal fun normalizeImdbId(raw: String?): String? {
    val value = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val candidate = value.substringBefore(':').lowercase(Locale.ROOT)
    return candidate.takeIf { IMDB_ID_REGEX.matches(it) }
}

internal fun subtitleRequestIds(media: MediaUrl, imdbId: String?): List<String> {
    val ids = LinkedHashSet<String>()
    media.streamId.takeIf(String::isNotBlank)?.let(ids::add)

    val imdb = normalizeImdbId(imdbId) ?: normalizeImdbId(media.baseId) ?: normalizeImdbId(media.videoId)
    if (imdb != null) {
        when {
            media.type == "movie" -> ids.add(imdb)
            media.type == "series" && media.season != null && media.episode != null ->
                ids.add("$imdb:${media.season}:${media.episode}")
        }
    }
    return ids.toList()
}

internal fun resolveSubtitleUrl(baseUrl: HttpUrl, rawUrl: String?): HttpUrl? {
    val value = rawUrl?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val resolved = value.toHttpUrlOrNull() ?: baseUrl.resolve(value) ?: return null
    return resolved.takeIf { it.scheme == "https" || it.scheme == "http" }
}

internal fun subtitleTracks(result: SubtitleResultDto, baseUrl: HttpUrl): List<Track> = result.subtitles.orEmpty().mapNotNull { subtitle ->
    val url = resolveSubtitleUrl(baseUrl, subtitle.url) ?: return@mapNotNull null
    val lang = sequenceOf(subtitle.lang, subtitle.language, subtitle.label)
        .mapNotNull { it?.trim() }
        .firstOrNull(String::isNotEmpty)
        ?: "Unknown"
    Track(url.toString(), lang)
}

internal fun finalizeSubtitleTracks(tracks: List<Track>, language: String): List<Track> = tracks.distinctBy { it.url to it.lang.lowercase(Locale.ROOT) }
    .sortedBy { if (it.lang.matchesLanguage(language)) 0 else 1 }

private val IMDB_ID_REGEX = Regex("^tt\\d+$", RegexOption.IGNORE_CASE)
