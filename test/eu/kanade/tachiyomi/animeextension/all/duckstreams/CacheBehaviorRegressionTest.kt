package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.AddonManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class CacheBehaviorRegressionTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val media = MediaUrl("series", "anime.series", "kitsu:50827", season = 2, episode = 1)
    private val expected = ExpectedEpisode(season = 2, episode = 1, absolute = null)

    @Test
    fun `empty and informational-only stream responses are not pinned and retry retrieves new streams`() = runBlocking {
        var now = 1_000L
        val streamCache = TtlCache<String, List<StreamDto>>(
            ttlMillis = 120_000L,
            maxEntries = 32,
            clock = { now },
        )
        val responses = ArrayDeque(
            listOf(
                """{"streams":[]}""",
                """{"streams":[{"name":"TorBox","title":"⏳ Caching to debrid\nTry again shortly"}]}""",
                """{"streams":[{"name":"AIOStreams","url":"https://cdn.example/ramparts.s02e01.mkv","behaviorHints":{"filename":"Ramparts.of.Ice.S02E01.1080p.mkv"}}]}""",
            ),
        )
        val fetchControls = mutableListOf<CacheControl>()

        // Call 1: empty response must not stay in streamCache.
        val first = fetchAndCacheStreams(
            streamCache = streamCache,
            cacheKey = "stream|kitsu:50827:2:1",
            fetchStreamsJson = { control ->
                fetchControls += control
                responses.removeFirst()
            },
            parseStreams = { body -> parseStreamResponse(body, media, json) },
        )
        assertTrue(first.isEmpty())
        assertEquals(0, streamCache.size())

        // Call 2 (immediate retry without advancing clock): informational-only response also not cached.
        val second = fetchAndCacheStreams(
            streamCache = streamCache,
            cacheKey = "stream|kitsu:50827:2:1",
            fetchStreamsJson = { control ->
                fetchControls += control
                responses.removeFirst()
            },
            parseStreams = { body -> parseStreamResponse(body, media, json) },
        )
        assertEquals(1, second.size)
        assertNull(second.single().toPlayableStreamUrl())
        assertEquals(0, streamCache.size())

        // Call 3 (immediate retry): retrieves newly available playable stream and caches it.
        val third = fetchAndCacheStreams(
            streamCache = streamCache,
            cacheKey = "stream|kitsu:50827:2:1",
            fetchStreamsJson = { control ->
                fetchControls += control
                responses.removeFirst()
            },
            parseStreams = { body -> parseStreamResponse(body, media, json) },
        )
        assertEquals(1, third.size)
        assertEquals("https://cdn.example/ramparts.s02e01.mkv", third.single().toPlayableStreamUrl())
        assertEquals(1, streamCache.size())
        assertTrue(fetchControls.all { it.noCache && it.maxAgeSeconds <= 0 })

        // TtlCache also never stores zero/negative TTL entries and expires cleanly at boundary.
        streamCache.put("dead", third, ttlMillis = 0L)
        assertNull(streamCache.get("dead"))
        now += 120_000L
        assertNull(streamCache.get("stream|kitsu:50827:2:1"))
    }

    @Test
    fun `valid playable stream responses remain cached in memory within TTL and refresh after expiry`() = runBlocking {
        var now = 10_000L
        val streamCache = TtlCache<String, List<StreamDto>>(
            ttlMillis = 120_000L,
            maxEntries = 32,
            clock = { now },
        )
        val fetchCount = AtomicInteger(0)
        val serverVersion = AtomicInteger(1)

        val load: suspend () -> List<StreamDto> = {
            fetchAndCacheStreams(
                streamCache = streamCache,
                cacheKey = "stream|onepiece:901",
                fetchStreamsJson = {
                    fetchCount.incrementAndGet()
                    val v = serverVersion.get()
                    """{"streams":[{"url":"https://cdn.example/op901-v$v.mkv","title":"One Piece 901"}]}"""
                },
                parseStreams = { body -> parseStreamResponse(body, media, json) },
            )
        }

        val initial = load()
        assertEquals("https://cdn.example/op901-v1.mkv", initial.single().toPlayableStreamUrl())
        assertEquals(1, fetchCount.get())

        // Within 2-minute TTL, valid response is served from streamCache without re-fetching.
        now += 60_000L
        serverVersion.set(2)
        val cached = load()
        assertEquals("https://cdn.example/op901-v1.mkv", cached.single().toPlayableStreamUrl())
        assertEquals(1, fetchCount.get())

        // After TTL expires, fresh response is fetched.
        now += 60_000L
        val refreshed = load()
        assertEquals("https://cdn.example/op901-v2.mkv", refreshed.single().toPlayableStreamUrl())
        assertEquals(2, fetchCount.get())
    }

    @Test
    fun `FORCE_NETWORK stream fetches and session cache clearing bypass max-age=600 HTTP disk cache`() = runBlocking {
        val cacheDir = Files.createTempDirectory("duckstreams-http-cache-test").toFile()
        val serverBody = AtomicReference("""{"streams":[]}""")
        val serverCacheHeader = AtomicReference("public")
        val serverHits = AtomicInteger(0)
        val server = startLocalHttpServer { _ ->
            serverHits.incrementAndGet()
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json\r\n" +
                "Cache-Control: ${serverCacheHeader.get()}\r\n" +
                "Content-Length: ${serverBody.get().toByteArray(StandardCharsets.UTF_8).size}\r\n" +
                "\r\n" +
                serverBody.get()
        }

        try {
            // Simulate core CacheControlInterceptor widening "Cache-Control: public" to request maxAgeSeconds=600.
            val widenPublicCacheInterceptor = Interceptor { chain ->
                val req = chain.request()
                val resp = chain.proceed(req)
                val maxAge = req.cacheControl.maxAgeSeconds
                val cc = resp.header("Cache-Control")
                if (maxAge > 0 && resp.isSuccessful && cc != null && cc.equals("public", ignoreCase = true)) {
                    resp.newBuilder().header("Cache-Control", "public, max-age=$maxAge").build()
                } else {
                    resp
                }
            }
            val diskCache = Cache(cacheDir, 1024L * 1024L)
            val client = OkHttpClient.Builder()
                .cache(diskCache)
                .addNetworkInterceptor(widenPublicCacheInterceptor)
                .build()

            val defaultTenMin = CacheControl.Builder().maxAge(10, TimeUnit.MINUTES).build()
            val streamUrl = "http://127.0.0.1:${server.localPort}/stream/series/kitsu:50827:2:1.json"
            val streamCache = TtlCache<String, List<StreamDto>>(ttlMillis = 120_000L, maxEntries = 32)

            // Baseline: default 10-minute CacheControl stores "public" response as max-age=600 on disk,
            // so a subsequent call with defaultTenMin serves stale empty JSON from disk without hitting the server.
            val warmBody = client.newCall(
                Request.Builder().url(streamUrl).cacheControl(defaultTenMin).build(),
            ).execute().use { it.body.string() }
            assertEquals("""{"streams":[]}""", warmBody)
            assertEquals(1, serverHits.get())

            serverBody.set("""{"streams":[{"url":"https://cdn.example/fresh.mkv","title":"Ramparts S02E01"}]}""")
            val staleDiskHit = client.newCall(
                Request.Builder().url(streamUrl).cacheControl(defaultTenMin).build(),
            ).execute().use { it.body.string() }
            assertEquals("""{"streams":[]}""", staleDiskHit)
            assertEquals(1, serverHits.get())

            // With Stage 6 fetchAndCacheStreams, FORCE_NETWORK bypasses that 600s disk-cached response immediately.
            val freshStreams = fetchAndCacheStreams(
                streamCache = streamCache,
                cacheKey = "stream|$streamUrl",
                fetchStreamsJson = { control ->
                    client.newCall(Request.Builder().url(streamUrl).cacheControl(control).build())
                        .execute()
                        .use { it.body.string() }
                },
                parseStreams = { body -> parseStreamResponse(body, media, json) },
            )
            assertEquals(2, serverHits.get())
            assertEquals("https://cdn.example/fresh.mkv", freshStreams.single().toPlayableStreamUrl())

            // After streamCache.clear(), the next stream fetch also bypasses the disk cache again.
            serverBody.set("""{"streams":[{"url":"https://cdn.example/fresh-v2.mkv","title":"Ramparts S02E01"}]}""")
            streamCache.clear()
            val afterClear = fetchAndCacheStreams(
                streamCache = streamCache,
                cacheKey = "stream|$streamUrl",
                fetchStreamsJson = { control ->
                    client.newCall(Request.Builder().url(streamUrl).cacheControl(control).build())
                        .execute()
                        .use { it.body.string() }
                },
                parseStreams = { body -> parseStreamResponse(body, media, json) },
            )
            assertEquals(3, serverHits.get())
            assertEquals("https://cdn.example/fresh-v2.mkv", afterClear.single().toPlayableStreamUrl())

            // Non-stream requests preserve disk caching normally, then bypass once after invalidateAll().
            val metaUrl = "http://127.0.0.1:${server.localPort}/meta/series/kitsu:50827.json"
            val bypassController = SessionHttpCacheController()
            val catalogHitsBefore = serverHits.get()
            serverCacheHeader.set("public, max-age=600")
            serverBody.set("""{"meta":{"id":"kitsu:50827","name":"v1"}}""")
            val metaFirst = client.newCall(
                Request.Builder()
                    .url(metaUrl)
                    .cacheControl(bypassController.cacheControlFor(metaUrl, defaultTenMin) ?: defaultTenMin)
                    .build(),
            ).execute().use { it.body.string() }
            assertTrue(metaFirst.contains("v1"))
            assertEquals(catalogHitsBefore + 1, serverHits.get())

            // Still uses disk cache before clearSessionCaches / invalidateAll().
            serverBody.set("""{"meta":{"id":"kitsu:50827","name":"v2"}}""")
            val metaCached = client.newCall(
                Request.Builder()
                    .url(metaUrl)
                    .cacheControl(bypassController.cacheControlFor(metaUrl, defaultTenMin) ?: defaultTenMin)
                    .build(),
            ).execute().use { it.body.string() }
            assertTrue(metaCached.contains("v1"))
            assertEquals(catalogHitsBefore + 1, serverHits.get())

            // Invalidate session caches -> first request for metaUrl sends FORCE_NETWORK and gets v2,
            // then marks refreshed so subsequent requests resume normal HTTP caching.
            bypassController.invalidateAll()
            val refreshEpoch = bypassController.currentEpoch()
            val refreshControl = bypassController.cacheControlFor(metaUrl, defaultTenMin) ?: defaultTenMin
            assertTrue(refreshControl.noCache)
            val metaRefreshed = client.newCall(
                Request.Builder().url(metaUrl).cacheControl(refreshControl).build(),
            ).execute().use { it.body.string() }
            bypassController.markRefreshed(metaUrl, refreshEpoch)
            assertTrue(metaRefreshed.contains("v2"))
            assertEquals(catalogHitsBefore + 2, serverHits.get())

            serverBody.set("""{"meta":{"id":"kitsu:50827","name":"v3"}}""")
            val resumedNormal = bypassController.cacheControlFor(metaUrl, defaultTenMin) ?: defaultTenMin
            assertFalse(resumedNormal.noCache)
            val metaCachedV2 = client.newCall(
                Request.Builder().url(metaUrl).cacheControl(resumedNormal).build(),
            ).execute().use { it.body.string() }
            assertTrue(metaCachedV2.contains("v2"))
            assertEquals(catalogHitsBefore + 2, serverHits.get())

            diskCache.close()
        } finally {
            server.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `addonManager invalidate and failed manifest retry request FORCE_NETWORK while preserving Stage 5 behavior`() = runBlocking {
        val manifestUrl = "https://stream.example/manifest.json"
        val validManifestJson = """
            {
              "name": "AIOStreams",
              "types": ["series"],
              "resources": ["stream"]
            }
        """.trimIndent()
        val now = 1_000L
        val manager = AddonManager(readAddonsPref = { manifestUrl }, clock = { now })
        val calls = mutableListOf<Boolean>()
        val responses = ArrayDeque(
            listOf(
                "{}", // HTTP 200 invalid empty manifest -> Stage 5 refuses to cache in memory
                validManifestJson, // Retry recovers and should bypass disk cache
                validManifestJson, // Call after invalidate() should also bypass disk cache
            ),
        )

        val firstFailed = manager.loadAddonsWithCacheControl(
            fetchManifestText = { _, forceNetwork ->
                calls += forceNetwork
                responses.removeFirst()
            },
            json = json,
        )
        assertNull(firstFailed.streamAddon)
        assertEquals(listOf(false), calls)

        // Failed manifest was not pinned; retry uses forceNetwork = true to avoid stale HTTP 200 {} disk cache.
        val recovered = manager.loadAddonsWithCacheControl(
            fetchManifestText = { _, forceNetwork ->
                calls += forceNetwork
                responses.removeFirst()
            },
            json = json,
        )
        assertNotNull(recovered.streamAddon)
        assertEquals(listOf(false, true), calls)

        // Clean load IS cached in memory until TTL or invalidate().
        manager.loadAddonsWithCacheControl(
            fetchManifestText = { _, forceNetwork ->
                calls += forceNetwork
                error("Should have hit AddonManager memory cache")
            },
            json = json,
        )
        assertEquals(listOf(false, true), calls)

        // After invalidate(), next load hits network with forceNetwork = true.
        manager.invalidate()
        val afterInvalidate = manager.loadAddonsWithCacheControl(
            fetchManifestText = { _, forceNetwork ->
                calls += forceNetwork
                responses.removeFirst()
            },
            json = json,
        )
        assertNotNull(afterInvalidate.streamAddon)
        assertEquals(listOf(false, true, true), calls)
    }

    @Test
    fun `unplayable informational stream entries produce redacted diagnostics without false episode-mismatch wording`() {
        val rawStreams = listOf(
            StreamDto(
                name = "TorBox",
                title = "⏳ Downloading to debrid https://torbox.example/stremio/secret-token/manifest.json?apikey=abc\nTry again",
            ),
            StreamDto(
                name = "Notice",
                url = "javascript:alert(1)",
                description = "Account status notice",
            ),
            StreamDto(
                name = "BadHash",
                infoHash = "invalid-hash",
            ),
        )

        val summary = summarizeRawStreams(rawStreams)
        assertFalse(summary.hasPlayableStreams)
        assertEquals(3, summary.unplayableCount)
        assertTrue(summary.unplayablePreviews.isNotEmpty())
        assertTrue(summary.unplayablePreviews.none { it.contains("secret-token") || it.contains("apikey=abc") })

        val message = buildNoVerifiedStreamsMessage(
            media = media,
            expected = expected,
            rawCount = rawStreams.size,
            rawSummary = summary,
            stats = StreamFilterStats(),
        )
        assertTrue(message.contains("3 informational/unplayable entries"))
        assertTrue(message.contains("without a playable URL or infoHash"))
        assertTrue(message.contains("TorBox"))
        assertFalse(message.contains("Refusing to play a different episode"))
        assertFalse(message.contains("secret-token"))
        assertFalse(message.contains("apikey=abc"))

        // Mixed case: 1 unplayable + 1 playable dropped by filter preserves unplayable count alongside mismatch stats.
        val mixed = listOf(
            StreamDto(name = "Info", title = "Caching"),
            StreamDto(url = "https://cdn.example/s01e05.mkv", title = "Wrong Episode S01E05"),
        )
        val mixedSummary = summarizeRawStreams(mixed)
        assertTrue(mixedSummary.hasPlayableStreams)
        assertEquals(1, mixedSummary.unplayableCount)
        val mixedMessage = buildNoVerifiedStreamsMessage(
            media = media,
            expected = expected,
            rawCount = mixed.size,
            rawSummary = mixedSummary,
            stats = StreamFilterStats(httpMismatchDropped = 1, httpExplicitMismatchDropped = 1),
        )
        assertTrue(mixedMessage.contains("raw=2 unplayable=1"))
        assertTrue(mixedMessage.contains("http-episode-mismatch=1"))
    }

    private fun startLocalHttpServer(respond: (String) -> String): ServerSocket {
        val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val headerLine = reader.readLine() ?: break
                            if (headerLine.isEmpty()) break
                        }
                        val responseBytes = respond(requestLine).toByteArray(StandardCharsets.UTF_8)
                        socket.getOutputStream().write(responseBytes)
                        socket.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                    if (server.isClosed) break
                }
            }
        }
        return server
    }
}
