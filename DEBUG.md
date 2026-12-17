# Debugging DuckStreams in AnymeX

DuckStreams does not print manifest URLs, API keys, or TorBox tokens. Do not add logging that exposes them, and do not paste a manifest URL into a bug report.

## 1. Capture useful logs

Connect the device with ADB, reproduce the problem, then capture:

```bash
adb logcat -c
adb logcat -s AnymeX_Hoster RuntimeBridge AndroidRuntime
```

If AnymeX uses a different process name, capture everything and filter later:

```bash
adb logcat > duckstreams-logcat.txt
```

Before sharing a log, search it for `manifest`, `token`, `torbox`, and your addon hostname, and remove any matching lines. Never share a full manifest URL: it can contain your TorBox API key.

## 2. Check the common cases

### Repository does not appear

- The AnymeX repository URL must be the raw `index.min.json` URL, not a GitHub page URL.
- The URL must use the `repo` branch.
- Open the URL in a browser first. It must return a JSON array beginning with `[`.
- Re-run **Release DuckStreams** and check that both the build and publish jobs are green.

### Search or posters are missing

- Confirm the metadata manifest URL ends in `/manifest.json` if you configured a custom metadata provider.
- Leave the metadata field empty to use AIOMetadata.
- Search for a plain title such as `Inception` or `The Mentalist`; punctuation-heavy searches can return fewer results.
- Confirm the device can reach both your playback add-on and the selected metadata provider.

### Seasons or episodes are missing

- Confirm the selected metadata provider returns `videos` for the series; DuckStreams does not fall back to Cinemeta.
- Season 0 specials are retained when the provider supplies them.
- AnymeX episode names are `Episode N - Episode Title` for anime and `Season N - Episode M - Episode Title` for live-action TV; anime specials use `Special N - Title` and TV specials use season 0.
- With `Show stream diagnostics` enabled, look for `media-resolve`, `episode-map`, and `stream-map` log lines. They show the canonical media id/type, requested season/episode/absolute coordinates, and whether streams were kept or dropped as explicit mismatches or unconfirmed.

### Playback says no direct streams were found

This is the expected Phase 1 error when the addon returns only magnets or TorrServer links.

- Confirm the stream addon is configured with TorBox and returns cached/direct links.
- Confirm the addon manifest lists the `stream` resource for the title's type (`movie` or `series`).
- Check the addon directly with its `/stream/...` endpoint if you can do so without exposing credentials.
- Phase 1 uses the first stream manifest only. A broken second manifest does not affect playback, but the first one must work.

### A manifest URL is rejected

- The URL must be `https://.../manifest.json` or `stremio://.../manifest.json`.
- `http://` is not accepted for addon manifests.
- Remove spaces, quotes, and line wrapping around the pasted URL.

## 3. Report a problem without leaking secrets

Include:

- AnymeX version and device/Android version.
- Title, media type (movie or series), season, and episode.
- The exact on-screen error.
- Whether Cinemeta or a custom metadata addon was configured.
- Relevant `AnymeX_Hoster` or `RuntimeBridge` lines **after redacting URLs, tokens, and hostnames**.

Do not include:

- The manifest URL or any part of its query string.
- TorBox API keys, addon configuration URLs, or playback URLs.
- Your keystore or GitHub Actions secrets.

## 4. Current scope and limitations

DuckStreams uses one configured add-on for video streams and does not merge streams across add-ons. It accepts direct HTTP(S) stream URLs; magnet, info-hash, and TorrServer playback are not supported. Subtitle tracks are read from configured add-ons that advertise the Stremio `subtitles` resource. Metadata and episode completeness depend on the selected provider, and AnymeX controls its own player filters and title-rating badge.
