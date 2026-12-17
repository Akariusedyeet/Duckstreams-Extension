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

        val secondSeason = MediaUrl(
            type = "series",
            metadataType = "anime",
            baseId = "kitsu:46231",
            season = 2,
            episode = 1,
            videoId = "kitsu:48671:1",
        )
        assertEquals(null, absoluteAnimeEpisode(secondSeason))
        // A host display offset must not be promoted to an absolute provider coordinate.
        assertEquals(null, absoluteAnimeEpisode(secondSeason, 13F))
        assertEquals(
            listOf("kitsu:48671:1", "tt21209876:2:1"),
            subtitleRequestIds(secondSeason, "tt21209876", 13F),
        )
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
    fun `stream response parser keeps attached release subtitles and release extras`() {
        val stream = json.decodeFromString<StreamDto>(
            """
            {
              "infoHash": "0123456789abcdef0123456789abcdef01234567",
              "behaviorHints": {
                "filename": "[SubsPlease] One Piece - 1025 (1080p) [ABCD1234].mkv",
                "videoHash": "0123456789abcdef",
                "videoSize": 123456789
              },
              "subtitles": [
                {"id": "1", "url": "https://subs.example/en.ass", "lang": "eng", "subtitleFileName": "en.ass"},
                {"url": "subs/ja.srt", "label": "Japanese"}
              ]
            }
            """.trimIndent(),
        )
        val base = subtitleBaseDirectory("https://addon.example/stremio/config".toHttpUrl())

        assertEquals(
            listOf(
                Track("https://subs.example/en.ass", "eng"),
                Track("https://addon.example/stremio/config/subs/ja.srt", "Japanese"),
            ),
            subtitleTracks(stream.subtitles, base),
        )
        assertEquals(
            ReleaseSubtitleExtras(
                filename = "[SubsPlease] One Piece - 1025 (1080p) [ABCD1234].mkv",
                videoHash = "0123456789abcdef",
                videoSize = 123456789L,
            ),
            stream.releaseSubtitleExtras(),
        )
    }

    @Test
    fun `release subtitle extras fall back to stream data and skip season packs`() {
        val torrentStream = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            behaviorHints = StreamDto.BehaviorHintDto(videoSize = 987654321L),
            streamData = StreamDto.StreamDataDto(
                filename = "[SubsPlease] One Piece - 1025 (1080p).mkv",
                torrent = StreamDto.StreamDataDto.TorrentDto(title = "One Piece - 1025.torrent"),
            ),
        )
        val packStream = torrentStream.copy(
            streamData = torrentStream.streamData?.copy(
                filename = null,
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )

        assertEquals(
            ReleaseSubtitleExtras(
                filename = "[SubsPlease] One Piece - 1025 (1080p).mkv",
                videoSize = 987654321L,
            ),
            torrentStream.releaseSubtitleExtras(),
        )
        assertEquals(
            ReleaseSubtitleExtras(videoSize = 987654321L),
            packStream.releaseSubtitleExtras(),
        )
    }

    @Test
    fun `subtitle request URL includes encoded release extras when available`() {
        val base = "https://addon.example/stremio/config".toHttpUrl()
        val extras = ReleaseSubtitleExtras(
            filename = "[SubsPlease] One Piece - 1025 (1080p) [ABCD1234].mkv",
            videoHash = "abc123",
            videoSize = 123456789L,
        )

        assertEquals(
            "https://addon.example/stremio/config/subtitles/series/kitsu:12:1025" +
                "/filename=%5BSubsPlease%5D%20One%20Piece%20-%201025%20%281080p%29%20%5BABCD1234%5D.mkv" +
                "&videoHash=abc123&videoSize=123456789.json",
            subtitleRequestUrl(base, "series", "kitsu:12:1025", extras).toString(),
        )
        assertEquals(
            "https://addon.example/stremio/config/subtitles/series/kitsu:12:1025.json",
            subtitleRequestUrl(base, "series", "kitsu:12:1025").toString(),
        )
        assertEquals(
            "https://addon.example/stremio/config/subtitles/movie/tt1375666/filename=Inception%202010.mkv.json",
            subtitleRequestUrl(
                base,
                "movie",
                "tt1375666",
                ReleaseSubtitleExtras(filename = "  Inception 2010.mkv  ", videoSize = 0),
            ).toString(),
        )
    }

    @Test
    fun `per stream subtitles merge before shared fallback and dedupe by URL`() {
        val attached = Track("https://subs.example/en.ass", "eng")
        val streamSpecific = listOf(
            attached,
            Track("https://subs.example/ja.ass", "jpn"),
        )
        val shared = listOf(
            Track("https://subs.example/en.ass", "ENG"),
            Track("https://subs.example/es.srt", "spa"),
            Track("https://subs.example/fr.srt", "fre"),
        )

        assertEquals(
            listOf(
                attached,
                Track("https://subs.example/ja.ass", "jpn"),
                Track("https://subs.example/es.srt", "spa"),
                Track("https://subs.example/fr.srt", "fre"),
            ),
            mergeSubtitleTracks(streamSpecific, shared, "en"),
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
