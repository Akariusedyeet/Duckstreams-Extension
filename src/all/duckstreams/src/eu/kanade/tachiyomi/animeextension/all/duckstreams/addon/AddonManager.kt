package eu.kanade.tachiyomi.animeextension.all.duckstreams.addon

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import keiyoushi.source.AniSource
import keiyoushi.utils.PreferenceDelegate
import keiyoushi.utils.get
import keiyoushi.utils.parallelMapNotNull
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class AddonManager(
    addonDelegate: PreferenceDelegate<String>,
) {
    private val addonValue by addonDelegate

    private var cachedAddons: String? = null
    private var addons: List<AddonDto>? = null

    context(source: AniSource)
    suspend fun getAddons(): List<AddonDto> {
        val value = addonValue
        if (value == cachedAddons) {
            return addons.orEmpty()
        }

        addons = getFromPref(value)
        cachedAddons = value
        return addons.orEmpty()
    }

    fun invalidate() {
        cachedAddons = null
        addons = null
    }

    context(source: AniSource)
    private suspend fun getFromPref(addons: String): List<AddonDto> {
        val urls = addons.lineSequence()
            .mapNotNull(::normalizeManifestUrl)
            .distinct()
            .toList()

        return urls.parallelMapNotNull { manifestUrl ->
            try {
                val manifest = source.client.get(manifestUrl).parseAs<ManifestDto>()
                AddonDto(
                    transportUrl = manifestUrl,
                    manifest = manifest,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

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
}
