package eu.kanade.tachiyomi.animeextension.all.duckstreams

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CanonicalMetadataIdentityRegressionTest {
    private val rampartsS2Media = MediaUrl("series", "anime.series", "kitsu:50827")
    private val rampartsS1Media = MediaUrl("series", "anime.series", "kitsu:50465")
    private val rampartsS2Meta = MetaDto(
        id = "kitsu:50827",
        imdbId = "tt39123061",
        type = "series",
        name = "The Ramparts of Ice Season 2",
        genres = listOf("Anime"),
    )

    @Test
    fun `canonical metadata lookup succeeds normally without consulting search`() = runBlocking {
        var searchCalled = false
        val resolved = resolveMediaIdentity(
            rawUrl = mediaUrl(rampartsS2Media),
            title = "The Ramparts of Ice",
            fetchCanonicalMeta = { media ->
                assertEquals(rampartsS2Media, media)
                CanonicalMetaResult(meta = rampartsS2Meta)
            },
            searchCandidatesByTitle = {
                searchCalled = true
                emptyList()
            },
        )

        assertNotNull(resolved)
        assertFalse(searchCalled)
        assertEquals(rampartsS2Media, resolved!!.media)
        assertEquals(rampartsS2Meta, resolved.meta)
        assertNull(resolved.updatedUrl)
        assertEquals("canonical-id-title-differs", resolved.resolutionSource)
    }

    @Test
    fun `temporary canonical lookup failure never switches kitsu 50827 to kitsu 50465 via title search`() = runBlocking {
        val searchResults = listOf(
            SearchMediaCandidate("The Ramparts of Ice", rampartsS1Media),
            SearchMediaCandidate("The Ramparts of Ice", MediaUrl("series", "series", "tt39123061")),
        )

        // Network/HTTP outage on canonical lookup fails fast with fetch cause and never invokes search.
        var ioSearchCalled = false
        var ioFailure: IllegalStateException? = null
        try {
            resolveMediaIdentity(
                rawUrl = mediaUrl(rampartsS2Media),
                title = "The Ramparts of Ice",
                fetchCanonicalMeta = { CanonicalMetaResult(failure = IOException("timeout")) },
                searchCandidatesByTitle = {
                    ioSearchCalled = true
                    searchResults
                },
            )
        } catch (e: IllegalStateException) {
            ioFailure = e
        }
        assertNotNull(ioFailure)
        assertFalse(ioSearchCalled)
        assertTrue(ioFailure!!.message.orEmpty().contains("kitsu:50827"))
        assertTrue(ioFailure.message.orEmpty().contains("timeout"))
        assertFalse(ioFailure.message.orEmpty().contains("no playable metadata id"))

        // Non-throwing empty canonical response with search returning kitsu:50465 still refuses to switch.
        var nullFailure: IllegalStateException? = null
        try {
            resolveMediaIdentity(
                rawUrl = mediaUrl(rampartsS2Media),
                title = "The Ramparts of Ice",
                fetchCanonicalMeta = { media ->
                    if (media.baseId == "kitsu:50465") {
                        CanonicalMetaResult(
                            meta = MetaDto(id = "kitsu:50465", type = "series", name = "The Ramparts of Ice"),
                        )
                    } else {
                        CanonicalMetaResult()
                    }
                },
                searchCandidatesByTitle = { searchResults },
            )
        } catch (e: IllegalStateException) {
            nullFailure = e
        }
        assertNotNull(nullFailure)
        assertTrue(nullFailure!!.message.orEmpty().contains("kitsu:50827"))
        assertFalse(nullFailure.message.orEmpty().contains("no playable metadata id"))

        // HTTP 503 failure propagates failure reason safely.
        var httpFailure: IllegalStateException? = null
        try {
            resolveMediaIdentity(
                rawUrl = mediaUrl(rampartsS2Media),
                title = "The Ramparts of Ice",
                fetchCanonicalMeta = { CanonicalMetaResult(failure = HttpException(503)) },
                searchCandidatesByTitle = { searchResults },
            )
        } catch (e: IllegalStateException) {
            httpFailure = e
        }
        assertNotNull(httpFailure)
        assertTrue(httpFailure!!.message.orEmpty().contains("kitsu:50827"))
    }

    @Test
    fun `fallback candidate or metadata with mismatched provider baseId or media type is rejected`() = runBlocking {
        assertFalse(preservesCanonicalIdentity(rampartsS2Media, rampartsS1Media))
        assertFalse(preservesCanonicalIdentity(rampartsS2Media, MediaUrl("series", "anime.series", "mal:50827")))
        assertFalse(preservesCanonicalIdentity(rampartsS2Media, MediaUrl("series", "series", "tt39123061")))
        assertFalse(preservesCanonicalIdentity(rampartsS2Media, MediaUrl("movie", "anime.movie", "kitsu:50827")))
        assertTrue(preservesCanonicalIdentity(rampartsS2Media, MediaUrl("series", "series", "kitsu:50827")))

        // Search returns only mismatched providers/baseIds + mismatched direct metadata response.
        var mismatchFailure: IllegalStateException? = null
        try {
            resolveMediaIdentity(
                rawUrl = mediaUrl(rampartsS2Media),
                title = "The Ramparts of Ice",
                fetchCanonicalMeta = { media ->
                    when (media.baseId) {
                        "kitsu:50827" -> CanonicalMetaResult(
                            meta = MetaDto(id = "kitsu:50465", type = "series", name = "The Ramparts of Ice"),
                        )
                        "mal:50827" -> CanonicalMetaResult(
                            meta = MetaDto(id = "mal:50827", type = "series", name = "The Ramparts of Ice"),
                        )
                        else -> CanonicalMetaResult(
                            meta = MetaDto(id = media.baseId, type = media.type, name = "The Ramparts of Ice"),
                        )
                    }
                },
                searchCandidatesByTitle = {
                    listOf(
                        SearchMediaCandidate("The Ramparts of Ice", rampartsS1Media),
                        SearchMediaCandidate("The Ramparts of Ice", MediaUrl("series", "anime.series", "mal:50827")),
                        SearchMediaCandidate("The Ramparts of Ice", MediaUrl("movie", "anime.movie", "kitsu:50827")),
                    )
                },
            )
        } catch (e: IllegalStateException) {
            mismatchFailure = e
        }
        assertNotNull(mismatchFailure)
        assertTrue(mismatchFailure!!.message.orEmpty().contains("kitsu:50827"))

        // Safe fallback succeeds ONLY when search includes matching canonical baseId and verifies cleanly.
        val recovered = resolveMediaIdentity(
            rawUrl = mediaUrl(MediaUrl("series", "legacy.type", "kitsu:50827")),
            title = "The Ramparts of Ice",
            fetchCanonicalMeta = { media ->
                if (media.metadataType == "anime.series" && media.baseId == "kitsu:50827") {
                    CanonicalMetaResult(meta = rampartsS2Meta)
                } else {
                    CanonicalMetaResult()
                }
            },
            searchCandidatesByTitle = {
                listOf(
                    SearchMediaCandidate("The Ramparts of Ice", rampartsS1Media),
                    SearchMediaCandidate("The Ramparts of Ice Season 2", MediaUrl("series", "anime.series", "kitsu:50827")),
                )
            },
        )
        assertNotNull(recovered)
        assertEquals("kitsu:50827", recovered!!.media.baseId)
        assertEquals("legacy.type", recovered.media.metadataType)
        assertEquals("canonical-id-search-fallback", recovered.resolutionSource)
    }

    @Test
    fun `request without canonical identity still resolves via title search keeping Mentalist series priority`() = runBlocking {
        val mentalistSeries = MediaUrl("series", "series", "tt1196946")
        val mentalistMovie = MediaUrl("movie", "movie", "tt2111458")
        val seriesMeta = MetaDto(id = "tt1196946", type = "series", name = "The Mentalist")

        val resolved = resolveMediaIdentity(
            rawUrl = "",
            title = "The Mentalist",
            fetchCanonicalMeta = { media ->
                if (media.baseId == "tt1196946" && media.type == "series") {
                    CanonicalMetaResult(meta = seriesMeta)
                } else {
                    CanonicalMetaResult()
                }
            },
            searchCandidatesByTitle = {
                listOf(
                    SearchMediaCandidate("The Mentalist", mentalistMovie, releaseYear = 2011),
                    SearchMediaCandidate("The Mentalist", mentalistSeries, releaseYear = 2008),
                )
            },
        )

        assertNotNull(resolved)
        assertEquals(mentalistSeries, resolved!!.media)
        assertEquals("series|series|tt1196946", resolved.updatedUrl)
        assertEquals("exact-title-search", resolved.resolutionSource)

        // Blank URL with no matching title result safely returns null (no fake identity fabricated).
        val unresolved = resolveMediaIdentity(
            rawUrl = "",
            title = "Nonexistent Title",
            fetchCanonicalMeta = { CanonicalMetaResult() },
            searchCandidatesByTitle = { emptyList() },
        )
        assertNull(unresolved)
    }

    @Test
    fun `canonical episode coordinates and absolute episode identity survive resolution`() = runBlocking {
        val onePieceAbs = MediaUrl(
            type = "series",
            metadataType = "anime.series",
            baseId = "kitsu:12",
            season = 21,
            episode = 134,
            videoId = "kitsu:12:1025",
            absoluteEpisode = 1025,
        )
        val onePieceMeta = MetaDto(id = "kitsu:12", type = "series", name = "One Piece")

        val direct = resolveMediaIdentity(
            rawUrl = mediaUrl(onePieceAbs),
            title = "One Piece",
            fetchCanonicalMeta = { CanonicalMetaResult(meta = onePieceMeta) },
            searchCandidatesByTitle = { emptyList() },
        )
        assertNotNull(direct)
        assertEquals(onePieceAbs, direct!!.media)
        assertNull(direct.updatedUrl)

        // Even via identity-preserving fallback, season/episode/videoId/absoluteEpisode stay intact.
        val onePiece901 = MediaUrl(
            type = "series",
            metadataType = "anime.series",
            baseId = "kitsu:12",
            season = 1,
            episode = 901,
            videoId = "kitsu:12:901",
            absoluteEpisode = 901,
        )
        var calls = 0
        val fallback = resolveMediaIdentity(
            rawUrl = mediaUrl(onePiece901),
            title = "One Piece",
            fetchCanonicalMeta = { media ->
                calls++
                if (calls == 1) {
                    CanonicalMetaResult()
                } else if (media.baseId == "kitsu:12") {
                    CanonicalMetaResult(meta = onePieceMeta)
                } else {
                    CanonicalMetaResult()
                }
            },
            searchCandidatesByTitle = {
                listOf(SearchMediaCandidate("One Piece", MediaUrl("series", "anime.series", "kitsu:12")))
            },
        )
        assertNotNull(fallback)
        assertEquals(onePiece901, fallback!!.media)
        assertEquals(1, fallback.media.season)
        assertEquals(901, fallback.media.episode)
        assertEquals("kitsu:12:901", fallback.media.videoId)
        assertEquals(901, fallback.media.absoluteEpisode)

        // Conflicting coordinate candidate must not pass preservesCanonicalIdentity.
        assertFalse(
            preservesCanonicalIdentity(
                onePiece901,
                onePiece901.copy(episode = 2, videoId = "kitsu:12:2", absoluteEpisode = 2),
            ),
        )
    }
}
