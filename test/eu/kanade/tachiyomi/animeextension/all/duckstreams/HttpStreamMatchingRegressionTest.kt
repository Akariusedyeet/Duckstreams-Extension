package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpStreamMatchingRegressionTest {
    private val rampartsS02E01 = ExpectedEpisode(absolute = null, season = 2, episode = 1)
    private val onePiece901 = ExpectedEpisode(absolute = 901, season = 1, episode = 901)

    @Test
    fun `description-only HTTP streams match verified episode and reject wrong episodes`() {
        val matchingRamparts = StreamDto(
            url = "https://cdn.example/ramparts-s02e01.mkv",
            name = "AIOStreams | 1080p",
            description = "📄 The.Ramparts.of.Ice.S02E01.1080p.NF.WEB-DL.mkv\n📦 1.24 GB | ⚙️ NyaaSi | 📅 2026-10-01 | 🔊 2.0 - 5.1",
        )
        val matchingOnePiece = StreamDto(
            url = "https://cdn.example/one-piece-901.mkv",
            name = "TorBox ⚡ | 1080p",
            description = "[SubsPlease] One Piece - 901 (1080p) - 2026 [AAC - 2.0].mkv",
        )
        val wrongRamparts = StreamDto(
            url = "https://cdn.example/ramparts-s02e02.mkv",
            name = "AIOStreams | 1080p",
            description = "The.Ramparts.of.Ice.S02E02.1080p.WEB-DL.mkv",
        )
        val wrongOnePiece = StreamDto(
            url = "https://cdn.example/one-piece-002.mkv",
            name = "AIOStreams | 1080p",
            description = "One Piece - 002 [1080p].mkv",
        )

        assertEquals(EpisodeMatchStatus.MATCH, matchingRamparts.episodeMatchStatus(rampartsS02E01))
        assertTrue(matchingRamparts.acceptsAsHttpEpisode(rampartsS02E01, isMovie = false))

        assertEquals(EpisodeMatchStatus.MATCH, matchingOnePiece.episodeMatchStatus(onePiece901))
        assertTrue(matchingOnePiece.acceptsAsHttpEpisode(onePiece901, isMovie = false))

        assertEquals(EpisodeMatchStatus.MISMATCH, wrongRamparts.episodeMatchStatus(rampartsS02E01))
        assertFalse(wrongRamparts.acceptsAsHttpEpisode(rampartsS02E01, isMovie = false))

        assertEquals(EpisodeMatchStatus.MISMATCH, wrongOnePiece.episodeMatchStatus(onePiece901))
        assertFalse(wrongOnePiece.acceptsAsHttpEpisode(onePiece901, isMovie = false))
    }

    @Test
    fun `selected file filenames prioritize verified episode over generic display formatting`() {
        val verifiedWithGenericNoise = StreamDto(
            url = "https://cdn.example/ramparts-s02e01.mkv",
            name = "TorBox ⚡ | Server - 2",
            title = "The Ramparts of Ice - 2026\nMirror - 10 | DDP - 5.1 | AAC - 2.0",
            description = "Audio - 2.0 | Subtitle track - 3",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E01.1080p.NF.WEB-DL.mkv",
            ),
        )
        val verifiedStreamDataFilenameOnly = StreamDto(
            url = "https://cdn.example/one-piece-901.mkv",
            name = "AIOStreams - 2026 | Mirror - 2",
            title = "Channel - 5.1",
            streamData = StreamDto.StreamDataDto(
                filename = "One.Piece.S01E901.1080p.WEB-DL.mkv",
            ),
        )
        val verifiedWithSeasonlessDisplay = StreamDto(
            url = "https://cdn.example/ramparts-s02e01.mkv",
            name = "Debrid | Ep 1",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
            ),
        )
        val conflictingDisplayEpisode = StreamDto(
            url = "https://cdn.example/ramparts-conflict.mkv",
            name = "Debrid | S02E02",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
            ),
        )
        val conflictingSelectedFiles = StreamDto(
            url = "https://cdn.example/ramparts-file-conflict.mkv",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
            ),
            streamData = StreamDto.StreamDataDto(
                filename = "The.Ramparts.of.Ice.S02E02.1080p.mkv",
            ),
        )

        assertEquals(EpisodeMatchStatus.MATCH, verifiedWithGenericNoise.episodeMatchStatus(rampartsS02E01))
        assertTrue(verifiedWithGenericNoise.acceptsAsHttpEpisode(rampartsS02E01, isMovie = false))

        assertEquals(EpisodeMatchStatus.MATCH, verifiedStreamDataFilenameOnly.episodeMatchStatus(onePiece901))
        assertTrue(verifiedStreamDataFilenameOnly.acceptsAsHttpEpisode(onePiece901, isMovie = false))

        assertEquals(EpisodeMatchStatus.MATCH, verifiedWithSeasonlessDisplay.episodeMatchStatus(rampartsS02E01))
        assertEquals(EpisodeMatchStatus.MISMATCH, conflictingDisplayEpisode.episodeMatchStatus(rampartsS02E01))
        assertEquals(EpisodeMatchStatus.MISMATCH, conflictingSelectedFiles.episodeMatchStatus(rampartsS02E01))
    }

    @Test
    fun `release years and audio channel values do not trigger false episode labels or matches`() {
        val yearAndAudioOnlyStream = StreamDto(
            url = "https://cdn.example/unconfirmed.mkv",
            name = "AIOStreams - 2026",
            title = "Show - 1999 | DDP - 5.1 | AAC - 2.0 | DTS - 7.1 | Video - 10-bit",
            description = "Stereo - 2.0ch | Surround - 5.1ch",
        )
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, yearAndAudioOnlyStream.episodeMatchStatus(ExpectedEpisode(null, 1, 2026)))
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, yearAndAudioOnlyStream.episodeMatchStatus(ExpectedEpisode(null, 1, 1999)))
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, yearAndAudioOnlyStream.episodeMatchStatus(ExpectedEpisode(null, 1, 5)))
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, yearAndAudioOnlyStream.episodeMatchStatus(ExpectedEpisode(null, 1, 2)))
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, yearAndAudioOnlyStream.episodeMatchStatus(ExpectedEpisode(null, 1, 7)))
        assertEquals(EpisodeMatchStatus.UNCONFIRMED, yearAndAudioOnlyStream.episodeMatchStatus(ExpectedEpisode(null, 1, 10)))

        // Episode 1 release mentioning - 2.0 or - 5.1 must not match episode 2 or episode 5.
        assertFalse(filenameMatchesEpisode("Show - 01 [Audio - 2.0].mkv", 1, 2))
        assertFalse(filenameMatchesEpisode("Show - 01 [DDP - 5.1].mkv", 1, 5))
        assertFalse(filenameMatchesEpisode("Show - 2026.mkv", 1, 2026))
        assertFalse(filenameMatchesEpisode("Show - 5.1.mkv", 1, 5))
        assertFalse(filenameMatchesEpisode("Show - 2.0.mkv", 1, 2))

        // Real episodes alongside release years, decimals, or similar prefixes still match.
        assertTrue(filenameMatchesEpisode("Show - 2026 - 01.mkv", 1, 1))
        assertTrue(filenameMatchesEpisode("Show - 202.mkv", 1, 202))
        assertTrue(filenameMatchesEpisode("One Piece - 901.1080p.mkv", null, 901))
    }

    @Test
    fun `HTTP debrid selected file inside a season pack matches while actual HTTP season packs are rejected`() {
        val debridSelectedFromPack = StreamDto(
            url = "https://debrid.example/ramparts-s02e01.mkv",
            name = "TorBox | 1080p",
            title = "[AnoZu] The Ramparts of Ice S02 1080p WEB-DL\nThe.Ramparts.of.Ice.S02E01.1080p.mkv",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
            ),
            streamData = StreamDto.StreamDataDto(
                filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
                folderName = "The.Ramparts.of.Ice.S02E01-E13.1080p",
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )
        val debridWrongEpisodeInPack = debridSelectedFromPack.copy(
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E02.1080p.mkv",
            ),
            streamData = debridSelectedFromPack.streamData?.copy(
                filename = "The.Ramparts.of.Ice.S02E02.1080p.mkv",
            ),
        )
        val httpPackFlaggedNoSelectedFile = StreamDto(
            url = "https://debrid.example/ramparts-s02-pack",
            name = "Debrid | S02E01",
            description = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
            streamData = StreamDto.StreamDataDto(
                folderName = "The Ramparts of Ice S02 Complete",
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )
        val httpPackNamedFile = StreamDto(
            url = "https://debrid.example/ramparts-s02-complete",
            name = "Debrid | S02E01",
            behaviorHints = StreamDto.BehaviorHintDto(
                filename = "The.Ramparts.of.Ice.S02E01-E13.1080p.mkv",
            ),
        )
        val httpPackDescriptionOnly = StreamDto(
            url = "https://debrid.example/ramparts-s02-batch",
            name = "TorBox | S02 Complete",
            description = "The.Ramparts.of.Ice.S02E01-E13.1080p.WEB-DL.mkv",
        )
        val httpUnlabelledWithSeasonPackFlag = StreamDto(
            url = "https://debrid.example/ramparts-unlabelled-pack",
            name = "Debrid | S02E01",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "The Ramparts of Ice 1080p.mkv"),
            streamData = StreamDto.StreamDataDto(
                parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
            ),
        )

        assertEquals(EpisodeMatchStatus.MATCH, debridSelectedFromPack.episodeMatchStatus(rampartsS02E01))
        assertTrue(debridSelectedFromPack.acceptsAsHttpEpisode(rampartsS02E01, isMovie = false))

        assertEquals(EpisodeMatchStatus.MISMATCH, debridWrongEpisodeInPack.episodeMatchStatus(rampartsS02E01))
        assertFalse(debridWrongEpisodeInPack.acceptsAsHttpEpisode(rampartsS02E01, isMovie = false))

        listOf(
            httpPackFlaggedNoSelectedFile,
            httpPackNamedFile,
            httpPackDescriptionOnly,
            httpUnlabelledWithSeasonPackFlag,
        ).forEach { pack ->
            assertEquals(EpisodeMatchStatus.UNCONFIRMED, pack.episodeMatchStatus(rampartsS02E01))
            assertFalse(pack.matchesExpectedEpisode(rampartsS02E01))
            assertFalse(pack.acceptsAsHttpEpisode(rampartsS02E01, isMovie = false))
        }
    }

    @Test
    fun `stream candidate filtering keeps verified description and debrid streams while dropping packs and unconfirmed`() {
        val streams = listOf(
            StreamDto(
                url = "https://cdn.example/valid-desc.mkv",
                name = "AIOStreams | 1080p",
                description = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
            ),
            StreamDto(
                url = "https://debrid.example/valid-debrid.mkv",
                name = "TorBox - 2026 | 1080p",
                behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv"),
                streamData = StreamDto.StreamDataDto(
                    filename = "The.Ramparts.of.Ice.S02E01.1080p.mkv",
                    folderName = "The.Ramparts.of.Ice.S02E01-E13.1080p",
                    parsedFile = StreamDto.StreamDataDto.ParsedFileDto(seasonPack = true),
                ),
            ),
            StreamDto(
                url = "https://debrid.example/http-pack.mkv",
                name = "TorBox | S02E01",
                behaviorHints = StreamDto.BehaviorHintDto(filename = "The.Ramparts.of.Ice.S02.Complete.mkv"),
            ),
            StreamDto(
                url = "https://cdn.example/year-only.mkv",
                name = "AIOStreams - 2026",
                description = "DDP - 5.1",
            ),
            StreamDto(
                url = "https://cdn.example/wrong-ep.mkv",
                description = "The.Ramparts.of.Ice.S02E02.1080p.mkv",
            ),
        )

        val candidates = streams.map { stream ->
            val status = stream.episodeMatchStatus(rampartsS02E01)
            StreamCandidate(
                video = Video(videoUrl = stream.url!!, videoTitle = stream.name ?: "Video"),
                infoHash = null,
                resolution = 1080,
                bitrateMbps = null,
                sizeBytes = null,
                isTorrent = false,
                episodeMatch = status == EpisodeMatchStatus.MATCH,
                httpEpisodeAccepted = stream.acceptsAsHttpEpisode(rampartsS02E01, isMovie = false),
                episodeMismatch = status == EpisodeMatchStatus.MISMATCH,
                fileIdx = null,
                languageKey = "en",
                attachedSubtitleTracks = emptyList(),
                releaseExtras = null,
            )
        }

        val filtered = filterStreamCandidates(
            candidates = candidates,
            options = StreamFilterOptions(
                includeHttpStreams = true,
                minResolution = 0,
                showUnverifiedTorrents = false,
                isMovie = false,
            ),
        )

        assertEquals(
            listOf(
                "https://cdn.example/valid-desc.mkv",
                "https://debrid.example/valid-debrid.mkv",
                "https://cdn.example/year-only.mkv",
            ),
            filtered.candidates.map { it.video.videoUrl },
        )
        assertEquals(1, filtered.stats.httpExplicitMismatchDropped)
        assertEquals(1, filtered.stats.httpUnconfirmedDropped)
    }
}
