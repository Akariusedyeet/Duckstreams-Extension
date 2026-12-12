import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

yuzono {
    name = "DuckStreams"
    versionCode = 2
    contentWarning = ContentWarning.SAFE
    libVersion = "16"
    torrent = true

    source {
        lang = "all"
        baseUrl = "https://duck-tools.pages.dev"
    }
}

dependencies {
    implementation("org.apache.commons:commons-text:1.15.0")
}
import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

yuzono {
    name = "DuckStreams"
    versionCode = 2
    contentWarning = ContentWarning.SAFE
    libVersion = "16"
    torrent = true

    source {
        lang = "all"
        baseUrl = "https://duck-tools.pages.dev"
    }
}

dependencies {
    implementation("org.apache.commons:commons-text:1.15.0")
}
