package eu.kanade.tachiyomi.animeextension.all.duckstreams.addon

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.mapBounded
import eu.kanade.tachiyomi.animeextension.all.duckstreams.normalizeManifestUrl
import keiyoushi.source.AniSource
import keiyoushi.utils.PreferenceDelegate
import keiyoushi.utils.get
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CancellationException

/**
 * Resolves configured Stremio addon manifests. Results are cached per preference value with a TTL
 * so repeated episode openings do not re-fetch manifests while still picking up addon changes
 * without an app restart once the cache expires or is invalidated.
 */
class AddonManager(
    addonDelegate: PreferenceDelegate<String>,
) {
    private val addonValue by addonDelegate

    private val lock = Any()
    private var cachedAddons: String? = null
    private var cachedAt = 0L
    private var addons: List<AddonDto>? = null

    context(source: AniSource)
    suspend fun getAddons(): List<AddonDto> {
        val value = addonValue
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val cached = addons
            if (value == cachedAddons && cached != null && now - cachedAt < CACHE_TTL_MS) {
                return cached
            }
        }

        val fetched = getFromPref(value)
        synchronized(lock) {
            // Do not pin an empty result caused by a failed request; retry on the next call while
            // still caching successful manifests for the TTL.
            if (fetched.isNotEmpty() || value.isBlank()) {
                addons = fetched
                cachedAddons = value
                cachedAt = now
            }
        }
        return fetched
    }

    fun invalidate() {
        synchronized(lock) {
            cachedAddons = null
            cachedAt = 0L
            addons = null
        }
    }

    context(source: AniSource)
    private suspend fun getFromPref(addons: String): List<AddonDto> {
        val urls = addons.lineSequence()
            .mapNotNull(::normalizeManifestUrl)
            .distinct()
            .toList()

        return urls.mapBounded(MAX_CONCURRENT_MANIFESTS) { manifestUrl ->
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
        }.filterNotNull()
    }

    private companion object {
        const val CACHE_TTL_MS = 15 * 60 * 1000L
        const val MAX_CONCURRENT_MANIFESTS = 6
    }
}
