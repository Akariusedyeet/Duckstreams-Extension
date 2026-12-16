package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.AddonResource
import eu.kanade.tachiyomi.animesource.model.Track
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleUtilsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `subtitle request ids add IMDb series coordinates for anime metadata ids`() {
        val media = MediaUrl(
            type = "series",
            metadataType = "anime",
            baseId = "kitsu:48363",
            season = 3,
            episode = 12,
            videoId = "kitsu:48363:12",
        )

        assertEquals(
            listOf("kitsu:48363:12", "tt12343534:3:12"),
            subtitleRequestIds(media, "tt12343534"),
        )
        assertEquals(
            listOf("tt12343534:3:12"),
            subtitleRequestIds(MediaUrl("series", "series", "tt12343534", 3, 12), "TT12343534"),
        )
    }

    @Test
    fun `subtitle request ids add absolute season one fallback for long running anime`() {
        val onePiece = MediaUrl(
            type = "series",
            metadataType = "anime",
            baseId = "kitsu:12",
            season = 21,
            episode = 126,
            videoId = "kitsu:12:1017",
        )
        val naruto = MediaUrl(
            type = "series",
            metadataType = "anime",
            baseId = "mal:20",
            season = 5,
            episode = 41,
            videoId = "kitsu:11:220",
        )

        assertEquals(
            listOf("kitsu:12:1017", "tt0388629:21:126", "tt0388629:1:1017"),
            subtitleRequestIds(onePiece, "tt0388629"),
        )
        assertEquals(
            listOf("kitsu:11:220", "tt0409591:5:41", "tt0409591:1:220"),
            subtitleRequestIds(naruto, "tt0409591"),
        )
        assertEquals(1017, absoluteAnimeEpisode(onePiece))
        assertEquals("tt0388629:1:1017", subtitleRequestIds(onePiece, "tt0388629").last())
        assertEquals(null, absoluteAnimeEpisode(onePiece.copy(videoId = "kitsu:45857:1", episode = 1)))
    }

    @Test
    fun `subtitle request ids add plain IMDb ids for movies`() {
        val media = MediaUrl("movie", "anime.movie", "kitsu:123")

        assertEquals(
            listOf("kitsu:123", "tt1375666"),
            subtitleRequestIds(media, "tt1375666"),
        )
        assertEquals(listOf("kitsu:123"), subtitleRequestIds(media, null))
    }

    @Test
    fun `OpenSubtitles addon only accepts IMDb requests`() {
        val manifest = openSubtitlesV3Addon.manifest

        assertTrue(manifest.supports(AddonResource.SUBTITLES, "series", "tt12343534:3:12"))
        assertTrue(manifest.supports(AddonResource.SUBTITLES, "movie", "tt1375666"))
        assertFalse(manifest.supports(AddonResource.SUBTITLES, "series", "kitsu:42765:3:12"))
        assertFalse(manifest.supports(AddonResource.SUBTITLES, "anime", "tt12343534:3:12"))
    }

    @Test
    fun `subtitle response parser accepts alternate fields and relative URLs`() {
        val result = json.decodeFromString<SubtitleResultDto>(
            """
            {
              "subtitles": [
                {"id": 1, "url": "https://subs.example/fr.srt", "lang": "fre", "subtitleFileName": "x"},
                {"url": "srt/en.srt", "language": "eng"},
                {"url": "javascript:alert(1)", "lang": "eng"},
                {"url": "https://subs.example/en.srt", "lang": "eng"}
              ]
            }
            """.trimIndent(),
        )
        val endpoint = "https://addon.example/subtitles/series/tt1:1:1.json".toHttpUrl()

        val tracks = subtitleTracks(result, endpoint)

        assertEquals(
            listOf(
                Track("https://subs.example/fr.srt", "fre"),
                Track("https://addon.example/subtitles/series/srt/en.srt", "eng"),
                Track("https://subs.example/en.srt", "eng"),
            ),
            tracks,
        )
    }

    @Test
    fun `subtitle response parser tolerates null subtitles and missing language`() {
        assertEquals(
            emptyList<Track>(),
            subtitleTracks(
                json.decodeFromString<SubtitleResultDto>("""{"subtitles":null}"""),
                "https://addon.example".toHttpUrl(),
            ),
        )
        assertEquals(
            listOf(Track("https://subs.example/file.srt", "Unknown")),
            subtitleTracks(
                json.decodeFromString<SubtitleResultDto>(
                    """{"subtitles":[{"url":"https://subs.example/file.srt"}]}""",
                ),
                "https://addon.example".toHttpUrl(),
            ),
        )
    }

    @Test
    fun `subtitle tracks are deduplicated and preferred language is sorted first`() {
        val tracks = listOf(
            Track("https://subs.example/fr.srt", "fre"),
            Track("https://subs.example/en.srt", "eng"),
            Track("https://subs.example/en.srt", "ENG"),
            Track("https://subs.example/ja.srt", "jpn"),
        )

        val finalized = finalizeSubtitleTracks(tracks, "en")

        assertEquals(
            listOf(
                Track("https://subs.example/en.srt", "eng"),
                Track("https://subs.example/fr.srt", "fre"),
                Track("https://subs.example/ja.srt", "jpn"),
            ),
            finalized,
        )
    }

    @Test
    fun `metadata parser reads snake case and camel case IMDb ids`() {
        val snake = json.decodeFromString<MetaDto>(
            """{"id":"kitsu:42765","imdb_id":"tt12343534","type":"series","name":"JUJUTSU KAISEN"}""",
        )
        val camel = json.decodeFromString<MetaDto>(
            """{"id":"kitsu:1","imdbId":"tt7654321","type":"movie","name":"Example"}""",
        )

        assertEquals("tt12343534", snake.resolvedImdbId)
        assertEquals("tt7654321", camel.resolvedImdbId)
        assertEquals("tt12343534", normalizeImdbId("TT12343534"))
        assertEquals(null, normalizeImdbId("kitsu:42765"))
    }
}
