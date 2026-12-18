package eu.kanade.tachiyomi.animeextension.all.duckstreams

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests modeled on live AIOMetadata responses captured on 2026-12-18 (metadata shapes
 * verified live; stream DTO payloads remain mocked because private AIOStreams URLs are unavailable).
 */
class Mapping1617RestorationRegressionTest {
    private val liveRampartsKitsuS2Meta = MetaDto(
        id = "kitsu:50827",
        imdbIdSnake = "tt39123061",
        type = "series",
        name = "The Ramparts of Ice Season 2",
        genres = listOf("Comedy", "Drama", "Romance", "Slice of Life"),
        videos = (1..13).map { ep ->
            VideoDto(
                id = "kitsu:50827:$ep",
                season = 1,
                episode = ep,
                title = when (ep) {
                    1 -> "Clouds and Rain"
                    2 -> "Stop and Go"
                    else -> "Episode $ep"
                },
                available = true,
            )
        },
    )

    private val liveRampartsImdbMeta = MetaDto(
        id = "tt39123061",
        imdbIdSnake = "tt39123061",
        type = "series",
        name = "The Ramparts of Ice",
        genres = listOf("Drama", "Comedy", "Animation", "Anime", "Romance"),
        videos = (1..14).map { ep ->
            VideoDto(id = "tt39123061:1:$ep", season = 1, episode = ep, title = "S1E$ep", available = true)
        } + (1..13).map { ep ->
            VideoDto(
                id = "tt39123061:2:$ep",
                season = 2,
                episode = ep,
                title = if (ep == 1) "Clouds and Rain" else "S2E$ep",
                available = true,
            )
        },
    )

    @Test
    fun `live-shaped Ramparts kitsu 50827 S02E01 accepts displayed and local season labels while rejecting mismatches`() {
        val media = MediaUrl("series", "anime.series", "kitsu:50827")
        val episodes = buildEpisodeList(liveRampartsKitsuS2Meta, media, episodeOffset = 14)
        val first = episodes.first()
        val parsed = parseMediaUrl(first.url)!!
        val expected = expectedEpisode(parsed, first.episode_number)

        assertEquals("Clouds and Rain", first.name)
        assertEquals(15F, first.episode_number)
        assertEquals(2, parsed.season)
        assertEquals(1, parsed.episode)
        assertEquals("kitsu:50827:1", parsed.videoId)
        assertEquals("kitsu:50827:1", parsed.streamId)
        assertNull(parsed.absoluteEpisode)
        assertNull(expected.absolute)
        assertTrue(expected.acceptsSeasonOneAlias)

        // Accepted displayed and provider-local first-episode representations.
        assertTrue(filenameMatchesEpisode("The.Ramparts.of.Ice.S02E01.1080p.mkv", expected))
        assertTrue(filenameMatchesEpisode("The Ramparts of Ice Season 2 - 01.mkv", expected))
        assertTrue(filenameMatchesEpisode("The.Ramparts.of.Ice.S01E01.1080p.mkv", expected))
        assertTrue(filenameMatchesEpisode("The Ramparts of Ice Ep 01.mkv", expected))
        assertTrue(filenameMatchesEpisode("The Ramparts of Ice - 01 [1080p].mkv", expected))

        // Explicit wrong-season / wrong-episode / unverified continuous-15 labels remain rejected.
        assertFalse(filenameMatchesEpisode("The.Ramparts.of.Ice.S02E02.1080p.mkv", expected))
        assertFalse(filenameMatchesEpisode("The.Ramparts.of.Ice.S01E02.1080p.mkv", expected))
        assertFalse(filenameMatchesEpisode("The.Ramparts.of.Ice.S01E15.1080p.mkv", expected))
        assertFalse(filenameMatchesEpisode("The.Ramparts.of.Ice.S03E01.1080p.mkv", expected))
        assertFalse(filenameMatchesEpisode("The Ramparts of Ice - 02.mkv", expected))
        assertFalse(filenameMatchesEpisode("The Ramparts of Ice - 15.mkv", expected))
    }

    @Test
    fun `live-shaped Ramparts tt39123061 S02E01 keeps strict season 2 matching`() {
        val media = MediaUrl("series", "series", "tt39123061")
        val episodes = buildEpisodeList(liveRampartsImdbMeta, media)
        val s2e1 = episodes.single { it.url.endsWith("v:tt39123061:2:1") }
        val parsed = parseMediaUrl(s2e1.url)!!
        val expected = expectedEpisode(parsed, s2e1.episode_number)

        assertEquals(2, parsed.season)
        assertEquals(1, parsed.episode)
        assertNull(parsed.absoluteEpisode)
        assertFalse(expected.acceptsSeasonOneAlias)
        assertTrue(filenameMatchesEpisode("The.Ramparts.of.Ice.S02E01.1080p.mkv", expected))
        assertFalse(filenameMatchesEpisode("The.Ramparts.of.Ice.S01E01.1080p.mkv", expected))
        assertFalse(filenameMatchesEpisode("The Ramparts of Ice - 01.mkv", expected))
    }

    @Test
    fun `live-shaped One Piece kitsu 12 with specials and 628 gap maps 901 strictly to 901`() {
        val meta = MetaDto(
            id = "kitsu:12",
            imdbIdSnake = "tt0388629",
            type = "series",
            name = "One Piece",
            genres = listOf("Fantasy", "Drama", "Comedy", "Animation", "Adventure", "Action", "Anime"),
            videos = listOf(
                VideoDto(id = "tt0388629:0:1", season = 0, episode = 1, title = "OVA 1"),
                VideoDto(id = "tt0388629:0:2", season = 0, episode = 2, title = "Movie 1"),
                VideoDto(id = "kitsu:12:627", season = 16, episode = 49, title = "S16E49"),
                // Mirrors real live AIOMetadata gap where kitsu:12:628 is absent.
                VideoDto(id = "kitsu:12:629", season = 17, episode = 1, title = "S17E1"),
                VideoDto(id = "kitsu:12:685", season = 17, episode = 57, title = "Steady Progress!"),
                VideoDto(
                    id = "kitsu:12:901",
                    season = 21,
                    episode = 10,
                    title = "Charging into the Enemy's Territory!",
                ),
            ),
        )
        val media = MediaUrl("series", "anime.series", "kitsu:12")
        val episodes = buildEpisodeList(meta, media)
        val ep901 = episodes.single { it.url.contains("v:kitsu:12:901") }
        val parsed = parseMediaUrl(ep901.url)!!
        val expected = expectedEpisode(parsed, ep901.episode_number)

        assertFalse(episodes.any { it.url.contains("tt0388629:0:") })
        assertEquals("Charging into the Enemy's Territory!", ep901.name)
        assertEquals(901F, ep901.episode_number)
        assertEquals(21, parsed.season)
        assertEquals(10, parsed.episode)
        assertEquals(901, parsed.absoluteEpisode)
        assertEquals(ExpectedEpisode(901, 21, 10), expected)
        assertTrue(filenameMatchesEpisode("One Piece - 901 [1080p].mkv", expected))
        assertTrue(filenameMatchesEpisode("One Piece S01E901.mkv", expected))
        assertFalse(filenameMatchesEpisode("One Piece - 685.mkv", expected))
        assertFalse(filenameMatchesEpisode("One Piece S01E02.mkv", expected))
    }

    @Test
    fun `unlabelled HTTP fallback accepts clean unlabelled streams but rejects mismatches and packs`() {
        val expected = ExpectedEpisode(null, 2, 1, acceptsSeasonOneAlias = true)
        val unlabelledHttp = StreamDto(
            url = "https://cdn.example/ramparts.m3u8",
            name = "1080p | WEB-DL | English",
        )
        val wrongEpisodeHttp = StreamDto(
            url = "https://cdn.example/ramparts-e02.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S02E02.1080p.mkv"),
        )
        val unsplitPackHttp = StreamDto(
            url = "https://cdn.example/pack.mkv",
            name = "The Ramparts of Ice S02 Complete Batch",
            streamData = StreamDto.StreamDataDto(
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
                folderName = "The Ramparts of Ice S02 Complete Batch",
            ),
        )
        val verifiedWithNoisyDisplay = StreamDto(
            url = "https://cdn.example/ramparts-s02e01.mkv",
            name = "TorBox 1080p - 2026 - 5.1",
            title = "The Ramparts of Ice Season 2 - 01",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv"),
        )

        assertTrue(unlabelledHttp.acceptsAsHttpEpisode(expected, isMovie = false))
        assertFalse(wrongEpisodeHttp.acceptsAsHttpEpisode(expected, isMovie = false))
        assertFalse(unsplitPackHttp.acceptsAsHttpEpisode(expected, isMovie = false))
        assertTrue(verifiedWithNoisyDisplay.acceptsAsHttpEpisode(expected, isMovie = false))
    }

    @Test
    fun `season dash episode exemption keeps compact season and episode ranges rejected as packs`() {
        assertFalse("The Ramparts of Ice Season 2 - 01.mkv".looksLikePackLabel())
        assertTrue("Show Season 1-2.mkv".looksLikePackLabel())
        assertTrue("Show Season 01-12.mkv".looksLikePackLabel())
        assertTrue("Show Season 1~2.mkv".looksLikePackLabel())
        assertTrue("The Ramparts of Ice Season 2 - 01-12.mkv".looksLikePackLabel())
    }

    @Test
    fun `tv shows keep season and episode labels while anime only show episode label at 100 plus episodes`() {
        val longAnimeMedia = MediaUrl(type = "series", metadataType = "anime", baseId = "kitsu:12")
        val longAnimeMeta = MetaDto(
            id = "kitsu:12",
            type = "anime",
            name = "Long Anime",
            genres = listOf("Anime"),
            videos = (1..100).map { ep ->
                VideoDto(id = "kitsu:12:$ep", season = 1, episode = ep, title = "Arc $ep")
            },
        )
        val longAnimeEpisodes = buildEpisodeList(longAnimeMeta, longAnimeMedia)
        assertEquals("Episode 1 - Arc 1", longAnimeEpisodes.first().name)
        assertEquals("Episode 100 - Arc 100", longAnimeEpisodes.last().name)

        val shortAnimeMeta = longAnimeMeta.copy(videos = longAnimeMeta.videos.orEmpty().take(99))
        val shortAnimeEpisodes = buildEpisodeList(shortAnimeMeta, longAnimeMedia)
        assertEquals("Arc 1", shortAnimeEpisodes.first().name)
        assertEquals("Arc 99", shortAnimeEpisodes.last().name)

        val tvMedia = MediaUrl(type = "series", metadataType = "series", baseId = "tt1196946")
        val tvMeta = MetaDto(
            id = "tt1196946",
            type = "series",
            name = "The Mentalist",
            videos = listOf(
                VideoDto(id = "tt1196946:1:1", season = 1, episode = 1, title = "Pilot"),
                VideoDto(id = "tt1196946:2:1", season = 2, episode = 1, title = "Redemption"),
            ),
        )
        val tvEpisodes = buildEpisodeList(tvMeta, tvMedia)
        assertEquals(
            listOf("Season 1 - Episode 1 - Pilot", "Season 2 - Episode 1 - Redemption"),
            tvEpisodes.map { it.name },
        )
    }
}
