package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.SEpisode
import java.util.Locale

internal val ANIME_EPISODE_ID = Regex("^(?:kitsu|mal|anilist|anidb):\\d+:(\\d+)$")
internal val ANIME_ID_PREFIX = Regex("^(?:kitsu|mal|anilist|anidb):", RegexOption.IGNORE_CASE)

internal fun MetaDto?.isAnime(): Boolean = this?.genres?.any { it.equals("Anime", ignoreCase = true) } == true ||
    this?.videos.orEmpty().any { ANIME_EPISODE_ID.matches(it.id) }

internal fun MetaDto?.hasAbsoluteAnimeIds(): Boolean = this?.videos.orEmpty().any { ANIME_EPISODE_ID.matches(it.id) }

internal fun MetaDto?.needsAnimeNumbering(media: MediaUrl): Boolean {
    if (this == null) return false
    if (ANIME_ID_PREFIX.containsMatchIn(media.baseId)) return false
    if (!isAnime() || hasAbsoluteAnimeIds()) return false
    val regular = videos.orEmpty().filter { (it.season ?: 0) > 0 }
    val seasons = regular.mapNotNull { it.season }.distinct()
    return regular.size > 26 || seasons.size > 1
}

internal fun episodeNumber(video: VideoDto, index: Int, isAnime: Boolean): Int? {
    if (isAnime) {
        val match = ANIME_EPISODE_ID.matchEntire(video.id)
        if (match != null) return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
        return video.episode?.takeIf { it > 0 }
    }
    return index + 1
}

internal fun episodeNumbers(videos: List<VideoDto>, isAnime: Boolean, baseId: String): List<Int?> {
    if (!isAnime) {
        return videos.mapIndexed { index, video ->
            video.episode?.takeIf { it > 0 } ?: (index + 1)
        }
    }

    val idMatches = videos.map { ANIME_EPISODE_ID.matchEntire(it.id) }
    val idBases = idMatches.mapNotNull { it?.value?.substringBeforeLast(':') }.distinct()
    val usesAbsoluteIds = idMatches.all { it != null } &&
        idBases.singleOrNull()?.equals(baseId, ignoreCase = true) == true
    if (usesAbsoluteIds) {
        return videos.mapIndexed { index, video ->
            idMatches[index]?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
                ?: video.episode?.takeIf { it > 0 }
                ?: episodeNumber(video, index, isAnime = true)
        }
    }

    // Per-season metadata (TVDB, or separate Kitsu entries per season) restarts at episode 1.
    // Anime has no season selector in the host, so offset each season by the episodes before it
    // and show one continuous episode list. Playback URLs keep the original season/episode.
    val seasonMaxEpisode = HashMap<Int, Int>()
    for (video in videos) {
        val season = video.season ?: 1
        val idEpisode = ANIME_EPISODE_ID.matchEntire(video.id)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val localEpisode = video.episode?.takeIf { it > 0 } ?: idEpisode ?: continue
        seasonMaxEpisode[season] = maxOf(seasonMaxEpisode[season] ?: 0, localEpisode)
    }
    val seasonOffsets = HashMap<Int, Int>()
    var priorEpisodes = 0
    for (season in seasonMaxEpisode.keys.sorted()) {
        seasonOffsets[season] = priorEpisodes
        priorEpisodes += seasonMaxEpisode.getValue(season)
    }
    return videos.map { video ->
        val season = video.season ?: 1
        val idEpisode = ANIME_EPISODE_ID.matchEntire(video.id)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val localEpisode = video.episode?.takeIf { it > 0 } ?: idEpisode ?: return@map null
        seasonOffsets.getValue(season) + localEpisode
    }
}

internal fun buildEpisodeList(
    meta: MetaDto?,
    media: MediaUrl,
    includeSpecials: Boolean = false,
): List<SEpisode> {
    val rawVideos = meta?.videos.orEmpty()
    val isAnime = meta?.genres?.any { it.equals("Anime", ignoreCase = true) } == true ||
        rawVideos.any { ANIME_EPISODE_ID.matches(it.id) }
    val videos = if (isAnime) {
        rawVideos.mapNotNull { video ->
            val idEpisode = ANIME_EPISODE_ID.matchEntire(video.id)
                ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
            val season = video.season ?: 1
            val episode = video.episode?.takeIf { it > 0 } ?: idEpisode ?: return@mapNotNull null
            if (season < 0) return@mapNotNull null
            video.copy(season = season, episode = episode)
        }
    } else {
        rawVideos
    }
    val merged = mergeEpisodeVideos(videos)
    val regular = dropPlaceholderEpisodes(merged.filter { (it.season ?: 0) != 0 })
    val numbers = episodeNumbers(regular, isAnime, media.baseId)

    fun episodeTitle(video: VideoDto, fallback: String): String = sequenceOf(video.title, video.name)
        .filterNotNull()
        .map(String::trim)
        .firstOrNull(String::isNotEmpty)
        ?.replaceFirst(EPISODE_TITLE_PREFIX, "")
        ?.takeIf(String::isNotBlank)
        ?: fallback

    fun buildEpisode(
        video: VideoDto,
        number: Int,
        displaySeason: Int,
        displayEpisode: Int,
        name: String,
        videoId: String,
    ): SEpisode = SEpisode.create().apply {
        this.name = name
        url = episodeMediaUrl(media, displaySeason, displayEpisode, videoId)
        episode_number = number.toFloat()
        summary = video.overview ?: video.description
        preview_url = video.thumbnail
        date_upload = parseReleaseDateMillis(video.released) ?: 0L
    }

    val regularEpisodes = regular.mapIndexedNotNull { index, video ->
        val number = numbers[index] ?: return@mapIndexedNotNull null
        val season = video.season ?: 0
        val episode = video.episode ?: 0
        val videoId = video.id.takeIf(String::isNotBlank)
            ?: if (isAnime) "${media.baseId}:$number" else "${media.baseId}:$season:$episode"
        val title = episodeTitle(video, "Episode $number")

        // AnymeX derives its season selector from "Season N" in the episode title. Keep that only
        // for live-action TV episodes; anime stays one continuous numbered list.
        val episodeName = if (isAnime) {
            title
        } else {
            val displayEpisode = episode.takeIf { it > 0 } ?: number
            "Season $season - Episode $displayEpisode - $title"
        }

        buildEpisode(video, number, season, episode, episodeName, videoId)
    }

    if (!includeSpecials) return regularEpisodes

    // Specials (season 0) are opt-in because metadata providers often include many OVAs/specials
    // that would interrupt the continuous anime numbering. When enabled, list them after regular
    // episodes with their own season-0 playback coordinates.
    val specials = dropPlaceholderEpisodes(merged.filter { (it.season ?: 0) == 0 })
    val nextNumber = (regularEpisodes.maxOfOrNull { it.episode_number }?.toInt() ?: 0) + 1
    return regularEpisodes + specials.mapIndexed { index, video ->
        val season = 0
        val episode = video.episode?.takeIf { it > 0 } ?: (index + 1)
        val number = nextNumber + index
        val videoId = video.id.takeIf(String::isNotBlank) ?: "${media.baseId}:$season:$episode"
        val title = episodeTitle(video, "Special $episode")
        val specialName = if (isAnime) {
            if (title == "Special $episode" || title.startsWith("Special ", ignoreCase = true)) {
                title
            } else {
                "Special $episode - $title"
            }
        } else {
            "Season 0 - Episode $episode - $title"
        }
        buildEpisode(video, number, season, episode, specialName, videoId)
    }
}

internal data class ExpectedEpisode(
    val absolute: Int?,
    val season: Int?,
    val episode: Int?,
)

internal fun expectedEpisode(media: MediaUrl): ExpectedEpisode {
    val match = media.videoId?.let(ANIME_EPISODE_ID::matchEntire)
    val idNumber = match?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    // Per-season Kitsu/TVDB ids can equal the local episode number (e.g. kitsu:12268:1 for S2E1).
    // Treat them as absolute only when they actually differ from the local episode.
    val absolute = idNumber?.takeIf { media.episode == null || it != media.episode }
    return ExpectedEpisode(absolute, media.season, media.episode ?: absolute)
}

private val BATCH_MARKER = Regex("(?i)\\b(?:batch|complete|season\\s*pack|full\\s*season)\\b")
private val SEASON_ONLY = Regex("(?i)\\bS\\d{1,2}\\b(?![\\s._-]*E)")
private val RANGE_MARKER = Regex(
    "(?i)E\\d{1,4}\\s*[-~]\\s*E\\d{1,4}(?![0-9a-z])|\\b\\d{1,4}\\s*[-~]\\s*\\d{1,4}\\b",
)
private val HASH_OR_DIGITS = Regex("(?i)^(?:[0-9a-f]{8}|\\d+)$")
private val SXXEYY = Regex("(?i)(?<![a-z0-9])S0*(\\d{1,2})[\\s._-]*E0*(\\d{1,4})(?!\\d)")
private val NUMBERED_EPISODE_LABEL = Regex("(?i)(?<![a-z0-9])(?:e|ep|episode)[\\s._-]*0*\\d+(?![0-9])")
private val DASH_EPISODE_LABEL = Regex("(?<![\\w.])\\s*-\\s*0*\\d{1,4}(?![\\w])")

private fun String.looksLikePackLabel(): Boolean = BATCH_MARKER.containsMatchIn(this) ||
    SEASON_ONLY.containsMatchIn(this) ||
    RANGE_MARKER.containsMatchIn(this)

/** Pure name check. [season] may be null (absolute numbering). */
internal fun filenameMatchesEpisode(name: String, season: Int?, episode: Int): Boolean {
    if (name.looksLikePackLabel()) return false
    val sxe = SXXEYY.findAll(name).toList()
    if (sxe.isNotEmpty()) {
        return sxe.any { match ->
            match.groupValues[1].toIntOrNull() == season && match.groupValues[2].toIntOrNull() == episode
        }
    }
    if (season != null && season > 1) return false
    return hasNumberedEpisode(name, episode)
}

private fun hasNumberedEpisode(name: String, episode: Int): Boolean {
    val ep = Regex("(?i)(?<![a-z0-9])(?:e|ep|episode)[\\s._-]*0*$episode(?![0-9])")
    if (ep.containsMatchIn(name)) return true
    val dash = Regex("(?<![\\w.])\\s*-\\s*0*$episode(?![\\w])")
    return dash.containsMatchIn(name)
}

/** True when a torrent stream is a multi-file pack / season pack. */
internal fun StreamDto.looksLikePack(): Boolean {
    val data = streamData
    if (data?.parsedFile?.seasonPack == true) return true
    if (data?.filename?.looksLikePackLabel() == true) return true
    if (data?.folderName?.looksLikePackLabel() == true) return true
    if (data?.torrent?.title?.looksLikePackLabel() == true) return true
    return behaviorHints?.filename?.looksLikePackLabel() == true
}

internal fun StreamDto.matchesExpectedEpisode(expected: ExpectedEpisode): Boolean {
    val isTorrent = infoHash != null || streamData?.torrent != null
    if (isTorrent && looksLikePack()) return false
    val names = episodeNames()
    if (names.isEmpty()) return !isTorrent
    val labelledNames = names.filter { it.hasEpisodeLabel() }
    if (labelledNames.isNotEmpty()) return labelledNames.all { filenameMatchesEpisode(it, expected) }
    return names.any { filenameMatchesEpisode(it, expected) }
}

/** Retain HTTP results when their names do not identify an episode, but reject explicit mismatches. */
internal fun StreamDto.matchesExpectedEpisodeOrUnlabelled(expected: ExpectedEpisode): Boolean {
    val labelledNames = episodeNames().filter { it.hasEpisodeLabel() }
    return labelledNames.isEmpty() || labelledNames.all { filenameMatchesEpisode(it, expected) }
}

private fun StreamDto.episodeNames(): List<String> = listOfNotNull(
    behaviorHints?.filename,
    streamData?.filename,
    name,
    title,
    streamData?.torrent?.title,
    streamData?.folderName,
).filter { it.isNotBlank() }

private fun String.hasEpisodeLabel(): Boolean = SXXEYY.containsMatchIn(this) ||
    NUMBERED_EPISODE_LABEL.containsMatchIn(this) ||
    DASH_EPISODE_LABEL.containsMatchIn(this)

internal fun filenameMatchesEpisode(name: String, expected: ExpectedEpisode): Boolean {
    if (name.looksLikePackLabel()) return false
    val seasonEpisodes = SXXEYY.findAll(name).toList()
    if (seasonEpisodes.isNotEmpty()) {
        return seasonEpisodes.any { match ->
            match.groupValues[1].toIntOrNull() == expected.season &&
                match.groupValues[2].toIntOrNull() == expected.episode
        }
    }
    if (expected.absolute?.let { hasNumberedEpisode(name, it) } == true) return true
    if (expected.season != null && expected.season > 1) return false
    return expected.episode?.let { hasNumberedEpisode(name, it) } == true
}

internal fun streamReleaseGroup(stream: StreamDto): String? {
    val filename = stream.behaviorHints?.filename
    if (filename != null) {
        BRACKET_GROUP.findAll(filename).forEach { match ->
            val group = match.groupValues[1].trim()
            if (group.isEmpty() || group.lowercase(Locale.US) in GROUP_TAGS) return@forEach
            if (group.length > 30 || HASH_OR_DIGITS.matches(group)) return@forEach
            return group
        }
    }
    return stream.streamData?.parsedFile?.releaseGroup?.trim()?.takeIf(String::isNotEmpty)
}

internal fun streamIndexer(stream: StreamDto): String? {
    val marker = INDEXER_MARKER.find(stream.title.orEmpty())
        ?: INDEXER_MARKER.find(stream.description.orEmpty())
    return marker?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty)
        ?: stream.streamData?.indexer?.trim()?.takeIf(String::isNotEmpty)
}

enum class StreamTitleStyle {
    MINIMAL,
    EMOJI,
}

internal fun formatStreamVideoTitle(
    releaseGroup: String?,
    indexer: String?,
    resolution: String?,
    bitrate: String?,
    size: String?,
    format: String?,
    language: String?,
    isTorrent: Boolean = false,
    style: StreamTitleStyle = StreamTitleStyle.MINIMAL,
): String {
    val seen = mutableSetOf<String>()
    fun raw(value: String?): String? {
        val text = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return text.takeIf { seen.add(it.lowercase(Locale.US)) }
    }

    val sourceType = if (isTorrent) "Torrent" else "HTTP"
    val hasDetails = listOf(releaseGroup, indexer, resolution, bitrate, size, format, language)
        .any { !it.isNullOrBlank() }
    // Bitrate is derived from size and duration, so only show it when size is missing.
    val detailBitrate = bitrate.takeIf { size.isNullOrBlank() }

    // Two scannable lines: what it is first, then technical details and origin.
    return when (style) {
        StreamTitleStyle.MINIMAL -> {
            // Quiet, monochrome, iOS-like: text glyphs instead of colour emoji, light separators.
            fun part(symbol: String, value: String?): String? = raw(value)?.let { "$symbol $it" }
            val primary = listOfNotNull(
                part("◈", resolution),
                part("▤", size),
                part("◎", language),
                if (hasDetails) part(if (isTorrent) "⇅" else "↗", sourceType) else null,
            )
            val secondary = listOfNotNull(
                part("»", detailBitrate),
                part("▭", format),
                part("▪", releaseGroup),
                part("◉", indexer),
            )
            listOf(primary, secondary)
                .map { it.joinToString("  ·  ") }
                .filter(String::isNotEmpty)
                .joinToString("\n")
                .ifBlank { "Video" }
        }
        StreamTitleStyle.EMOJI -> {
            fun part(icon: String, value: String?): String? = raw(value)?.let { "$icon $it" }
            val primary = listOfNotNull(
                part("🎬", resolution),
                part("📦", size),
                part("🗣️", language),
                if (hasDetails) part(if (isTorrent) "🧲" else "🌐", sourceType) else null,
            )
            val secondary = listOfNotNull(
                part("⚡", detailBitrate),
                part("🎞️", format),
                part("🏷️", releaseGroup),
                part("📡", indexer),
            )
            listOf(primary, secondary)
                .map { it.joinToString("  •  ") }
                .filter(String::isNotEmpty)
                .joinToString("\n")
                .ifBlank { "🎬 Video" }
        }
    }
}

private val PLACEHOLDER_EPISODE_TITLE = Regex("(?i)^(?:episode|ep\\.?)\\s*\\d+$")

private fun VideoDto.isPlaceholderEpisode(): Boolean {
    val episodeTitle = sequenceOf(title, name)
        .mapNotNull { it?.trim() }
        .firstOrNull(String::isNotEmpty)
    val genericTitle = episodeTitle == null || PLACEHOLDER_EPISODE_TITLE.matches(episodeTitle)
    return available == false &&
        released.isNullOrBlank() &&
        overview.isNullOrBlank() &&
        description.isNullOrBlank() &&
        genericTitle
}

/**
 * Metadata providers sometimes list an announced next season (or unaired episodes) as unavailable
 * placeholder entries ("Episode 1", no air date, no overview). Drop those while keeping real
 * episodes. If everything is a placeholder, keep the list so the series still opens.
 */
internal fun dropPlaceholderEpisodes(videos: List<VideoDto>): List<VideoDto> {
    if (videos.isEmpty()) return videos
    val filtered = videos.filterNot(VideoDto::isPlaceholderEpisode)
    return filtered.ifEmpty { videos }
}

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
    return episodes.values.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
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

private val EPISODE_TITLE_PREFIX = Regex(
    "^(?:S\\d+[\\s:_.-]*E\\d+|Season\\s+\\d+[\\s,:-]+(?:Episode|Ep\\.?)\\s*\\d+|Episode\\s+\\d+|Ep\\.?\\s*\\d+)\\s*[-–—:]?\\s*",
    RegexOption.IGNORE_CASE,
)
private val BRACKET_GROUP = Regex("\\[([^]]+)]")
private val INDEXER_MARKER = Regex("(?:⚙️|🔍|📡|🏷️)\\s*([^\\n]+)")
private val GROUP_TAGS = setOf(
    "1080p", "2160p", "720p", "480p", "4320p", "1440p", "4k", "uhd", "hevc", "x265", "h265", "aac",
    "batch", "dual", "multi", "bd", "web-dl", "webdl", "web", "x264", "h264", "av1", "10bit", "8bit",
)
