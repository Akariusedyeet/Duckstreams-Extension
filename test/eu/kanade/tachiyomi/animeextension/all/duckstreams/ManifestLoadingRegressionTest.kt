package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.AddonManager
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.AddonRole
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonResource
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ResourceDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.parseStreamAddonSlotSpecs
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ManifestLoadingRegressionTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val streamAddonJson = """
        {
          "name": "AIOStreams",
          "types": ["movie", "series"],
          "idPrefixes": ["tt"],
          "resources": [
            {"name": "stream", "types": ["movie", "series"], "idPrefixes": ["tt", "kitsu:"]},
            "subtitles"
          ]
        }
    """.trimIndent()

    private val subtitleAddonJson = """
        {
          "name": "Subtitles Addon",
          "types": ["movie", "series"],
          "idPrefixes": ["tt"],
          "resources": [
            {"name": "subtitles", "types": ["movie", "series"], "idPrefixes": ["tt"]}
          ]
        }
    """.trimIndent()

    private val secondaryHybridAddonJson = """
        {
          "name": "Secondary Hybrid",
          "types": ["movie", "series"],
          "resources": ["stream", "subtitles"]
        }
    """.trimIndent()

    private val secondSubtitleAddonJson = """
        {
          "name": "OpenSubtitles Mirror",
          "types": ["movie", "series"],
          "resources": ["subtitles"]
        }
    """.trimIndent()

    @Test
    fun `failed stream manifest cannot promote subtitle addon into stream slot`() = runBlocking {
        val streamUrl = "https://stream.example/stremio/secret-uuid-123/secret-token/manifest.json"
        val subtitleUrl = "https://subs.example/manifest.json"
        val secondaryHybridUrl = "https://hybrid.example/manifest.json"
        val streamRecovered = AtomicBoolean(false)

        val client = mockHttpClient { request ->
            val url = request.url.toString()
            when {
                url == streamUrl && !streamRecovered.get() ->
                    jsonResponse(request, 502, """{"error":"bad gateway"}""")
                url == streamUrl ->
                    jsonResponse(request, 200, streamAddonJson)
                url == subtitleUrl ->
                    jsonResponse(request, 200, subtitleAddonJson)
                url == secondaryHybridUrl ->
                    jsonResponse(request, 200, secondaryHybridAddonJson)
                else -> error("Unexpected URL: $url")
            }
        }

        val manager = AddonManager(
            readAddonsPref = { "$streamUrl\n$subtitleUrl\n$secondaryHybridUrl" },
        )

        val failedLoad = manager.loadAddons(
            fetchManifestText = { url -> fetchViaOkHttpClient(client, url) },
            json = json,
        )
        assertEquals(3, failedLoad.entries.size)
        assertEquals(AddonRole.STREAM, failedLoad.entries[0].role)
        assertEquals(AddonRole.SUBTITLE, failedLoad.entries[1].role)
        assertEquals(AddonRole.SUBTITLE, failedLoad.entries[2].role)

        assertNull(failedLoad.streamAddon)
        assertNotNull(failedLoad.streamFailure)
        assertEquals(ManifestFailureKind.HTTP_ERROR, failedLoad.streamFailure!!.kind)
        assertEquals(502, failedLoad.streamFailure!!.httpStatusCode)
        assertTrue(failedLoad.streamFailure!!.cause is HttpException)
        assertEquals(2, failedLoad.subtitleAddons.size)
        assertEquals("Subtitles Addon", failedLoad.subtitleAddons[0].manifest.name)

        var thrown: IllegalStateException? = null
        try {
            failedLoad.requireStreamAddon()
        } catch (e: IllegalStateException) {
            thrown = e
        }
        assertNotNull(thrown)
        assertTrue(thrown!!.cause is HttpException)
        assertTrue(thrown.message.orEmpty().contains("HTTP 502"))
        assertFalse(thrown.message.orEmpty().contains("secret-uuid-123"))
        assertFalse(thrown.message.orEmpty().contains("secret-token"))

        // Primary failure must not be cached across retries once the stream manifest recovers.
        streamRecovered.set(true)
        val recoveredLoad = manager.loadAddons(
            fetchManifestText = { url -> fetchViaOkHttpClient(client, url) },
            json = json,
        )
        assertNotNull(recoveredLoad.streamAddon)
        assertEquals("AIOStreams", recoveredLoad.streamAddon!!.manifest.name)
        assertEquals(3, recoveredLoad.subtitleAddons.size)
    }

    @Test
    fun `invalid primary stream manifest URL never shifts subtitle addon to slot zero`() = runBlocking {
        val subtitleUrl = "https://subs.example/manifest.json"
        val manager = AddonManager(
            readAddonsPref = { "http://insecure.example/manifest.json\n$subtitleUrl" },
        )

        val load = manager.loadAddons(
            fetchManifestText = { subtitleAddonJson },
            json = json,
        )

        assertEquals(2, load.entries.size)
        assertEquals(AddonRole.STREAM, load.entries[0].role)
        assertNull(load.streamAddon)
        assertEquals(ManifestFailureKind.INVALID_URL, load.streamFailure?.kind)
        assertEquals(AddonRole.SUBTITLE, load.entries[1].role)
        assertEquals("Subtitles Addon", load.entries[1].addon?.manifest?.name)

        val slots = parseStreamAddonSlotSpecs("http://insecure.example/manifest.json\n$subtitleUrl")
        assertEquals(listOf(AddonRole.STREAM, AddonRole.SUBTITLE), slots.map { it.role })
        assertNull(slots[0].normalizedUrl)
        assertEquals(subtitleUrl, slots[1].normalizedUrl)
    }

    @Test
    fun `successful stream and subtitle manifests retain configured roles and capabilities`() = runBlocking {
        val streamUrl = "https://stream.example/manifest.json"
        val subtitleUrl = "https://subs.example/manifest.json"
        val requestCount = AtomicInteger(0)

        val client = mockHttpClient { request ->
            requestCount.incrementAndGet()
            when (request.url.toString()) {
                streamUrl -> jsonResponse(request, 200, streamAddonJson)
                subtitleUrl -> jsonResponse(request, 200, subtitleAddonJson)
                else -> error("Unexpected URL: ${request.url}")
            }
        }
        val manager = AddonManager(readAddonsPref = { "$streamUrl\n$subtitleUrl" })

        val state = manager.loadAddons(
            fetchManifestText = { url -> fetchViaOkHttpClient(client, url) },
            json = json,
        )
        assertEquals(2, requestCount.get())
        assertEquals(2, state.entries.size)
        assertEquals(AddonRole.STREAM, state.entries[0].role)
        assertEquals(AddonRole.SUBTITLE, state.entries[1].role)
        assertSame(state.entries[0].addon, state.streamAddon)
        assertEquals("AIOStreams", state.streamAddon?.manifest?.name)
        assertEquals(listOf("AIOStreams", "Subtitles Addon"), state.subtitleAddons.map { it.manifest.name })
        assertTrue(state.optionalFailures.isEmpty())

        // Clean loads are cached within the TTL.
        val cached = manager.loadAddons(
            fetchManifestText = { url -> fetchViaOkHttpClient(client, url) },
            json = json,
        )
        assertEquals(2, requestCount.get())
        assertSame(state.streamAddon, cached.streamAddon)
    }

    @Test
    fun `failed optional subtitle addon does not break loading valid stream and subtitle addons`() = runBlocking {
        val streamUrl = "https://stream.example/manifest.json"
        val brokenSubUrl = "https://broken-subs.example/stremio/secret-sub-key/manifest.json"
        val goodSubUrl = "https://good-subs.example/manifest.json"

        val manager = AddonManager(readAddonsPref = { "$streamUrl\n$brokenSubUrl\n$goodSubUrl" })
        val state = manager.loadAddons(
            fetchManifestText = { url ->
                when (url) {
                    streamUrl -> streamAddonJson
                    brokenSubUrl -> throw IOException("timeout reaching $brokenSubUrl")
                    goodSubUrl -> secondSubtitleAddonJson
                    else -> error("Unexpected URL: $url")
                }
            },
            json = json,
        )

        val streamAddon = state.requireStreamAddon()
        assertEquals("AIOStreams", streamAddon.manifest.name)
        assertEquals(listOf("AIOStreams", "OpenSubtitles Mirror"), state.subtitleAddons.map { it.manifest.name })
        assertEquals(1, state.optionalFailures.size)
        val optionalFailure = state.optionalFailures.single()
        assertEquals(1, optionalFailure.slotIndex)
        assertEquals(AddonRole.SUBTITLE, optionalFailure.role)
        assertEquals(ManifestFailureKind.NETWORK_ERROR, optionalFailure.failure?.kind)
        assertTrue(optionalFailure.failure?.cause is IOException)
        assertFalse(optionalFailure.failure?.summary.orEmpty().contains("secret-sub-key"))
    }

    @Test
    fun `resource-level idPrefixes take precedence over root-level idPrefixes`() {
        val streamWinsManifest = json.decodeFromString<ManifestDto>(streamAddonJson)

        // Root idPrefixes=["tt"] must not reject kitsu: when stream resource declares ["tt", "kitsu:"].
        assertTrue(streamWinsManifest.supports(AddonResource.STREAM, "series", "kitsu:50827:1"))
        assertTrue(streamWinsManifest.supports(AddonResource.STREAM, "series", "tt12345:1:1"))
        assertFalse(streamWinsManifest.supports(AddonResource.STREAM, "series", "mal:50827:1"))

        // Explicit narrower resource idPrefixes also override a broader root idPrefixes list.
        val narrowStreamManifest = ManifestDto(
            name = "Narrow Stream",
            types = listOf("movie", "series"),
            idPrefixes = listOf("tt", "kitsu:"),
            resources = listOf(
                ResourceDto(
                    name = AddonResource.STREAM,
                    types = listOf("series"),
                    idPrefixes = listOf("tt"),
                ),
            ),
        )
        assertFalse(narrowStreamManifest.supports(AddonResource.STREAM, "series", "kitsu:50827:1"))
        assertTrue(narrowStreamManifest.supports(AddonResource.STREAM, "series", "tt39123061:2:1"))

        val unsupportedDiagnostic = describeUnsupportedManifestResource(
            manifest = narrowStreamManifest,
            resourceType = AddonResource.STREAM,
            entryType = "series",
            id = "kitsu:50827:1",
            addonLabel = "Stream addon #1",
        )
        assertTrue(unsupportedDiagnostic.contains("kitsu:"))
        assertTrue(unsupportedDiagnostic.contains("tt"))
    }

    @Test
    fun `root-level idPrefixes remain fallback when resource-level idPrefixes are absent`() {
        val manifest = json.decodeFromString<ManifestDto>(
            """
            {
              "name": "Root Fallback",
              "types": ["movie", "series"],
              "idPrefixes": ["tt"],
              "resources": [
                "subtitles",
                {"name": "meta", "types": ["series"]}
              ]
            }
            """.trimIndent(),
        )

        assertTrue(manifest.supports(AddonResource.SUBTITLES, "series", "tt39123061:2:1"))
        assertFalse(manifest.supports(AddonResource.SUBTITLES, "series", "kitsu:50827:1"))
        assertTrue(manifest.supports(AddonResource.META, "series", "tt39123061"))
        assertFalse(manifest.supports(AddonResource.META, "series", "kitsu:50827"))

        // Without root or resource prefixes, all id prefixes are allowed.
        val openManifest = ManifestDto(
            name = "Open",
            types = listOf("series"),
            idPrefixes = null,
            resources = listOf(ResourceDto(name = AddonResource.STREAM)),
        )
        assertTrue(openManifest.supports(AddonResource.STREAM, "series", "kitsu:50827:1"))
    }

    @Test
    fun `missing, invalid, parse-failed, and redacted manifests retain clear diagnostics`() = runBlocking {
        // Blank config reports missing manifest.
        val emptyManager = AddonManager(readAddonsPref = { "   \n  " })
        val emptyLoad = emptyManager.loadAddons(fetchManifestText = { error("Should not fetch") }, json = json)
        assertTrue(emptyLoad.entries.isEmpty())
        var missingError: IllegalStateException? = null
        try {
            emptyLoad.requireStreamAddon()
        } catch (e: IllegalStateException) {
            missingError = e
        }
        assertTrue(missingError?.message.orEmpty().contains("No stream manifest URL configured"))

        // Malformed JSON / HTML gateway body preserves PARSE_ERROR + SerializationException cause.
        val url = "https://addon.example/stremio/private-user/private-key/manifest.json"
        val parseFailLoad = AddonManager(readAddonsPref = { url }).loadAddons(
            fetchManifestText = { "<html>502 Bad Gateway</html>" },
            json = json,
        )
        assertEquals(ManifestFailureKind.PARSE_ERROR, parseFailLoad.streamFailure?.kind)
        assertTrue(parseFailLoad.streamFailure?.cause is SerializationException)

        // Empty JSON object or unrecognized error object fails as INVALID_MANIFEST.
        val emptyJsonLoad = AddonManager(readAddonsPref = { url }).loadAddons(
            fetchManifestText = { """{"error":"invalid token"}""" },
            json = json,
        )
        assertEquals(ManifestFailureKind.INVALID_MANIFEST, emptyJsonLoad.streamFailure?.kind)
        assertTrue(emptyJsonLoad.streamFailure?.cause is InvalidManifestException)

        // Subtitle-only manifest placed in slot 0 is reported clearly without promoting anything.
        val subOnlyLoad = AddonManager(readAddonsPref = { url }).loadAddons(
            fetchManifestText = { subtitleAddonJson },
            json = json,
        )
        val slot0 = subOnlyLoad.requireStreamAddon()
        val capabilityError = describeUnsupportedManifestResource(
            manifest = slot0.manifest,
            resourceType = AddonResource.STREAM,
            entryType = "series",
            id = "tt39123061:2:1",
            addonLabel = "Stream addon #1",
        )
        assertTrue(capabilityError.contains("does not provide streams"))
        assertTrue(capabilityError.contains("provides: subtitles"))

        // Wrong media type on a stream-capable addon reports clear type mismatch diagnostic.
        val movieOnlyManifest = ManifestDto(
            name = "Movies Only",
            types = listOf("movie"),
            resources = listOf(ResourceDto(name = AddonResource.STREAM)),
        )
        val typeError = describeUnsupportedManifestResource(
            manifest = movieOnlyManifest,
            resourceType = AddonResource.STREAM,
            entryType = "series",
            id = "tt39123061:2:1",
            addonLabel = "Stream addon #1",
        )
        assertTrue(typeError.contains("does not provide streams for 'series'"))

        // Diagnostic URL/text sanitizer protects API keys and secret paths while preserving clean host paths.
        val report = formatManifestTestReport(
            listOf(
                ManifestTestEntry(
                    label = "Stream manifest 1",
                    url = "https://addon.example/stremio/secret-uuid/secret-key/manifest.json?apikey=topsecret",
                    error = describeManifestError(
                        IOException("GET https://addon.example/stremio/secret-uuid/secret-key/manifest.json?apikey=topsecret failed"),
                    ),
                ),
            ),
        )
        assertTrue(report.contains("https://addon.example/<redacted>/manifest.json"))
        assertFalse(report.contains("secret-uuid"))
        assertFalse(report.contains("secret-key"))
        assertFalse(report.contains("topsecret"))
    }

    private fun fetchViaOkHttpClient(client: OkHttpClient, url: String): String {
        val request = Request.Builder().url(url).build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpException(response.code)
            response.body.string()
        }
    }

    private fun mockHttpClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error $code")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
}
