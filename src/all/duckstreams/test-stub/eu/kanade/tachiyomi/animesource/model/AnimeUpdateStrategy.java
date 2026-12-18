package eu.kanade.tachiyomi.animesource.model;

/**
 * Test-only JVM mirror of {@link AnimeUpdateStrategy} for {@code SAnime} in unit-test runtime
 * classpaths.
 */
public enum AnimeUpdateStrategy {
    ALWAYS_UPDATE,
    ONLY_FETCH_ONCE,
}
