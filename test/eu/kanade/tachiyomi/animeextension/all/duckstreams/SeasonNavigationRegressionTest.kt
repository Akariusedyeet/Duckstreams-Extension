package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.FetchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeasonNavigationRegressionTest {

    @Test
    fun `initialCatalogFetchType keeps seasons for tv shows and uses episodes for anime and movies`() {
        val movieMeta = MetaDto(id = "tt0133093", type = "movie", name = "The Matrix")
        val tvSeriesMeta = MetaDto(id = "tt1196946", type = "series", name = "The Mentalist")
        val singleSeasonTvMeta = MetaDto(
            id = "tt9999999",
            type = "series",
            name = "Short Drama",
            videos = listOf(VideoDto(id = "tt9999999:1:1", season = 1, episode = 1, title = "Ep 1")),
        )
        val singleSeasonTvWithSpecialsMeta = singleSeasonTvMeta.copy(
            videos = singleSeasonTvMeta.videos.orEmpty() +
                VideoDto(id = "tt9999999:0:1", season = 0, episode = 1, title = "Special 1"),
        )
        val kitsuAnimeMeta = MetaDto(id = "kitsu:12", type = "series", name = "One Piece")
        val typedAnimeMeta = MetaDto(id = "tt39123061", type = "anime", name = "The Ramparts of Ice")
        val genreAnimeMeta = MetaDto(
            id = "tt39123061",
            type = "series",
            name = "The Ramparts of Ice",
            genres = listOf("Anime", "Drama"),
        )

        assertEquals(FetchType.Episodes, initialCatalogFetchType("movie", movieMeta, includeSpecials = false))
        assertEquals(FetchType.Seasons, initialCatalogFetchType("series", tvSeriesMeta, includeSpecials = false))
        assertEquals(
            FetchType.Episodes,
            initialCatalogFetchType("series", singleSeasonTvMeta, includeSpecials = false),
        )
        assertEquals(
            FetchType.Seasons,
            initialCatalogFetchType("series", singleSeasonTvMeta, includeSpecials = true),
        )
        assertEquals(
            FetchType.Seasons,
            initialCatalogFetchType("series", singleSeasonTvWithSpecialsMeta, includeSpecials = true),
        )
        assertEquals(
            FetchType.Episodes,
            initialCatalogFetchType("series", kitsuAnimeMeta, includeSpecials = false),
        )
        assertEquals(
            FetchType.Episodes,
            initialCatalogFetchType("series", kitsuAnimeMeta, includeSpecials = true),
        )
        assertEquals(
            FetchType.Episodes,
            initialCatalogFetchType("series", typedAnimeMeta, includeSpecials = true),
        )
        assertEquals(
            FetchType.Episodes,
            initialCatalogFetchType("series", genreAnimeMeta, includeSpecials = true),
        )
    }

    @Test
    fun `multi-season series builds separate season pages and keeps specials separate`() {
        val media = MediaUrl(type = "series", metadataType = "series", baseId = "tt1196946")
        val meta = MetaDto(
            id = "tt1196946",
            type = "series",
            name = "The Mentalist",
            videos = listOf(
                VideoDto(id = "tt1196946:0:1", season = 0, episode = 1, title = "Unaired Pilot"),
                VideoDto(id = "tt1196946:2:1", season = 2, episode = 1, title = "Redemption"),
                VideoDto(id = "tt1196946:1:1", season = 1, episode = 1, title = "Pilot"),
                VideoDto(id = "tt1196946:1:2", season = 1, episode = 2, title = "Red Hair"),
            ),
        )

        val seasonsWithoutSpecials = buildSeasonList(meta, media, includeSpecials = false)
        assertEquals(listOf("Season 1", "Season 2"), seasonsWithoutSpecials.map { it.title })
        assertEquals(listOf(1.0, 2.0), seasonsWithoutSpecials.map { it.season_number })
        assertEquals(listOf(FetchType.Episodes, FetchType.Episodes), seasonsWithoutSpecials.map { it.fetch_type })
        assertEquals(
            listOf("series|series|tt1196946|s:1", "series|series|tt1196946|s:2"),
            seasonsWithoutSpecials.map { it.url },
        )

        val seasonsWithSpecials = buildSeasonList(meta, media, includeSpecials = true)
        assertEquals(listOf("Season 1", "Season 2", "Specials"), seasonsWithSpecials.map { it.title })
        assertEquals(listOf(1.0, 2.0, 0.0), seasonsWithSpecials.map { it.season_number })
        assertEquals("series|series|tt1196946|s:0", seasonsWithSpecials.last().url)

        val season2Episodes = buildEpisodeList(meta, media, includeSpecials = true, selectedSeason = 2)
        assertEquals(1, season2Episodes.size)
        assertEquals("Episode 1 - Redemption", season2Episodes.single().name)
        assertEquals("series|series|tt1196946|e:2:1|v:tt1196946:2:1", season2Episodes.single().url)

        val specialsPage = buildEpisodeList(meta, media, includeSpecials = true, selectedSeason = 0)
        assertEquals(1, specialsPage.size)
        assertEquals("Special 1 - Unaired Pilot", specialsPage.single().name)
        assertEquals("series|series|tt1196946|e:0:1|v:tt1196946:0:1", specialsPage.single().url)
    }

    @Test
    fun `one piece season page preserves absolute episode 901 and clean label`() {
        val media = MediaUrl(type = "series", metadataType = "anime", baseId = "kitsu:12")
        val meta = MetaDto(
            id = "kitsu:12",
            type = "anime",
            name = "One Piece",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:12:1", season = 1, episode = 1, title = "I'm Luffy!"),
                VideoDto(id = "kitsu:12:901", season = 21, episode = 10, title = "Charging into the Enemy's Territory!"),
            ),
        )

        val seasons = buildSeasonList(meta, media, includeSpecials = false)
        assertEquals(listOf("Season 1", "Season 21"), seasons.map { it.title })

        val season21Episodes = buildEpisodeList(meta, media, selectedSeason = 21)
        assertEquals(1, season21Episodes.size)
        val ep901 = season21Episodes.single()
        assertEquals("Episode 901 - Charging into the Enemy's Territory!", ep901.name)
        assertEquals(901F, ep901.episode_number)
        assertEquals("series|anime|kitsu:12|e:21:10|v:kitsu:12:901|a:901", ep901.url)
    }

    @Test
    fun `ramparts single-season kitsu and multi-season imdb preserve S02E01 mapping in season page`() {
        val kitsuMedia = MediaUrl(type = "series", metadataType = "anime", baseId = "kitsu:50827")
        val kitsuMeta = MetaDto(
            id = "kitsu:50827",
            type = "anime",
            name = "The Ramparts of Ice Season 2",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:50827:1", season = 1, episode = 1, title = "Episode 1"),
            ),
        )
        val kitsuSeasons = buildSeasonList(kitsuMeta, kitsuMedia)
        assertEquals(listOf("Season 2"), kitsuSeasons.map { it.title })
        assertEquals("series|anime|kitsu:50827|s:2", kitsuSeasons.single().url)

        val kitsuSeason2Episodes = buildEpisodeList(kitsuMeta, kitsuMedia, selectedSeason = 2)
        val kitsuEp = kitsuSeason2Episodes.single()
        assertEquals("Episode 1 - Episode 1", kitsuEp.name)
        assertEquals("series|anime|kitsu:50827|e:2:1|v:kitsu:50827:1", kitsuEp.url)
        val kitsuParsed = parseMediaUrl(kitsuEp.url)!!
        assertNull(kitsuParsed.absoluteEpisode)
        val expected = expectedEpisode(kitsuParsed, kitsuEp.episode_number)
        assertEquals(ExpectedEpisode(absolute = null, season = 2, episode = 1, acceptsSeasonOneAlias = true), expected)

        val imdbMedia = MediaUrl(type = "series", metadataType = "series", baseId = "tt39123061")
        val imdbMeta = MetaDto(
            id = "tt39123061",
            type = "series",
            name = "The Ramparts of Ice",
            videos = listOf(
                VideoDto(id = "tt39123061:1:1", season = 1, episode = 1, title = "S1 Ep 1"),
                VideoDto(id = "tt39123061:2:1", season = 2, episode = 1, title = "S2 Ep 1"),
            ),
        )
        val imdbSeasons = buildSeasonList(imdbMeta, imdbMedia)
        assertEquals(listOf("Season 1", "Season 2"), imdbSeasons.map { it.title })
        val imdbSeason2Episodes = buildEpisodeList(imdbMeta, imdbMedia, selectedSeason = 2)
        assertEquals(1, imdbSeason2Episodes.size)
        assertEquals("Episode 1 - S2 Ep 1", imdbSeason2Episodes.single().name)
        assertEquals("series|series|tt39123061|e:2:1|v:tt39123061:2:1", imdbSeason2Episodes.single().url)
    }

    @Test
    fun `legacy episode list without selectedSeason keeps full flat behavior`() {
        val media = MediaUrl(type = "series", metadataType = "anime", baseId = "kitsu:50827")
        val meta = MetaDto(
            id = "kitsu:50827",
            type = "anime",
            name = "The Ramparts of Ice Season 2",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:50827:1", season = 1, episode = 1, title = "Premiere"),
            ),
        )

        val flat = buildEpisodeList(meta, media, selectedSeason = null)
        assertEquals("Season 2 - Episode 1 - Premiere", flat.single().name)
    }
}
