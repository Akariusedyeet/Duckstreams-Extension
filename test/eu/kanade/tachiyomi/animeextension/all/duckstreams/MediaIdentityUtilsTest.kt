package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.animeextension.all.duckstreams.addon.dto.CatalogDto
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaIdentityUtilsTest {
    private val onePieceKitsuMeta = MetaDto(
        id = "kitsu:12",
        imdbId = "tt0388629",
        type = "series",
        name = "One Piece",
        genres = listOf("Anime"),
        videos = listOf(
            video("kitsu:12:685", 1, 685, "Steady Progress! Luffy's Army vs. Pica!"),
            video("kitsu:12:901", 1, 901, "Charging into the Enemy's Territory! Bakura Town - Where Officials Thrive!"),
        ),
    )

    private val onePieceTvdbMeta = MetaDto(
        id = "tt0388629",
        imdbId = "tt0388629",
        type = "series",
        name = "One Piece",
        genres = listOf("Anime"),
        videos = listOf(
            video("tt0388629:20:14", 20, 14, "Earlier episode"),
            video("tt0388629:21:10", 21, 10, "Charging into the Enemy's Territory! Bakura Town - Where Officials Thrive!"),
        ),
    )

    private val overlordKitsuMeta = MetaDto(
        id = "kitsu:9965",
        imdbId = "tt4869896",
        type = "series",
        name = "Overlord",
        genres = listOf("Anime"),
        videos = (1..13).map { episode ->
            val title = when (episode) {
                1 -> "End and Beginning"
                11 -> "Confusion and Understanding"
                12 -> "The Bloody Valkyrie"
                else -> "Overlord Episode $episode"
            }
            video("kitsu:9965:$episode", 1, episode, title)
        },
    )

    @Test
    fun `search ranks The Mentalist series before the same-title movie`() {
        // Live AIOMetadata search.movie/tt2111458 and search.series/tt1196946 ordering.
        val movie = SearchMediaCandidate(
            title = "The Mentalist",
            media = MediaUrl("movie", "movie", "tt2111458"),
            releaseYear = 2011,
        )
        val series = SearchMediaCandidate(
            title = "The Mentalist",
            media = MediaUrl("series", "series", "tt1196946"),
            releaseYear = 2008,
        )
        val ranked = rankSearchCandidates(listOf(movie, series), "The Mentalist")

        assertEquals(listOf("series", "movie"), ranked.map { it.media.type })
        assertEquals("tt1196946", ranked.first().media.baseId)
        // An explicit host Type filter for movies still overrides the default tie-break.
        val movieFirst = rankSearchCandidates(listOf(movie, series), "The Mentalist", preferredType = "movie")
        assertEquals(listOf("movie", "series"), movieFirst.map { it.media.type })
    }

    @Test
    fun `live The Mentalist search series payload with object aliases decodes and outranks the movie`() {
        // Live AIOMetadata search.series/search.movie response shapes for "The Mentalist".
        val json = Json { ignoreUnknownKeys = true }
        val seriesPayload = json.decodeFromString<CatalogListDto>(
            """{"metas":[
                {"id":"tt1196946","type":"series","name":"The Mentalist","releaseInfo":"2008-2015","genres":["Drama","Crime"],
                 "aliases":[{"language":"heb","name":"\u05d4\u05de\u05e0\u05d8\u05dc\u05d9\u05e1\u05d8"},{"language":"fra","name":"Le mentaliste"}]},
                {"id":"tt27712361","type":"series","name":"Mentalist","releaseInfo":"2023","aliases":[{"language":"eng","name":"The Mentalist"}]},
                {"id":"tvdb:431052","type":"series","name":"The Mentalist (KR)","aliases":[]}
            ]}""",
        )
        val moviePayload = json.decodeFromString<CatalogListDto>(
            """{"metas":[{"id":"tt2111458","type":"movie","name":"The Mentalist","releaseInfo":"2011"}]}""",
        )

        val seriesMetas = seriesPayload.metas.orEmpty()
        assertEquals(listOf("tt1196946", "tt27712361", "tvdb:431052"), seriesMetas.map { it.id })
        assertEquals(listOf("\u05d4\u05de\u05e0\u05d8\u05dc\u05d9\u05e1\u05d8", "Le mentaliste"), seriesMetas.first().aliases)
        assertTrue(seriesMetas.first().matchesDiscoveryTitle("Le mentaliste"))

        val seriesCandidates = seriesMetas.mapNotNull { meta ->
            val type = normalizeCatalogMediaType(meta.type) ?: return@mapNotNull null
            SearchMediaCandidate(meta.name, MediaUrl(type, meta.type, meta.id), meta.releaseYear())
        }
        val movieCandidates = moviePayload.metas.orEmpty().map { meta ->
            SearchMediaCandidate(meta.name, MediaUrl("movie", meta.type, meta.id), meta.releaseYear())
        }
        val all = seriesCandidates + movieCandidates
        val selected = selectExactMediaCandidate(all, "The Mentalist")
        assertEquals("series", selected?.media?.type)
        assertEquals("tt1196946", selected?.media?.baseId)
        assertEquals("tt2111458", selectExactMediaCandidate(all, "The Mentalist", requiredType = "movie")?.media?.baseId)
    }

    @Test
    fun `exact media selection never substitutes movie for required series or reverse`() {
        val candidates = listOf(
            SearchMediaCandidate("The Mentalist", MediaUrl("movie", "movie", "tt2111458")),
            SearchMediaCandidate("The Mentalist", MediaUrl("series", "series", "tt1196946")),
        )

        assertEquals("tt1196946", selectExactMediaCandidate(candidates, "The Mentalist", requiredType = "series")?.media?.baseId)
        assertEquals("tt2111458", selectExactMediaCandidate(candidates, "The Mentalist", requiredType = "movie")?.media?.baseId)
        assertEquals("tt1196946", selectExactMediaCandidate(candidates, "The Mentalist")?.media?.baseId)
        assertNull(selectExactMediaCandidate(candidates, "The Mentalist", requiredType = "movie")?.takeIf { it.media.baseId == "tt1196946" })
    }

    @Test
    fun `catalog entry with conflicting declared type is rejected`() {
        val movieMeta = MetaDto(id = "tt2111458", type = "movie", name = "The Mentalist")
        val seriesCatalog = CatalogDto(id = "search.series", type = "series", name = "Series")
        val seriesMeta = MetaDto(id = "tt1196946", type = "series", name = "The Mentalist")

        assertNull(seriesCatalog.validatedMediaType(movieMeta.type))
        assertEquals("series", seriesCatalog.validatedMediaType(seriesMeta.type))
        assertEquals("movie", CatalogDto(id = "search.movie", type = "movie").validatedMediaType(movieMeta.type))
    }

    @Test
    fun `metadata identity rejects wrong canonical id and wrong media type`() {
        val series = MediaUrl("series", "series", "tt1196946")
        val movie = MediaUrl("movie", "movie", "tt2111458")

        assertNull(mediaIdentityMismatch(series, MetaDto(id = "tt1196946", type = "series", name = "The Mentalist")))
        assertNotNull(mediaIdentityMismatch(series, MetaDto(id = "tt2111458", type = "series", name = "The Mentalist")))
        assertNotNull(mediaIdentityMismatch(series, MetaDto(id = "tt1196946", type = "movie", name = "The Mentalist")))
        assertNotNull(mediaIdentityMismatch(movie, MetaDto(id = "tt2111458", type = "series", name = "The Mentalist")))
    }

    @Test
    fun `anime upgrade requires same imdb id absolute ids and full episode coverage`() {
        val shortCurrent = onePieceTvdbMeta
        assertTrue(shouldUpgradeToAbsoluteAnimeMeta(shortCurrent, onePieceKitsuMeta))

        assertFalse(
            shouldUpgradeToAbsoluteAnimeMeta(
                shortCurrent,
                onePieceKitsuMeta.copy(imdbId = "tt0000000"),
            ),
        )
        val kitsuVideos = requireNotNull(onePieceKitsuMeta.videos)
        assertFalse(
            shouldUpgradeToAbsoluteAnimeMeta(
                shortCurrent,
                onePieceKitsuMeta.copy(videos = kitsuVideos.drop(1)),
            ),
        )
        val tvdbOnlyCandidate = onePieceKitsuMeta.copy(
            videos = kitsuVideos.map { it.copy(id = "tt0388629:1:${it.episode}") },
        )
        assertFalse(shouldUpgradeToAbsoluteAnimeMeta(shortCurrent, tvdbOnlyCandidate))
        assertFalse(shouldUpgradeToAbsoluteAnimeMeta(shortCurrent, candidateMeta = null))
    }

    @Test
    fun `One Piece episode 901 preserves absolute coordinate and rejects episode 685`() {
        val media = MediaUrl("series", "anime.series", "kitsu:12")
        val episodes = buildEpisodeList(onePieceKitsuMeta, media)
        val episode901 = episodes.single { it.episode_number.toInt() == 901 }

        assertEquals("Season 1 - Episode 901 - Charging into the Enemy's Territory! Bakura Town - Where Officials Thrive!", episode901.name)
        val resolved = parseMediaUrl(episode901.url)!!
        assertEquals("kitsu:12", resolved.baseId)
        assertEquals("kitsu:12:901", resolved.videoId)
        assertEquals(901, resolved.episode)
        assertEquals(901, resolved.absoluteEpisode)

        val expected = expectedEpisode(resolved)
        assertEquals(ExpectedEpisode(901, 1, 901), expected)
        assertTrue(filenameMatchesEpisode("One Piece - 901 - Charging into the Enemy's Territory.mkv", expected))
        assertTrue(filenameMatchesEpisode("One Piece S01E901.mkv", expected))
        assertFalse(filenameMatchesEpisode("One Piece - 685 - Steady Progress.mkv", expected))

        val wrongStream = StreamDto(
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            title = "Torrentio",
            behaviorHints = StreamDto.BehaviorHintDto(filename = "One Piece - 685.mkv"),
        )
        assertEquals(EpisodeMatchStatus.MISMATCH, wrongStream.episodeMatchStatus(expected))
    }

    @Test
    fun `Overlord episode 1 maps to episode 1 not episode 11`() {
        val media = MediaUrl("series", "anime.series", "kitsu:9965")
        val episodes = buildEpisodeList(overlordKitsuMeta, media)
        val episode1 = episodes.single { it.episode_number.toInt() == 1 }

        assertEquals("Season 1 - Episode 1 - End and Beginning", episode1.name)
        val resolved = parseMediaUrl(episode1.url)!!
        assertEquals("kitsu:9965:1", resolved.videoId)
        assertEquals(1, resolved.episode)
        assertEquals(1, resolved.absoluteEpisode)

        val expected = expectedEpisode(resolved)
        assertEquals(ExpectedEpisode(1, 1, 1), expected)
        assertTrue(filenameMatchesEpisode("Overlord S01E01.mkv", expected))
        assertTrue(filenameMatchesEpisode("Overlord - 01 [1080p].mkv", expected))
        assertFalse(filenameMatchesEpisode("Overlord S01E11.mkv", expected))
        assertFalse(filenameMatchesEpisode("Overlord - 11 - Confusion and Understanding.mkv", expected))
    }

    @Test
    fun `TVDB season coordinates are never promoted to arithmetic absolute coordinates`() {
        val media = MediaUrl("series", "series", "tt0388629")
        val episodes = buildEpisodeList(onePieceTvdbMeta, media)
        val s21e10 = episodes.single { parseMediaUrl(it.url)?.season == 21 }
        assertEquals(24, s21e10.episode_number.toInt())

        val resolved = parseMediaUrl(s21e10.url)!!
        assertEquals("tt0388629", resolved.baseId)
        assertEquals(21, resolved.season)
        assertEquals(10, resolved.episode)
        assertEquals("tt0388629:21:10", resolved.videoId)
        assertNull(resolved.absoluteEpisode)
        assertEquals(ExpectedEpisode(null, 21, 10), expectedEpisode(resolved))
        assertTrue(filenameMatchesEpisode("One Piece S21E10.mkv", expectedEpisode(resolved)))
        assertFalse(filenameMatchesEpisode("One Piece - 901.mkv", expectedEpisode(resolved)))
    }

    @Test
    fun `explicit episode mismatch is dropped even when unverified torrents are enabled`() {
        val mismatched = candidate("wrong", isTorrent = true, episodeMatch = false, episodeMismatch = true)
        val unverified = candidate("unverified", isTorrent = true, episodeMatch = false, episodeMismatch = false)

        val result = filterStreamCandidates(
            candidates = listOf(mismatched, unverified),
            options = StreamFilterOptions(
                includeHttpStreams = true,
                minResolution = 0,
                showUnverifiedTorrents = true,
                isMovie = false,
            ),
        )

        assertEquals(listOf("unverified"), result.candidates.map { it.video.videoUrl })
        assertEquals(1, result.stats.p2pKept)
        assertEquals(1, result.stats.p2pDropped)
        assertEquals(1, result.stats.p2pExplicitMismatchDropped)
    }

    @Test
    fun `media URL round-trips absolute identity and cache keys separate type episode and metadata namespace`() {
        val kitsu901 = MediaUrl(
            type = "series",
            metadataType = "anime.series",
            baseId = "kitsu:12",
            season = 1,
            episode = 901,
            videoId = "kitsu:12:901",
            absoluteEpisode = 901,
        )
        val encoded = mediaUrl(kitsu901)
        assertTrue(encoded.contains("|a:901"))
        assertEquals(kitsu901, parseMediaUrl(encoded))

        val kitsu685 = kitsu901.copy(episode = 685, videoId = "kitsu:12:685", absoluteEpisode = 685)
        val movie = kitsu901.copy(type = "movie", metadataType = "movie")
        assertNotEquals(streamCacheKey("https://addon.example", kitsu901), streamCacheKey("https://addon.example", kitsu685))
        assertNotEquals(streamCacheKey("https://addon.example", kitsu901), streamCacheKey("https://addon.example", movie))
        assertNotEquals(
            metaCacheKey("https://meta.example/manifest.json", "series", "tt1196946"),
            metaCacheKey("https://meta.example/manifest.json", "movie", "tt1196946"),
        )
        assertNotEquals(
            catalogCacheKey("https://meta.example/manifest.json", "series", "search.series", "The Mentalist", 0),
            catalogCacheKey("https://meta.example/manifest.json", "movie", "search.movie", "The Mentalist", 0),
        )
    }

    private fun video(id: String, season: Int, episode: Int, title: String) = VideoDto(
        id = id,
        title = title,
        season = season,
        episode = episode,
    )

    private fun candidate(
        url: String,
        isTorrent: Boolean,
        episodeMatch: Boolean,
        episodeMismatch: Boolean,
    ) = StreamCandidate(
        video = Video(videoUrl = url, videoTitle = url),
        infoHash = if (isTorrent) "hash-$url" else null,
        resolution = 1080,
        bitrateMbps = null,
        sizeBytes = null,
        isTorrent = isTorrent,
        episodeMatch = episodeMatch,
        httpEpisodeAccepted = !episodeMismatch,
        episodeMismatch = episodeMismatch,
        fileIdx = null,
        languageKey = "en",
        attachedSubtitleTracks = emptyList(),
        releaseExtras = null,
    )
}
