package eu.kanade.tachiyomi.animesource.model;

/**
 * Test-only JVM implementation of {@link SAnime} prepended to unit-test runtime classpaths so
 * {@code SAnime.create()} does not throw {@code Exception("Stub!")} outside Anikku/Aniyomi.
 */
public interface SAnime {
    int UNKNOWN = 0;
    int ONGOING = 1;
    int COMPLETED = 2;
    int LICENSED = 3;
    int PUBLISHING_FINISHED = 4;
    int CANCELLED = 5;
    int ON_HIATUS = 6;
    int UPCOMING = 7;

    Companion Companion = new Companion();

    String getUrl();

    void setUrl(String url);

    String getTitle();

    void setTitle(String title);

    String getArtist();

    void setArtist(String artist);

    String getAuthor();

    void setAuthor(String author);

    String getDescription();

    void setDescription(String description);

    String getGenre();

    void setGenre(String genre);

    int getStatus();

    void setStatus(int status);

    String getThumbnail_url();

    void setThumbnail_url(String thumbnailUrl);

    String getBackground_url();

    void setBackground_url(String backgroundUrl);

    AnimeUpdateStrategy getUpdate_strategy();

    void setUpdate_strategy(AnimeUpdateStrategy updateStrategy);

    FetchType getFetch_type();

    void setFetch_type(FetchType fetchType);

    double getSeason_number();

    void setSeason_number(double seasonNumber);

    boolean getInitialized();

    void setInitialized(boolean initialized);

    final class Companion {
        static final Companion $$INSTANCE = new Companion();

        private Companion() {}

        public SAnime create() {
            return new Impl();
        }
    }

    final class Impl implements SAnime {
        private String url = "";
        private String title = "";
        private String artist;
        private String author;
        private String description;
        private String genre;
        private int status = UNKNOWN;
        private String thumbnail_url;
        private String background_url;
        private AnimeUpdateStrategy update_strategy = AnimeUpdateStrategy.ALWAYS_UPDATE;
        private FetchType fetch_type = FetchType.Episodes;
        private double season_number = 0.0;
        private boolean initialized = false;

        @Override
        public String getUrl() {
            return url;
        }

        @Override
        public void setUrl(String url) {
            this.url = url;
        }

        @Override
        public String getTitle() {
            return title;
        }

        @Override
        public void setTitle(String title) {
            this.title = title;
        }

        @Override
        public String getArtist() {
            return artist;
        }

        @Override
        public void setArtist(String artist) {
            this.artist = artist;
        }

        @Override
        public String getAuthor() {
            return author;
        }

        @Override
        public void setAuthor(String author) {
            this.author = author;
        }

        @Override
        public String getDescription() {
            return description;
        }

        @Override
        public void setDescription(String description) {
            this.description = description;
        }

        @Override
        public String getGenre() {
            return genre;
        }

        @Override
        public void setGenre(String genre) {
            this.genre = genre;
        }

        @Override
        public int getStatus() {
            return status;
        }

        @Override
        public void setStatus(int status) {
            this.status = status;
        }

        @Override
        public String getThumbnail_url() {
            return thumbnail_url;
        }

        @Override
        public void setThumbnail_url(String thumbnailUrl) {
            this.thumbnail_url = thumbnailUrl;
        }

        @Override
        public String getBackground_url() {
            return background_url;
        }

        @Override
        public void setBackground_url(String backgroundUrl) {
            this.background_url = backgroundUrl;
        }

        @Override
        public AnimeUpdateStrategy getUpdate_strategy() {
            return update_strategy;
        }

        @Override
        public void setUpdate_strategy(AnimeUpdateStrategy updateStrategy) {
            this.update_strategy = updateStrategy;
        }

        @Override
        public FetchType getFetch_type() {
            return fetch_type;
        }

        @Override
        public void setFetch_type(FetchType fetchType) {
            this.fetch_type = fetchType;
        }

        @Override
        public double getSeason_number() {
            return season_number;
        }

        @Override
        public void setSeason_number(double seasonNumber) {
            this.season_number = seasonNumber;
        }

        @Override
        public boolean getInitialized() {
            return initialized;
        }

        @Override
        public void setInitialized(boolean initialized) {
            this.initialized = initialized;
        }
    }
}
