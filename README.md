# DuckStreams for AnymeX

DuckStreams is an Aniyomi-format extension for [AnymeX](https://github.com/RyanYuuki/AnymeX). It connects AnymeX to a Stremio addon configured with Duck Streams / AIOStreams and TorBox.

It is a bridge, not a scraper: 

- No API keys, TorBox tokens, or manifest URLs are stored in this repository.
- Your own manifest URL stays in AnymeX settings and is sent only to the addon you configure.
- Catalog and metadata can come from that addon or the built-in Cinemeta fallback.
- Direct `http(s)` streams come from the **first** configured addon. Subtitle tracks are loaded from configured addons that advertise the Stremio `subtitles` resource. Magnets, TorrServer streams, and merging streams from multiple addons are not supported.

## What you need

1. A Duck Streams / AIOStreams manifest configured with your TorBox account.
2. The public `manifest.json` URL for that configuration.
3. Optional: another Stremio metadata addon's `manifest.json` URL. If none is set, the extension uses Cinemeta.

A manifest URL often contains your TorBox API key. Never post it in an issue, screenshot, or log. The extension never displays or logs the full URL.

## 1. Fork this repository

Fork `https://github.com/<your-account>/anime-extensions` (or the repository you received) to your own GitHub account.

You do not need to edit any source file. The build workflow is already included.

## 2. Add four GitHub Actions secrets

In your fork, open **Settings → Secrets and variables → Actions → New repository secret** and add:

| Secret | Value |
| --- | --- |
| `ALIAS` | Key alias inside your keystore, for example `duckstreams` |
| `KEY_STORE_PASSWORD` | Keystore password |
| `KEY_PASSWORD` | Key password |
| `SIGNING_KEY` | Base64 text of your `.jks` keystore |

Create a keystore if you do not have one (keep it outside this repository and keep a backup):

```powershell
keytool -genkeypair -v -keystore duckstreams.jks -alias duckstreams -keyalg RSA -keysize 2048 -validity 10000
[Convert]::ToBase64String([IO.File]::ReadAllBytes("duckstreams.jks")) | Set-Clipboard
```

Paste the clipboard contents into `SIGNING_KEY`. Do not commit `duckstreams.jks`.

## 3. Run the release workflow

1. In the fork, open **Actions** and enable workflows if GitHub asks.
2. Select **Release DuckStreams → Run workflow** on `master`.
3. Wait for the workflow to finish. It builds and signs the APK, then publishes `index.min.json` and `duckstreams.apk` to the `repo` branch.
4. If the `repo` branch does not exist, the workflow creates it on the first run.

The build uses Java 25, Gradle 9.7.1, and the four secrets above. The workflow deletes the temporary keystore from the runner after the build.

## 4. Add the repository to AnymeX

After the first successful run, copy this URL, replacing the account and repository name with your fork:

```text
https://raw.githubusercontent.com/<your-account>/<your-repository>/repo/index.min.json
```

In AnymeX:

1. Open **Settings → Extensions → Repositories**.
2. Choose **Add repository** and paste the URL above.
3. Open the repository and install **DuckStreams**.

The repository URL must point at `index.min.json` on the `repo` branch. Do not paste the GitHub HTML page URL.

## 5. Configure DuckStreams

In AnymeX, open **Settings → Extensions → DuckStreams** (or the extension's settings icon):

### Duck Streams manifest URL

Paste your Duck Streams / AIOStreams manifest URL, for example:

```text
https://your-addon.example/configured/manifest.json
```

- It must end in `/manifest.json`.
- `https://` and `stremio://` forms are accepted; `stremio://` is converted to `https://`.
- The first valid URL supplies streams. Additional configured URLs are checked for subtitle resources, but are not used for video streams.

### Preferred language

Enter a language code such as `en`, `ja`, or `pt-BR` (default: `en`). Matching streams are marked preferred and listed first; matching subtitle tracks are listed first in the player. Leave blank to disable language prioritization. Stream-language matching depends on language tags or names provided in the addon’s stream metadata.

### Metadata manifest URL

Leave this empty to use the built-in Cinemeta manifest:

```text
https://v3-cinemeta.strem.io/manifest.json
```

You can enter a different Stremio metadata addon if it provides `meta` and `catalog` resources for `movie` and `series`.

## 6. Use it in AnymeX

1. Open the **Anime** or **Movies** section and choose DuckStreams as the source.
2. Search for a title, for example **The Mentalist**.
3. Open the result and select a season and episode.
4. Choose a stream. Stream titles include available quality, bitrate, size, format, and addon/source details (for example, `1080p FHD • 17.8 Mbps • 6.0 GB • MKV • Duck Streams`).

Search uses the metadata addon first and falls back to Cinemeta. Details and episode lists also prefer the metadata addon, then Cinemeta.

Phase 1 behaviour:

- Movies show one episode named `Movie`.
- Series episodes are named exactly `S01E02 - Episode Title`.
- Season 0 / specials are skipped.
- Streams come from the first valid stream addon only; subtitle tracks are collected from configured addons advertising subtitle support.
- Only direct `https://` or `http://` stream URLs are shown.
- The preferred-language setting prioritizes matching stream metadata and subtitle tracks.
- Source and quality filter controls are provided by AnymeX’s player UI, not by this extension; the extension supplies richer stream titles and quality metadata for that UI.
- Magnet links and `infoHash` entries are ignored.
- If the first stream addon returns no direct URLs, AnymeX shows a clear error instead of a broken player.

## Build locally

Requirements: Java 25, Android SDK, and a Gradle wrapper (included).

```bash
./gradlew :src:all:duckstreams:assembleDebug
```

The debug APK is written under `src/all/duckstreams/build/outputs/apk/debug/`.

For a compile-only check:

```bash
./gradlew :src:all:duckstreams:compileDebugKotlin
```

Do not commit `local.properties`, a keystore, or a manifest URL.

## Troubleshooting

See [DEBUG.md](DEBUG.md).

## Credits and licence

The extension follows the Stremio addon protocol and is based on the structure of the Stremio extension in the Yūzōnō anime-extensions repository. It does not include or host any media.

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE).
