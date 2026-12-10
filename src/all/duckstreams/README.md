# DuckStreams module

Phase 1 bridge between AnymeX and a Stremio-protocol stream addon configured for Duck Streams / AIOStreams + TorBox.

## Settings

- `Duck Streams manifest URL`: first line is used for streaming in Phase 1. Extra lines are reserved for Phase 2.
- `Metadata manifest URL`: optional; defaults to Cinemeta.
- `Cached / direct links only`: retained for Phase 2. Phase 1 always returns direct URLs only.

## Commands

```bash
./gradlew :src:all:duckstreams:compileDebugKotlin
./gradlew :src:all:duckstreams:assembleRelease
```

See the repository [README](../../../README.md) for setup and [DEBUG.md](../../../DEBUG.md) for diagnostics.
