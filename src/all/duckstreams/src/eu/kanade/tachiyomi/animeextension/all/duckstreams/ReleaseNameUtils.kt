package eu.kanade.tachiyomi.animeextension.all.duckstreams

/**
 * Shared release-name checks used by episode matching and subtitle extras. Keeping one definition
 * prevents the subtitle and stream paths from disagreeing about what counts as a batch/season pack.
 */
internal fun String.looksLikePackLabel(): Boolean = PACK_BATCH_MARKER.containsMatchIn(this) ||
    PACK_SEASON_ONLY.containsMatchIn(this) ||
    PACK_EPISODE_RANGE.containsMatchIn(this)

/** True for a single explicit `SxxEyy` episode label (and not an episode range). */
internal fun String.hasExplicitSingleEpisode(): Boolean = EXPLICIT_EPISODE_LABEL.containsMatchIn(this) && !PACK_EPISODE_RANGE.containsMatchIn(this)

internal fun isPackReleaseFilename(name: String): Boolean = name.looksLikePackLabel()

private val PACK_BATCH_MARKER = Regex("(?i)\\b(?:batch|complete|season\\s*pack|full\\s*season)\\b")
private val PACK_SEASON_ONLY = Regex("(?i)\\bS\\d{1,2}\\b(?![\\s._-]*E)")
private val EXPLICIT_EPISODE_LABEL = Regex("(?i)(?<![a-z0-9])S0*\\d{1,2}[\\s._-]*E0*\\d{1,4}(?!\\d)")
private val PACK_EPISODE_RANGE = Regex(
    "(?i)E0*\\d{1,4}\\s*[-~]\\s*(?:S0*\\d{1,2}[\\s._-]*)?E0*\\d{1,4}(?![0-9a-z])|\\b\\d{1,4}\\s*[-~]\\s*\\d{1,4}\\b",
)
