# LyricAutopsy UI Enhancement — TODO

**Spec:** [Approved UI Enhancement Spec](../../ui-enhancement/SPEC.md)

**Storyboard:** [Reviewed interactive walkthrough](../../ui-enhancement/STORYBOARD.html)

For each ticket, verify user-visible behavior through the existing Compose or device test seam. Preserve the existing local-first guarantees, Room schema, migrations, permissions, navigation approach, and dependencies. Use the existing screen and app-shell test seams. Every screen body must allow its primary controls to be reached at 1.0× and 1.3× font scale. Interactive targets must be at least 48 dp.

## Ticket 01 — Reach and select any lyric line

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Let a learner open a song, read the current lyric line, and navigate to any other line on a small screen.

### Acceptance criteria

- [ ] The song title stays in the fixed top bar. The compact playback panel, mode switch, context card, controls, and lyric list share a scrollable body.
- [ ] Selecting a lyric row or using previous and next updates the current lyric and its context. Previous and next are adjacent to the current context, with sensible disabled states at the song boundaries.
- [ ] Through the real app shell in a fixed small viewport, the learner can reach the last lyric row and all line-navigation controls at 1.0× and 1.3× font scale.

---

## Ticket 02 — Browse a song's lexemes

- **Status:** ready-for-agent
- **Blocked by:** Ticket 01
- **What to build:** Let a learner switch the song detail to the lexeme list, open a lexeme, and read the lyric line where it occurs.

### Acceptance criteria

- [ ] The lexeme list is the first content below the song detail mode switch. Playback and lyric context panels leave the lexeme list's initial viewport available to the list.
- [ ] A lexeme row displays the canonical lexeme. Its expanded context uses plain language and preserves the original lyric line and the exact occurrence as sung.
- [ ] The last lexeme and its expanded context are reachable in the app shell at both font scales. Existing song actions stay accessible during the move to the overflow in Tickets 05 and 06.

---

## Ticket 03 — Orient learners in the main navigation

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Give learners an identifiable current destination, a meaningful screen heading, and a focused shell for nested screens.

### Acceptance criteria

- [ ] Every primary destination shows an icon and label. Exactly one bottom navigation item has a visible selection indicator and selected semantics.
- [ ] Each screen exposes its title as a heading. The review home shows its title once, back icons have accessible names, and notices appear below the top bar.
- [ ] The shell can hide primary navigation and data-tool chrome for a focused destination while keeping existing back behavior. Later search and review tickets use this shell configuration.
- [ ] App-shell tests verify both the selected main navigation and a focused destination with the bottom bar hidden.

---

## Ticket 04 — Run full-library backup and migration from the data sheet

- **Status:** ready-for-agent
- **Blocked by:** Ticket 03
- **What to build:** Let a learner open full-library backup or migration on demand from the main top bar and return to the same page after closing the sheet.

### Acceptance criteria

- [ ] The top-bar overflow opens the Data and Backup bottom sheet over the existing page. It preserves underlying content and scroll position, and the permanent backup and migration controls are removed.
- [ ] Full-library backup and migration export, preview, and import remain reachable. The preview renders structured counts once, and existing full-library migration and interop contract tests pass.
- [ ] A collapsed diagnostics disclosure contains the required identifiers, fingerprints, and permission details. The primary sheet and its previews use learner-facing labels.
- [ ] The app-shell test verifies the overlay and dismissal without shifting the page. Temporary entry points for song operations remain reachable until their replacement is functional.

---

## Ticket 05 — Export grammar requests and lexemes for one song

- **Status:** ready-for-agent
- **Blocked by:** Ticket 02
- **What to build:** Let a learner open the current song's overflow from either study mode and export its grammar request or its Anki or CSV content.

### Acceptance criteria

- [ ] Both song detail modes expose the grammar-request and Anki or CSV actions from the top-bar overflow. The actions leave the lyric and lexeme list viewport available for study.
- [ ] With two songs present, even when they share a lexeme, the grammar request and Anki or CSV export include only the selected song's applicable lyrics, lexemes, and context.
- [ ] Export success, cancellation, and failure use plain wording. Existing interop formats and applicable export contract tests remain valid.

---

## Ticket 06 — Transfer learning content for one song

- **Status:** ready-for-agent
- **Blocked by:** Ticket 05
- **What to build:** Let a learner transfer the current song's learning content from the song overflow and understand which song the transfer affects.

### Acceptance criteria

- [ ] The transfer entry uses the song overflow from both study modes. Its preview identifies the relevant song and shows the applicable counts once.
- [ ] In a two-song fixture, only the selected song's transferable notes, tags, and meaning corrections are included or applied. Existing identity matching and the transfer format are preserved.
- [ ] An incompatible or cancelled transfer does not modify either song. Successful transfer leaves the other song's content intact and gives a plain-language result.

---

## Ticket 07 — Study and edit comfortably in either system theme

- **Status:** ready-for-agent
- **Blocked by:** Ticket 03
- **What to build:** Let learners read and edit their learning content in a consistent interface that follows the system's light or dark setting.

### Acceptance criteria

- [ ] The window, system bars, and Compose UI follow the system theme with fixed light and dark palettes. Wallpaper changes leave the brand palette intact. Accent use follows the storyboard.
- [ ] Study and editing flows use shared typography, spacing, cards, labeled rows, banners, empty states, and button hierarchy. Remaining screens adopt the same primitives as their feature tickets land.
- [ ] Notes, tags, and meaning corrections use the same field style, retain their existing save behavior, and expose suitable keyboard actions.
- [ ] Selection uses fill, border, and weight as well as selected or toggled semantics. Disabled actions stay legible, icon buttons have meaningful names, and status changes retain live-region announcements.

---

## Ticket 08 — Pick files, confirm language, and save a song once

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Let a learner import a local audio file and timed lyrics, recover from invalid input, and move on after a successful save.

### Acceptance criteria

- [ ] The audio picker requests audio and the lyric picker requests text. The app validates the returned file and presents a nearby error with an actionable recovery. The selected-audio card shows a filename and short permission status, with a secondary reselect action.
- [ ] The progress card accurately reports waiting, audio chosen, lyrics parsed, language confirmed, writing, success, or the failed stage and next action. Replacing an input reflects its effect on later steps, and the language gate explains why saving is blocked once.
- [ ] The mixed-language checkbox is readable, with spacing between the control and label. Save cannot write a second copy during the current in-flight or completed import.
- [ ] After success, the learner sees a plain confirmation and can open the saved song or start a fresh import. UI tests cover MIME requests, invalid files, gating, saving, and completion.

---

## Ticket 09 — Recognize songs and reconnect unavailable audio

- **Status:** ready-for-agent
- **Blocked by:** Ticket 08
- **What to build:** Show consistent song names and useful library states so a learner can recognize a song throughout the app and repair broken audio access.

### Acceptance criteria

- [ ] The library, import or bundle summary, song detail, search, and review resolve song titles and artists consistently. Existing names take precedence. When the corresponding field is missing, use an available audio filename or LRC title tag for the title and an available LRC artist tag for the artist.
- [ ] New LRC imports can use available metadata through the existing save flow. Legacy songs with unavailable metadata display the approved untitled-song and unknown-artist labels without a backfill or schema change.
- [ ] A healthy library card shows title, artist, duration, and language. Unavailable audio shows a learner-facing explanation and an action to reconnect it through the existing permission flow.
- [ ] The library distinguishes loading from empty. Its home copy describes current actions. Primary cards and summaries keep diagnostic identifiers and implementation jargon out of learner-facing copy.

---

## Ticket 10 — Review a lexeme and record a judgement deliberately

- **Status:** ready-for-agent
- **Blocked by:** Ticket 03
- **What to build:** Let a learner judge a lexeme, see the answer and its lyric context, and control whether a pending judgement is recorded.

### Acceptance criteria

- [ ] Review home distinguishes loading, an empty schedule, and due lexemes. An empty round explains that nothing is due and offers a secondary return action.
- [ ] During a round, the learner sees the count and progress indicator, with no bottom navigation, search, or data tools. The prompt uses the canonical lexeme, and the three judgements are visually and semantically distinguishable.
- [ ] After judging, the answer shows the resolved meaning with a single source label, or one missing-meaning message. The original lyric line preserves and highlights the actual occurrence.
- [ ] The explanation says that Next records the final judgement. A learner can change it before advancing. Back with a pending judgement offers continue or discard and exit, while previously recorded judgements remain saved.
- [ ] UI tests cover the focused shell, rating changes, meaning states, and the commit and discard boundaries.

---

## Ticket 11 — Follow whole-song playback or read independently

- **Status:** ready-for-agent
- **Blocked by:** Ticket 01
- **What to build:** Let a learner see and control whole-song playback while deciding whether the current lyric should follow the audio.

### Acceptance criteria

- [ ] Whole-song playback exposes accessible play and pause, elapsed and total time, and a working seek bar. Playing, paused, unavailable, and retryable errors have plain-language feedback.
- [ ] Following is enabled on entry. Playback and seeking update the current lyric from its timestamp while following is enabled.
- [ ] Selecting a line with the row, previous, or next changes the reading position and turns off following while preserving playback position and state. Re-enabling following immediately returns to the lyric at the playback position. Seeking changes audio position while a manual reading selection stays in place when following is off.
- [ ] Existing lyric or context audio actions still work. Tests cover normal playback, seeking, manual selection, rejoining playback, and unavailable audio.

---

## Ticket 12 — Search in a focused full-page view

- **Status:** ready-for-agent
- **Blocked by:** Tickets 03 and 09
- **What to build:** Let a learner open search, refine a query, and return to the previous page without losing their place.

### Acceptance criteria

- [ ] Search occupies the page body without bottom navigation, backup tools, or the underlying page content. Closing it restores the underlying screen.
- [ ] The field has a labeled clear action and a working Search IME action. Results use the shared song display-name policy. The no-results state offers a useful next step.
- [ ] Results and actions are reachable at 1.0× and 1.3× font scale. UI tests cover the shell, query, clear, results, and empty states.

---

## Ticket 13 — Verify the complete learning flow on MuMu

- **Status:** ready-for-agent
- **Blocked by:** Tickets 01–12
- **What to build:** Verify that a learner can go from local import to study and review, then find search, backup, and song tools through their intended entry points on a device.

### Acceptance criteria

- [ ] Walk through the approved storyboard on the verified MuMu device in light and dark themes. Cover import and recovery, library, both song study modes, playback, review, search, full-library backup and migration, and song-scoped actions.
- [ ] Use the real app shell on a fixed small viewport to verify primary lists and actions at 1.0× and 1.3× font scale. If the check changes the device font setting, restore it afterward.
- [ ] Unit tests, lint, release assembly, and connected instrumentation pass. Record totals against the spec's baseline, including any new tests, and report warnings and skips. Full-library migration, interop, and song scoping are covered.
- [ ] Verify that the release manifest has no `INTERNET` permission and confirm that opening and studying a local song works offline.
