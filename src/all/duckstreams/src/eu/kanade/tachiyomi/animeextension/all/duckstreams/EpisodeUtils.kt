package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.SEpisode
import java.util.Locale

internal val ANIME_EPISODE_ID = Regex("^(?:kitsu|mal|anilist|anidb):\\d+:(\\d+)$")
internal val ANIME_ID_PREFIX = Regex("^(?:kitsu|mal|anilist|anidb):", RegexOption.IGNORE_CASE)

internal fun MetaDto?.isAnime(): Boolean = this?.genres?.any { it.equals("Anime", ignoreCase = true) } == true ||
    this?.videos.orEmpty().any { ANIME_EPISODE_ID.matches(it.id) }

internal fun MetaDto?.hasAbsoluteAnimeIds(): Boolean = this?.videos.orEmpty().any { ANIME_EPISODE_ID.matches(it.id) }

internal fun MetaDto?.regularEpisodeCount(): Int = this?.videos.orEmpty().count { (it.season ?: 1) > 0 && (it.episode ?: 0) > 0 }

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

/**
 * Separates the host-facing continuous episode number from a provider-verified series-absolute
 * episode number. [absolute] is populated only when every video uses series-absolute ids belonging
 * to the current metadata entry; TVDB season/episode coordinates and per-season entries never
 * become absolute numbers by arithmetic.
 */
internal data class EpisodeNumbering(
    val display: Int?,
    val absolute: Int?,
)

internal fun episodeNumberings(
    videos: List<VideoDto>,
    isAnime: Boolean,
    baseId: String,
    perSeasonEntry: Boolean = false,
): List<EpisodeNumbering> {
    if (!isAnime) {
        return videos.mapIndexed { index, video ->
            EpisodeNumbering(video.episode?.takeIf { it > 0 } ?: (index + 1), absolute = null)
        }
    }

    val idMatches = videos.map { ANIME_EPISODE_ID.matchEntire(it.id) }
    val idBases = idMatches.mapNotNull { it?.value?.substringBeforeLast(':') }.distinct()
    val usesSeriesAbsoluteIds = !perSeasonEntry &&
        idMatches.all { it != null } &&
        idBases.singleOrNull()?.equals(baseId, ignoreCase = true) == true
    if (usesSeriesAbsoluteIds) {
        return videos.mapIndexed { index, video ->
            val absolute = idMatches[index]?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
            EpisodeNumbering(absolute, absolute = absolute)
        }
    }

    // Per-season metadata (TVDB, or separate Kitsu entries per season) restarts at episode 1.
    // Anime has no season selector in the host, so offset each season by the episodes before it
    // and show one continuous episode list. Playback URLs keep the original season/episode and do
    // not claim an absolute number unless the provider supplied series-absolute ids.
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
        val localEpisode = video.episode?.takeIf { it > 0 } ?: idEpisode
        EpisodeNumbering(localEpisode?.let { seasonOffsets.getValue(season) + it }, absolute = null)
    }
}

internal fun episodeNumbers(
    videos: List<VideoDto>,
    isAnime: Boolean,
    baseId: String,
    perSeasonEntry: Boolean = false,
): List<Int?> = episodeNumberings(videos, isAnime, baseId, perSeasonEntry).map { it.display }

/** Extracts a season number from a per-season metadata title such as `Show Season 2`. */
internal fun metadataSeasonNumber(title: String?): Int? {
    val name = title?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
    val match = METADATA_SEASON_PATTERNS.firstNotNullOfOrNull { it.find(name) } ?: return null
    return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
}

/**
 * Metadata providers return separate single-season entries for some anime (for example Kitsu
 * `Show Season 2` with all videos labelled season 1, episodes 1..25). Treat them as that season
 * so `S02E01` releases and season-specific subtitles match.
 */
internal fun MetaDto?.singleSeasonNumber(): Int? {
    val videos = this?.videos.orEmpty()
    if (videos.isEmpty() || videos.any { (it.season ?: 1) > 1 }) return null
    return metadataSeasonNumber(this?.name)
}

/** Episode count before [beforeSeason], used to keep continuous anime episode numbers. */
internal fun priorSeasonEpisodeCount(meta: MetaDto?, beforeSeason: Int): Int {
    if (meta == null || beforeSeason <= 1) return 0
    val seasonMaxEpisode = HashMap<Int, Int>()
    for (video in meta.videos.orEmpty()) {
        val season = video.season ?: 1
        if (season < 1 || season >= beforeSeason) continue
        val idEpisode = ANIME_EPISODE_ID.matchEntire(video.id)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val episode = video.episode?.takeIf { it > 0 } ?: idEpisode ?: continue
        seasonMaxEpisode[season] = maxOf(seasonMaxEpisode[season] ?: 0, episode)
    }
    return seasonMaxEpisode.values.sum()
}

internal fun buildEpisodeList(
    meta: MetaDto?,
    media: MediaUrl,
    includeSpecials: Boolean = false,
    episodeOffset: Int = 0,
): List<SEpisode> {
    val rawVideos = meta?.videos.orEmpty()
    val isAnime = meta?.genres?.any { it.equals("Anime", ignoreCase = true) } == true ||
        rawVideos.any { ANIME_EPISODE_ID.matches(it.id) }
    val singleSeason = meta.singleSeasonNumber()
    val videos = if (isAnime) {
        rawVideos.mapNotNull { video ->
            val idEpisode = ANIME_EPISODE_ID.matchEntire(video.id)
                ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
            val sourceSeason = video.season ?: 1
            val season = if (singleSeason != null && sourceSeason == 1) singleSeason else sourceSeason
            val episode = video.episode?.takeIf { it > 0 } ?: idEpisode ?: return@mapNotNull null
            if (season < 0) return@mapNotNull null
            video.copy(season = season, episode = episode)
        }
    } else {
        rawVideos.map { video ->
            val sourceSeason = video.season ?: 1
            if (singleSeason != null && sourceSeason == 1) video.copy(season = singleSeason) else video
        }
    }
    val merged = mergeEpisodeVideos(videos)
    val regular = dropPlaceholderEpisodes(merged.filter { (it.season ?: 0) != 0 })
    val numberings = episodeNumberings(regular, isAnime, media.baseId, perSeasonEntry = singleSeason != null)
        .map { numbering ->
            val display = numbering.display?.let { if (episodeOffset > 0) it + episodeOffset else it }
            // An offset only changes the host-facing continuous number, never the verified
            // provider-absolute coordinate.
            EpisodeNumbering(display, numbering.absolute)
        }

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
        absoluteEpisode: Int? = null,
    ): SEpisode = SEpisode.create().apply {
        this.name = name
        url = episodeMediaUrl(media, displaySeason, displayEpisode, videoId, absoluteEpisode)
        episode_number = number.toFloat()
        summary = video.overview ?: video.description
        preview_url = video.thumbnail
        date_upload = parseReleaseDateMillis(video.released) ?: 0L
    }

    val regularEpisodes = regular.mapIndexedNotNull { index, video ->
        val numbering = numberings[index]
        val number = numbering.display ?: return@mapIndexedNotNull null
        val season = video.season ?: 0
        val providerEpisode = video.episode ?: 0
        // A verified series-absolute id is the canonical identity. In season 1 a conflicting
        // provider episode coordinate must not replace it (e.g. kitsu:12:901 labelled as S1E2).
        val episode = if (isAnime &&
            season == 1 &&
            numbering.absolute != null &&
            numbering.absolute > 0 &&
            providerEpisode != numbering.absolute
        ) {
            numbering.absolute
        } else {
            providerEpisode
        }
        val videoId = video.id.takeIf(String::isNotBlank)
            ?: if (isAnime) {
                numbering.absolute?.let { "${media.baseId}:$it" } ?: "${media.baseId}:$season:$episode"
            } else {
                "${media.baseId}:$season:$episode"
            }
        val title = episodeTitle(video, "Episode $number")

        // AnymeX derives its season selector from "Season N" in the episode title. Keep that only
        // for live-action TV/movies; anime (including OVAs) stays one continuous numbered list with
        // only the episode dropdown so season-based metadata is not split or mismatched. AnymeX
        // still needs the episode number in the title for its parser, so use "Episode N - title"
        // without the season prefix.
        val episodeName = if (isAnime) {
            if (title == "Episode $number") title else "Episode $number - $title"
        } else {
            val displayEpisode = episode.takeIf { it > 0 } ?: number
            "Season $season - Episode $displayEpisode - $title"
        }

        buildEpisode(video, number, season, episode, episodeName, videoId, numbering.absolute)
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
        buildEpisode(video, number, season, episode, specialName, videoId, absoluteEpisode = null)
    }
}

internal data class ExpectedEpisode(
    val absolute: Int?,
    val season: Int?,
    val episode: Int?,
)

@Suppress("UNUSED_PARAMETER")
internal fun expectedEpisode(media: MediaUrl, episodeNumber: Float? = null): ExpectedEpisode {
    val explicitAbsolute = media.absoluteEpisode?.takeIf { it > 0 }
    // Old library URLs predate the explicit `a:` coordinate. Recover an absolute id only when the
    // provider video id suffix clearly differs from the local episode (for example
    // kitsu:12:1025 on S21E134). Per-season entries such as kitsu:12268:1 are left local, and the
    // host's display number is never promoted to a verified absolute episode hint.
    val legacyMatch = media.videoId?.let(ANIME_EPISODE_ID::matchEntire)
    val legacyAbsolute = legacyMatch?.groupValues?.get(1)?.toIntOrNull()?.takeIf { id ->
        id > 0 && (media.episode == null || id != media.episode)
    }
    val absolute = explicitAbsolute ?: legacyAbsolute
    // Keep provider season/episode coordinates for multi-season mappings such as S21E134
    // (kitsu:12:1025), but a conflicting season-1 coordinate cannot overwrite the canonical
    // series-absolute episode. This also repairs legacy URLs saved as e:1:2|v:kitsu:12:901.
    val providerEpisode = media.episode?.takeIf { episode ->
        absolute == null || media.season != 1 || episode == absolute
    }
    return ExpectedEpisode(absolute, media.season, providerEpisode ?: absolute)
}

private val METADATA_SEASON_PATTERNS = listOf(
    Regex("(?i)\\bseason\\s*0*(\\d{1,2})\\b"),
    Regex("(?i)\\b0*(\\d{1,2})(?:st|nd|rd|th)\\s+season\\b"),
)
private val HASH_OR_DIGITS = Regex("(?i)^(?:[0-9a-f]{8}|\\d+)$")
private const val EPISODE_NUMBER_BOUNDARY = "(?=\\z|[^\\w]|v\\d)"
private val SXXEYY = Regex(
    "(?i)(?<![a-z0-9])S0*(\\d{1,2})[\\s._-]*E0*(\\d{1,4})$EPISODE_NUMBER_BOUNDARY",
)
private val X_STYLE = Regex(
    "(?i)(?<![a-z0-9])0*(\\d{1,2})\\s*x\\s*0*(\\d{1,4})$EPISODE_NUMBER_BOUNDARY",
)
private val SEASON_EPISODE_WORDS = Regex(
    "(?i)\\bseason\\s*0*(\\d{1,2})[\\s,._/-]*(?:episode|ep\\.?|e)\\s*0*(\\d{1,4})$EPISODE_NUMBER_BOUNDARY",
)
private val SEASON_SEPARATED_EPISODE = Regex(
    "(?i)(?<![a-z0-9])S0*(\\d{1,2})[\\s._-]+0*(\\d{1,3})$EPISODE_NUMBER_BOUNDARY",
)
private val SEASON_MARKER = Regex("(?i)(?<![a-z0-9])S0*(\\d{1,2})(?![a-z0-9])")
private val ORDINAL_SEASON_MARKER = Regex("(?i)\\b0*(\\d{1,2})(?:st|nd|rd|th)\\s+season\\b")
private val SEASON_WORD_MARKER = Regex("(?i)\\bseason\\s*0*(\\d{1,2})(?![a-z0-9])")
private val NUMBERED_EPISODE_NUMBER = Regex(
    "(?i)(?<![a-z0-9])(?:e|ep|episode)[\\s._-]*0*(\\d{1,4})$EPISODE_NUMBER_BOUNDARY",
)
private val DASH_EPISODE_NUMBER = Regex(
    "(?<![\\w.])\\s*-\\s*-?0*(\\d{1,4})$EPISODE_NUMBER_BOUNDARY",
)
private val NUMBERED_EPISODE_LABEL = Regex(
    "(?i)(?<![a-z0-9])(?:e|ep|episode)[\\s._-]*0*\\d+$EPISODE_NUMBER_BOUNDARY",
)
private val DASH_EPISODE_LABEL = Regex("(?<![\\w.])\\s*-\\s*0*\\d{1,4}$EPISODE_NUMBER_BOUNDARY")

/** Pure name check. [season] may be null (absolute numbering). */
internal fun filenameMatchesEpisode(name: String, season: Int?, episode: Int): Boolean {
    val expected = if (season == null) {
        ExpectedEpisode(episode, null, episode)
    } else {
        ExpectedEpisode(null, season, episode)
    }
    return filenameMatchesEpisode(name, expected)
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

internal enum class EpisodeMatchStatus {
    /** Metadata filename/selection explicitly confirms the requested episode. */
    MATCH,

    /** A filename or selected file explicitly names a different episode. Never playable. */
    MISMATCH,

    /** No usable episode label (or an unsplit pack). Only usable with explicit opt-in. */
    UNCONFIRMED,
}

internal fun StreamDto.episodeMatchStatus(expected: ExpectedEpisode): EpisodeMatchStatus {
    val isTorrent = infoHash != null || streamData?.torrent != null
    if (isTorrent) {
        val labelledSelected = selectedFileNames().filter { it.hasEpisodeLabel() }
        if (labelledSelected.isNotEmpty()) {
            if (labelledSelected.any { it.looksLikePackLabel() }) return EpisodeMatchStatus.UNCONFIRMED
            // AIOStreams marks a file inside a season-pack torrent as seasonPack=true because the
            // folder name carries the season. When the stream selects one file (fileIdx or a direct
            // URL), its explicit episode label is authoritative and the folder/torrent title is not.
            if (hasSelectedFileIndex() || hasPlayableHttpUrl() || !looksLikePack()) {
                return if (labelledSelected.all { filenameMatchesEpisode(it, expected) }) {
                    EpisodeMatchStatus.MATCH
                } else {
                    EpisodeMatchStatus.MISMATCH
                }
            }
        }
        if (looksLikePack()) return EpisodeMatchStatus.UNCONFIRMED
    }
    val names = episodeNames()
    // No release name means no episode was identified, whether the stream is HTTP or torrent.
    // Playback selection requires an explicit MATCH; unlabelled streams are never silently trusted.
    if (names.isEmpty()) return EpisodeMatchStatus.UNCONFIRMED
    val labelledNames = names.filter { it.hasEpisodeLabel() }
    if (labelledNames.isNotEmpty()) {
        return if (labelledNames.all { filenameMatchesEpisode(it, expected) }) {
            EpisodeMatchStatus.MATCH
        } else {
            EpisodeMatchStatus.MISMATCH
        }
    }
    return if (names.any { filenameMatchesEpisode(it, expected) }) {
        EpisodeMatchStatus.MATCH
    } else {
        EpisodeMatchStatus.UNCONFIRMED
    }
}

internal fun StreamDto.matchesExpectedEpisode(expected: ExpectedEpisode): Boolean = episodeMatchStatus(expected) == EpisodeMatchStatus.MATCH

/** True only when a filename/selection explicitly names another episode. */
internal fun StreamDto.explicitlyMismatchesEpisode(expected: ExpectedEpisode): Boolean = episodeMatchStatus(expected) == EpisodeMatchStatus.MISMATCH

/**
 * Legacy prefilter that still admits unlabelled HTTP results. Playback uses
 * [matchesExpectedEpisode]; this helper is kept only for callers that explicitly want to
 * inspect explicit mismatches separately from unconfirmed names.
 */
internal fun StreamDto.matchesExpectedEpisodeOrUnlabelled(expected: ExpectedEpisode): Boolean = episodeMatchStatus(expected) != EpisodeMatchStatus.MISMATCH

/** HTTP series playback requires an explicit episode match unless the request is a movie. */
internal fun StreamDto.acceptsAsHttpEpisode(expected: ExpectedEpisode, isMovie: Boolean): Boolean = isMovie || episodeMatchStatus(expected) == EpisodeMatchStatus.MATCH

private fun StreamDto.selectedFileNames(): List<String> = listOfNotNull(
    behaviorHints?.filename,
    streamData?.filename,
).map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()

private fun StreamDto.hasSelectedFileIndex(): Boolean = (streamData?.torrent?.fileIdx ?: fileIdx)?.let { it >= 0 } == true

private fun StreamDto.hasPlayableHttpUrl(): Boolean {
    val value = url?.trim().orEmpty()
    return value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)
}

private fun StreamDto.episodeNames(): List<String> = listOfNotNull(
    behaviorHints?.filename,
    streamData?.filename,
    name,
    title,
    streamData?.torrent?.title,
    streamData?.folderName,
).filter { it.isNotBlank() }

private fun String.hasEpisodeLabel(): Boolean {
    val label = withoutReleaseYearRanges()
    return SXXEYY.containsMatchIn(label) ||
        X_STYLE.containsMatchIn(label) ||
        SEASON_EPISODE_WORDS.containsMatchIn(label) ||
        SEASON_SEPARATED_EPISODE.containsMatchIn(label) ||
        NUMBERED_EPISODE_LABEL.containsMatchIn(label) ||
        DASH_EPISODE_LABEL.containsMatchIn(label)
}

internal fun filenameMatchesEpisode(name: String, expected: ExpectedEpisode): Boolean {
    val label = name.withoutReleaseYearRanges()
    if (label.looksLikePackLabel()) return false

    val seasonEpisodes = SXXEYY.findAll(label).toList()
    if (seasonEpisodes.isNotEmpty()) {
        return seasonEpisodes.any { match ->
            match.groupValues[1].toIntOrNull() == expected.season &&
                match.groupValues[2].toIntOrNull() == expected.episode
        }
    }

    val xEpisodes = X_STYLE.findAll(label).toList()
    if (xEpisodes.isNotEmpty()) {
        return xEpisodes.any { match ->
            match.groupValues[1].toIntOrNull() == expected.season &&
                match.groupValues[2].toIntOrNull() == expected.episode
        }
    }

    val wordEpisodes = SEASON_EPISODE_WORDS.findAll(label).toList()
    if (wordEpisodes.isNotEmpty()) {
        return wordEpisodes.any { match ->
            match.groupValues[1].toIntOrNull() == expected.season &&
                match.groupValues[2].toIntOrNull() == expected.episode
        }
    }

    val separatedEpisodes = SEASON_SEPARATED_EPISODE.findAll(label).toList()
    if (separatedEpisodes.isNotEmpty()) {
        return separatedEpisodes.any { match ->
            match.groupValues[1].toIntOrNull() == expected.season &&
                match.groupValues[2].toIntOrNull() == expected.episode
        }
    }

    val seasonMarkers = buildSet {
        SEASON_MARKER.findAll(label).forEach { match ->
            match.groupValues[1].toIntOrNull()?.let(::add)
        }
        SEASON_WORD_MARKER.findAll(label).forEach { match ->
            match.groupValues[1].toIntOrNull()?.let(::add)
        }
        ORDINAL_SEASON_MARKER.findAll(label).forEach { match ->
            match.groupValues[1].toIntOrNull()?.let(::add)
        }
    }
    val numbers = episodeNumbersIn(label)
    // A provider-verified series-absolute number wins over loose "Season N" folder hints. Explicit
    // SxxEyy markers above remain authoritative.
    if (expected.absolute != null && expected.absolute in numbers) return true
    if (seasonMarkers.isNotEmpty()) {
        if (expected.season != null && expected.season !in seasonMarkers) return false
        return expected.episode?.let { it in numbers } == true
    }
    if (expected.season != null && expected.season > 1) return false
    return expected.episode?.let { it in numbers } == true
}

private fun episodeNumbersIn(name: String): Set<Int> = buildSet {
    NUMBERED_EPISODE_NUMBER.findAll(name).forEach { match ->
        match.groupValues[1].toIntOrNull()?.let(::add)
    }
    DASH_EPISODE_NUMBER.findAll(name).forEach { match ->
        match.groupValues[1].toIntOrNull()?.let(::add)
    }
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
