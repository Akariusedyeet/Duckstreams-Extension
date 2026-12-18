package eu.kanade.tachiyomi.animeextension.all.duckstreams

import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchUtilsTest {
    @Test
    fun `search catalog URL includes catalog id and encoded query`() {
        val url = catalogRequestUrl(
            "https://aiometadata.elfhosted.com/stremio/fd14ca8b-cb32-40ec-9752-35a2c561f51c".toHttpUrl(),
            "series",
            "top",
            "The Boys",
        )

        assertEquals(
            "https://aiometadata.elfhosted.com/stremio/fd14ca8b-cb32-40ec-9752-35a2c561f51c/catalog/series/top/search=The%20Boys.json",
            url.toString(),
        )
    }

    @Test
    fun `catalog URL omits search path when query is absent`() {
        val url = catalogRequestUrl(
            "https://aiometadata.elfhosted.com/stremio/fd14ca8b-cb32-40ec-9752-35a2c561f51c".toHttpUrl(),
            "movie",
            "top",
            null,
        )

        assertEquals("https://aiometadata.elfhosted.com/stremio/fd14ca8b-cb32-40ec-9752-35a2c561f51c/catalog/movie/top.json", url.toString())
    }

    @Test
    fun `query matching requires every meaningful term`() {
        assertTrue("The Boys".matchesTitleQuery("The Boys"))
        assertTrue("The Boys: Gen V".matchesTitleQuery("The Boys"))
        assertTrue("Boys State".matchesTitleQuery("Boys"))
        assertFalse("Boys State".matchesTitleQuery("The Boys"))
        assertFalse("The Boys".matchesTitleQuery("Boys State"))
        assertFalse("Popular Movies".matchesTitleQuery("Boys"))
    }

    @Test
    fun `query matching handles compact spelling and punctuation variants`() {
        assertTrue("DAN DA DAN".matchesTitleQuery("Dandadan"))
        assertTrue("DAN DA DAN".matchesTitleQuery("DAN DA DAN"))
        assertTrue("Re:ZERO -Starting Life in Another World-".matchesTitleQuery("ReZero"))
        assertFalse("Dandarin Rules".matchesTitleQuery("Dandadan"))
        assertFalse("Attack on Titan".matchesTitleQuery("It"))
        assertTrue("One Piece".matchesExactTitle("ONE PIECE"))
        assertTrue("DAN DA DAN".matchesExactTitle("Dandadan"))
        assertFalse("My Hero Academia: Vigilantes".matchesExactTitle("My Hero Academia"))
    }

    @Test
    fun `fuzzy ranking prefers exact localized main titles over longer variants`() {
        assertEquals(0, titleMatchRank("DAN DA DAN", "Dandadan"))
        assertEquals(0, titleMatchRank("One Piece", "One Piece"))
        assertEquals(1, titleMatchRank("ONE PIECE (2023)", "One Piece"))
        assertTrue(
            titleSimilarityScore("My Hero Academia", "Boku no Hero Academia") >
                titleSimilarityScore("My Hero Academia: Vigilantes", "Boku no Hero Academia"),
        )
        assertTrue(
            titleSimilarityScore("My Hero Academia", "Boku no Hero Academia") >
                titleSimilarityScore("My Hero Academia Season 2", "Boku no Hero Academia"),
        )
        assertTrue(
            titleSimilarityScore("Attack on Titan", "Shingeki no Kyojin") >
                titleSimilarityScore("Attack on Titan: Picture Drama", "Shingeki no Kyojin"),
        )
    }

    @Test
    fun `language fallback only marks first stream when preferred language is unavailable`() {
        assertEquals(listOf(true, false), preferredFallbackFlags("en", listOf(false, false)))
        assertEquals(listOf(false, true), preferredFallbackFlags("en", listOf(false, true)))
        assertEquals(listOf(false, false), preferredFallbackFlags("", listOf(false, false)))
        assertEquals(emptyList<Boolean>(), preferredFallbackFlags("en", emptyList()))
    }

    @Test
    fun `episode merge includes specials and sorts unusual season numbers`() {
        val videos = mergeEpisodeVideos(
            listOf(
                VideoDto(id = "special", season = 0, episode = 2),
                VideoDto(id = "late-season", season = 12, episode = 1),
                VideoDto(id = "regular", season = 1, episode = 10),
                VideoDto(id = "missing-season", episode = 1),
                VideoDto(id = "zero-episode", season = 1, episode = 0),
                VideoDto(id = "negative-season", season = -1, episode = 1),
            ),
        )

        assertEquals(
            listOf("special", "regular", "late-season"),
            videos.map { it.id },
        )
    }

    @Test
    fun `episode merge preserves unlabelled season zero entries with regular seasons`() {
        val videos = mergeEpisodeVideos(
            listOf(
                VideoDto(id = "empty-special", season = 0, episode = 1),
                VideoDto(id = "named-special", season = 0, episode = 2, title = "OVA"),
                VideoDto(id = "regular", season = 1, episode = 1),
            ),
        )

        assertEquals(listOf("empty-special", "named-special", "regular"), videos.map { it.id })
    }

    @Test
    fun `episode merge keeps unaired episodes`() {
        val videos = mergeEpisodeVideos(
            listOf(
                VideoDto(id = "aired", season = 1, episode = 1, released = "2026-12-01T00:00:00.000Z"),
                VideoDto(id = "unreleased", season = 1, episode = 2, released = "2026-12-31T00:00:00.000Z"),
                VideoDto(id = "no-date", season = 1, episode = 3),
            ),
        )
        assertEquals(listOf("aired", "unreleased", "no-date"), videos.map { it.id })
    }

    @Test
    fun `unavailable placeholder seasons are dropped from the episode list`() {
        val videos = listOf(
            VideoDto(
                id = "tt12343534:1:1",
                season = 1,
                episode = 1,
                title = "Ryomen Sukuna",
                available = true,
                released = "2020-10-03T00:00:00.000Z",
            ),
            VideoDto(
                id = "tt12343534:1:2",
                season = 1,
                episode = 2,
                title = "For Myself",
                available = true,
                released = "2020-10-10T00:00:00.000Z",
            ),
            VideoDto(
                id = "tt12343534:2:1",
                season = 2,
                episode = 1,
                title = "Hidden Inventory",
                available = true,
                released = "2023-07-06T00:00:00.000Z",
            ),
            VideoDto(id = "tt12343534:4:1", season = 4, episode = 1, title = "Episode 1", available = false),
        )
        val episodes = buildEpisodeList(
            MetaDto(id = "tt12343534", type = "series", genres = listOf("Anime"), videos = videos),
            MediaUrl("series", "series", "tt12343534"),
        )

        assertEquals(
            listOf(
                "Season 1 - Episode 1 - Ryomen Sukuna",
                "Season 1 - Episode 2 - For Myself",
                "Season 2 - Episode 3 - Hidden Inventory",
            ),
            episodes.map { it.name },
        )
        assertEquals(listOf(1F, 2F, 3F), episodes.map { it.episode_number })
    }

    @Test
    fun `unavailable placeholder episodes inside a real season are dropped`() {
        val videos = listOf(
            VideoDto(id = "tt4508902:3:1", season = 3, episode = 1, title = "Waking Up to a Nightmare", available = true),
            VideoDto(id = "tt4508902:3:2", season = 3, episode = 2, title = "Unfathomable", available = true),
            VideoDto(id = "tt4508902:3:13", season = 3, episode = 13, title = "Episode 13", available = false),
        )
        val episodes = buildEpisodeList(
            MetaDto(id = "tt4508902", type = "series", videos = videos),
            MediaUrl("series", "series", "tt4508902"),
        )

        assertEquals(
            listOf(
                "Season 3 - Episode 1 - Waking Up to a Nightmare",
                "Season 3 - Episode 2 - Unfathomable",
            ),
            episodes.map { it.name },
        )
    }

    @Test
    fun `scheduled unavailable episodes with release dates are kept`() {
        val videos = listOf(
            VideoDto(id = "tt1:1:1", season = 1, episode = 1, title = "Pilot", available = true),
            VideoDto(
                id = "tt1:1:2",
                season = 1,
                episode = 2,
                title = "Next Week",
                available = false,
                released = "2027-01-07T00:00:00.000Z",
            ),
            VideoDto(id = "tt1:1:3", season = 1, episode = 3, title = "Episode 3", available = false),
        )
        val episodes = buildEpisodeList(
            MetaDto(id = "tt1", type = "series", videos = videos),
            MediaUrl("series", "series", "tt1"),
        )

        assertEquals(
            listOf(
                "Season 1 - Episode 1 - Pilot",
                "Season 1 - Episode 2 - Next Week",
            ),
            episodes.map { it.name },
        )
    }

    @Test
    fun `filename matching is strict and rejects packs and ranges`() {
        assertTrue(filenameMatchesEpisode("Overgeared.S01E01", 1, 1))
        assertTrue(filenameMatchesEpisode("Overgeared - 01", 1, 1))
        assertTrue(filenameMatchesEpisode("Show S02 - 01", 2, 1))
        assertTrue(filenameMatchesEpisode("Show.S02.01.1080p", 2, 1))
        assertTrue(filenameMatchesEpisode("Show 2x01", 2, 1))
        assertTrue(filenameMatchesEpisode("Show Season 2 Episode 1", 2, 1))
        assertTrue(filenameMatchesEpisode("Show 2nd Season - 01", 2, 1))
        assertTrue(filenameMatchesEpisode("Show 2020-2024 - 01", 1, 1))
        assertFalse(filenameMatchesEpisode("Show S02 - 02", 2, 1))
        assertFalse(filenameMatchesEpisode("Show S03 - 01", 2, 1))
        assertFalse(filenameMatchesEpisode("Overgeared.S01E11", 1, 1))
        assertFalse(filenameMatchesEpisode("Overgeared [Cap.101]", 1, 1))
        assertFalse(filenameMatchesEpisode("Overgeared.S01E01-E11", 1, 1))
        assertFalse(filenameMatchesEpisode("Overgeared 01-10", 1, 1))
        assertFalse(filenameMatchesEpisode("Overgeared S01", 1, 1))
        assertFalse(filenameMatchesEpisode("Overgeared.S01.1080p", 1, 1))
        assertFalse(filenameMatchesEpisode("Overgeared Batch", 1, 1))
        assertFalse(filenameMatchesEpisode("Overgeared Complete", 1, 1))
        assertFalse(filenameMatchesEpisode("Show 2020-2024", 1, 1))
    }

    @Test
    fun `one piece absolute and tvdb numbering`() {
        assertTrue(filenameMatchesEpisode("One Piece - 1025", null, 1025))
        assertTrue(filenameMatchesEpisode("One Piece e1025", null, 1025))
        assertFalse(filenameMatchesEpisode("One Piece - 134", null, 1025))
        assertFalse(filenameMatchesEpisode("One Piece - 10250", null, 1025))
        assertFalse(filenameMatchesEpisode("Season 21/One Piece S21E134", null, 1025))
        assertTrue(filenameMatchesEpisode("One Piece S21E134", 21, 134))
        assertTrue(filenameMatchesEpisode("One Piece S21E134.mkv", ExpectedEpisode(1025, 21, 134)))
        assertFalse(filenameMatchesEpisode("One Piece S20E134.mkv", ExpectedEpisode(1025, 21, 134)))
    }

    @Test
    fun `episode merge deduplicates by season and episode keeping the richer entry`() {
        val primary = VideoDto(id = "primary", season = 1, episode = 1, title = "Pilot")
        val fallback = VideoDto(
            id = "fallback",
            season = 1,
            episode = 1,
            title = "Pilot",
            overview = "Episode overview",
            thumbnail = "https://example.org/pilot.jpg",
        )

        assertEquals(listOf(fallback), mergeEpisodeVideos(listOf(primary), listOf(fallback)))
    }

    @Test
    fun `metadata media url preserves add-on type and series episode coordinates`() {
        assertEquals("movie", normalizeCatalogMediaType("anime.movie"))
        assertEquals("series", normalizeCatalogMediaType("anime.series"))

        val media = MediaUrl(
            type = "series",
            metadataType = "anime.series",
            baseId = "mal:12345",
            season = 0,
            episode = 2,
        )
        val url = episodeMediaUrl(media.copy(season = null, episode = null), season = 0, episode = 2)

        assertEquals("series|anime.series|mal:12345|e:0:2", url)
        assertEquals("mal:12345:0:2", media.streamId)
        assertEquals(media, parseMediaUrl(url))
        val videoUrl = episodeMediaUrl(media, 21, 134, "kitsu:12:1025")
        assertEquals("kitsu:12:1025", parseMediaUrl(videoUrl)?.videoId)
        assertEquals("kitsu:12:1025", parseMediaUrl(videoUrl)?.streamId)
        assertEquals(
            ExpectedEpisode(1025, 21, 134),
            expectedEpisode(parseMediaUrl(videoUrl)!!),
        )
    }

    @Test
    fun `kitsu series S21E134 url resolves Kitsu episode 1025 for playback matching`() {
        val meta = MetaDto(
            id = "kitsu:12",
            type = "series",
            videos = listOf(
                VideoDto(
                    id = "kitsu:12:1025",
                    season = 21,
                    episode = 134,
                    title = "Episode 1025 - One Piece",
                ),
            ),
        )
        val episode = buildEpisodeList(meta, MediaUrl("series", "series", "kitsu:12")).single()
        val media = parseMediaUrl(episode.url)!!
        val correctStream = StreamDto(
            url = "https://example.org/one-piece-s21e134.m3u8",
            title = "One Piece S21E134",
        )
        val wrongStream = StreamDto(
            url = "https://example.org/one-piece-s21e133.m3u8",
            title = "One Piece S21E133",
        )

        assertEquals("Season 21 - Episode 1025 - One Piece", episode.name)
        assertEquals("series", media.type)
        assertEquals("kitsu:12:1025", media.streamId)
        assertEquals(ExpectedEpisode(1025, 21, 134), expectedEpisode(media))
        assertTrue(correctStream.matchesExpectedEpisodeOrUnlabelled(expectedEpisode(media)))
        assertFalse(wrongStream.matchesExpectedEpisodeOrUnlabelled(expectedEpisode(media)))
    }

    @Test
    fun `one piece and overgeared anime labels keep episode numbers without season prefixes`() {
        val onePiece = buildEpisodeList(
            MetaDto(
                id = "kitsu:12",
                type = "series",
                genres = listOf("Anime"),
                videos = listOf(
                    VideoDto(id = "kitsu:12:1", season = 1, episode = 1, title = "I'm Luffy!"),
                    VideoDto(id = "kitsu:12:9", season = 2, episode = 1, title = "Enter the Great Swordsman"),
                    VideoDto(
                        id = "kitsu:12:1025",
                        season = 21,
                        episode = 134,
                        title = "The Worst Generation Gets Wiped Out",
                    ),
                ),
            ),
            MediaUrl("series", "anime", "kitsu:12"),
        )

        assertEquals(
            listOf(
                "Season 1 - Episode 1 - I'm Luffy!",
                "Season 2 - Episode 9 - Enter the Great Swordsman",
                "Season 21 - Episode 1025 - The Worst Generation Gets Wiped Out",
            ),
            onePiece.map { it.name },
        )
        assertEquals(listOf(1F, 9F, 1025F), onePiece.map { it.episode_number })
        assertTrue(onePiece[2].url.contains("e:21:134|v:kitsu:12:1025"))

        val overgeared = buildEpisodeList(
            MetaDto(
                id = "kitsu:50743",
                type = "series",
                genres = listOf("Anime"),
                videos = listOf(
                    VideoDto(id = "kitsu:50743:1", season = 1, episode = 1, title = "Legendary Class"),
                    VideoDto(
                        id = "kitsu:50743:2",
                        season = 1,
                        episode = 2,
                        title = "First Step Towards Being a Blacksmith",
                    ),
                ),
            ),
            MediaUrl("series", "anime", "kitsu:50743"),
        )

        assertEquals(
            listOf(
                "Season 1 - Episode 1 - Legendary Class",
                "Season 1 - Episode 2 - First Step Towards Being a Blacksmith",
            ),
            overgeared.map { it.name },
        )
        assertEquals(listOf(1F, 2F), overgeared.map { it.episode_number })
    }

    @Test
    fun `anime episode numbering uses provider ids without sequential positions`() {
        val media = MediaUrl("series", "anime", "kitsu:12")
        val videos = listOf(
            VideoDto(id = "kitsu:12:1025", season = 1, episode = 1),
            VideoDto(id = "kitsu:12:1026", season = 1, episode = 2),
        )

        val numbers = videos.mapIndexed { index, video -> episodeNumber(video, index, isAnime = true) }

        assertEquals(listOf(1025, 1026), numbers)
        assertEquals("kitsu:12:1025", media.copy(videoId = videos.first().id).streamId)
        assertEquals("series|anime|kitsu:12|e:1:1|v:kitsu:12:1025", episodeMediaUrl(media, 1, 1, videos.first().id))
    }

    @Test
    fun `kitsu episode request preserves series type video id and season coordinates`() {
        val media = MediaUrl(
            type = "series",
            metadataType = "anime",
            baseId = "kitsu:12",
            season = 21,
            episode = 134,
            videoId = "kitsu:12:1025",
        )

        assertEquals("series", media.type)
        assertEquals("kitsu:12:1025", media.streamId)
        assertEquals(ExpectedEpisode(1025, 21, 134), expectedEpisode(media))
        assertEquals(
            "series|anime|kitsu:12|e:21:134|v:kitsu:12:1025",
            episodeMediaUrl(media.copy(season = null, episode = null), 21, 134, "kitsu:12:1025"),
        )
    }

    @Test
    fun `anime ids supply missing season and episode coordinates`() {
        val episodes = buildEpisodeList(
            MetaDto(
                id = "kitsu:12",
                type = "anime",
                videos = listOf(VideoDto(id = "kitsu:12:1025", title = "Episode 1025 - One Piece")),
            ),
            MediaUrl("series", "anime", "kitsu:12"),
        )

        assertEquals(1, episodes.size)
        assertEquals(1025F, episodes.single().episode_number)
        assertTrue(episodes.single().url.contains("e:1:1025|v:kitsu:12:1025"))
        assertEquals("Season 1 - Episode 1025 - One Piece", episodes.single().name)
    }

    @Test
    fun `anime numbering fallback only applies to long or multi season non anime ids`() {
        val oneSeason = MetaDto(
            type = "series",
            genres = listOf("Anime"),
            videos = (1..12).map { VideoDto(id = "tt0388629:1:$it", season = 1, episode = it) },
        )
        val longRunning = MetaDto(
            type = "series",
            genres = listOf("Anime"),
            videos = (1..27).map { VideoDto(id = "tt0388629:1:$it", season = 1, episode = it) },
        )
        val media = MediaUrl("series", "series", "tt0388629")

        assertFalse(oneSeason.needsAnimeNumbering(media))
        assertTrue(longRunning.needsAnimeNumbering(media))
        assertFalse(longRunning.needsAnimeNumbering(media.copy(baseId = "kitsu:12")))
    }

    @Test
    fun `anime episode numbering falls back to metadata episode`() {
        assertEquals(12, episodeNumber(VideoDto(id = "unknown", episode = 12), 0, isAnime = true))
        assertEquals(null, episodeNumber(VideoDto(id = "unknown"), 0, isAnime = true))
    }

    @Test
    fun `non anime episode numbering remains sequential`() {
        assertEquals(1, episodeNumber(VideoDto(id = "s1e4", episode = 4), 0, isAnime = false))
        assertEquals(2, episodeNumber(VideoDto(id = "s2e1", episode = 1), 1, isAnime = false))
    }

    @Test
    fun `one piece absolute episode ids survive missing episodes and omit specials`() {
        val videos = buildList {
            for (special in 1..63) {
                add(VideoDto(id = "tt0388629:0:$special", season = 0, episode = special, title = "Special $special"))
            }
            for (absolute in 1..1180) {
                if (absolute == 628) continue
                val season = if (absolute == 1025) 21 else 1
                val episode = if (absolute == 1025) 134 else absolute
                add(VideoDto(
                    id = "kitsu:12:$absolute",
                    season = season,
                    episode = episode,
                    title = "Episode $absolute - One Piece",
                ))
            }
        }
        val media = MediaUrl("series", "anime", "kitsu:12")

        val episodes = buildEpisodeList(MetaDto(id = "kitsu:12", type = "series", videos = videos), media)
        val target = episodes.single { it.url.contains("v:kitsu:12:1025") }

        assertEquals(1025F, target.episode_number)
        assertTrue(target.url.contains("e:21:134|v:kitsu:12:1025"))
        assertEquals("Season 21 - Episode 1025 - One Piece", target.name)
        assertFalse(episodes.any { it.url.contains("tt0388629:0:") })
        assertFalse(episodes.any { it.name.startsWith("Special") })
    }

    @Test
    fun `tt mirror anime genre uses continuous episode numbers`() {
        val videos = listOf(
            VideoDto(id = "tt0388629:1:1", season = 1, episode = 1, title = "Episode 1 - One Piece"),
            VideoDto(id = "tt0388629:1:2", season = 1, episode = 2, title = "Episode 2 - One Piece"),
            VideoDto(id = "tt0388629:1:3", season = 1, episode = 3, title = "Episode 3 - One Piece"),
            VideoDto(id = "tt0388629:2:1", season = 2, episode = 1, title = "Episode 4 - One Piece"),
            VideoDto(id = "tt0388629:2:2", season = 2, episode = 2, title = "Episode 5 - One Piece"),
        ) + (1..2).map { special ->
            VideoDto(id = "tt0388629:0:$special", season = 0, episode = special)
        }
        val episodes = buildEpisodeList(
            MetaDto(id = "tt0388629", type = "series", genres = listOf("Anime"), videos = videos),
            MediaUrl("series", "series", "tt0388629"),
        )
        val target = episodes.single { it.url.contains("v:tt0388629:2:2") }

        assertEquals(listOf(1F, 2F, 3F, 4F, 5F), episodes.map { it.episode_number })
        assertTrue(target.url.contains("e:2:2|v:tt0388629:2:2"))
        assertEquals("Season 2 - Episode 5 - One Piece", target.name)
        assertEquals(ExpectedEpisode(null, 2, 2), expectedEpisode(parseMediaUrl(target.url)!!))
        assertFalse(episodes.any { it.url.contains("tt0388629:0:") })
    }

    @Test
    fun `per season kitsu ids use continuous anime episode numbers`() {
        val videos = (1..13).map { episode ->
            VideoDto(
                id = "kitsu:11469:$episode",
                season = 1,
                episode = episode,
                title = "Season 1 episode $episode",
            )
        } + listOf(
            VideoDto(id = "kitsu:12268:1", season = 2, episode = 1, title = "That's the Idea, Ochaco"),
            VideoDto(id = "kitsu:12268:2", season = 2, episode = 2, title = "Roaring Sports Festival"),
        )
        val episodes = buildEpisodeList(
            MetaDto(
                id = "kitsu:11469",
                type = "series",
                genres = listOf("Anime"),
                videos = videos,
            ),
            MediaUrl("series", "anime", "kitsu:11469"),
        )
        val target = episodes.single { it.url.contains("v:kitsu:12268:1") }

        assertEquals((1..15).map { it.toFloat() }, episodes.map { it.episode_number })
        assertTrue(target.url.contains("e:2:1|v:kitsu:12268:1"))
        assertEquals("Season 2 - Episode 14 - That's the Idea, Ochaco", target.name)
        assertEquals(ExpectedEpisode(null, 2, 1, acceptsSeasonOneAlias = true), expectedEpisode(parseMediaUrl(target.url)!!))
        val firstSeason = episodes.first()
        assertTrue(firstSeason.url.contains("e:1:1|v:kitsu:11469:1"))
        assertEquals("Season 1 - Episode 1 - Episode 1", firstSeason.name)

        assertEquals(14F, target.episode_number)
        val targetMedia = parseMediaUrl(target.url)!!
        assertEquals(null, expectedEpisode(targetMedia).absolute)
        assertEquals(ExpectedEpisode(null, 2, 1, acceptsSeasonOneAlias = true), expectedEpisode(targetMedia, target.episode_number))
        val verifiedExpected = expectedEpisode(targetMedia, target.episode_number)
        // The continuous display number is not a provider-verified absolute episode for a
        // per-season metadata entry; displayed season and provider-local labels can match.
        assertFalse(filenameMatchesEpisode("Show - 14.mkv", verifiedExpected))
        assertTrue(filenameMatchesEpisode("Show.S02E01.mkv", verifiedExpected))
        assertTrue(filenameMatchesEpisode("Show S02 - 01.mkv", verifiedExpected))
        assertTrue(filenameMatchesEpisode("Show - 01.mkv", verifiedExpected))
    }

    @Test
    fun `per season kitsu title restores season and continuous numbering`() {
        val meta = MetaDto(
            id = "kitsu:12268",
            type = "series",
            name = "My Hero Academia Season 2",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:12268:1", season = 1, episode = 1, title = "That's the Idea, Ochaco"),
                VideoDto(id = "kitsu:12268:2", season = 1, episode = 2, title = "Roaring Sports Festival"),
            ),
        )
        val media = MediaUrl("series", "anime", "kitsu:12268")
        assertEquals(2, meta.singleSeasonNumber())
        assertEquals(2, metadataSeasonNumber("Show 2nd Season"))
        assertEquals(3, metadataSeasonNumber("Show 3rd Season"))
        assertEquals(2, metadataSeasonNumber("Solo Leveling Season 2 -Arise-"))
        assertEquals(null, metadataSeasonNumber("Show"))
        assertEquals(
            null,
            meta.copy(videos = meta.videos?.map { it.copy(season = 2) }).singleSeasonNumber(),
        )

        val seriesMeta = MetaDto(
            type = "series",
            videos = listOf(
                VideoDto(id = "tt5626028:1:1", season = 1, episode = 1),
                VideoDto(id = "tt5626028:1:2", season = 1, episode = 2),
                VideoDto(id = "tt5626028:2:1", season = 2, episode = 1),
            ),
        )
        assertEquals(2, priorSeasonEpisodeCount(seriesMeta, 2))
        assertEquals(0, priorSeasonEpisodeCount(seriesMeta, 1))

        val episodes = buildEpisodeList(meta, media, episodeOffset = 13)
        val target = episodes.first()
        assertEquals(14F, target.episode_number)
        assertTrue(target.url.contains("e:2:1|v:kitsu:12268:1"))
        assertEquals("Season 2 - Episode 14 - That's the Idea, Ochaco", target.name)
        val targetMedia = parseMediaUrl(target.url)!!
        val expected = expectedEpisode(targetMedia, target.episode_number)
        assertEquals(ExpectedEpisode(null, 2, 1, acceptsSeasonOneAlias = true), expected)
        assertTrue(filenameMatchesEpisode("My Hero Academia S02E01.mkv", expected))
        assertTrue(filenameMatchesEpisode("My Hero Academia S01E01.mkv", expected))
        assertTrue(filenameMatchesEpisode("My Hero Academia - 01.mkv", expected))
        assertFalse(filenameMatchesEpisode("My Hero Academia - 14.mkv", expected))
        assertFalse(filenameMatchesEpisode("My Hero Academia S02E02.mkv", expected))
    }

    @Test
    fun `live action tv episodes keep season grouping and local episode numbers`() {
        val episodes = buildEpisodeList(
            MetaDto(
                id = "tt1",
                type = "series",
                videos = listOf(
                    VideoDto(id = "tt1:1:1", season = 1, episode = 1, title = "Pilot"),
                    VideoDto(id = "tt1:1:2", season = 1, episode = 2, title = "Second"),
                    VideoDto(id = "tt1:2:1", season = 2, episode = 1, title = "Premiere"),
                ),
            ),
            MediaUrl("series", "series", "tt1"),
        )

        assertEquals(
            listOf(
                "Season 1 - Episode 1 - Pilot",
                "Season 1 - Episode 2 - Second",
                "Season 2 - Episode 1 - Premiere",
            ),
            episodes.map { it.name },
        )
        assertEquals(listOf(1F, 2F, 1F), episodes.map { it.episode_number })
    }

    @Test
    fun `torrent matching uses absolute episode before season and episode`() {
        val expected = expectedEpisode(
            MediaUrl("series", "series", "kitsu:12", season = 21, episode = 134, videoId = "kitsu:12:1025"),
        )
        assertTrue(filenameMatchesEpisode("One Piece - 1025 - title.mkv", expected))
        assertTrue(filenameMatchesEpisode("One Piece e1025 title.mkv", expected))
        assertFalse(filenameMatchesEpisode("One Piece - 134 - title.mkv", expected))
        assertFalse(filenameMatchesEpisode("One Piece - 10250 - title.mkv", expected))
        assertTrue(filenameMatchesEpisode("Season 21/One Piece S21E134.mkv", expected))
        assertFalse(filenameMatchesEpisode("One Piece S21.mkv", expected))

        val tvdbExpected = expectedEpisode(
            MediaUrl("series", "series", "tt0388629", season = 21, episode = 134, videoId = "tt0388629:21:134"),
        )
        assertEquals(null, tvdbExpected.absolute)
        assertFalse(filenameMatchesEpisode("One Piece - 134.mkv", tvdbExpected))
        assertFalse(filenameMatchesEpisode("One Piece - 1025.mkv", tvdbExpected))
        assertTrue(filenameMatchesEpisode("One Piece S21E134.mkv", tvdbExpected))

        assertFalse(
            StreamDto(url = "https://example.org/one-piece-episode.m3u8")
                .matchesExpectedEpisode(tvdbExpected),
        )
        assertEquals(
            EpisodeMatchStatus.UNCONFIRMED,
            StreamDto(url = "https://example.org/one-piece-episode.m3u8").episodeMatchStatus(tvdbExpected),
        )

        val stream = StreamDto(
            title = "Torrentio\n1080p\nSeason 20/One Piece - 1025 - title.mkv",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece - 1025 - title.mkv"),
        )
        assertTrue(stream.matchesExpectedEpisode(expected))
        assertTrue(
            stream.copy(behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S21E134 - 1025 - title.mkv"))
                .matchesExpectedEpisode(expected),
        )

        val singleFileTorrent = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "Overgeared.S01E01.mkv"),
            streamData = StreamDto.StreamDataDto(
                torrent = StreamDto.StreamDataDto.TorrentDto(fileIdx = 2, title = "Overgeared.S01E01.mkv"),
            ),
        )
        assertTrue(singleFileTorrent.matchesExpectedEpisode(ExpectedEpisode(null, 1, 1)))
        assertTrue(
            StreamDto(streamData = StreamDto.StreamDataDto(filename = "Overgeared.S01E01.mkv"))
                .matchesExpectedEpisode(ExpectedEpisode(null, 1, 1)),
        )
        assertTrue(
            singleFileTorrent.copy(
                streamData = StreamDto.StreamDataDto(
                    torrent = StreamDto.StreamDataDto.TorrentDto(fileIdx = 2, title = "Overgeared.S01E01.mkv"),
                    parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
                ),
            ).matchesExpectedEpisode(ExpectedEpisode(null, 1, 1)),
        )
        assertFalse(
            singleFileTorrent.copy(
                fileIdx = null,
                streamData = StreamDto.StreamDataDto(
                    torrent = StreamDto.StreamDataDto.TorrentDto(title = "Overgeared.S01E01.mkv"),
                    folderName = "Overgeared S01 Complete",
                    parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
                ),
            ).matchesExpectedEpisode(ExpectedEpisode(null, 1, 1)),
        )
        val selectedFromPack = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            fileIdx = 2,
            behaviorHints = StreamDto.BehaviorHintDto(filename = "Show.S02E01.1080p.mkv"),
            streamData = StreamDto.StreamDataDto(
                filename = "Show.S02E01.1080p.mkv",
                folderName = "Show S02 Complete 1080p",
                torrent = StreamDto.StreamDataDto.TorrentDto(fileIdx = 2, title = "Show S02 Complete 1080p"),
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )
        val secondSeasonExpected = ExpectedEpisode(13, 2, 1)
        assertTrue(selectedFromPack.matchesExpectedEpisode(secondSeasonExpected))
        assertTrue(selectedFromPack.matchesExpectedEpisodeOrUnlabelled(secondSeasonExpected))
        assertTrue(
            selectedFromPack.copy(url = "https://debrid.example/file", infoHash = null)
                .matchesExpectedEpisode(secondSeasonExpected),
        )
        assertFalse(
            selectedFromPack.copy(
                behaviorHints = StreamDto.BehaviorHintDto(filename = "Show.S02E02.1080p.mkv"),
                streamData = selectedFromPack.streamData?.copy(filename = "Show.S02E02.1080p.mkv"),
            ).matchesExpectedEpisode(secondSeasonExpected),
        )
        assertFalse(
            StreamDto(
                infoHash = "0123456789abcdef0123456789abcdef01234567",
                fileIdx = 2,
                behaviorHints = StreamDto.BehaviorHintDto(filename = "Show S02 Complete.mkv"),
                streamData = selectedFromPack.streamData?.copy(filename = null),
            ).matchesExpectedEpisode(secondSeasonExpected),
        )
    }

    @Test
    fun `optional stream data fallback preserves HTTP streams and rejects packs`() {
        val expected = ExpectedEpisode(1025, 21, 134)
        val http = StreamDto(
            url = "https://example.org/one-piece.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S21E134.mkv"),
        )
        assertEquals("https://example.org/one-piece.m3u8", http.toPlayableStreamUrl())
        assertTrue(http.matchesExpectedEpisode(expected))

        val torrent = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            fileIdx = 4,
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece - 1025.mkv"),
        )
        assertTrue(torrent.toPlayableStreamUrl().orEmpty().contains("&index=4"))
        assertTrue(torrent.matchesExpectedEpisode(expected))

        val selectedFileFromSeasonPack = torrent.copy(
            streamData = StreamDto.StreamDataDto(
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )
        assertTrue(selectedFileFromSeasonPack.matchesExpectedEpisode(expected))

        val pack = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            fileIdx = 4,
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S02 Complete.mkv"),
            streamData = StreamDto.StreamDataDto(
                folderName = "One Piece S02 Complete",
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )
        assertFalse(pack.matchesExpectedEpisode(expected))
    }

    @Test
    fun `HTTP streams with explicit episode mismatches are rejected and unlabelled streams remain available`() {
        val expected = ExpectedEpisode(1025, 21, 134)
        val matching = StreamDto(
            url = "https://example.org/one-piece-s21e134.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S21E134.mkv"),
        )
        val wrongSeasonEpisode = StreamDto(
            url = "https://example.org/one-piece-s21e133.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S21E133.mkv"),
        )
        val wrongSeason = StreamDto(
            url = "https://example.org/one-piece-s20e134.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece S20E134.mkv"),
        )
        val wrongAbsoluteEpisode = StreamDto(
            url = "https://example.org/one-piece-134.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece - 134.mkv"),
        )
        val matchingAbsoluteEpisode = StreamDto(
            url = "https://example.org/one-piece-1025.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece - 1025.mkv"),
        )
        val unlabelled = StreamDto(
            url = "https://example.org/one-piece-stream.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece 1080p.mkv"),
            streamData = StreamDto.StreamDataDto(
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )
        val noFilename = StreamDto(url = "https://example.org/stream.m3u8")
        val conflictingLabels = matching.copy(
            streamData = StreamDto.StreamDataDto(filename = "One Piece S21E133.mkv"),
        )

        assertTrue(matching.matchesExpectedEpisodeOrUnlabelled(expected))
        assertTrue(matchingAbsoluteEpisode.matchesExpectedEpisodeOrUnlabelled(expected))
        assertFalse(wrongSeasonEpisode.matchesExpectedEpisodeOrUnlabelled(expected))
        assertFalse(wrongSeason.matchesExpectedEpisodeOrUnlabelled(expected))
        assertFalse(conflictingLabels.matchesExpectedEpisodeOrUnlabelled(expected))
        assertFalse(wrongAbsoluteEpisode.matchesExpectedEpisodeOrUnlabelled(expected))
        assertTrue(unlabelled.matchesExpectedEpisodeOrUnlabelled(expected))
        assertTrue(noFilename.matchesExpectedEpisodeOrUnlabelled(expected))
        assertEquals("https://example.org/one-piece-stream.m3u8", unlabelled.toPlayableStreamUrl())
    }

    @Test
    fun `stream labels show release group and indexer without quality tags as groups`() {
        val ncRaws = StreamDto(
            title = "Torrentio\n1080p\nShow - 12.mkv\n⚙️ NyaaSi",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "[NC-Raws][1080p][HEVC] Show - 12.mkv"),
        )
        assertEquals("NC-Raws", streamReleaseGroup(ncRaws))
        assertEquals("NyaaSi", streamIndexer(ncRaws))

        val animeTime = StreamDto(
            description = "🔍 1337x",
            streamData = StreamDto.StreamDataDto(
                indexer = "fallback indexer",
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(releaseGroup = "FallbackGroup"),
            ),
            behaviorHints = StreamDto.BehaviorHintDto(filename = "[Anime Time][1080p][Batch] One Piece.mkv"),
        )
        assertEquals("Anime Time", streamReleaseGroup(animeTime))
        assertEquals("1337x", streamIndexer(animeTime))
        assertEquals(null, streamReleaseGroup(StreamDto(behaviorHints = StreamDto.BehaviorHintDto(filename = "[1080p][HEVC] x.mkv"))))
        assertEquals(
            null,
            streamReleaseGroup(StreamDto(behaviorHints = StreamDto.BehaviorHintDto(filename = "[1712E191] One Piece - 1025.mkv"))),
        )
    }

    @Test
    fun `anime catalog type is recognized and normalized as series`() {
        assertTrue("anime".isMediaType())
        assertEquals("series", normalizeCatalogMediaType("anime"))
        assertEquals("movie", normalizeCatalogMediaType("anime.movie"))
        assertEquals("series", normalizeCatalogMediaType("anime.series"))
    }

    @Test
    fun `magnet streams become playable URLs with encoded torrent metadata`() {
        val stream = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            fileIdx = null,
            name = "1080p English",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece 1080p.mkv"),
            streamData = StreamDto.StreamDataDto(torrent = StreamDto.StreamDataDto.TorrentDto(fileIdx = 2)),
            sources = listOf("tracker:udp://tracker.example:80/announce", "dht:unsupported"),
        )

        assertEquals(
            "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&index=2&dn=One+Piece+1080p.mkv&tr=udp%3A%2F%2Ftracker.example%3A80%2Fannounce",
            stream.toPlayableStreamUrl(),
        )
        assertEquals("https://example.org/video.m3u8", StreamDto(url = "https://example.org/video.m3u8").toPlayableStreamUrl())
        assertEquals(null, StreamDto(url = "javascript:alert(1)").toPlayableStreamUrl())
    }

    @Test
    fun `legacy IMDb episode url retains special season mapping`() {
        val media = parseMediaUrl("series|tt1234567:0:2")

        assertEquals(MediaUrl("series", "series", "tt1234567", season = 0, episode = 2), media)
        assertEquals("tt1234567:0:2", media?.streamId)
    }

    @Test
    fun `rating formatting includes only valid metadata IMDb ratings`() {
        assertEquals("IMDb: 8.4/10", formatImdbRating(JsonPrimitive("8.4")))
        assertEquals("IMDb: 0.0/10", formatImdbRating(JsonPrimitive(0)))
        assertEquals(null, formatImdbRating(null))
        assertEquals(null, formatImdbRating(JsonPrimitive("N/A")))
        assertEquals(null, formatImdbRating(JsonPrimitive(10.1)))
        assertEquals(
            "A synopsis\n\nRelease: 2025\n\nIMDb: 8.4/10",
            metadataDescription("A synopsis", "2025", JsonPrimitive(8.4)),
        )
    }

    @Test
    fun `stream titles use minimalist layout by default`() {
        val torrentTitle = formatStreamVideoTitle(
            releaseGroup = "NC-Raws",
            indexer = "NyaaSi",
            resolution = "1080p FHD",
            bitrate = "8.5 Mbps",
            size = "1.4 GB",
            format = "MKV",
            language = "EN/JA",
            isTorrent = true,
        )
        assertEquals(
            "◈ 1080p FHD  ·  ▤ 1.4 GB  ·  ◎ EN/JA  ·  ⇅ Torrent\n" +
                "▭ MKV  ·  ▪ NC-Raws  ·  ◉ NyaaSi",
            torrentTitle,
        )
        val directTitle = formatStreamVideoTitle(
            releaseGroup = null,
            indexer = "NyaaSi",
            resolution = "720p HD",
            bitrate = null,
            size = null,
            format = "MP4",
            language = "JA",
        )
        assertEquals(
            "◈ 720p HD  ·  ◎ JA  ·  ↗ HTTP\n▭ MP4  ·  ◉ NyaaSi",
            directTitle,
        )
        assertEquals(
            "◈ 1080p FHD  ·  ⇅ Torrent\n◉ NyaaSi",
            formatStreamVideoTitle(null, "NyaaSi", "1080p FHD", null, null, null, null, isTorrent = true),
        )
        assertEquals(
            "◈ 1080p FHD  ·  ↗ HTTP\n» 8.5 Mbps",
            formatStreamVideoTitle(null, null, "1080p FHD", "8.5 Mbps", null, null, null),
        )
        assertEquals("Video", formatStreamVideoTitle(null, null, null, null, null, null, null))
    }

    @Test
    fun `emoji stream title style remains available`() {
        val torrentTitle = formatStreamVideoTitle(
            releaseGroup = "NC-Raws",
            indexer = "NyaaSi",
            resolution = "1080p FHD",
            bitrate = "8.5 Mbps",
            size = "1.4 GB",
            format = "MKV",
            language = "EN/JA",
            isTorrent = true,
            style = StreamTitleStyle.EMOJI,
        )
        assertEquals(
            "🎬 1080p FHD  •  📦 1.4 GB  •  🗣️ EN/JA  •  🧲 Torrent\n" +
                "🎞️ MKV  •  🏷️ NC-Raws  •  📡 NyaaSi",
            torrentTitle,
        )
        assertEquals(
            "🎬 Video",
            formatStreamVideoTitle(null, null, null, null, null, null, null, style = StreamTitleStyle.EMOJI),
        )
    }

    @Test
    fun `language detection recognizes aliases and does not mistake subtitles for audio`() {
        val languages = detectStreamLanguages(
            listOf("[JPN] Dub • English Subs • 1080p WEB-DL"),
        )

        assertEquals(listOf("ja"), languages.map { it.code })
        assertFalse(preferredLanguageMatches(languages, "en"))
        assertEquals("Japanese", languageLabel(languages, emptyList()))
        assertEquals("JA", languageLabel(languages, emptyList(), compact = true))
        assertTrue(detectStreamLanguages(listOf("Hi10P release • it looks good")).isEmpty())
    }

    @Test
    fun `language detection labels dual language and regional preference tags`() {
        val texts = listOf("Dual Audio [ENG+JPN]")
        val languages = detectStreamLanguages(texts)

        assertEquals(listOf("en", "ja"), languages.map { it.code })
        assertTrue(preferredLanguageMatches(languages, "en-US"))
        assertEquals("English / Japanese • Dual audio", languageLabel(languages, texts))
        assertEquals("EN/JA • Dual audio", languageLabel(languages, texts, compact = true))
    }
}
