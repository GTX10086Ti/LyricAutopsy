# Ticket 35 — waveform reuse across a real offline restart (device evidence)

Device evidence for **Ticket 22** (one prepared envelope reused by every practice
context) and **Ticket 23** (the stored envelope surviving the process), covering
P18 and P19. It is kept separately from the earlier regression record: the
existing repository-recreation tests (`PracticeWaveformRestartDeviceTest`,
`WaveformReviewSharingDeviceTest`) stay as the fast, fake-decoder coverage, and
this record is the real-recording, real-process, real-trace run.

## Device and build

| | |
| --- | --- |
| Device | MuMu emulator, `V2241A`, `ro.build.fingerprint=vivo/PD2241/PD2241:15/V417IR/1407:user/release-keys` |
| Android | API 35 (Android 15), `x86_64` |
| Serial | `127.0.0.1:16384` (`ANDROID_SERIAL`), never `emulator-5554` |
| App | `com.lyricautopsy.app`, debug build from `:app:assembleDebug`, installed with the androidTest APK |
| Test class | `com.lyricautopsy.app.library.Ticket35WaveformRestartDeviceTest` |
| Host | JDK 17 (`C:/LAENV/jdk-17`), `ANDROID_HOME=C:/LAENV/android-sdk`, `GRADLE_USER_HOME=C:/LAENV/gradle` |

## Recording

A real 16-bit PCM RIFF/WAVE file written by the shared test fixture
(`writeWavFixture`) on the device, at
`/data/user/0/com.lyricautopsy.app/files/ticket35/ticket35-recording.wav`
(1 728 044 bytes, 48 kHz mono, 18 s = 864 000 frames). Three full-scale impulses
sit at frames 336 000 / 432 000 / 624 000, i.e. **7.00 s, 9.00 s, 13.00 s**, so
the line-3 window (7.2–10.8 s) and the line-4 window (12.0–15.0 s) both carry a
sound. The file is created once and reused by every later process; rewriting it
would change its size/mtime, which is part of `RecordingIdentity` (Ticket 22), and
the cache could not be hit.

Peaks are decoded by the **production** `AndroidPracticeWaveformLoader` (raw PCM
track, folded directly from the extractor) and stored by the **production**
`fileWaveformEnvelopeStore(context)` under the app's own `cache/practice-waveform`
directory, with the **production** `AndroidRecordingAccessProbe` and
`sharedPreferencesWaveformRevisionStore`. Only the loader is wrapped — to count
`load` calls and to bracket them with a device trace — never replaced.

## Run sequence

The class is deliberately **not** runnable in one process: each method is one
instrumented invocation, and the app is force-stopped in between so the second
run is a new process. `-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`
keeps the app (and therefore its cache, its recording and the evidence file)
installed between runs.

```powershell
$env:JAVA_HOME='C:/LAENV/jdk-17'; $env:ANDROID_HOME='C:/LAENV/android-sdk'; $env:GRADLE_USER_HOME='C:/LAENV/gradle'
$env:ANDROID_SERIAL='127.0.0.1:16384'
$adb='C:/LAENV/android-sdk/platform-tools/adb.exe'

# 1. seed: empty cache, one real decode from a cold open
.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true `
  "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.library.Ticket35WaveformRestartDeviceTest#prepareRealRecordingFromAnEmptyCacheAndReuseItAcrossContexts"

& $adb shell am force-stop com.lyricautopsy.app
# 2. new process: song detail cold open, line change, lexeme context
.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true `
  "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.library.Ticket35WaveformRestartDeviceTest#aNewProcessShowsTheStoredPeaksInSongDetailWithoutADecode"

& $adb shell am force-stop com.lyricautopsy.app
# 3. new process: revealed review answer of the same passage
.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true `
  "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.library.Ticket35WaveformRestartDeviceTest#aNewProcessShowsTheStoredPeaksInARevealedReview"

& $adb shell am force-stop com.lyricautopsy.app
# 4. new process: evict the entry, rebuild, check peaks/clip/preferences
.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true `
  "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.library.Ticket35WaveformRestartDeviceTest#anEvictedEntryRebuildsTheSamePeaksClipsAndPreferences"
```

A class-wide run (`...RunnerArguments.class=...Ticket35WaveformRestartDeviceTest`)
passes the prepare method and **skips** the three verify methods through
`Assume` ("run prepare… first", then "run this method in a fresh invocation
after `adb shell am force-stop`"), so CI cannot report restart evidence it does
not have. Verified from a clean state: `tests=4, failures=0, skipped=3`.

Device settings: nothing was changed for these runs (no font scale, night mode,
window size or network change); the recording is a local file and playback was
not started by any of the four methods.

## Measured timings

"First peaks" is wall time from the learner action to the editor's ready status
(`practice_waveform_status` / `lexeme100_practice_waveform_status` /
`review301_practice_waveform_status`). "Decoder calls" is the count of
`PracticeWaveformLoader.load` calls in that process. Peak column is the first
drawn column of the slider bitmap (P18 alignment).

| Phase | Process | Context | First peaks | Decoder calls | Peak column |
| --- | --- | --- | --- | --- | --- |
| 1 seed (empty cache) | 42742 | cold open — **one real decode, 40 ms** | 422 ms | 1 | 89 |
| 1 seed | 42742 | line change | 332 ms | 1 total | 233 |
| 1 seed | 42742 | lexeme context | 367 ms | 1 total | 89 |
| 2 restart | 43004 | cold open | 417 ms | **0** | 89 |
| 2 restart | 43004 | line change | 335 ms | **0** | 233 |
| 2 restart | 43004 | lexeme context | 358 ms | **0** | 89 |
| 3 restart | 43270 | revealed review | 208 ms | **0** | 79 |
| 4 eviction | 43527 | cold open after eviction — **one rebuild decode, 47 ms** | 418 ms | **1** | 89 |

The three pids differ, and each verify method refuses to measure in the seed's
own process (`Assume`: `prepare.pid != myPid()`), so "the same repository in
another object" cannot pass as a restart. Store entry: 3 736 bytes (1 800 intervals × 2 B + header) in every phase;
a cache hit does not rewrite it.

## Peak identity

`preparedEnvelope` after the restart equals the seed's decoded envelope:
1 800 intervals of 10 ms, `durationMs = 18 000`, peaks exactly `0` everywhere
except **interval 700, 900 and 1 300 = 1.0** (the 7 s, 9 s and 13 s impulses).
Both the seed's decoded array and the published entry (read back through
`FileWaveformEnvelopeStore.read`) are recorded in
[`t35-evidence.properties`](t35-evidence.properties) and compared in every verify
method (tolerance 2e-5 = one 16-bit step, since the store quantises peaks).
Slider columns for the same passage are identical across processes: 89 in song
detail (both before and after the restart, and after the rebuild), 79 in review.

## Eviction and rebuild

Phase 4 deletes the entry file (the platform reclaiming the disposable cache),
then opens the same line: exactly **one** decode (47 ms) and the entry is
republished at the same 3 736 bytes, decoding back to the same peaks. A real
`practice_clips` row (`Ticket 35 passage`, 7 000–9 000 ms) inserted into a
file-backed Room database in phase 1 is still there, and the production
preferences still hold `layout=waveform`, `speed=0.75`, `repeatCount=3`.

## Trace evidence

### What the device cannot record

MuMu exposes no media or codec trace source — probe output in
[`t35-trace-availability.txt`](t35-trace-availability.txt):

* `atrace --list_categories` lists 35 categories; the only media-adjacent ones are
  `audio` and `video`. There is **no `media` or `codec` category**, so
  MediaCodec/MediaExtractor ATRACE tags cannot be enabled.
* The kernel exposes **no `atrace` event group** at all
  (`ls /sys/kernel/tracing/events | grep -i atrace` → no match, 98 groups), so
  even a hand-written ftrace configuration cannot pull ATRACE spans for a library
  that emits them.
* `available_events` contains **0** events matching `codec`, `media` or
  `extractor`, so MediaCodec's own ftrace tracepoints (`media_codec_*`) do not
  exist here, and perfetto's data-source list has no `android.media.*` source
  (only `linux.ftrace`, …).
* The recording is a raw PCM WAV, which the loader folds straight from the
  extractor so no `MediaCodec` is configured for it even where tracing exists.

Consequently the "no second full decode" claim cannot be shown as a MediaCodec
session count on this emulator. It is instead shown at three levels:

1. **Call counts** — 0 `load` calls in the two restarted processes and in the
   review context; 1 in the seed and 1 after eviction (table above).
2. **App-level device trace** — each context is bracketed with
   `Trace.beginSection("t35:measure")` and every decode with
   `Trace.beginAsyncSection("t35:decode", n)`, captured with
   `atrace --async_start -a com.lyricautopsy.app -b 8192 sched freq` and
   `atrace --async_dump -b 8192`:

   | trace | context spans | decode spans |
   | --- | --- | --- |
   | [`t35-seed.atrace.txt`](t35-seed.atrace.txt) | 3 | **1** (`S … F` inside the first) |
   | [`t35-cachehit.atrace.txt`](t35-cachehit.atrace.txt) | 3 | **0** |
   | [`t35-review.atrace.txt`](t35-review.atrace.txt) | 1 | **0** |
   | [`t35-rebuild.atrace.txt`](t35-rebuild.atrace.txt) | 1 | **1** |

   In the seed the decode span starts at `13259.301250` on `DefaultDispatch` and
   ends at `13259.342089` — the cold-open measure (`13259.338198`) begins 4 ms
   before the decode finishes, i.e. the wait really is waiting on that decode.
   In the rebuild trace the same shape appears once
   (`13309.364433` → `13309.412253` around the single measure). No decode span
   exists anywhere in the cache-hit or review traces.
3. **Store and pixel identity** — same entry bytes, same 1 800 peak values, same
   drawn columns (previous section).

The four `.atrace.txt` files are excerpts of the app's own sections from raw
captures of 130 000–197 000 ftrace lines; the raw dumps are not committed.

## Unavailable checks

* MediaCodec/MediaExtractor session tracing (see above) — unavailable on MuMu, and
  not applicable to a raw PCM fixture.
* A real offline network state was not needed and not changed: the recording and
  its cache are local files, and none of the four methods touches the network. The
  "offline" part of P19 is exercised as "no network is required" rather than by
  toggling `svc wifi`; no device setting was modified or restored.
* Audio playback was not verified by ear (practice playback is not started by
  these methods, and no audible check was recorded).

## Risks

* The four methods must run in four invocations; a single-process run skips the
  three verify methods (by design, with an explicit message). A CI job that wants
  this evidence has to script the `am force-stop` sequence.
* Timings are one emulator's wall-clock numbers on a debug build; they are logged
  and recorded, never asserted, so a classifier regression cannot fail the test —
  only a decode on a cache hit, a changed peak or a lost clip/preference can.
* The fixture is a synthetic PCM tone-less impulse file: it proves alignment and
  reuse, not that a lossy codec's priming offset is handled (that is Ticket 20/21
  coverage with a real file).
