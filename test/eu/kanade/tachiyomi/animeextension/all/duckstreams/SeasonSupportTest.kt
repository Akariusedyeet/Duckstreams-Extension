package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.FetchType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeasonSupportTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `buildSeasonNumbers returns sorted regular seasons and optional specials`() {
        val meta = MetaDto(
            id = "tt1655610",
            type = "series",
            name = "Baka and Test: Summon the Beasts",
            genres = listOf("Anime", "Comedy"),
            videos = listOf(
                VideoDto(id = "tt1655610:0:1", title = "Christmas Special", season = 0, episode = 1),
                VideoDto(id = "tt1655610:2:1", title = "S2 Ep 1", season = 2, episode = 1),
                VideoDto(id = "tt1655610:1:1", title = "S1 Ep 1", season = 1, episode = 1),
                VideoDto(id = "tt1655610:1:2", title = "S1 Ep 2", season = 1, episode = 2),
            ),
        )

        assertEquals(listOf(1, 2), buildSeasonNumbers(meta, includeSpecials = false))
        assertEquals(listOf(1, 2, 0), buildSeasonNumbers(meta, includeSpecials = true))
    }

    @Test
    fun `buildSeasonNumbers remaps single-season titled entries`() {
        val meta = MetaDto(
            id = "kitsu:5367",
            type = "series",
            name = "Baka & Test - Summon the Beasts Season 2",
            videos = listOf(
                VideoDto(id = "kitsu:5367:1", title = "Episode 1", season = 1, episode = 1),
                VideoDto(id = "kitsu:5367:2", title = "Episode 2", season = 1, episode = 2),
            ),
        )

        assertEquals(listOf(2), buildSeasonNumbers(meta, includeSpecials = false))
    }

    @Test
    fun `buildEpisodeList filters to selectedSeason and uses season-local episode numbers`() {
        val meta = MetaDto(
            id = "tt1655610",
            type = "series",
            name = "Baka and Test: Summon the Beasts",
            genres = listOf("Anime", "Comedy"),
            videos = listOf(
                VideoDto(id = "tt1655610:0:1", title = "Christmas Special", season = 0, episode = 1),
                VideoDto(id = "tt1655610:1:1", title = "Idiots, Classes and a Summoning War", season = 1, episode = 1),
                VideoDto(id = "tt1655610:2:1", title = "Me, Everyone, and Swimming in the Ocean!", season = 2, episode = 1),
                VideoDto(id = "tt1655610:2:2", title = "Me, Yukata, and Festivities!", season = 2, episode = 2),
            ),
        )
        val media = MediaUrl("series", "series", "tt1655610", season = 2)

        val s2Episodes = buildEpisodeList(meta, media, includeSpecials = false, selectedSeason = 2)
        assertEquals(2, s2Episodes.size)
        assertEquals(1f, s2Episodes[0].episode_number)
        assertEquals("Me, Everyone, and Swimming in the Ocean!", s2Episodes[0].name)
        assertTrue(s2Episodes[0].url.contains("|e:2:1|v:tt1655610:2:1"))
        assertEquals(2f, s2Episodes[1].episode_number)
        assertTrue(s2Episodes[1].url.contains("|e:2:2|v:tt1655610:2:2"))

        val specials = buildEpisodeList(meta, media.copy(season = 0), includeSpecials = true, selectedSeason = 0)
        assertEquals(1, specials.size)
        assertEquals(1f, specials[0].episode_number)
        assertTrue(specials[0].url.contains("|e:0:1|v:tt1655610:0:1"))
    }

    @Test
    fun `defaultFetchTypeForMediaType uses Seasons for series and Episodes for movies or seasons`() {
        val raw = """
            {
              "id": "tt1655610",
              "type": "series",
              "name": "Baka and Test",
              "app_extras": {
                "seasonPosters": {
                  "1": "https://example.com/s1.jpg",
                  "2": "https://example.com/s2.jpg"
                }
              }
            }
        """.trimIndent()

        val seriesMeta = json.decodeFromString<MetaDto>(raw)
        assertEquals(FetchType.Seasons, defaultFetchTypeForMediaType(seriesMeta.type))
        assertEquals(FetchType.Episodes, defaultFetchTypeForMediaType(seriesMeta.type, hasSeason = true))
        assertEquals("https://example.com/s2.jpg", seriesMeta.appExtras?.seasonPosters?.get("2"))

        val movieMeta = MetaDto(id = "tt0133093", type = "movie", name = "The Matrix")
        assertEquals(FetchType.Episodes, defaultFetchTypeForMediaType(movieMeta.type))
        assertEquals(FetchType.Seasons, defaultFetchTypeForMediaType("anime.series"))
    }

    @Test
    fun `resolvedAuthor and resolvedStatus handle writer, networks, and Ended or Continuing`() {
        val endedWithWriter = MetaDto(
            id = "tt9522300",
            type = "series",
            name = "Kaguya-sama: Love Is War",
            director = emptyList(),
            writer = listOf("Aka Akasaka"),
            networks = listOf("Tokyo MX"),
            status = "Ended",
            releaseInfo = "2019-2022",
        )
        assertEquals("Aka Akasaka", endedWithWriter.resolvedAuthor())
        assertEquals(eu.kanade.tachiyomi.animesource.model.SAnime.COMPLETED, endedWithWriter.resolvedStatus())

        val ongoingWithNetwork = MetaDto(
            id = "tt1234567",
            type = "series",
            name = "Ongoing Show",
            networks = listOf("TV Tokyo"),
            status = "Continuing",
            releaseInfo = "2024-",
        )
        assertEquals("TV Tokyo", ongoingWithNetwork.resolvedAuthor())
        assertEquals(eu.kanade.tachiyomi.animesource.model.SAnime.ONGOING, ongoingWithNetwork.resolvedStatus())
    }

    @Test
    fun `buildEpisodeList with groupBySeason sets scanlator and season-local numbers for Dartotsu`() {
        val meta = MetaDto(
            id = "tt9522300",
            type = "series",
            name = "Kaguya-sama: Love Is War",
            genres = listOf("Anime", "Comedy"),
            videos = listOf(
                VideoDto(id = "tt9522300:0:1", title = "OVA", season = 0, episode = 1),
                VideoDto(id = "tt9522300:1:1", title = "S1E1", season = 1, episode = 1),
                VideoDto(id = "tt9522300:1:2", title = "S1E2", season = 1, episode = 2),
                VideoDto(id = "tt9522300:2:1", title = "S2E1", season = 2, episode = 1),
                VideoDto(id = "tt9522300:2:2", title = "S2E2", season = 2, episode = 2),
            ),
        )
        val media = MediaUrl("series", "series", "tt9522300")

        val grouped = buildEpisodeList(meta, media, includeSpecials = true, groupBySeason = true)
        assertEquals(5, grouped.size)
        assertEquals(listOf("Season 1", "Season 1", "Season 2", "Season 2", "Specials"), grouped.map { it.scanlator })
        assertEquals(listOf(1f, 2f, 1f, 2f, 1f), grouped.map { it.episode_number })
        assertTrue(grouped[2].url.contains("|e:2:1|v:tt9522300:2:1"))
        assertTrue(grouped[4].url.contains("|e:0:1|v:tt9522300:0:1"))
    }

    @Test
    fun `selectDeduplicatedSearchIndices collapses same tmdbId preferring unified series id`() {
        val entries = listOf(
            MediaUrl("series", "anime.series", "kitsu:41373") to "83121",
            MediaUrl("series", "anime.series", "kitsu:42632") to "83121",
            MediaUrl("series", "series", "tt9522300") to "83121",
            MediaUrl("series", "series", "tvdb:403435") to "127164",
            MediaUrl("series", "anime.series", "kitsu:45542") to null,
        )

        val kept = selectDeduplicatedSearchIndices(entries)
        assertEquals(listOf(2, 3, 4), kept)
    }
}
