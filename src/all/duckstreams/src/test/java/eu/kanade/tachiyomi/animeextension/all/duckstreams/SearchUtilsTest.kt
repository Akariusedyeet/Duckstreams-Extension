package eu.kanade.tachiyomi.animeextension.all.duckstreams

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchUtilsTest {
    @Test
    fun `search catalog URL includes catalog id and encoded query`() {
        val url = catalogRequestUrl(
            "https://v3-cinemeta.strem.io/".toHttpUrl(),
            "series",
            "top",
            "The Boys",
        )

        assertEquals(
            "https://v3-cinemeta.strem.io/catalog/series/top/search=The%20Boys.json",
            url.toString(),
        )
    }

    @Test
    fun `catalog URL omits search path when query is absent`() {
        val url = catalogRequestUrl(
            "https://v3-cinemeta.strem.io/".toHttpUrl(),
            "movie",
            "top",
            null,
        )

        assertEquals("https://v3-cinemeta.strem.io/catalog/movie/top.json", url.toString())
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
}
