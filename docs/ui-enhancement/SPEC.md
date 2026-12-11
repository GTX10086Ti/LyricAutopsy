# UI Enhancement Spec — LyricAutopsy

**Status:** Approved for implementation on 2026-12-12 after owner review of [STORYBOARD.html](STORYBOARD.html).

**Implementation plan:** [UI Enhancement TODO](../plans/ui-enhancement/TODO.md).

The original device and source reviews are referenced as `docs/research/device-ui-review.md` (B1–B2, H1–H9, M1–M13) and `docs/research/project-ui-analysis.md`. Those files and the baseline screenshots are unavailable in this checkout.

## Problem Statement

On a real device the app's core learning loop is broken. On the song detail screen the lyric line list and the lexeme list are pushed off-screen and the screen does not scroll, so a learner can only ever see the first lyric line and can never browse the vocabulary extracted from a song (B1, B2). Around that, the app still behaves like a workbench for its developers: the bottom navigation does not show which tab is active (H1), the app ignores the system dark theme and flips against the dark system file picker (H2), internal identifiers and jargon (raw content URI, UUID, external ID, source fingerprint, "媒体：健康", "Surface / Lexeme", ticket numbers) are shown as primary UI (H3), and two backup/migration accordions sit permanently above every screen title and can take almost half the viewport (H4).

The import and review flows work end to end but mislead: the file pickers accept any file type (H5), the import progress card keeps saying "waiting for files" after both files are chosen and parsed and reports a finished import as "phase 4 of 5" (H6), the save button stays enabled after a successful import (H7), the review detail shows no meaning and two contradicting "释义来源" lines (H8), and whole-song playback has no progress, time or seek control and never moves the current lyric line (H9). Secondary screens show duplicated titles, stale placeholder copy, four different fallbacks for a missing song title, inconsistent text fields, near-invisible disabled buttons, low-contrast selected chips and an empty review round that offers a primary-styled "back" action (M1–M13).

## Solution

A single UI enhancement pass over the existing Compose UI, with no change to the domain model, database schema or permissions:

1. **Reachability first.** Every screen body becomes a scrollable column (or a bounded column whose list takes the remaining height). The song detail screen is restructured so that the line list and the lexeme list are always visible or reachable, with working previous/next line controls, and stays usable at 1.3x system font scale.
2. **A real app shell.** Bottom navigation shows icons, an indicator and selected semantics. Full-library backup and migration open from the top-bar overflow in a bottom sheet. Song-scoped operations open from the song-detail overflow. Review sessions and search use focused pages with only their own controls.
3. **A small design system.** Light and dark color schemes following the approved dark "lyric workbench" direction, typography and spacing tokens, and shared components (top bar, section card, labeled value row, one text-field style, empty state, state banner, chips with an unmistakable selected state, icon buttons with content descriptions).
4. **Clean user-facing copy.** One fallback for missing title/artist (derived from the file name or LRC tags when available), no internal identifiers or jargon in primary UI, diagnostics behind a disclosure, no stale placeholder text.
5. **Honest state and feedback.** MIME-filtered pickers with inline validation errors, an import progress card that reflects the real step, a save button that cannot re-import after success, one meaning-source line in the review detail, and a minimal playback transport whose position drives the current lyric line.

## User Stories

1. As a learner, I want the song detail screen to keep the lyric line list visible or reachable by scrolling, so that I can move to any line of the song.
2. As a learner, I want working previous-line and next-line controls next to the current line, so that I can step through the song without depending on the list.
3. As a learner, I want the lexeme list of a song to be the first thing on the 词条 tab, so that I can browse the words extracted from that song.
4. As a learner, I want the export and transfer actions on the song detail screen to live in an overflow menu, so that they do not push the vocabulary list out of view.
5. As a learner, I want the context card and the playback card to be compact, so that the list gets the remaining height.
6. As a low-vision learner, I want every screen to remain fully usable at 1.3x system font scale, so that no content is cut off when I enlarge text.
7. As a learner, I want the bottom navigation to show which tab is active with an icon and an indicator, so that I always know where I am.
8. As a screen-reader user, I want the active tab to be exposed as selected, so that I know which destination I am in.
9. As a learner, I want backup and migration to live in one place that I open deliberately, so that they never cover the screen I am working on.
10. As a learner, I want the review session to hide the backup links, search and bottom bar, so that I can focus and cannot lose my round with a stray tap.
11. As a learner, I want search to replace the page content instead of pushing it down, so that the results are the only thing on screen.
12. As a screen-reader user, I want each screen title to be exposed as a heading, so that I can navigate by heading.
13. As a night-mode learner, I want the app to follow the system dark theme, so that it does not glare at night and does not flip against the dark system file picker.
14. As a learner, I want one consistent visual language for color, type, spacing and cards across all screens, so that the app feels like one product.
15. As a learner, I want selected chips and buttons to look clearly selected (fill, border and weight, not color alone), so that I can tell what I picked.
16. As a reviewer, I want the three rating buttons to be visually distinguishable from each other, so that I do not mis-tap "忘记" as "认识".
17. As a learner, I want icons on primary actions such as play/pause, back, search and clear, so that I can recognize them at a glance.
18. As a learner, I want disabled actions to stay legible, so that I know they exist and can find out why they are unavailable.
19. As a learner, I want the save confirmation to say that the song was saved without printing an internal identifier, so that the message means something to me.
20. As a learner, I want the selected-audio card to show the file name and a short permission status instead of a raw content URI, so that I can tell what I picked.
21. As a learner, I want the library card to show title, artist, duration and language only, so that my song list is scannable.
22. As a learner, I want media health to appear only when something is wrong, together with a relink action, so that healthy songs look normal.
23. As a learner, I want the same fallback wording everywhere for a missing title or artist, derived from the audio file name or the LRC tags when they exist, so that my songs are identifiable.
24. As a learner, I want the song detail and the review detail to use plain wording instead of "Surface / Lexeme" style jargon, so that I understand what I am looking at.
25. As a learner, I want the home screen to describe what it does today instead of what it will do later, so that I trust it.
26. As a learner, I want the 背词 page title to appear once, so that the page does not look duplicated.
27. As a learner, I want the audio picker to offer only audio files and the lyric picker to offer only text files, so that I cannot pick the wrong file.
28. As a learner, I want an inline error when the file I picked cannot be used, so that I know what to do next.
29. As a learner, I want the import progress card to reflect the real step — audio chosen, lyrics parsed, language confirmed, writing, done — so that I know where the import stands.
30. As a learner, I want the save button to be disabled or replaced after a successful import, so that I cannot import the same song twice by accident.
31. As a learner, I want a clear next action after saving, such as opening the song or importing another, so that I can keep going.
32. As a learner, I want the language gate to explain once why saving is blocked, so that I am not told the same thing in two places.
33. As a reviewer, I want the answer to show the meaning, or to say clearly that there is none, with a single source label, so that I can judge the word.
34. As a reviewer, I want the lyric line the word came from, with the word highlighted, so that I have context for my judgement.
35. As a reviewer, I want an empty round to explain that nothing is due and to offer a way back as a secondary action, so that I am not stuck on a dead end.
36. As a reviewer, I want the progress of the round to be visible as a count and a progress indicator, so that I know how much is left.
37. As a reviewer, I want the pending-judgement hint to say plainly when my rating is recorded, so that I trust that my answer is saved.
38. As a learner, I want a play/pause control with elapsed and total time and a seek bar for the whole song, so that I can navigate the audio.
39. As a learner, I want the current lyric line to follow playback, with a toggle to turn that off, so that I can read along.
40. As a learner, I want the playback status to use plain states such as playing, paused or unavailable, instead of internal labels, so that I understand what the player is doing.
41. As a learner, I want a clear button and a search keyboard action in the search field, so that I can correct a query quickly.
42. As a learner, I want the no-results state to suggest what to do next, so that I am not at a dead end.
43. As a learner, I want loading and empty states to look different on the library and review lists, so that I do not think my data disappeared.
44. As a learner, I want the mixed-language checkbox label to have breathing room from its box, so that the control is readable.
45. As a learner, I want notes, tags and meaning-correction fields to share one text-field style with a sensible keyboard action, so that typing behaves the same everywhere.

## Implementation Decisions

**Scope and constraints**

- Keep the domain model, Room schema, migrations, permissions and offline guarantee unchanged. The existing "no network permission" acceptance check must keep passing. The transport uses the existing playback engine through a narrow UI-facing position, duration and seek interface.
- No new libraries. Everything is built on the Compose Material 3 stack already in the project.
- Navigation stays as it is (local state plus back handling). This pass adds an overflow menu and a bottom sheet; it does not introduce a navigation graph or a ViewModel layer.
- Dynamic color is **not** enabled in this pass: the approved prototype prescribes a specific brand direction (charcoal background, warm-white lyrics, a fluorescent yellow-green accent reserved for the current lexeme, playback focus and key actions, weak borders, low-contrast secondary text), and a wallpaper-derived palette would fight it. This is reversible later.

**Design system**

- A single theme entry point wraps the app and reads the system dark-mode setting; it supplies light and dark color schemes, a typography scale, a spacing scale and shapes. The XML window theme uses matching day and night resources so the window background and system bars match without adding a dependency.
- Spacing and sizes come from the theme's scale instead of inline literals; no fixed maximum heights that can clip scaled text — use minimum heights plus scrolling.
- Shared components: app top bar (title as heading, optional back, optional overflow), section card, labeled value row, one text-field style (single visual treatment, IME action per field), empty state, state banner, chip row with a high-contrast selected state, icon buttons with content descriptions, primary/secondary/tertiary button hierarchy.
- Selected state is never color-only: fill plus border plus weight, and `selected` semantics.
- Minimum interactive size of 48 dp for every control, including custom clickable rows.

**Layout rule (fixes B1, B2, M13)**

- Every screen body is a single scrollable column, or a bounded column in which the list takes the remaining height through a weight. Fixed chrome (top bar, bottom bar) stays outside the scroll.
- No screen may depend on its content fitting the viewport. Reachability is verified at 1.0x and 1.3x system font scale.
- Song detail, 逐句 mode: the top app bar stays fixed. The compact transport, mode switch, context card, line controls and lyric list share one scroll. Put previous/next beside the current lyric context.
- Song detail, 词条 mode: the lexeme list comes first; user-content transfer, grammar-request export and Anki/CSV export move into the overflow menu.

**App shell (fixes H1, H4, M9, M10)**

- Bottom navigation uses real navigation items with icon, label, indicator and selected semantics.
- Full-library backup export and migration import open in the "数据与备份" bottom sheet from the main top-bar overflow. The sheet overlays the page. Song-scoped user-content transfer, grammar-request export and Anki/CSV export belong in the song-detail overflow. The existing transfer and Anki entry points operate globally, so both need verified song scoping before they can ship under single-song labels.
- The review session and the search overlay render without the bottom bar and without the data tools.
- Notices and banners move below the top bar and never stack above the page title.

**Copy and identifiers (fixes H3, M1, M2, M3, M4)**

- Use one display-name policy in the library, bundle summary, detail, search and review. Use an available audio filename or LRC `[ti]` for the title and available LRC `[ar]` for the artist when corresponding metadata is missing. Use "未命名歌曲" and "未知歌手" when the relevant information is unavailable. Existing songs need no backfill. The current LRC importer does not expose those tags, and some saved songs have no recoverable filename.
- Removed from primary UI: raw content URI, saved-track UUID, external ID, source fingerprint, media health when healthy, "Surface / Lexeme" mapping line, "Track Bundle", "relink", "Manifest", ticket references, and the stale "后续将…" placeholder copy.
- The audio card keeps the file name and a short permission badge; the library card keeps title, artist, duration and language; health appears only when unhealthy, with the relink action.
- The export preview renders the counts once, in a structured form.
- Diagnostics that must remain reachable (identifiers, fingerprints, permission detail) live behind a "诊断信息" disclosure in the data surface.
- The 背词 page shows its title once.

**Import flow (fixes H5, H6, H7, M11, M12)**

- Both file pickers request a MIME filter (audio for the song, text for the lyrics); the picked file is validated and an inline error is shown when it cannot be used.
- The progress card is driven by an explicit pipeline step (no file → audio chosen → lyrics parsed → language confirmed → writing → done, plus failure with its stage and next action) instead of a state label with "N/5" numbering.
- After a successful import the save button is disabled and replaced by next actions (open the song / import another).
- The language gate states its reason once.
- The "选择本地音频" button becomes a secondary "重新选择" once a file is chosen.

**Review flow (fixes H8, M7, M8)**

- Meaning and meaning-source are resolved once and rendered once; when no gloss exists the screen says so once and shows the lyric line as the only context.
- The round shows a progress indicator next to the count; the empty round uses a secondary action for "返回复习首页"; the three ratings are visually distinct.
- The pending-judgement hint states plainly that the rating is recorded on "下一词".
- Back with a pending judgement asks the learner to continue or discard that pending judgement and exit. Already recorded ratings remain saved.
- The recall prompt and lexeme list use the lexeme. Highlight the actual occurrence in the original lyric in the answer context.

**Playback (fixes H9)**

- The playback card gains a play/pause icon button, elapsed and total time, and a seek bar.
- The current lyric line follows the playback position, with a "跟随播放" toggle that defaults to on. Tapping a lyric row, previous or next selects a line for reading, pauses automatic following and leaves audio playing at its current position. Re-enable following to return to the line at the current playback position. The seek bar changes audio position.
- Status text is reduced to user-facing states (playing, paused, unavailable, error with retry).

**Accessibility**

- Screen titles are headings; icons have content descriptions; tabs, chips and toggles expose selected/toggled state; status changes keep their live regions; no state depends on color alone.

## Testing Decisions

A good test asserts what a user can observe — the semantics tree, visible text, enabled/selected/toggled state, and whether a control can be reached — and never the modifiers or internal state that produced it.

Seams, in order of preference:

1. **Composable-level Compose UI tests with a compose rule and test tags (existing seam, primary for component behavior).** Covers: chip and rating selected states, save button disabled after success, pipeline progress text, single meaning-source line, text-field keyboard actions, empty and loading states, copy assertions (no URI/UUID/identifier text in the rendered tree), MIME filter inputs of the picker contracts.
2. **App-shell level with the activity compose rule and Hilt (existing seam, required for the blockers).** The current per-screen tests mount a screen composable in a full-size container, which is exactly why the unreachable line list and lexeme list were not caught. Reachability must be asserted through the real shell: on a fixed-size container, every primary list and action is either displayed or reachable by scrolling, at 1.0x and at 1.3x font scale; the bottom bar exposes exactly one selected item; the data surface opens from the overflow and does not displace page content; the review session shows no bottom bar.
3. **Device contract tests for migration and interop (existing seam).** Existing full-library backup and migration contracts must keep passing. Also verify that each song-scoped action uses only the selected song and preserves the existing interop format.

Prior art to follow: the existing screen tests for track detail, lexeme browsing, review home/recall/rerating, search, audio import, import status, language confirmation, library, migration UI, plus the guardrail and MVP acceptance suites.

If the compose test API cannot override the font scale, the 1.3x reachability check is written as a device test that sets the system font scale and restores it afterwards.

Manual verification: walk through home, review home, search, the data surface, pickers, import to library, both song detail modes, review recall and detail on the emulator. Use the approved storyboard as the walkthrough reference and compare with the original screenshots in `.screenshots/ui-review/` when available.

## Windows Development and Verification Baseline

The following Windows setup was installed and verified on 2026-12-12. Test counts describe the baseline before UI enhancement work.

| Component | Verified configuration |
| --- | --- |
| JDK | Eclipse Temurin 17.0.21.1 at `C:\LAENV\jdk-17`, set as the user `JAVA_HOME` |
| Android SDK | `C:\LAENV\android-sdk`, set as the user `ANDROID_HOME` and configured via `sdk.dir=C:/LAENV/android-sdk` in the checkout's `local.properties` |
| SDK packages | `platforms;android-35`, `build-tools;35.0.0`, and `platform-tools` 37.0.3. AGP also installed and selected Build Tools 34.0.0 for the current project defaults. |
| Gradle | Project Gradle Wrapper 8.9, with user `GRADLE_USER_HOME` set to `C:\LAENV\gradle` |
| Build stack | AGP 8.7.3, Kotlin 2.0.21, KSP 2.0.21-1.0.27, Hilt 2.52, Compose BOM 2024.10.00, Room 2.6.1, Media3 1.4.1 |
| Android levels | `minSdk` 26, `compileSdk` 35, `targetSdk` 35 |
| Test device | Existing MuMu instance, Android 15 (API 35), ADB `127.0.0.1:16384`. ADB may also discover the same instance as `emulator-5554`. The debug APK was installed successfully. |

Run from the repository root in PowerShell. The explicit serial keeps the device run on the verified MuMu connection.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
adb connect 127.0.0.1:16384
$env:ANDROID_SERIAL = '127.0.0.1:16384'
.\gradlew.bat :app:connectedDebugAndroidTest
```

- Unit tests passed 748 of 748. Lint passed with 0 errors and 17 warnings. MuMu instrumentation passed 374 of 374, with no skipped tests.
- Release assembly produced `app/build/outputs/apk/release/app-release-unsigned.apk`. APK inspection confirmed that its manifest does not declare `INTERNET`. The app stores learning data locally and has no cloud sync or hosted LLM dependency.
- For a distributable prerelease, use Build Tools 35.0.0 to align the unsigned APK with `zipalign`, then sign the aligned output with `apksigner` and verify the resulting signature. The local test key is `%USERPROFILE%\.android\debug.keystore`, alias `androiddebugkey`, with the standard debug password `android`. The baseline artifact is unsigned.

## Out of Scope

- Product gaps that are not UI defects: Grammar Pack import UI, a full settings destination, the language filter and "继续学习" card on the 学歌 home, the "全部词条" entry, search over grammar hints, manual timing correction.
- Full localization: moving the hardcoded Chinese strings into resources is a separate effort. This spec only requires that new and changed copy is consistent and centralized.
- Architecture refactors: navigation library, ViewModels, splitting the activity's injected collaborators.
- Dictionary and gloss data. The "no meaning" state is a data gap; only its presentation is fixed here.
- Dynamic color, custom fonts, illustrations, and animations beyond simple state transitions.
- Performance work.

## Further Notes

- Prioritize B1 and B2 because they block the core learning flow. The implementation plan lists the dependencies for the remaining work.
