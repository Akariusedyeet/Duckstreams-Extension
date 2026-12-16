# DuckStreams

**DuckStreams** is an Aniyomi-format extension for [AnymeX](https://github.com/RyanYuuki/AnymeX). It connects the app to a Stremio-protocol Duck Streams / AIOStreams add-on for playback, while using AIOMetadata for catalogue and title information by default.

> DuckStreams is a client-side bridge, not a media host or scraper. You must provide your own compatible playback add-on. This project does not include or distribute video content.

## Highlights

- Browse and search movie and series catalogues through AIOMetadata by default.
- Load title details, season and episode data, and IMDb ratings supplied by the metadata provider.
- Preserve provider-supplied specials in season 0 and map episodes using their season/episode coordinates.
- Connect to your own Duck Streams / AIOStreams manifest for playback.
- Prioritize stream and subtitle languages using the configurable preferred-language setting.
- Display available quality and stream details when supplied by the add-on.

## Important: three different URLs

These URLs have separate purposes; do not interchange them:

| URL | Purpose | Where it goes |
| --- | --- | --- |
| **AnymeX extension repository index** | Lets AnymeX find and update DuckStreams | AnymeX repository settings |
| **Your private Duck Streams / AIOStreams manifest URL** | Supplies your configured playback streams | DuckStreams’ **Duck Streams manifest URL** setting |
| **AIOMetadata manifest** | Supplies catalogue and title metadata; used by default | Built in; you normally do not need to enter it |

The default metadata add-on is AIOMetadata:

```text
https://aiometadata.elfhosted.com/stremio/fd14ca8b-cb32-40ec-9752-35a2c561f51c/manifest.json
```

## Install in AnymeX

The repository index becomes available after a successful maintainer publish. Until then, this URL may return 404.

```text
https://raw.githubusercontent.com/kusokohei/Duckstreams-Extension/repo/index.min.json
```

1. In AnymeX, open **Settings → Extensions → Repositories** and choose **Add repository**.
2. Paste the raw `index.min.json` URL above. If using a fork, replace the owner and repository with your fork’s values.
3. Open the added repository and install **DuckStreams**.
4. Open **Settings → Extensions → DuckStreams** (or the extension’s settings) and configure your playback manifest as described below.

Use the raw `index.min.json` URL on the `repo` branch—not a GitHub HTML page, APK URL, or Stremio manifest URL.

## Configure

### Duck Streams manifest URL

Paste your own Duck Streams / AIOStreams `manifest.json` URL into **Duck Streams manifest URL**. `https://` and `stremio://` forms are accepted. This URL can contain credentials; treat it as a secret and never paste it into issues, screenshots, or logs.

The first configured add-on supplies video streams. Additional configured add-ons can be checked for subtitle resources; video streams are not merged across add-ons. When no configured add-on supplies subtitles, DuckStreams also looks them up through the built-in OpenSubtitles v3 add-on using the title's IMDb id (resolved from the metadata provider when needed).

### Preferred language

The default is `en`. Enter a language code such as `en`, `ja`, or `pt-BR` to prioritize matching stream metadata and subtitle tracks. Leave the setting blank to disable language prioritization. Matching depends on language information supplied by the add-on.

### Metadata manifest URL

Leave **Metadata manifest URL** blank to use built-in AIOMetadata. You may enter another HTTPS Stremio metadata add-on if it supplies the catalogue and metadata resources DuckStreams needs for movies and series. This setting is independent of your playback manifest.

## Metadata and episode handling

The metadata and episode updates in this release include:

- AIOMetadata as the default catalogue and metadata source; no Cinemeta fallback is used.
- Improved search filtering/ranking and metadata ID/type handling.
- Season/episode mapping based on provider metadata, with deterministic ordering and duplicate handling.
- Anime episodes are listed as one continuous numbered list without a season selector; live-action TV episodes keep season grouping.
- Legitimate season 0 specials are retained when supplied by the metadata provider.
- IMDb ratings are included in the extension description when valid ratings are supplied; missing or invalid ratings are omitted.
- Regression tests cover episode/season mapping, specials, and rating handling.

Metadata availability and completeness depend on the configured provider. A provider cannot supply details or episodes it does not return.

## Playback scope and limitations

- The first valid configured stream add-on supplies video streams. Other configured add-ons are considered for subtitles, not stream merging.
- Only direct `http://` and `https://` stream URLs are accepted. Magnet links, info hashes, and TorrServer streams are not supported.
- Subtitle tracks come from add-ons advertising the Stremio `subtitles` resource, plus the built-in OpenSubtitles v3 fallback for titles with a resolvable IMDb id. Long-running anime also try absolute season-1 episode numbering when provider IDs differ from TVDB seasons.
- Stream quality/source filters are controlled by the AnymeX player UI. DuckStreams supplies stream information for the host to display.
- A stream add-on must advertise and return compatible resources for the requested movie or series.
- Ratings appear in extension metadata/description where the host exposes it; the host’s separate title-rating badge is not controlled by this extension.

## Privacy and security

- This repository does not contain your personalized playback manifest, TorBox token, API key, or signing credentials.
- Your playback manifest may contain sensitive credentials. Keep it in AnymeX’s extension settings and share it with no one.
- Playback requests are sent to the add-on you configure. Catalogue and metadata requests go to AIOMetadata by default, or to the metadata provider you choose.
- Do not include complete manifest URLs, access tokens, playback links, keystores, or GitHub Actions secrets in bug reports or logs.

## Release and build information

The product release is **DuckStreams v1.0**. The release tag stays `v1.0`; the extension build version is separate and this update reports **16.8** (lib 16, version code 8).

Maintainers can use **Actions → Release DuckStreams → Run workflow**:

- Pushes and manual runs with publishing unchecked build and upload the `duckstreams-release` artifact only.
- A manual run from `main` with **Publish extension version 16.8 and replace the APK on the existing v1.0 release** checked publishes the APK/index to the `repo` branch and replaces the APK asset on the existing GitHub release without changing its tag or release notes.
- The publish option is intentionally opt-in. Review the selected branch and workflow run before enabling it.

A signed release build requires Java 25, Android SDK, and the GitHub Actions secrets `ALIAS`, `KEY_STORE_PASSWORD`, `KEY_PASSWORD`, and `SIGNING_KEY`. Never commit a keystore, `local.properties`, or these credentials.

For local development, run the module-scoped checks:

```bash
./gradlew :src:all:duckstreams:spotlessCheck
./gradlew :src:all:duckstreams:testDebugUnitTest
./gradlew :src:all:duckstreams:assembleRelease
```

The unit tests and Android build require an Android SDK. A test APK’s static metadata/signature inspection does not replace installing it and testing it in AnymeX.

## Troubleshooting

See [DEBUG.md](DEBUG.md) for repository, metadata, episode, playback, and privacy-safe diagnostic guidance.

## Credits and license

DuckStreams uses the Stremio add-on protocol and the extension infrastructure from the Yūzōnō anime-extensions project. It does not include or host media. Licensed under the [Apache License 2.0](LICENSE).
