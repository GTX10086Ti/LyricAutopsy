# Listening practice — device verification

Results below are recorded separately from the P01–P20 joint regression in
[TODO.md](TODO.md). Traces are evidence for the stated device and build only.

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

**Comparison with the storyboard**

- The selected line keeps one action row; 原句, 单句循环 and 精听 retain distinct hit areas instead of sharing the row edge. The selected row keeps its highlight and the adjacent lines stay readable/selectable, matching the reading-first intent of the storyboard.
- At 1.0× the Waveform editor (layout selector, A/B times, slider, nudge buttons, audition, loop, save and reset) fits within the scrollable area. At 1.3× the long Japanese line wraps to five lines and the lower editor controls move below the viewport; vertical scrolling reveals them without moving A/B or focus.
- Compact hides speed, repeat count, gap and automatic audition behind 跟读选项. Opening it pushes the speed rows below the fold at 360 dp; scrolling reveals them. This matches the storyboard's compact intent of keeping the range and primary actions first.
- Both themes use the same structure and remain legible; no control depends on color alone (selected chips also carry selection semantics and border/weight).
- **Residual visual risk:** 回到顶部 floats at the bottom end and, at some scroll positions (notably Compact with options open), overlaps part of 保存. Scrolling a little further moves 保存 out from under it; the automated keyboard/scroll tests confirm the editor remains reachable. This is recorded rather than hidden; it does not block the ticket's 48 dp and reachability criteria.
- Lower controls can look cut at the bottom edge of the initial viewport. That is the scroll boundary, not a fixed inner height; the keyboard tests move the list and bring the active input back.
