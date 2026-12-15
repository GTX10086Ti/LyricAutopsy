# Listening practice — device verification

Results below are recorded separately from the P01–P20 joint regression in
[TODO.md](TODO.md). Screenshots and traces are evidence for the stated device and build only.

## Ticket 34 — narrow-width reachability and visual comparison

**Device and build**

| Item | Value |
| --- | --- |
| Device | V2241A (MuMu emulator), Android 15 / API 35, `127.0.0.1:16384` |
| Display | `wm size 720x1280`, 360 dp layout width |
| Build | `:app:debug` from this ticket's commit |
| Themes | light and dark, `cmd uimode night no/yes` |
| Text | 1.0× and 1.3× system font scale |

**Automated evidence**

| Check | Test |
| --- | --- |
| Adjacent rows and the three actions each have a ≥48 dp target, including at 1.3× | `Ticket34TouchTargetDeviceTest.lyricRowsAndActionsHaveIndependent48DpTargetsAtNarrowWidth` |
| Left/right edge taps activate only 原句, 单句循环 or 精听 | `Ticket34TouchTargetDeviceTest.boundaryTapsActivateOnlyTheIntendedAction` |
| Spoken names, A/B focus, nudge, full-scale toggle, speed, count, gap, save and stop | `Ticket34TouchTargetDeviceTest.spokenNamesFocusAndNamedPracticeControlsAreExposed` |
| Vertical scrolling and the active end-time input stay reachable with the keyboard open in all three layouts | `Ticket34VisualDeviceTest.keyboardReachabilityWaveform/Compact/Words` |

**Screenshots (360 dp, 720×1280)**

| State | Light 1.0× | Light 1.3× | Dark 1.0× | Dark 1.3× |
| --- | --- | --- | --- | --- |
| Collapsed | [PNG](screenshots/t34_collapsed_light_1.0_360dp.png) | [PNG](screenshots/t34_long_japanese_collapsed_light_1.3_360dp.png) | [PNG](screenshots/t34_collapsed_dark_1.0_360dp.png) | [PNG](screenshots/t34_collapsed_dark_1.3_360dp.png) |
| Expanded, Waveform | [PNG](screenshots/t34_expanded_light_1.0_360dp.png) | [PNG](screenshots/t34_expanded_light_1.3_360dp.png) | [PNG](screenshots/t34_expanded_dark_1.0_360dp.png) | [PNG](screenshots/t34_expanded_dark_1.3_360dp.png) |
| Keyboard open | — | [Waveform](screenshots/t34_keyboard_waveform_light_1.3_360dp.png) · [Compact](screenshots/t34_keyboard_compact_light_1.3_360dp.png) · [Words](screenshots/t34_keyboard_words_light_1.3_360dp.png) | — | — |

Compact variants and the other layouts at 1.0× light:
[options closed](screenshots/t34_compact_options_closed_light_1.0_360dp.png) ·
[options open](screenshots/t34_compact_options_open_light_1.0_360dp.png) ·
[Waveform](screenshots/t34_layout_waveform_light_1.0_360dp.png) ·
[Words](screenshots/t34_layout_words_light_1.0_360dp.png).

**Comparison with the storyboard**

- The selected line keeps one action row; 原句, 单句循环 and 精听 retain distinct hit areas instead of sharing the row edge. The selected row keeps its highlight and the adjacent lines stay readable/selectable, matching the reading-first intent of the storyboard.
- At 1.0× the Waveform editor (layout selector, A/B times, slider, nudge buttons, audition, loop, save and reset) fits within the scrollable area. At 1.3× the long Japanese line wraps to five lines and the lower editor controls move below the viewport; vertical scrolling reveals them without moving A/B or focus.
- Compact hides speed, repeat count, gap and automatic audition behind 跟读选项. Opening it pushes the speed rows below the fold at 360 dp; scrolling reveals them. This matches the storyboard's compact intent of keeping the range and primary actions first.
- Both themes use the same structure and remain legible; no control depends on color alone (selected chips also carry selection semantics and border/weight).
- **Floating 回到顶部:** it stays at the spec-defined bottom end and, at some scroll positions (notably Compact with options open), overlaps part of 保存. The review follow-up added `Ticket34TouchTargetDeviceTest.saveStaysTappableWhenReturnToTopFloatsOverTheOpenEditor`, which reproduces the overlap, scrolls until the bounds are clear, then clicks 保存 and asserts the naming sheet. The control remains genuinely reachable; the captured screenshot intentionally shows the overlapping offset.
- Screen captures show the initial viewport, so lower controls can look cut at the bottom edge. That is the scroll boundary, not a fixed inner height; the keyboard tests move the list and bring the active input back.

## Ticket 35 — real recording, real process restart and trace availability

Full detail: [device evidence record](traces/ticket35-device-evidence.md). Harness:
`Ticket35WaveformRestartDeviceTest`, four methods run in four separate instrumented
invocations with `adb shell am force-stop com.lyricautopsy.app` between them.

**Recording and cache**

- Real 18 s, 48 kHz mono 16-bit WAV (1 728 044 bytes) with full-scale impulses at
  7, 9 and 13 s; production `AndroidPracticeWaveformLoader`, production file
  envelope store, access probe and revision store. Cache starts empty.
- Four run sequence reproduced: seed (pid 42742), force-stop, song-detail restart
  (43004), force-stop, review restart (43270), force-stop, eviction (43527).
  The verify methods refuse to run in the seed's own pid.

| Phase | Context | First peaks | Decoder calls | Peak column |
| --- | --- | --- | --- | --- |
| Seed, empty cache | cold open (one 40 ms decode) | 422 ms | 1 | 89 |
| Seed | line change | 332 ms | 1 total | 233 |
| Seed | lexeme context | 367 ms | 1 total | 89 |
| New process | cold open | 417 ms | **0** | 89 |
| New process | line change | 335 ms | **0** | 233 |
| New process | lexeme context | 358 ms | **0** | 89 |
| New process | revealed review | 208 ms | **0** | 79 |
| New process after eviction | cold open (one 47 ms rebuild) | 418 ms | **1** | 89 |

- Stored and decoded arrays are identical: 1 800 × 10 ms intervals with peaks only
  at intervals 700, 900 and 1 300. Entry size 3 736 B before and after; the evicted
  entry is republished byte-for-byte at the same size. The saved clip
  `Ticket 35 passage` (7 000–9 000 ms) and preferences (`waveform`, 0.75×, 3
  passes) survive the rebuild.

**Trace evidence and the limit**

- App-level device ATRACE (`atrace --async_start -a com.lyricautopsy.app`) brackets
  every measure and every `PracticeWaveformLoader.load`. Excerpts:
  [seed](traces/t35-seed.atrace.txt) has 3 measures and **1** decode span;
  [cache hit](traces/t35-cachehit.atrace.txt) has 3 measures and **0** decode spans;
  [review](traces/t35-review.atrace.txt) has 1 measure and **0** decode spans;
  [rebuild](traces/t35-rebuild.atrace.txt) has 1 measure and **1** decode span.
- **Unavailable:** MediaCodec/MediaExtractor-level tracing. MuMu exposes no
  `media`/`codec` atrace category, no ATRACE ftrace event group, 0 codec/media/
  extractor ftrace events, and no `android.media.*` Perfetto source (see
  [probe output](traces/t35-trace-availability.txt)). The fixture is raw PCM, so it
  never configures MediaCodec. The media-codec half of P19's trace check is
  **unverified on this emulator**; it needs a device with media tracing. The
  ticket is closed with that explicit hardware exception, while the cache-hit
  behaviour itself is proven by the app-level zero-decode trace and peak identity.
- Offline behaviour is exercised as "no network is required" rather than by
  toggling connectivity: the recording, cache and database are local files and the
  run makes no network call. Audible playback was not evaluated.
