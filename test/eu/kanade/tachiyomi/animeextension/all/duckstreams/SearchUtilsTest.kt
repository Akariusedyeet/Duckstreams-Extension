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
            1_796_169_600_000L,
            listOf(
                VideoDto(id = "empty-special", season = 0, episode = 1),
                VideoDto(id = "named-special", season = 0, episode = 2, title = "OVA"),
                VideoDto(id = "regular", season = 1, episode = 1),
            ),
        )

        assertEquals(listOf("empty-special", "named-special", "regular"), videos.map { it.id })
    }

    @Test
    fun `episode merge removes future episodes and retains aired entries`() {
        val now = 1_796_169_600_000L
        val videos = mergeEpisodeVideos(
            now,
            listOf(
                VideoDto(id = "aired", season = 1, episode = 1, released = "2026-12-01T00:00:00.000Z"),
                VideoDto(id = "unreleased", season = 1, episode = 2, released = "2026-12-31T00:00:00.000Z"),
                VideoDto(id = "no-date", season = 1, episode = 3),
            ),
        )

        assertEquals(listOf("aired", "no-date"), videos.map { it.id })
    }

    @Test
    fun `episode merge retains duplicate if any metadata source marks it aired`() {
        val now = 1_796_169_600_000L
        val videos = mergeEpisodeVideos(
            now,
            listOf(VideoDto(id = "future", season = 1, episode = 1, released = "2026-12-31T00:00:00.000Z")),
            listOf(VideoDto(id = "aired", season = 1, episode = 1, released = "2026-12-01T00:00:00.000Z")),
        )

        assertEquals(listOf("aired"), videos.map { it.id })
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
            fileIdx = 2,
            name = "1080p English",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece 1080p.mkv"),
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
    fun `language detection recognizes aliases and does not mistake subtitles for audio`() {
        val languages = detectStreamLanguages(
            listOf("[JPN] Dub • English Subs • 1080p WEB-DL"),
        )

        assertEquals(listOf("ja"), languages.map { it.code })
        assertFalse(preferredLanguageMatches(languages, "en"))
        assertEquals("Japanese", languageLabel(languages, emptyList()))
        assertTrue(detectStreamLanguages(listOf("Hi10P release • it looks good")).isEmpty())
    }

    @Test
    fun `language detection labels dual language and regional preference tags`() {
        val texts = listOf("Dual Audio [ENG+JPN]")
        val languages = detectStreamLanguages(texts)

        assertEquals(listOf("en", "ja"), languages.map { it.code })
        assertTrue(preferredLanguageMatches(languages, "en-US"))
        assertEquals("English / Japanese • Dual audio", languageLabel(languages, texts))
    }
}
