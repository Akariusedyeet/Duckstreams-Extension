package eu.kanade.tachiyomi.animeextension.all.duckstreams

internal fun mergeEpisodeVideos(vararg groups: List<VideoDto>): List<VideoDto> {
    val episodes = LinkedHashMap<Pair<Int, Int>, VideoDto>()
    for (video in groups.asSequence().flatten()) {
        val season = video.season?.takeIf { it >= 0 } ?: continue
        val episode = video.episode?.takeIf { it > 0 } ?: continue
        val key = season to episode
        val current = episodes[key]
        if (current == null || video.completenessScore() > current.completenessScore()) {
            episodes[key] = video
        }
    }

    return episodes.values.sortedWith(compareBy<VideoDto>({ it.season }, { it.episode }))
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
