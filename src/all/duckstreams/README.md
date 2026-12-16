# DuckStreams module

Phase 1 bridge between AnymeX and a Stremio-protocol stream addon configured for Duck Streams / AIOStreams + TorBox.

## Settings

- `Duck Streams manifest URL`: the first line supplies streams; any additional lines are checked for subtitle resources.
- `Metadata manifest URL`: optional; defaults to the selected AIOMetadata Stremio add-on. Catalog search, title details, season/episode data, and IMDb ratings come from this metadata provider.
- `Preferred language`: defaults to `en`; matching stream metadata is marked preferred and matching subtitle tracks are listed first. Leave blank to disable prioritization.
- `Stream title style`: defaults to `Minimal (iOS-style)` — a quiet two-line label with monochrome glyph icons and light separators instead of colour emoji. Choose `Emoji` for the badge-style icons. Labels keep only what helps pick a source (resolution, size, compact language codes, HTTP/torrent, format, group, indexer), so they stay readable when the host app uppercases or wraps them. The host app draws the source list itself, so glass/icon rendering is controlled there.
- `Show stream diagnostics`: off by default. When enabled, logs stream filtering details and appends episode id info to source labels for troubleshooting.
- Streams come from the first configured addon. Subtitle tracks come from the release itself when the stream response includes them, then from configured addons that advertise the Stremio `subtitles` resource. Requests include the release filename, video hash, and size when the stream provides them, and a short-lived shared fallback keeps add-on, metadata, and OpenSubtitles v3 subtitles available for every source. Duplicate tracks are removed and preferred-language tracks are listed first; the host player controls how source and quality filters are displayed.
- Torrent releases expose subtitles that AnymeX/TorrServer provide with the stream; sidecar files packed inside a torrent are not currently surfaced by the host. MKV-embedded subtitles come from the player under its Embedded tab.
- Unavailable metadata placeholders (such as an announced next season listed only as an unreleased `Episode 1`) are left out of the episode list. Placeholder entries without availability, air date, or overview are skipped while real and scheduled episodes are kept.
- Ratings supplied by metadata are included in the extension description. The host's separate rating badge is not extension-controlled by the available `SAnime` API.

## Commands

```bash
./gradlew :src:all:duckstreams:compileDebugKotlin
./gradlew :src:all:duckstreams:assembleRelease
```

See the repository [README](../../../README.md) for setup and [DEBUG.md](../../../DEBUG.md) for diagnostics.
