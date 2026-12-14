package eu.kanade.tachiyomi.animeextension.all.duckstreams

import okhttp3.HttpUrl
import java.util.Locale

internal fun catalogRequestUrl(baseUrl: HttpUrl, type: String, catalogId: String, query: String?): HttpUrl {
    val builder = baseUrl.newBuilder()
        .addPathSegment("catalog")
        .addPathSegment(type)

    if (query.isNullOrBlank()) {
        builder.addPathSegment("$catalogId.json")
    } else {
        builder.addPathSegment(catalogId)
            .addPathSegment("search=${query.trim()}.json")
    }

    return builder.build()
}

internal fun String.isMediaType(): Boolean = normalizeCatalogMediaType(this) != null || equals("anime", ignoreCase = true)

internal fun String.normalizedTitle(): String = lowercase(Locale.US)
    .split(TITLE_SEPARATOR)
    .filter(String::isNotBlank)
    .joinToString(" ")

internal fun String.matchesTitleQuery(query: String): Boolean {
    val normalized = normalizedTitle()
    val normalizedQuery = query.normalizedTitle()
    val titleTokens = normalized.titleTokens()
    val queryTokens = normalizedQuery.titleTokens()
    if (titleTokens.isEmpty() || queryTokens.isEmpty()) return false

    // Keep leading articles meaningful in multiword queries, so "The Boys" does not match "Boys State".
    if (normalizedQuery.split(' ').any { it in TITLE_STOP_WORDS } && !normalized.contains(normalizedQuery)) {
        return false
    }
    return queryTokens.all { it in titleTokens }
}

internal fun preferredFallbackFlags(language: String, languageMatches: List<Boolean>): List<Boolean> {
    if (language.isBlank() || languageMatches.isEmpty() || languageMatches.any { it }) {
        return languageMatches
    }

    // If the requested language is absent, keep the best available stream as the preferred fallback.
    return languageMatches.indices.map { it == 0 }
}

private fun String.titleTokens(): Set<String> = split(' ')
    .filter { it.isNotBlank() && it !in TITLE_STOP_WORDS }
    .toSet()

private val TITLE_SEPARATOR = Regex("""[^\p{L}\p{N}]+""")

private val TITLE_STOP_WORDS = setOf(
    "the", "a", "an", "of", "and", "or", "to", "in", "on", "at", "for", "with",
)
