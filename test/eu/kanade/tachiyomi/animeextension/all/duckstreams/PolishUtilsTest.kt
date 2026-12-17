package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.CatalogDto
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.Track
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolishUtilsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `ttl cache expires entries and evicts least recently used`() {
        var now = 1_000L
        val cache = TtlCache<String, Int>(ttlMillis = 100, maxEntries = 2, clock = { now })

        cache.put("a", 1)
        cache.put("b", 2)
        assertEquals(1, cache.get("a"))
        cache.put("c", 3)
        assertNull(cache.get("b"))
        assertEquals(1, cache.get("a"))

        now = 1_101L
        assertNull(cache.get("a"))
        assertNull(cache.get("c"))
    }

    @Test
    fun `catalog pagination URLs include skip only on later pages`() {
        val base = "https://meta.example/stremio/config".toHttpUrl()

        assertEquals(
            "https://meta.example/stremio/config/catalog/series/top/skip=40.json",
            catalogRequestUrl(base, "series", "top", null, skip = 40).toString(),
        )
        assertEquals(
            "https://meta.example/stremio/config/catalog/series/top/search=The%20Boys&skip=40.json",
            catalogRequestUrl(base, "series", "top", "The Boys", skip = 40).toString(),
        )
    }

    @Test
    fun `catalog filters parse host controls and match metadata`() {
        val filters = parseCatalogFilters(
            AnimeFilterList(
                CatalogTypeFilter().apply { state = 1 },
                CatalogGenreFilter().apply { state = "Action, Sci-Fi" },
                CatalogYearFilter().apply { state = "2020-2024" },
                CatalogNameFilter().apply { state = "top" },
            ),
        )

        assertEquals("series", filters.type)
        assertEquals(listOf("action", "sci-fi"), filters.genres)
        assertEquals(2020..2024, filters.yearRange)
        assertEquals("top", filters.catalogQuery)

        val catalog = CatalogDto(id = "top", type = "series", name = "Top Series")
        assertTrue(filters.matchesCatalog(catalog))
        assertFalse(filters.matchesCatalog(catalog.copy(id = "other", name = "Other")))
        assertTrue(
            filters.matchesMeta(
                MetaDto(type = "series", genres = listOf("Action", "Sci-Fi"), releaseInfo = "2020-2024"),
                catalog,
            ),
        )
        assertFalse(
            filters.matchesMeta(
                MetaDto(type = "series", genres = listOf("Action"), releaseInfo = "2019"),
                catalog,
            ),
        )
        assertFalse(
            filters.matchesMeta(
                MetaDto(type = "series", genres = listOf("Comedy"), releaseInfo = "2022"),
                catalog,
            ),
        )
        assertEquals(2024..2024, parseYearRange("2024"))
        assertEquals(2020..9999, parseYearRange("2020-"))
        assertNull(parseYearRange("soon"))
    }

    @Test
    fun `stream metric helpers parse sizes bitrates durations and resolutions`() {
        assertEquals(150.0, parseDurationSeconds("2:30")!!, 0.001)
        assertEquals(3_723.0, parseDurationSeconds("1:02:03")!!, 0.001)
        assertNull(parseDurationSeconds("not a duration"))
        assertEquals("2160p", detectResolutionLabel("4K UHD 1080p"))
        assertEquals("1080p FHD", displayQuality("1080p"))
        assertEquals(1_500_000_000L, parseSizeBytes("Size 1.5 GB"))
        assertEquals(1_610_612_736L, parseSizeBytes("Size 1.5 GiB"))
        assertEquals(123_456L, parseSizeBytes("no size", 123_456L))
        assertEquals(0.85, parseBitrateMbps("850 kbps")!!, 0.001)
        assertEquals(8.5, parseBitrateMbps("8.5 Mbps")!!, 0.001)
        assertEquals("8.5 Mbps", formatBitrateMbps(8.5))
        assertEquals("1.5 GB", formatReadableSize(1_500_000_000L))
        assertEquals("2.00 TB", formatReadableSize(2_000_000_000_000L))
    }

    @Test
    fun `subtitle flags labels language codes and availability hint`() {
        val result = json.decodeFromString<SubtitleResultDto>(
            """
            {
              "subtitles": [
                {"url": "https://subs.example/en.srt", "label": "English", "forced": true, "hearingImpaired": true},
                {"url": "https://subs.example/ja.srt", "lang": "jpn"},
                {"url": "https://subs.example/fr.srt", "lang": "fre"},
                {"url": "https://subs.example/de.srt", "lang": "ger"}
              ]
            }
            """.trimIndent(),
        )
        val tracks = subtitleTracks(result, "https://addon.example/subtitles/series/x.json".toHttpUrl())

        assertEquals("English [Forced, SDH]", tracks.first().lang)
        assertEquals("en", languageCode(tracks.first().lang))
        assertEquals(
            "◌ 4 subs · JA/EN/FR",
            subtitleAvailabilityLabel(tracks, "ja", emoji = false),
        )
        assertEquals(
            "💬 1 sub · EN",
            subtitleAvailabilityLabel(listOf(Track("https://subs.example/en.srt", "eng")), "en", emoji = true),
        )
        assertNull(subtitleAvailabilityLabel(emptyList(), "en", emoji = false))
    }

    @Test
    fun `subtitle dedupe treats regional language tags as the same language`() {
        val tracks = listOf(
            Track("https://subs.example/en.srt/", "English"),
            Track("https://subs.example/en.srt", "en-US"),
            Track("https://subs.example/en.srt", "eng"),
            Track("https://subs.example/fr.srt", "fre"),
        )

        assertEquals(
            listOf(
                Track("https://subs.example/en.srt/", "English"),
                Track("https://subs.example/fr.srt", "fre"),
            ),
            finalizeSubtitleTracks(tracks, "en"),
        )
    }

    @Test
    fun `release subtitle extras reject pack filenames but keep hash hints`() {
        assertTrue(isPackReleaseFilename("[Group] Show S01 Complete (1080p).mkv"))
        assertTrue(isPackReleaseFilename("[Group] Show S01E01-E12.mkv"))
        assertTrue(isPackReleaseFilename("Overgeared 01-10"))
        assertFalse(isPackReleaseFilename("[Group] Show S01E01 (1080p).mkv"))
        assertFalse(isPackReleaseFilename("One Piece - 1025 (1080p).mkv"))

        val pack = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "[Group] Show S01 Complete (1080p).mkv",
                videoHash = "abc123",
            ),
            streamData = StreamDto.StreamDataDto(
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )
        val extras = pack.releaseSubtitleExtras()
        assertEquals(ReleaseSubtitleExtras(videoHash = "abc123"), extras)
    }

    @Test
    fun `anime specials are opt-in and listed after regular episodes`() {
        val meta = MetaDto(
            id = "kitsu:1",
            type = "series",
            genres = listOf("Anime"),
            videos = listOf(
                VideoDto(id = "kitsu:1:1", season = 1, episode = 1, title = "Episode 1 - Start"),
                VideoDto(id = "kitsu:1:2", season = 1, episode = 2, title = "Episode 2 - Next"),
                VideoDto(id = "kitsu:1:100", season = 0, episode = 1, title = "OVA"),
            ),
        )
        val media = MediaUrl("series", "anime", "kitsu:1")

        val defaultEpisodes = buildEpisodeList(meta, media)
        val withSpecials = buildEpisodeList(meta, media, includeSpecials = true)

        assertEquals(
            listOf(
                "Season 1 - Episode 1 - Start",
                "Season 1 - Episode 2 - Next",
            ),
            defaultEpisodes.map { it.name },
        )
        assertEquals(
            listOf(
                "Season 1 - Episode 1 - Start",
                "Season 1 - Episode 2 - Next",
                "Special 1 - OVA",
            ),
            withSpecials.map { it.name },
        )
        assertEquals(listOf(1F, 2F, 3F), withSpecials.map { it.episode_number })
        assertTrue(withSpecials.last().url.contains("e:0:1|v:kitsu:1:100"))
    }

    @Test
    fun `split cour anime seasons use continuous numbering and release dates`() {
        val videos = (1..12).map { episode ->
            VideoDto(
                id = "kitsu:1:$episode",
                season = 1,
                episode = episode,
                title = "Episode $episode - Cour One",
                released = "2024-01-01T00:00:00.000Z",
            )
        } + (1..12).map { episode ->
            VideoDto(
                id = "kitsu:2:$episode",
                season = 2,
                episode = episode,
                title = "Episode $episode - Cour Two",
                released = "2024-04-01T00:00:00.000Z",
            )
        }
        val meta = MetaDto(id = "kitsu:1", type = "series", genres = listOf("Anime"), videos = videos)
        val episodes = buildEpisodeList(meta, MediaUrl("series", "anime", "kitsu:1"))

        assertEquals((1..24).map { it.toFloat() }, episodes.map { it.episode_number })
        assertTrue(episodes[12].url.contains("e:2:1|v:kitsu:2:1"))
        val expectedDate = parseReleaseDateMillis("2024-04-01T00:00:00.000Z")
        assertTrue(expectedDate != null && expectedDate > 0)
        assertEquals(expectedDate, episodes[12].date_upload)
        assertTrue(episodes.first().date_upload < episodes[12].date_upload)
    }
}
