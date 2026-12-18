package eu.kanade.tachiyomi.animeextension.all.duckstreams

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AbsoluteEpisodeIdentityRegressionTest {
    private val onePieceMedia = MediaUrl("series", "anime.series", "kitsu:12")

    @Test
    fun `normal One Piece kitsu 12 901 entry preserves absolute 901`() {
        val meta = MetaDto(
            id = "kitsu:12",
            imdbId = "tt0388629",
            type = "series",
            name = "One Piece",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:12:2", season = 1, episode = 2, title = "Zoro"),
                VideoDto(id = "kitsu:12:901", season = 21, episode = 10, title = "Bakura Town"),
            ),
        )

        val episodes = buildEpisodeList(meta, onePieceMedia)
        assertEquals(listOf(2F, 901F), episodes.map { it.episode_number })

        val ep901 = episodes.last()
        val parsed = parseMediaUrl(ep901.url)!!
        assertEquals(21, parsed.season)
        assertEquals(10, parsed.episode)
        assertEquals("kitsu:12:901", parsed.videoId)
        assertEquals(901, parsed.absoluteEpisode)
        assertEquals(ExpectedEpisode(901, 21, 10), expectedEpisode(parsed))
        assertTrue(filenameMatchesEpisode("One Piece - 901.mkv", expectedEpisode(parsed)))
        assertFalse(filenameMatchesEpisode("One Piece S01E02.mkv", expectedEpisode(parsed)))
    }

    @Test
    fun `foreign video IDs mixed into valid Kitsu series do not invalidate verified absolute IDs`() {
        val withImdbForeign = MetaDto(
            id = "kitsu:12",
            imdbId = "tt0388629",
            type = "series",
            name = "One Piece",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:12:2", season = 1, episode = 2, title = "Zoro"),
                VideoDto(id = "kitsu:12:901", season = 21, episode = 10, title = "Bakura Town"),
                VideoDto(id = "tt0388629:23:26", season = 23, episode = 26, title = "Unmapped Latest"),
            ),
        )

        val episodes = buildEpisodeList(withImdbForeign, onePieceMedia)
        assertEquals(3, episodes.size)

        val ep901 = parseMediaUrl(episodes[1].url)!!
        assertEquals(901F, episodes[1].episode_number)
        assertEquals(901, ep901.absoluteEpisode)
        assertEquals(ExpectedEpisode(901, 21, 10), expectedEpisode(ep901))

        val foreign = parseMediaUrl(episodes[2].url)!!
        assertTrue(episodes[2].episode_number > 901F)
        assertNull(foreign.absoluteEpisode)
        assertEquals("tt0388629:23:26", foreign.videoId)
        assertEquals(ExpectedEpisode(null, 23, 26), expectedEpisode(foreign))

        // Foreign anime ID base (e.g. mal or stray kitsu) must likewise leave canonical kitsu:12 intact.
        val withForeignAnime = MetaDto(
            id = "kitsu:12",
            type = "series",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:12:2", season = 1, episode = 2, title = "Zoro"),
                VideoDto(id = "kitsu:12:901", season = 1, episode = 901, title = "Bakura Town"),
                VideoDto(id = "mal:21:1", season = 2, episode = 1, title = "Foreign"),
            ),
        )
        val mixedAnimeEps = buildEpisodeList(withForeignAnime, onePieceMedia)
        val mixed901 = parseMediaUrl(mixedAnimeEps.single { it.url.contains("kitsu:12:901") }.url)!!
        assertEquals(901, mixed901.absoluteEpisode)
    }

    @Test
    fun `blank video ID mixed into valid Kitsu series preserves canonical absolute IDs`() {
        val meta = MetaDto(
            id = "kitsu:12",
            type = "series",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:12:1", season = 1, episode = 1, title = "Luffy"),
                VideoDto(id = "", season = 1, episode = 2, title = "Missing Id Episode 2"),
                VideoDto(id = "kitsu:12:901", season = 21, episode = 10, title = "Bakura Town"),
                VideoDto(id = "   ", season = 23, episode = 26, title = "Blank Latest"),
            ),
        )

        val episodes = buildEpisodeList(meta, onePieceMedia)
        assertEquals(4, episodes.size)
        assertEquals(1F, episodes[0].episode_number)
        assertEquals(2F, episodes[1].episode_number)
        assertEquals(901F, episodes[2].episode_number)
        assertTrue(episodes[3].episode_number > 901F)

        val blankS1 = parseMediaUrl(episodes[1].url)!!
        assertNull(blankS1.absoluteEpisode)
        assertEquals("kitsu:12:1:2", blankS1.videoId)

        val ep901 = parseMediaUrl(episodes[2].url)!!
        assertEquals(901, ep901.absoluteEpisode)
        assertEquals(ExpectedEpisode(901, 21, 10), expectedEpisode(ep901))

        val blankLatest = parseMediaUrl(episodes[3].url)!!
        assertNull(blankLatest.absoluteEpisode)
        assertEquals("kitsu:12:23:26", blankLatest.videoId)
    }

    @Test
    fun `conflicting S1E2 coordinate on kitsu 12 901 is repaired even with mixed foreign IDs`() {
        val meta = MetaDto(
            id = "kitsu:12",
            imdbId = "tt0388629",
            type = "series",
            name = "One Piece",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(
                    id = "kitsu:12:901",
                    season = 1,
                    episode = 2,
                    title = "Bakura Town",
                    overview = "Full overview",
                ),
                VideoDto(
                    id = "tt0388629:23:26",
                    season = 23,
                    episode = 26,
                    title = "Unmapped Latest",
                ),
            ),
        )

        val episodes = buildEpisodeList(meta, onePieceMedia)
        assertEquals(2, episodes.size)

        val ep901 = parseMediaUrl(episodes.first().url)!!
        assertEquals(901F, episodes.first().episode_number)
        assertEquals(1, ep901.season)
        assertEquals(901, ep901.episode)
        assertEquals("kitsu:12:901", ep901.videoId)
        assertEquals(901, ep901.absoluteEpisode)
        val expected = expectedEpisode(ep901)
        assertEquals(ExpectedEpisode(901, 1, 901), expected)
        assertFalse(filenameMatchesEpisode("One Piece S01E02.mkv", expected))
        assertTrue(filenameMatchesEpisode("One Piece - 901.mkv", expected))
    }

    @Test
    fun `duplicate S1E2 coordinates between kitsu 12 2 and corrupted kitsu 12 901 do not discard either episode`() {
        val ep2Sparse = VideoDto(id = "kitsu:12:2", season = 1, episode = 2, title = "Zoro")
        val ep901RichBadS1 = VideoDto(
            id = "kitsu:12:901",
            season = 1,
            episode = 2,
            title = "Bakura Town",
            overview = "Detailed overview",
            released = "2019-09-08T00:00:00.000Z",
        )
        val ep2Rich = ep2Sparse.copy(
            overview = "Detailed Zoro overview",
            released = "1999-11-17T00:00:00.000Z",
            thumbnail = "https://img.example/2.jpg",
        )
        val ep901SparseBadS1 = VideoDto(id = "kitsu:12:901", season = 1, episode = 2, title = "Bakura Town")

        // Rich corrupted 901 must not discard sparse 2.
        val firstList = buildEpisodeList(
            MetaDto(id = "kitsu:12", type = "series", genres = listOf("Anime"), videos = listOf(ep2Sparse, ep901RichBadS1)),
            onePieceMedia,
        )
        assertEquals(listOf(2F, 901F), firstList.map { it.episode_number })
        assertEquals(
            listOf("kitsu:12:2", "kitsu:12:901"),
            firstList.map { parseMediaUrl(it.url)!!.videoId },
        )

        // Rich 2 must not discard sparse corrupted 901.
        val secondList = buildEpisodeList(
            MetaDto(id = "kitsu:12", type = "series", genres = listOf("Anime"), videos = listOf(ep2Rich, ep901SparseBadS1)),
            onePieceMedia,
        )
        assertEquals(listOf(2F, 901F), secondList.map { it.episode_number })
        assertEquals(
            listOf("kitsu:12:2", "kitsu:12:901"),
            secondList.map { parseMediaUrl(it.url)!!.videoId },
        )

        // Direct mergeEpisodeVideos with conflicting canonical IDs on S21E9 also retains both.
        val directMerged = mergeEpisodeVideos(
            listOf(
                VideoDto(id = "kitsu:12:900", season = 21, episode = 9, title = "Ep 900"),
                VideoDto(id = "kitsu:12:901", season = 21, episode = 9, title = "Ep 901", overview = "More info"),
            ),
        )
        assertEquals(listOf("kitsu:12:900", "kitsu:12:901"), directMerged.map { it.id })
    }

    @Test
    fun `Ramparts of Ice S02E01 preserves season 2 episode 1 without promoting display 15 to absolute`() {
        val mergedMeta = MetaDto(
            id = "kitsu:50827",
            imdbId = "tt39123061",
            type = "series",
            name = "The Ramparts of Ice",
            genres = listOf("Anime"),
            videos = (1..14).map { ep ->
                VideoDto(id = "kitsu:50465:$ep", season = 1, episode = ep, title = "S1E$ep")
            } + (1..13).map { ep ->
                VideoDto(
                    id = "kitsu:50827:$ep",
                    season = 2,
                    episode = ep,
                    title = if (ep == 1) "Clouds and Rain" else "S2E$ep",
                )
            },
        )
        val mergedMedia = MediaUrl("series", "anime.series", "kitsu:50827")
        val mergedEps = buildEpisodeList(mergedMeta, mergedMedia)
        val s2e1 = mergedEps.single { it.url.endsWith("|v:kitsu:50827:1") }
        val resolved = parseMediaUrl(s2e1.url)!!

        assertEquals(15F, s2e1.episode_number)
        assertEquals(2, resolved.season)
        assertEquals(1, resolved.episode)
        assertNull(resolved.absoluteEpisode)
        assertEquals(
            ExpectedEpisode(null, 2, 1, acceptsSeasonOneAlias = true),
            expectedEpisode(resolved, s2e1.episode_number),
        )
        assertTrue(filenameMatchesEpisode("The.Ramparts.of.Ice.S02E01.1080p.mkv", expectedEpisode(resolved)))
        assertTrue(filenameMatchesEpisode("The.Ramparts.of.Ice.S01E01.1080p.mkv", expectedEpisode(resolved)))
        assertTrue(filenameMatchesEpisode("The Ramparts of Ice - 01.mkv", expectedEpisode(resolved)))
        assertFalse(filenameMatchesEpisode("The Ramparts of Ice - 15.mkv", expectedEpisode(resolved)))
        assertFalse(filenameMatchesEpisode("The.Ramparts.of.Ice.S02E02.1080p.mkv", expectedEpisode(resolved)))
        assertFalse(filenameMatchesEpisode("The.Ramparts.of.Ice.S01E02.1080p.mkv", expectedEpisode(resolved)))

        // Live per-season Kitsu metadata ("... Season 2", all season=1, offset=14) also stays S2E1.
        val liveS2Meta = MetaDto(
            id = "kitsu:50827",
            imdbIdSnake = "tt39123061",
            type = "series",
            name = "The Ramparts of Ice Season 2",
            genres = listOf("Anime"),
            videos = (1..13).map { ep ->
                VideoDto(id = "kitsu:50827:$ep", season = 1, episode = ep, title = "S2E$ep")
            },
        )
        val liveEps = buildEpisodeList(liveS2Meta, mergedMedia, episodeOffset = 14)
        val liveS2E1 = parseMediaUrl(liveEps.first().url)!!
        assertEquals(15F, liveEps.first().episode_number)
        assertEquals(2, liveS2E1.season)
        assertEquals(1, liveS2E1.episode)
        assertNull(liveS2E1.absoluteEpisode)
        assertEquals(
            ExpectedEpisode(null, 2, 1, acceptsSeasonOneAlias = true),
            expectedEpisode(liveS2E1, liveEps.first().episode_number),
        )
    }

    @Test
    fun `legitimate duplicate entries merge cleanly while keeping richest metadata and canonical ID`() {
        val mergedCanonical = mergeEpisodeVideos(
            listOf(
                VideoDto(id = "kitsu:12:901", season = 21, episode = 10, title = "Bakura Town"),
                VideoDto(id = "", season = 1, episode = 1, title = "Episode 1"),
            ),
            listOf(
                VideoDto(
                    id = "kitsu:12:901",
                    season = 21,
                    episode = 10,
                    title = "Bakura Town",
                    overview = "Rich overview",
                    thumbnail = "https://img.example/901.jpg",
                ),
                VideoDto(
                    id = "tt1234567:1:1",
                    season = 1,
                    episode = 1,
                    title = "Romance Dawn",
                    overview = "Pilot overview",
                ),
            ),
        )
        assertEquals(2, mergedCanonical.size)
        val ep901 = mergedCanonical.single { it.id == "kitsu:12:901" }
        assertEquals("Rich overview", ep901.overview)
        val ep1 = mergedCanonical.single { it.season == 1 && it.episode == 1 }
        assertEquals("Pilot overview", ep1.overview)
        assertEquals("tt1234567:1:1", ep1.id)

        // Canonical ID survives even when a blank-ID duplicate has higher completeness score.
        val blankVsCanonical = mergeEpisodeVideos(
            listOf(VideoDto(id = "kitsu:12:2", season = 1, episode = 2, title = "Zoro")),
            listOf(
                VideoDto(
                    id = "",
                    season = 1,
                    episode = 2,
                    title = "Zoro",
                    overview = "Full overview",
                    released = "1999-11-17T00:00:00.000Z",
                    thumbnail = "https://img.example/2.jpg",
                ),
            ),
        )
        assertEquals(1, blankVsCanonical.size)
        assertNotNull(blankVsCanonical.single().overview)
        assertEquals("kitsu:12:2", blankVsCanonical.single().id)
    }
}
