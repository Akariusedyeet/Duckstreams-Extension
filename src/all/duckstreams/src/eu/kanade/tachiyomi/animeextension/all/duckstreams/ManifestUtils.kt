package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonResource
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import eu.kanade.tachiyomi.network.HttpException
import java.io.IOException

internal data class ManifestTestEntry(
    val label: String,
    val url: String,
    val name: String? = null,
    val capabilities: String? = null,
    val error: String? = null,
)

internal fun manifestCapabilities(manifest: ManifestDto): String {
    val resources = manifest.resources.map { it.name }.toSet()
    val capabilities = buildList {
        if (AddonResource.STREAM in resources) add("streams")
        if (AddonResource.SUBTITLES in resources) add("subtitles")
        if (AddonResource.META in resources) add("meta")
        if (manifest.catalogs.isNotEmpty()) add("catalogs")
    }
    return capabilities.joinToString(", ").ifEmpty { "no supported resources" }
}

internal fun formatManifestTestReport(entries: List<ManifestTestEntry>): String {
    if (entries.isEmpty()) return "No manifest URLs configured."
    return entries.joinToString("\n") { entry ->
        if (entry.error != null) {
            "[FAIL] ${entry.label}: ${entry.url.ifBlank { "(none)" }}\n  ${entry.error}"
        } else {
            val caps = entry.capabilities ?: "no supported resources"
            val name = entry.name?.trim()?.takeIf(String::isNotEmpty) ?: "Unnamed addon"
            "[OK] ${entry.label}: $name ($caps)"
        }
    }
}

internal fun describeManifestError(error: Throwable): String = when {
    error is HttpException -> "HTTP ${error.code}"
    error is IOException -> error.message?.trim()?.takeIf(String::isNotEmpty) ?: "Network error"
    else -> error.message?.trim()?.takeIf(String::isNotEmpty)
        ?: error::class.simpleName
        ?: "Invalid manifest response"
}.take(200)
