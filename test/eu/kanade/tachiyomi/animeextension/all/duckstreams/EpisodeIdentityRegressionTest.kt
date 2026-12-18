package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeIdentityRegressionTest {
    private val onePieceMedia = MediaUrl("series", "anime.series", "kitsu:12")

    private fun video(id: String, season: Int, episode: Int, title: String = "Episode $episode") = VideoDto(
        id = id,
        title = title,
        season = season,
        episode = episode,
    )

    private fun candidate(
        url: String,
        isTorrent: Boolean,
        episodeMatch: Boolean,
        httpEpisodeAccepted: Boolean,
        episodeMismatch: Boolean = false,
    ) = StreamCandidate(
        video = Video(videoUrl = url, videoTitle = url),
        infoHash = if (isTorrent) "hash-$url" else null,
        resolution = 1080,
        bitrateMbps = null,
        sizeBytes = null,
        isTorrent = isTorrent,
        episodeMatch = episodeMatch,
        httpEpisodeAccepted = httpEpisodeAccepted,
        episodeMismatch = episodeMismatch,
        fileIdx = null,
        languageKey = "en",
        attachedSubtitleTracks = emptyList(),
        releaseExtras = null,
    )

    @Test
    fun `One Piece 901 remains 901 through episode list stream request and matching`() {
        val meta = MetaDto(
            id = "kitsu:12",
            imdbId = "tt0388629",
            type = "series",
            name = "One Piece",
            genres = listOf("Anime"),
            videos = listOf(
                video("kitsu:12:2", 1, 2, "They Call Him Straw Hat Luffy"),
                video("kitsu:12:685", 1, 685, "Steady Progress! Luffy's Army vs. Pica!"),
                video("kitsu:12:901", 1, 901, "Charging into the Enemy's Territory!"),
            ),
        )
        val episodes = buildEpisodeList(meta, onePieceMedia)
        val episode901 = episodes.single { it.episode_number.toInt() == 901 }

        assertEquals("Season 1 - Episode 901 - Charging into the Enemy's Territory!", episode901.name)
        val resolved = parseMediaUrl(episode901.url)!!
        assertEquals("kitsu:12", resolved.baseId)
        assertEquals(1, resolved.season)
        assertEquals(901, resolved.episode)
        assertEquals("kitsu:12:901", resolved.videoId)
        assertEquals("kitsu:12:901", resolved.streamId)
        assertEquals(901, resolved.absoluteEpisode)

        val expected = expectedEpisode(resolved)
        assertEquals(ExpectedEpisode(901, 1, 901), expected)
        assertTrue(filenameMatchesEpisode("One Piece - 901 - Charging into the Enemy's Territory.mkv", expected))
        assertTrue(filenameMatchesEpisode("One Piece S01E901.mkv", expected))
        assertFalse(filenameMatchesEpisode("One Piece - 685.mkv", expected))
        assertNotEquals(
            streamCacheKey("https://addon.example", resolved),
            streamCacheKey(
                "https://addon.example",
                resolved.copy(episode = 2, videoId = "kitsu:12:2", absoluteEpisode = 2),
            ),
        )
    }

    @Test
    fun `One Piece 901 cannot silently resolve to episode 2`() {
        val expected = ExpectedEpisode(901, 1, 901)
        val labelledEpisode2 = StreamDto(
            url = "https://cdn.example/one-piece-s01e02.m3u8",
            name = "One Piece S01E02",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S01E02.mkv"),
        )
        val unlabelledHttp = StreamDto(
            url = "https://cdn.example/one-piece-stream.m3u8",
            name = "1080p English",
        )

        assertEquals(EpisodeMatchStatus.MISMATCH, labelledEpisode2.episodeMatchStatus(expected))
        assertFalse(labelledEpisode2.matchesExpectedEpisode(expected))
        assertFalse(labelledEpisode2.acceptsAsHttpEpisode(expected, isMovie = false))

        assertEquals(EpisodeMatchStatus.UNCONFIRMED, unlabelledHttp.episodeMatchStatus(expected))
        assertFalse(unlabelledHttp.matchesExpectedEpisode(expected))
        // 16.17 HTTP fallback accepts unlabelled non-pack HTTP streams when no mismatch exists.
        assertTrue(unlabelledHttp.acceptsAsHttpEpisode(expected, isMovie = false))
        assertTrue(unlabelledHttp.acceptsAsHttpEpisode(expected, isMovie = true))
    }

    @Test
    fun `absolute and season numbering are not confused`() {
        val absolute = ExpectedEpisode(901, 1, 901)
        assertTrue(filenameMatchesEpisode("One Piece S01E901.mkv", absolute))
        assertFalse(filenameMatchesEpisode("One Piece S01E02.mkv", absolute))
        assertFalse(filenameMatchesEpisode("One Piece - 02.mkv", absolute))

        val tvdbStyle = expectedEpisode(
            MediaUrl(
                type = "series",
                metadataType = "anime.series",
                baseId = "kitsu:12",
                season = 21,
                episode = 134,
                videoId = "kitsu:12:1025",
                absoluteEpisode = 1025,
            ),
        )
        assertEquals(ExpectedEpisode(1025, 21, 134), tvdbStyle)
        assertTrue(filenameMatchesEpisode("One Piece S21E134.mkv", tvdbStyle))
        assertTrue(filenameMatchesEpisode("One Piece - 1025.mkv", tvdbStyle))
        assertFalse(filenameMatchesEpisode("One Piece - 134.mkv", tvdbStyle))
        assertTrue(filenameMatchesEpisode("One Piece S01E1025.mkv", tvdbStyle))
    }

    @Test
    fun `provider season one coordinates cannot overwrite canonical absolute episode`() {
        val corruptedMeta = MetaDto(
            id = "kitsu:12",
            imdbId = "tt0388629",
            type = "series",
            name = "One Piece",
            genres = listOf("Anime"),
            videos = listOf(
                video("kitsu:12:901", season = 1, episode = 2, title = "Bakura Town"),
            ),
        )
        val episode = buildEpisodeList(corruptedMeta, onePieceMedia).single()
        val resolved = parseMediaUrl(episode.url)!!

        assertEquals(901F, episode.episode_number)
        assertEquals(1, resolved.season)
        assertEquals(901, resolved.episode)
        assertEquals("kitsu:12:901", resolved.videoId)
        assertEquals(901, resolved.absoluteEpisode)
        val expected = expectedEpisode(resolved)
        assertEquals(ExpectedEpisode(901, 1, 901), expected)
        assertFalse(filenameMatchesEpisode("One Piece S01E02.mkv", expected))

        // Saved library URLs from before the explicit `a:` coordinate must resolve the same way.
        val legacy = parseMediaUrl("series|anime.series|kitsu:12|e:1:2|v:kitsu:12:901")!!
        assertNull(legacy.absoluteEpisode)
        assertEquals(ExpectedEpisode(901, 1, 901), expectedEpisode(legacy))
        assertFalse(filenameMatchesEpisode("One Piece S01E02.mkv", expectedEpisode(legacy)))
    }

    @Test
    fun `stream cache entries cannot cross contaminate episodes`() {
        var clock = 1_000L
        val cache = TtlCache<String, List<StreamDto>>(ttlMillis = 5_000L, maxEntries = 8, clock = { clock })
        val episode901 = MediaUrl("series", "anime.series", "kitsu:12", 1, 901, "kitsu:12:901", 901)
        val episode2 = MediaUrl("series", "anime.series", "kitsu:12", 1, 2, "kitsu:12:2", 2)
        val key901 = streamCacheKey("https://addon.example", episode901)
        val key2 = streamCacheKey("https://addon.example", episode2)

        assertNotEquals(key901, key2)
        cache.put(key901, listOf(StreamDto(url = "https://cdn.example/one-piece-901.m3u8")))
        cache.put(key2, listOf(StreamDto(url = "https://cdn.example/one-piece-002.m3u8")))
        clock += 100

        assertEquals(
            "https://cdn.example/one-piece-901.m3u8",
            cache.get(key901)?.single()?.url,
        )
        assertEquals(
            "https://cdn.example/one-piece-002.m3u8",
            cache.get(key2)?.single()?.url,
        )
    }

    @Test
    fun `incorrect stream candidates are rejected while verified episode is kept`() {
        val expected = ExpectedEpisode(901, 1, 901)
        val mismatchedHttp = StreamDto(
            url = "https://cdn.example/one-piece-s01e02.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S01E02.mkv"),
        )
        val unconfirmedHttp = StreamDto(
            url = "https://cdn.example/one-piece.m3u8",
            name = "1080p English",
        )
        val conflictingHttp = StreamDto(
            url = "https://cdn.example/one-piece-conflict.m3u8",
            name = "One Piece S01E02",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece - 901.mkv"),
        )
        val matchingHttp = StreamDto(
            url = "https://cdn.example/one-piece-901.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece - 901.mkv"),
        )
        val mismatchedTorrent = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S01E02.mkv"),
        )
        val matchingTorrent = StreamDto(
            infoHash = "89abcdef0123456789abcdef0123456789abcdef",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S01E901.mkv"),
        )

        assertEquals(EpisodeMatchStatus.MISMATCH, mismatchedHttp.episodeMatchStatus(expected))
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, unconfirmedHttp.episodeMatchStatus(expected))
        assertEquals(EpisodeMatchStatus.MISMATCH, conflictingHttp.episodeMatchStatus(expected))
        assertEquals(EpisodeMatchStatus.MATCH, matchingHttp.episodeMatchStatus(expected))
        assertEquals(EpisodeMatchStatus.MISMATCH, mismatchedTorrent.episodeMatchStatus(expected))
        assertEquals(EpisodeMatchStatus.MATCH, matchingTorrent.episodeMatchStatus(expected))

        val filtered = filterStreamCandidates(
            candidates = listOf(
                candidate(
                    "https://cdn.example/one-piece-s01e02.m3u8",
                    isTorrent = false,
                    episodeMatch = false,
                    httpEpisodeAccepted = mismatchedHttp.acceptsAsHttpEpisode(expected, isMovie = false),
                    episodeMismatch = true,
                ),
                candidate(
                    "https://cdn.example/one-piece.m3u8",
                    isTorrent = false,
                    episodeMatch = false,
                    httpEpisodeAccepted = unconfirmedHttp.acceptsAsHttpEpisode(expected, isMovie = false),
                ),
                candidate(
                    "https://cdn.example/one-piece-901.m3u8",
                    isTorrent = false,
                    episodeMatch = true,
                    httpEpisodeAccepted = matchingHttp.acceptsAsHttpEpisode(expected, isMovie = false),
                ),
                candidate(
                    "magnet:?xt=urn:btih:bad",
                    isTorrent = true,
                    episodeMatch = false,
                    httpEpisodeAccepted = true,
                    episodeMismatch = true,
                ),
                candidate(
                    "magnet:?xt=urn:btih:good",
                    isTorrent = true,
                    episodeMatch = true,
                    httpEpisodeAccepted = true,
                ),
            ),
            options = StreamFilterOptions(
                includeHttpStreams = true,
                minResolution = 0,
                showUnverifiedTorrents = true,
                isMovie = false,
            ),
        )

        assertEquals(
            listOf(
                "https://cdn.example/one-piece.m3u8",
                "https://cdn.example/one-piece-901.m3u8",
                "magnet:?xt=urn:btih:good",
            ),
            filtered.candidates.map { it.video.videoUrl },
        )
        assertEquals(1, filtered.stats.httpMismatchDropped)
        assertEquals(1, filtered.stats.httpExplicitMismatchDropped)
        assertEquals(0, filtered.stats.httpUnconfirmedDropped)
        assertEquals(1, filtered.stats.p2pExplicitMismatchDropped)
    }

    @Test
    fun `missing or unverifiable metadata produces explicit failure`() {
        var missing: IllegalStateException? = null
        try {
            verifiedMetaOrThrow(onePieceMedia, null)
        } catch (e: IllegalStateException) {
            missing = e
        }
        assertNotNull(missing)
        assertTrue(missing!!.message.orEmpty().contains("Unable to verify metadata identity"))

        val blankId = MetaDto(id = "", type = "series", name = "One Piece")
        assertNotNull(mediaIdentityMismatch(onePieceMedia, blankId))
        var blankFailure: IllegalStateException? = null
        try {
            verifiedMetaOrThrow(onePieceMedia, blankId)
        } catch (e: IllegalStateException) {
            blankFailure = e
        }
        assertNotNull(blankFailure)
        assertTrue(blankFailure!!.message.orEmpty().contains("metadata id blank"))

        val wrongType = MetaDto(id = "kitsu:12", type = "movie", name = "One Piece")
        assertNotNull(mediaIdentityMismatch(onePieceMedia, wrongType))

        val emptyMeta = MetaDto(id = "kitsu:12", type = "series", videos = emptyList())
        assertTrue(buildEpisodeList(emptyMeta, onePieceMedia).isEmpty())
    }
}
