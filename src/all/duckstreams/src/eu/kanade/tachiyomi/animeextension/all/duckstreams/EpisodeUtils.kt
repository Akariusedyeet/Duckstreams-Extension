package eu.kanade.tachiyomi.animeextension.all.duckstreams

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal fun mergeEpisodeVideos(vararg groups: List<VideoDto>): List<VideoDto> = mergeEpisodeVideos(System.currentTimeMillis(), *groups)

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

    val hasRegularSeason = episodes.keys.any { it.first > 0 }
    return episodes.values
        .filterNot { video ->
            hasRegularSeason && video.isEmptySeasonZeroPlaceholder()
        }
        .sortedWith(compareBy<VideoDto>({ it.season }, { it.episode }))
}

private fun VideoDto.isEmptySeasonZeroPlaceholder(): Boolean = season == 0 && episode == 1 &&
    title.isNullOrBlank() && name.isNullOrBlank() && overview.isNullOrBlank() &&
    description.isNullOrBlank() && thumbnail.isNullOrBlank()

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
