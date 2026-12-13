# R1 maintenance fix — production yt-dlp auto-update (2026-12-13)

**Symptom:** YouTube links suddenly failed to add/play — toast with the fallback-ladder
hint. Not network (phone pinged youtube.com fine; desktop reproduced deterministically).

## Diagnosis

- The app's bundled yt-dlp **2025.11.12** (youtubedl-android 0.18.1, `res/raw/ytdlp`) got
  **no muxed formats** from any default client — YouTube's SABR-only rollout
  (yt-dlp#12482) → `-f "best[height<=720]/best"` matches nothing →
  `Requested format is not available` (identical on desktop and Redmi logcat).
- Client matrix (no cookies / no PO token): only `android_vr` still *lists* itag 18 and its
  URL **403s** (GVS PO token); split DASH (134+140) fetches fine (HTTP 206).
- The documented D2 mitigation ("self-updates in-app via `updateYoutubeDL` when YouTube
  breaks extraction") existed **only in the debug `SpikeActivity`** — production never
  called it. Phase 3's YouTube regression check had been a cache hit, masking the breakage.

## Fix

- `YtDlpExtractor`: when extraction fails → `updateYoutubeDL(STABLE)` + one retry
  (24 h cooldown; `CancellationException` rethrown untouched; only extraction failures
  trigger the refresh — mapping errors propagate immediately). Both call sites (add flow
  + player re-resolve) share the singleton extractor, so both are covered.
- Deleted the duplicate, buggy `extractVideoId` (`indexOf(...) ?: return null` never
  fired — `-1` produced garbage ids) in favor of the already-tested
  `extractYouTubeVideoId` (`library/UrlKind.kt`).
- `resolving_link` string now honest: resolve takes ~70 s (new binary probes several
  clients + JS challenges), not 30–60 s.

## Verification

- `./gradlew clean` → `assembleDebug` + `testDebugUnitTest` **143/143** + `lintDebug`
  **0 errors** (22 warnings: 11 time-based `NewerVersionAvailable`, rest pre-existing;
  none in changed files).
- Installed on Redmi `94d32c7b7d78`; staged the stale-binary scenario (deleted refreshed
  binary + prefs record, cold start) → observed the exact production chain in logcat:
  first `getInfo` fails → `yt-dlp update: DONE` → retry succeeds → **Added** → plays →
  cached (`yt|<id>|18`). Owner-confirmed end-to-end; LOCAL + DIRECT spot-checks pass (R16).

## Notes / limits

- Resolve ≈70 s; the first failure of a day may roughly double that (update + retry).
- The updater decides via SharedPreferences `dlpVersion`, **not** the binary file. Normal
  flows keep prefs and `no_backup/youtubedl-android/yt-dlp/` in sync; a manually deleted
  binary with current prefs makes it answer `ALREADY_UP_TO_DATE` and refuse to restore
  (self-heals only after the prefs record is reset).
- If a future rollout breaks even the refreshed binary: POT ladder
  (`mweb`/`android_vr` + bgutil server on :4416, R15 recipe) is the documented fallback;
  beyond that sits a D3 discussion (merge video-only + audio-only) — owner gate.
