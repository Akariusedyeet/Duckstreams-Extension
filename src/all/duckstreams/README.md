# DuckStreams module

Phase 1 bridge between AnymeX and a Stremio-protocol stream addon configured for Duck Streams / AIOStreams + TorBox.

## Settings

- `Duck Streams manifest URL`: the first line supplies streams; any additional lines are checked for subtitle resources.
- `Metadata manifest URL`: optional; defaults to Cinemeta.
- `Preferred language`: defaults to `en`; matching stream metadata is marked preferred and matching subtitle tracks are listed first. Leave blank to disable prioritization.
- Streams come from the first configured addon. Subtitle tracks are fetched from configured addons that advertise the Stremio `subtitles` resource; the host player controls how source and quality filters are displayed.

## Commands

```bash
./gradlew :src:all:duckstreams:compileDebugKotlin
./gradlew :src:all:duckstreams:assembleRelease
```

See the repository [README](../../../README.md) for setup and [DEBUG.md](../../../DEBUG.md) for diagnostics.
