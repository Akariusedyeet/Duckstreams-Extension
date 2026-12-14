# DuckStreams v1.0

DuckStreams v1.0 is the first product release of the AnymeX bridge for Duck Streams / AIOStreams. The current APK reports extension version **16.8** (extensions-lib 16, version code 8); `v1.0` remains the product release tag.

## Highlights

- **AIOMetadata by default:** Catalogue search and title metadata use the configured Stremio metadata add-on, with AIOMetadata as the default and no Cinemeta fallback.
- **Improved season and episode handling:** Episode coordinates are mapped from provider metadata, episodes are ordered and deduplicated, and future-only episodes are excluded where reliable release dates are available.
- **Specials are preserved:** Provider-supplied season 0 episodes are retained, including specials with incomplete descriptive metadata.
- **IMDb rating handling:** Valid provider-supplied IMDb ratings are shown in the extension description; absent or invalid values are omitted.
- **Search and language improvements:** Search results are filtered and ranked more carefully, and preferred-language hints can prioritize matching streams and subtitle tracks.
- **Playback and diagnostics:** Stream titles include available quality details, subtitle resources are supported, and the setup/troubleshooting guidance distinguishes install, playback, and metadata URLs.

## Compatibility and limitations

- Install in AnymeX by adding the extension repository index after it has been published.
- Configure your own Duck Streams / AIOStreams playback manifest; it may contain credentials and must be kept private.
- The first configured add-on provides video streams; configured add-ons can be checked for subtitles, but streams are not merged.
- Only direct HTTP(S) streams are supported. Magnet, info-hash, and TorrServer playback are outside this release’s scope.
- Metadata completeness depends on the selected metadata provider. The host’s separate rating badge and player filter UI are outside the extension’s control.

## Verification note

Regression tests cover season/episode mapping, season 0 specials, and rating formatting. Run the Android module unit tests and install/test the signed APK in AnymeX before treating runtime behavior as verified. APK signature/structure checks alone do not establish runtime compatibility.
