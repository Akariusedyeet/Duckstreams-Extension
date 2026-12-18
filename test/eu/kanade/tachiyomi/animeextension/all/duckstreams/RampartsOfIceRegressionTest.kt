package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RampartsOfIceRegressionTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val s2Meta = MetaDto(
        id = "kitsu:50827",
        imdbId = "tt39123061",
        type = "series",
        name = "The Ramparts of Ice",
        genres = listOf("Drama", "Comedy", "Animation", "Anime", "Romance"),
        videos = buildList {
            for (episode in 1..14) {
                add(
                    VideoDto(
                        id = "kitsu:50465:$episode",
                        season = 1,
                        episode = episode,
                        title = if (episode == 1) "Lines and Walls" else "Season 1 Episode $episode",
                        available = true,
                    ),
                )
            }
            for (episode in 1..13) {
                add(
                    VideoDto(
                        id = "kitsu:50827:$episode",
                        season = 2,
                        episode = episode,
                        title = when (episode) {
                            1 -> "Clouds and Rain"
                            2 -> "Stop and Go"
                            else -> "Episode $episode"
                        },
                        available = episode != 13,
                        released = if (episode == 13) "2026-12-24T14:45:00.000Z" else "2026-10-01T14:45:00.000Z",
                    ),
                )
            }
        },
    )

    private val s2Media = MediaUrl("series", "anime.series", "kitsu:50827")

    private fun candidate(
        stream: StreamDto,
        expected: ExpectedEpisode,
    ): StreamCandidate {
        val isTorrent = stream.infoHash != null
        val status = stream.episodeMatchStatus(expected)
        return StreamCandidate(
            video = Video(videoUrl = stream.url ?: "magnet:?xt=urn:btih:${stream.infoHash}", videoTitle = "Video"),
            infoHash = stream.infoHash,
            resolution = 1080,
            bitrateMbps = null,
            sizeBytes = null,
            isTorrent = isTorrent,
            episodeMatch = status == EpisodeMatchStatus.MATCH,
            httpEpisodeAccepted = stream.acceptsAsHttpEpisode(expected, isMovie = false),
            episodeMismatch = status == EpisodeMatchStatus.MISMATCH,
            fileIdx = null,
            languageKey = "en",
            attachedSubtitleTracks = emptyList(),
            releaseExtras = null,
        )
    }

    @Test
    fun `Ramparts S2 metadata identity is kitsu 50827 and rejects unrelated ids`() {
        assertEquals(null, mediaIdentityMismatch(s2Media, s2Meta))
        assertTrue(s2Meta.matchesDiscoveryTitle("The Ramparts of Ice"))
        assertTrue(metadataIdMatches(s2Media, s2Meta))
        assertEquals(s2Meta, verifiedMetaOrThrow(s2Media, s2Meta))

        val seasonOneEntry = s2Meta.copy(id = "kitsu:50465")
        val mismatch = mediaIdentityMismatch(s2Media, seasonOneEntry)
        assertNotNull(mismatch)
        assertTrue(mismatch.orEmpty().contains("kitsu:50465"))
    }

    @Test
    fun `Ramparts S2E1 is identified as season 2 episode 1 with provider id kitsu 50827 1`() {
        val episodes = buildEpisodeList(s2Meta, s2Media)
        val s2e1 = episodes.single { it.url.endsWith("|v:kitsu:50827:1") }

        assertEquals("Season 2 - Episode 15 - Clouds and Rain", s2e1.name)
        assertEquals(15F, s2e1.episode_number)
        assertTrue(s2e1.url.contains("|e:2:1|v:kitsu:50827:1"))

        val resolved = parseMediaUrl(s2e1.url)!!
        assertEquals("kitsu:50827", resolved.baseId)
        assertEquals(2, resolved.season)
        assertEquals(1, resolved.episode)
        assertEquals("kitsu:50827:1", resolved.videoId)
        assertEquals("kitsu:50827:1", resolved.streamId)
        assertNull(resolved.absoluteEpisode)

        val firstSeason = episodes.single { it.url.endsWith("|v:kitsu:50465:1") }
        assertTrue(firstSeason.url.contains("|e:1:1|v:kitsu:50465:1"))
        assertEquals(1F, firstSeason.episode_number)
        assertEquals("Season 1 - Episode 1 - Lines and Walls", firstSeason.name)
    }

    @Test
    fun `Ramparts S2E1 provider coordinates never promote display episode 15 to absolute`() {
        val s2e1 = parseMediaUrl(
            buildEpisodeList(s2Meta, s2Media).single { it.url.endsWith("|v:kitsu:50827:1") }.url,
        )!!
        val expected = expectedEpisode(s2e1, 15F)

        assertEquals(ExpectedEpisode(null, 2, 1, acceptsSeasonOneAlias = true), expected)
        assertEquals("series|anime.series|kitsu:50827|e:2:1|v:kitsu:50827:1", s2e1.let(::mediaUrl))
        assertNotEquals(
            streamCacheKey("https://addon.example", s2e1),
            streamCacheKey(
                "https://addon.example",
                MediaUrl(
                    type = "series",
                    metadataType = "anime.series",
                    baseId = "kitsu:50465",
                    season = 1,
                    episode = 1,
                    videoId = "kitsu:50465:1",
                ),
            ),
        )
        assertNotEquals(
            streamCacheKey("https://addon.example", s2e1),
            streamCacheKey(
                "https://addon.example",
                s2e1.copy(season = 2, episode = 2, videoId = "kitsu:50827:2"),
            ),
        )
    }

    @Test
    fun `Ramparts S2E1 matching S02E01 stream is accepted`() {
        val expected = ExpectedEpisode(null, 2, 1)
        val http = StreamDto(
            url = "https://cdn.example/ramparts-s02e01.m3u8",
            name = "1080p | WEB-DL",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E01.1080p.NF.WEB-DL.DUAL.AAC2.0.H.264-VARYG.mkv",
            ),
        )
        val torrent = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            name = "[Judas] Koori no Jouheki (The Ramparts of Ice) - S02E01",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "Koori.no.Jouheki.S02E01.1080p.HEVC.x265.10bit.mkv",
            ),
        )

        assertEquals(EpisodeMatchStatus.MATCH, http.episodeMatchStatus(expected))
        assertTrue(http.matchesExpectedEpisode(expected))
        assertTrue(http.acceptsAsHttpEpisode(expected, isMovie = false))
        assertEquals(EpisodeMatchStatus.MATCH, torrent.episodeMatchStatus(expected))
        assertTrue(torrent.matchesExpectedEpisode(expected))
        assertTrue(filenameMatchesEpisode("The Ramparts of Ice Season 2 Episode 1.mkv", expected))
    }

    @Test
    fun `Ramparts S2E1 wrong episode and unverified absolute labels are rejected`() {
        val expected = ExpectedEpisode(null, 2, 1)
        val wrongSeasonTwo = StreamDto(
            url = "https://cdn.example/ramparts-s02e02.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S02E02.1080p.mkv"),
        )
        val wrongSeasonOne = StreamDto(
            url = "https://cdn.example/ramparts-s01e01.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S01E01.1080p.mkv"),
        )
        val absoluteOnly = StreamDto(
            url = "https://cdn.example/ramparts-15.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "Koori no Jouheki - 15 [1080p].mkv"),
        )
        val unconfirmed = StreamDto(
            url = "https://cdn.example/ramparts-stream.m3u8",
            name = "1080p English",
        )

        assertEquals(EpisodeMatchStatus.MISMATCH, wrongSeasonTwo.episodeMatchStatus(expected))
        assertFalse(wrongSeasonTwo.acceptsAsHttpEpisode(expected, isMovie = false))
        assertEquals(EpisodeMatchStatus.MISMATCH, wrongSeasonOne.episodeMatchStatus(expected))
        assertFalse(wrongSeasonOne.acceptsAsHttpEpisode(expected, isMovie = false))
        assertFalse(filenameMatchesEpisode("Koori no Jouheki - 15 [1080p].mkv", expected))
        assertFalse(absoluteOnly.matchesExpectedEpisode(expected))
        assertFalse(absoluteOnly.acceptsAsHttpEpisode(expected, isMovie = false))
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, unconfirmed.episodeMatchStatus(expected))
        assertFalse(unconfirmed.matchesExpectedEpisode(expected))
        // 16.17 HTTP fallback accepts unlabelled non-pack HTTP streams when no mismatch exists.
        assertTrue(unconfirmed.acceptsAsHttpEpisode(expected, isMovie = false))

        val matching = StreamDto(
            url = "https://cdn.example/ramparts-s02e01.m3u8",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv"),
        )
        val matchingTorrent = StreamDto(
            infoHash = "89abcdef0123456789abcdef0123456789abcdef",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv"),
        )
        val wrongTorrent = StreamDto(
            infoHash = "abcdef0123456789abcdef0123456789abcdef01",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S01E01.1080p.mkv"),
        )
        val filtered = filterStreamCandidates(
            candidates = listOf(
                candidate(wrongSeasonTwo, expected),
                candidate(absoluteOnly, expected),
                candidate(unconfirmed, expected),
                candidate(matching, expected),
                candidate(wrongTorrent, expected),
                candidate(matchingTorrent, expected),
            ),
            options = StreamFilterOptions(
                includeHttpStreams = true,
                minResolution = 0,
                showUnverifiedTorrents = true,
                isMovie = false,
            ),
        )

        assertEquals(3, filtered.candidates.size)
        assertTrue(filtered.candidates.any { it.video.videoUrl == matching.url })
        assertTrue(filtered.candidates.any { it.video.videoUrl == unconfirmed.url })
        assertTrue(filtered.candidates.any { it.infoHash == matchingTorrent.infoHash })
        assertEquals(2, filtered.stats.httpExplicitMismatchDropped)
        assertEquals(0, filtered.stats.httpUnconfirmedDropped)
        assertEquals(1, filtered.stats.p2pExplicitMismatchDropped)
    }

    @Test
    fun `Ramparts S2E1 missing metadata fails explicitly instead of mapping by title`() {
        var missing: IllegalStateException? = null
        try {
            verifiedMetaOrThrow(s2Media, null)
        } catch (e: IllegalStateException) {
            missing = e
        }
        assertNotNull(missing)
        assertTrue(missing!!.message.orEmpty().contains("Unable to verify metadata identity"))
        assertTrue(missing.message.orEmpty().contains("kitsu:50827"))

        val blankMeta = s2Meta.copy(id = "")
        assertTrue(mediaIdentityMismatch(s2Media, blankMeta).orEmpty().contains("metadata id blank"))
        val emptyVideos = s2Meta.copy(videos = emptyList())
        assertTrue(buildEpisodeList(emptyVideos, s2Media).isEmpty())
    }

    @Test
    fun `provider parse failure is distinct from an empty valid stream response`() {
        val media = MediaUrl(
            type = "series",
            metadataType = "anime.series",
            baseId = "kitsu:50827",
            season = 2,
            episode = 1,
            videoId = "kitsu:50827:1",
        )

        assertTrue(parseStreamResponse("""{"streams":[]}""", media, json).isEmpty())
        val decoded = parseStreamResponse(
            """
            {
              "streams": [
                {
                  "url": "https://cdn.example/ramparts-s02e01.m3u8",
                  "behaviorHints": {"filename": "The.Ramparts.of.Ice.S02E01.1080p.mkv"}
                }
              ]
            }
            """.trimIndent(),
            media,
            json,
        )
        assertEquals(1, decoded.size)
        assertEquals(
            "The.Ramparts.of.Ice.S02E01.1080p.mkv",
            decoded.single().behaviorHints?.filename,
        )

        var malformed: IllegalStateException? = null
        try {
            parseStreamResponse("""{"streams":"not-an-array"}""", media, json)
        } catch (e: IllegalStateException) {
            malformed = e
        }
        assertNotNull(malformed)
        assertTrue(malformed!!.message.orEmpty().contains("AIOStreams stream response parse failed"))
        assertTrue(malformed.message.orEmpty().contains("series/kitsu:50827:1"))
    }
}
