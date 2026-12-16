# DuckStreams module

Phase 1 bridge between AnymeX and a Stremio-protocol stream addon configured for Duck Streams / AIOStreams + TorBox.

## Settings

- `Duck Streams manifest URL`: the first line supplies streams; any additional lines are checked for subtitle resources.
- `Metadata manifest URL`: optional; defaults to the selected AIOMetadata Stremio add-on. Catalog search, title details, season/episode data, and IMDb ratings come from this metadata provider.
- `Preferred language`: defaults to `en`; matching stream metadata is marked preferred and matching subtitle tracks are listed first. Leave blank to disable prioritization.
- `Stream title style`: defaults to `Minimal (iOS-style)` — a quiet two-line label with monochrome glyph icons and light separators instead of colour emoji. Choose `Emoji` for the badge-style icons. The host app draws the source list itself, so glass/icon rendering is controlled there.
- Streams come from the first configured addon. Subtitle tracks are fetched from configured addons that advertise the Stremio `subtitles` resource; the host player controls how source and quality filters are displayed.
- Ratings supplied by metadata are included in the extension description. The host's separate rating badge is not extension-controlled by the available `SAnime` API.

## Commands

```bash
./gradlew :src:all:duckstreams:compileDebugKotlin
./gradlew :src:all:duckstreams:assembleRelease
```

See the repository [README](../../../README.md) for setup and [DEBUG.md](../../../DEBUG.md) for diagnostics.
