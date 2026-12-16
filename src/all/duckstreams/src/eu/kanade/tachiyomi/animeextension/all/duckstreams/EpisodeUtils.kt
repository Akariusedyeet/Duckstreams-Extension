package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.SEpisode
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal fun mergeEpisodeVideos(vararg groups: List<VideoDto>): List<VideoDto> = mergeEpisodeVideos(System.currentTimeMillis(), *groups)

internal val ANIME_EPISODE_ID = Regex("^(?:kitsu|mal|anilist|anidb):\\d+:(\\d+)$")

internal fun episodeNumber(video: VideoDto, index: Int, isAnime: Boolean): Int? {
    if (isAnime) {
        val match = ANIME_EPISODE_ID.matchEntire(video.id)
        if (match != null) return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
        return video.episode?.takeIf { it > 0 }
    }
    return index + 1
}

internal fun buildEpisodeList(meta: MetaDto?, media: MediaUrl): List<SEpisode> {
    val rawVideos = meta?.videos.orEmpty()
    val isAnime = meta?.genres?.any { it.equals("Anime", ignoreCase = true) } == true ||
        rawVideos.any { ANIME_EPISODE_ID.matches(it.id) }
    val videos = if (isAnime) {
        rawVideos.mapNotNull { video ->
            val idEpisode = ANIME_EPISODE_ID.matchEntire(video.id)?.groupValues?.get(1)?.toIntOrNull()
            val season = video.season ?: 1
            val episode = video.episode ?: idEpisode ?: return@mapNotNull null
            if (season < 0 || episode <= 0) return@mapNotNull null
            video.copy(season = season, episode = episode)
        }
    } else {
        rawVideos
    }
    val regular = mergeEpisodeVideos(videos).filter { (it.season ?: 0) != 0 }

    return regular.mapIndexedNotNull { index, video ->
        val number = episodeNumber(video, index, isAnime) ?: return@mapIndexedNotNull null
        val season = video.season ?: 0
        val episode = video.episode ?: 0
        val videoId = video.id.takeIf(String::isNotBlank)
            ?: if (isAnime) "${media.baseId}:$number" else "${media.baseId}:$season:$episode"
        val title = sequenceOf(video.title, video.name)
            .filterNotNull()
            .map(String::trim)
            .firstOrNull(String::isNotEmpty)
            ?.replaceFirst(EPISODE_TITLE_PREFIX, "")
            ?.takeIf(String::isNotBlank)
            ?: "Episode $number"

        SEpisode.create().apply {
            name = title
            url = episodeMediaUrl(media, season, episode, videoId)
            episode_number = number.toFloat()
            summary = video.overview ?: video.description
            preview_url = video.thumbnail
        }
    }
}

internal data class ExpectedEpisode(
    val absolute: Int?,
    val season: Int?,
    val episode: Int?,
)

internal fun expectedEpisode(media: MediaUrl): ExpectedEpisode {
    val match = media.videoId?.let(ANIME_EPISODE_ID::matchEntire)
    val absolute = if (match != null) {
        match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
    } else {
        media.episode
    }
    return ExpectedEpisode(absolute, media.season, media.episode)
}

internal fun filenameMatchesEpisode(filename: String, expected: ExpectedEpisode): Boolean {
    val absolute = expected.absolute?.takeIf { it > 0 }?.let {
        Regex("(?i)(?<![0-9])0*$it(?![0-9pPiI])").containsMatchIn(filename)
    } == true
    val seasonEpisode = if (expected.season != null && expected.episode != null) {
        val season = expected.season
        val episode = expected.episode
        Regex("(?i)\\bS0*$season[\\s._-]*E0*$episode\\b").containsMatchIn(filename) ||
            Regex("(?i)\\b0*$season[\\s._-]*x[\\s._-]*0*$episode\\b").containsMatchIn(filename)
    } else {
        false
    }
    return absolute || seasonEpisode
}

internal fun StreamDto.matchesExpectedEpisode(expected: ExpectedEpisode): Boolean = sequenceOf(
    behaviorHints?.filename,
    streamData?.filename,
    title?.lineSequence()?.drop(1)?.firstOrNull(),
).firstOrNull { it?.isNotBlank() == true }
    ?.let { filenameMatchesEpisode(it, expected) }
    ?: false

internal fun streamReleaseGroup(stream: StreamDto): String? {
    val filename = stream.behaviorHints?.filename
    if (filename != null) {
        BRACKET_GROUP.findAll(filename).forEach { match ->
            val group = match.groupValues[1].trim()
            if (group.isNotEmpty() && group.lowercase(Locale.US) !in GROUP_TAGS) return group
        }
        TRAILING_GROUP.find(filename)?.groupValues?.get(1)?.trim()?.takeIf {
            it.isNotEmpty() && it.lowercase(Locale.US) !in GROUP_TAGS && it.any(Char::isLetter)
        }?.let { return it }
    }
    return stream.streamData?.parsedFile?.releaseGroup?.trim()?.takeIf(String::isNotEmpty)
}

internal fun streamIndexer(stream: StreamDto): String? {
    val marker = INDEXER_MARKER.find(stream.title.orEmpty())
        ?: INDEXER_MARKER.find(stream.description.orEmpty())
    return marker?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty)
        ?: stream.streamData?.indexer?.trim()?.takeIf(String::isNotEmpty)
}

internal fun formatStreamVideoTitle(
    releaseGroup: String?,
    indexer: String?,
    resolution: String?,
    bitrate: String?,
    size: String?,
    format: String?,
    language: String?,
    addon: String?,
): String = listOfNotNull(
    releaseGroup?.let { "[$it]" },
    indexer,
    resolution,
    bitrate,
    size,
    format,
    language,
    addon,
).distinctBy { it.lowercase(Locale.US) }
    .joinToString(" • ")
    .ifBlank { "Video" }

internal fun mergeEpisodeVideos(nowMillis: Long, vararg groups: List<VideoDto>): List<VideoDto> {
    val validVideos = groups.asSequence().flatten()
        .filter { (it.season ?: -1) >= 0 && (it.episode ?: 0) > 0 }
        .toList()
    val futureOnlyEpisodes = validVideos
        .groupBy { it.season!! to it.episode!! }
        .filterValues { videos ->
            videos.all { video -> video.releaseTimeMillis()?.let { it > nowMillis } == true }
        }
        .keys

    val episodes = LinkedHashMap<Pair<Int, Int>, VideoDto>()
    for (video in validVideos) {
        val season = video.season!!
        val episode = video.episode!!
        val key = season to episode
        if (key in futureOnlyEpisodes) continue

        val current = episodes[key]
        if (current == null || video.completenessScore() > current.completenessScore()) {
            episodes[key] = video
        }
    }

    return episodes.values
        .sortedWith(compareBy<VideoDto>({ it.season }, { it.episode }))
}

private fun VideoDto.releaseTimeMillis(): Long? = released?.let(::parseReleaseTimeMillis)

private fun parseReleaseTimeMillis(value: String): Long? {
    val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ssX",
    )
    for (pattern in patterns) {
        val parser = SimpleDateFormat(pattern, Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val position = ParsePosition(0)
        val parsed = parser.parse(value, position)
        if (parsed != null && position.index == value.length) return parsed.time
    }
    return null
}

private fun VideoDto.completenessScore(): Int = listOf(
    title,
    name,
    overview,
    description,
    thumbnail,
    released,
    id,
).count { !it.isNullOrBlank() }

private val EPISODE_TITLE_PREFIX = Regex("^(?:S\\d+[\\s:_.-]*E\\d+|Episode\\s+\\d+|Ep\\.?\\s*\\d+)\\s*[-–—:]\\s*")
private val BRACKET_GROUP = Regex("\\[([^]]+)]")
private val TRAILING_GROUP = Regex("-([A-Za-z0-9][A-Za-z0-9._-]*)\\.[^.]+$")
private val INDEXER_MARKER = Regex("(?:⚙️|🔍|📡|🏷️)\\s*([^\\n]+)")
private val GROUP_TAGS = setOf(
    "1080p", "2160p", "720p", "480p", "4320p", "1440p", "4k", "uhd", "hevc", "x265", "h265", "aac",
    "batch", "dual", "multi", "bd", "web-dl", "webdl", "web", "x264", "h264", "av1", "10bit", "8bit",
)
