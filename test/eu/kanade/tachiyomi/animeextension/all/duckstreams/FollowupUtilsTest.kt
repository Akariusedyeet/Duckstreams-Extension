package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonResource
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.CatalogDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ManifestDto
import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.ResourceDto
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

class FollowupUtilsTest {
    @Test
    fun `interleaved catalog entries stay stable when later pages append`() {
        val firstRound = interleaveCatalogEntries(listOf(listOf("a0", "a1", "a2"), listOf("b0", "b1")))
        val secondRound = interleaveCatalogEntries(listOf(listOf("a0", "a1", "a2", "a3"), listOf("b0", "b1")))

        assertEquals(listOf("a0", "b0", "a1", "b1", "a2"), firstRound)
        assertEquals(listOf("a0", "b0", "a1", "b1", "a2", "a3"), secondRound)
        assertEquals(firstRound, secondRound.take(firstRound.size))
    }

    @Test
    fun `catalog pagination uses per-catalog skip cursors and keeps boundaries stable`() = runBlocking {
        val catalogs = listOf(
            CatalogDto(id = "a", type = "series", name = "A"),
            CatalogDto(id = "b", type = "series", name = "B"),
        )
        val source = mapOf(
            "a" to listOf("a0", "a1", "a2", "a3"),
            "b" to listOf("b0", "b1", "b2"),
        )
        val requested = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        val fetchChunk: suspend (CatalogDto, Int) -> CatalogChunk<String> = { catalog, skip ->
            requested += catalog.id to skip
            val all = source.getValue(catalog.id)
            val items = all.drop(skip).take(2)
            CatalogChunk(
                entries = items,
                rawKeys = items,
                rawCount = items.size,
                hasMore = skip + 2 < all.size,
            )
        }
        val process: (List<String>) -> List<String> = { entries -> entries.distinct() }

        val page1 = paginateCatalogs(catalogs, page = 1, pageSize = 3, process = process, fetchChunk = fetchChunk)
        val page2 = paginateCatalogs(catalogs, page = 2, pageSize = 3, process = process, fetchChunk = fetchChunk)
        val page3 = paginateCatalogs(catalogs, page = 3, pageSize = 3, process = process, fetchChunk = fetchChunk)

        assertEquals(listOf("a0", "b0", "a1"), page1.entries)
        assertEquals(listOf("b1", "a2", "b2"), page2.entries)
        assertEquals(listOf("a3"), page3.entries)
        assertTrue(page1.hasMore)
        assertTrue(page2.hasMore)
        assertFalse(page3.hasMore)
        assertEquals(
            listOf("a0", "a1", "a2", "a3", "b0", "b1", "b2"),
            (page1.entries + page2.entries + page3.entries).sorted(),
        )
        assertTrue(requested.contains("a" to 2))
        assertTrue(requested.contains("b" to 2))
    }

    @Test
    fun `parallel catalog responses are not truncated by a single shared skip`() = runBlocking {
        val catalogs = listOf(
            CatalogDto(id = "a", type = "series", name = "A"),
            CatalogDto(id = "b", type = "series", name = "B"),
        )
        val fetchChunk: suspend (CatalogDto, Int) -> CatalogChunk<String> = { catalog, skip ->
            val items = when (catalog.id) {
                "a" -> listOf("a0", "a1", "a2", "a3").drop(skip).take(2)
                else -> listOf("b0", "b1").drop(skip).take(2)
            }
            CatalogChunk(items, items, items.size, skip == 0 && items.size == 2 && catalog.id == "a")
        }
        val result = paginateCatalogs(catalogs, page = 1, pageSize = 10, process = { it.distinct() }, fetchChunk = fetchChunk)

        assertEquals(listOf("a0", "b0", "a1", "b1", "a2", "a3"), result.entries)
        assertFalse(result.hasMore)
    }

    @Test
    fun `stream filtering applies visibility resolution and episode rules with stats`() {
        val candidates = listOf(
            candidate("http-ok", resolution = 1080),
            candidate("http-mismatch", resolution = 1080, httpEpisodeAccepted = false),
            candidate("http-low", resolution = 480),
            candidate("torrent-ok", isTorrent = true, resolution = 1080, episodeMatch = true),
            candidate("torrent-unverified", isTorrent = true, resolution = 1080, episodeMatch = false),
            candidate("torrent-low", isTorrent = true, resolution = 480, episodeMatch = true),
            candidate("torrent-unknown-res", isTorrent = true, resolution = 0, episodeMatch = true),
        )

        val filtered = filterStreamCandidates(
            candidates,
            StreamFilterOptions(
                includeHttpStreams = true,
                minResolution = 720,
                showUnverifiedTorrents = false,
                isMovie = false,
            ),
        )

        assertEquals(
            listOf("http-ok", "torrent-ok", "torrent-unknown-res"),
            filtered.candidates.map { it.video.videoUrl },
        )
        assertEquals(1, filtered.stats.httpCount)
        assertEquals(1, filtered.stats.httpMismatchDropped)
        assertEquals(2, filtered.stats.resolutionDropped)
        assertEquals(2, filtered.stats.p2pKept)
        assertEquals(1, filtered.stats.p2pDropped)
        assertEquals(0, filtered.stats.httpHiddenDropped)
    }

    @Test
    fun `stream filtering hides http streams and honours unverified toggle and movies`() {
        val candidates = listOf(
            candidate("http", resolution = 1080, httpEpisodeAccepted = false),
            candidate("torrent", isTorrent = true, resolution = 1080, episodeMatch = false),
        )

        val hidden = filterStreamCandidates(
            candidates,
            StreamFilterOptions(
                includeHttpStreams = false,
                minResolution = 0,
                showUnverifiedTorrents = true,
                isMovie = false,
            ),
        )
        assertEquals(listOf("torrent"), hidden.candidates.map { it.video.videoUrl })
        assertEquals(1, hidden.stats.httpHiddenDropped)
        assertEquals(1, hidden.stats.p2pKept)

        val movie = filterStreamCandidates(
            listOf(candidate("movie-http", httpEpisodeAccepted = false)),
            StreamFilterOptions(
                includeHttpStreams = true,
                minResolution = 0,
                showUnverifiedTorrents = false,
                isMovie = true,
            ),
        )
        assertEquals(listOf("movie-http"), movie.candidates.map { it.video.videoUrl })
    }

    @Test
    fun `stream dedupe keeps richer candidate and sorting prioritizes preferred streaming order`() {
        val lower = candidate("https://cdn.example/same.mkv", bitrate = 2.0, size = 100)
        val richer = candidate(
            "https://cdn.example/same.mkv",
            bitrate = 5.0,
            size = 200,
            subtitles = listOf(Track("https://subs.example/en.srt", "en")),
        )
        val differentSubtitle = candidate("https://cdn.example/same.mkv", bitrate = 5.0, size = 200)

        assertEquals(listOf(richer), dedupeStreamCandidates(listOf(lower, richer, differentSubtitle)))

        val sorted = sortStreamCandidates(
            listOf(
                candidate("torrent-unverified", isTorrent = true, resolution = 2160, episodeMatch = false),
                candidate("http-720-preferred", resolution = 720, preferred = true),
                candidate("http-1080", resolution = 1080),
                candidate("torrent-verified", isTorrent = true, resolution = 2160, episodeMatch = true),
            ),
        )
        assertEquals(
            listOf("http-720-preferred", "http-1080", "torrent-verified", "torrent-unverified"),
            sorted.map { it.video.videoUrl },
        )
        assertEquals(
            listOf("http-720-preferred", "http-1080"),
            selectStreamCandidates(
                listOf(
                    candidate("torrent-verified", isTorrent = true, resolution = 2160, episodeMatch = true),
                    candidate("http-1080", resolution = 1080),
                    candidate("http-720-preferred", resolution = 720, preferred = true),
                ),
                maxStreams = 2,
            ).map { it.video.videoUrl },
        )
    }

    @Test
    fun `manifest capabilities report supported resources`() {
        val manifest = ManifestDto(
            name = "Demo",
            types = listOf("movie", "series"),
            resources = listOf(
                ResourceDto(AddonResource.STREAM),
                ResourceDto(AddonResource.SUBTITLES),
                ResourceDto(AddonResource.META),
            ),
            catalogs = listOf(CatalogDto(id = "top", type = "movie")),
        )
        assertEquals("streams, subtitles, meta, catalogs", manifestCapabilities(manifest))
        assertEquals("no supported resources", manifestCapabilities(ManifestDto()))

        val report = formatManifestTestReport(
            listOf(
                ManifestTestEntry(
                    label = "Stream manifest 1",
                    url = "https://addon.example/manifest.json",
                    name = "Demo",
                    capabilities = manifestCapabilities(manifest),
                ),
                ManifestTestEntry(
                    label = "Metadata manifest",
                    url = "https://meta.example/manifest.json",
                    error = describeManifestError(HttpException(404)),
                ),
            ),
        )
        assertTrue(report.contains("[OK] Stream manifest 1: Demo (streams, subtitles, meta, catalogs)"))
        assertTrue(report.contains("[FAIL] Metadata manifest: https://meta.example/manifest.json"))
        assertTrue(report.contains("HTTP 404"))
        assertEquals("No manifest URLs configured.", formatManifestTestReport(emptyList()))
    }

    @Test
    fun `retry policy only treats IO and 5xx failures as transient`() {
        assertTrue(isTransientNetworkFailure(IOException("timeout")))
        assertTrue(isTransientNetworkFailure(HttpException(500)))
        assertTrue(isTransientNetworkFailure(HttpException(503)))
        assertFalse(isTransientNetworkFailure(HttpException(404)))
        assertFalse(isTransientNetworkFailure(HttpException(429)))
        assertFalse(isTransientNetworkFailure(IllegalStateException("bad payload")))
        assertEquals("timeout", describeManifestError(IOException("timeout")))
        assertEquals("HTTP 500", describeManifestError(HttpException(500)))
    }

    @Test
    fun `subtitle language priority list orders tracks and validates input`() {
        assertEquals(listOf("ja", "en", "fr"), languagePriority("ja, en, ja, fr"))
        assertEquals(listOf("pt"), languagePriority("pt-BR"))
        assertTrue(isValidLanguageTag("pt-BR"))
        assertTrue(isValidLanguageTag(""))
        assertFalse(isValidLanguageTag("en,ja"))
        assertTrue(isValidLanguagePriorityList(""))
        assertTrue(isValidLanguagePriorityList("en, ja"))
        assertTrue(isValidLanguagePriorityList("pt-BR; ja"))
        assertFalse(isValidLanguagePriorityList("en, bogus!"))
        assertFalse(isValidLanguagePriorityList(","))

        val tracks = listOf(
            Track("https://subs.example/en.srt", "eng"),
            Track("https://subs.example/fr.srt", "fre"),
            Track("https://subs.example/ja.srt", "jpn"),
            Track("https://subs.example/de.srt", "ger"),
        )
        assertEquals(
            listOf("jpn", "fre", "eng", "ger"),
            finalizeSubtitleTracks(tracks, "ja, fr").map { it.lang },
        )
        assertTrue(subtitleAvailabilityLabel(tracks, "ja, fr", emoji = false).orEmpty().contains("JA/FR/EN"))

        val languages = listOf(StreamLanguage("en", "English"), StreamLanguage("ja", "Japanese"))
        assertTrue(preferredLanguageMatches(languages, "ja, en"))
        assertFalse(preferredLanguageMatches(languages, "fr, de"))
    }

    @Test
    fun `shared release name helpers agree on packs and single episodes`() {
        assertTrue("[Group] Show S01 Complete (1080p).mkv".looksLikePackLabel())
        assertTrue("[Group] Show S01E01-E12.mkv".looksLikePackLabel())
        assertTrue("Overgeared 01-10".looksLikePackLabel())
        assertTrue("[Group] Show S01E01-S01E12.mkv".looksLikePackLabel())
        assertFalse("[Group] Show S01E01 (1080p).mkv".looksLikePackLabel())
        assertFalse("[Group] Show S02 - 01 (1080p).mkv".looksLikePackLabel())
        assertFalse("Show.S02.01.1080p.mkv".looksLikePackLabel())
        assertFalse("Show (2020-2024).mkv".looksLikePackLabel())
        assertFalse("Show 2020-2024 S01E01.mkv".looksLikePackLabel())
        assertTrue("Show 2020-2024 01-12.mkv".looksLikePackLabel())
        assertTrue("Show.S02.1080p.mkv".looksLikePackLabel())
        assertTrue("Show.S01E01.1080p.mkv".hasExplicitSingleEpisode())
        assertTrue("Show 2020-2024 S01E01.mkv".hasExplicitSingleEpisode())
        assertFalse("Show.S01E01-E12.mkv".hasExplicitSingleEpisode())
        assertTrue(isPackReleaseFilename("Overgeared Batch"))
    }

    private fun candidate(
        url: String,
        isTorrent: Boolean = false,
        resolution: Int = 1080,
        episodeMatch: Boolean = true,
        httpEpisodeAccepted: Boolean = true,
        bitrate: Double? = null,
        size: Long? = null,
        preferred: Boolean = false,
        subtitles: List<Track> = emptyList(),
    ): StreamCandidate = StreamCandidate(
        video = Video(
            videoUrl = url,
            videoTitle = url,
            resolution = resolution.takeIf { it > 0 },
            preferred = preferred,
        ),
        infoHash = if (isTorrent) "hash-$url" else null,
        resolution = resolution,
        bitrateMbps = bitrate,
        sizeBytes = size,
        isTorrent = isTorrent,
        episodeMatch = episodeMatch,
        httpEpisodeAccepted = httpEpisodeAccepted,
        fileIdx = null,
        languageKey = "en",
        attachedSubtitleTracks = subtitles,
        releaseExtras = null,
    )
}
