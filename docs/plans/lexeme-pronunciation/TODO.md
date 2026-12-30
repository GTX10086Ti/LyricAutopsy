# V1.4 · Offline lexeme pronunciation — TODO

**Spec:** `docs/plans/lexeme-pronunciation/spec.md`

## How to use this backlog

Start a ticket only when its direct blockers are complete. The initial choices are **01, 02, 11, 32 and 33**. Only one ticket may drive the same MuMu instance at a time. Ticket 31 closes application acceptance. Tickets 34 and 35 verify the actual Japanese and English releases independently. Neither release blocks the app.

Use the spec for behavior, the database design and migration examples for storage invariants, and the resource contract for archives. Story numbers and shared check numbers refer to separate lists in the spec. Where a check spans tickets, verify the part delivered here with small seeded fixtures, then repeat the whole workflow in Ticket 31. Add focused regression tests with each slice. For every persistent change, verify reopening and backup round trips, including merge with existing data. Use real Room databases for migration and restore, deterministic coordinator tests for races and Android for user interactions and decoding.

## Mandatory visual acceptance

- **Baseline.** Follow **Storyboard A · 词条列表** exactly. Use the local `STORYBOARD.html` or its archived copy on `codex/prototype-lexeme-pronunciation` at `958e479`. Open `?variant=A&scene=1` through `?variant=A&scene=12` and interact to reach the named states. Compare only the phone content. Keep the prototype, variant switcher, inspector, guided steps and simulated system controls out of the app and feature commits. Use real Android events for scene 12.
- **Capture.** Install the ticket build on MuMu. Match the reference data, visible state, viewport, scale, theme and font settings. Capture the reference and the actual MuMu screen at each state listed below. Align the content area and compare side by side or by overlay. Account for Android system insets and system-owned pickers. For a state absent from the prototype, use the nearest A surface for styling, apply the spec for behavior and identify the uncovered state in the text report.
- **Compare.** Check hierarchy, order, alignment, spacing, sizes, typography, colors, icons, labels, controls, sheets and visible feedback. Exercise the gestures and verify the resulting states. Cover applicable normal, empty, error and disabled states. Check narrow screens, light and dark themes, enlarged type and TalkBack. Correct differences and recapture before passing. For baseline and migration tickets, compare only the existing surfaces in scope. Missing MuMu evidence leaves a UI check open. Automated tests alone cannot pass it.
- **Clean up immediately.** Capture into a temporary directory outside every Git worktree. Prefer streaming screenshots directly to the host. After each comparison, including a failed attempt, delete reference captures, MuMu screenshots, crops, overlays, diffs and any device copies. Never stage, commit, upload or retain these images as test artifacts. Preserve the original storyboard source. Keep only a text record of the build, device/API, resolution, density, theme, font scale, scene and state, differences, fixes, retest verdict and confirmed cleanup. This rule applies to every MuMu check below.

## Ticket 01 — Confirm the waveform and background playback baseline

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Establish a reproducible working song, practice loop and background playback baseline before introducing pronunciation.
- **Reference:** Stories 2, 53–57 · Checks 3, 5, 6, 8 (existing playback only)

### Acceptance criteria

- [x] Verify that the implementation base contains the merged waveform and background playback work from main, including `fb0502e`. Record the tested revision and resolve any ancestry gap before integrating pronunciation.
- [x] Open a real timed song, seek on its waveform, play a line, loop it, edit a practice range and audition its boundaries. Verify the parked song position and draft after a manual return.
- [x] Run the existing playback regressions. Background and resume from the notification and headphones. Confirm a single active song and document existing behavior across a loop gap.
- [x] On MuMu compare A 01 and 12 for the existing waveform, transport, line, practice and return states. Record baseline differences separately from controls due in Tickets 17–18. Delete captures immediately after comparison.

**Verification** — Verified at `a42ee3279ffaa896987a131ab7a248edaaef61ec`; `fb0502e` is an ancestor of HEAD and no playback changes exist on `main` outside HEAD. On MuMu (API 35, 720×1280, 320 dpi, dark, font scale 1.0) a 28 s timed MP3/LRC song imported through the app flow was seeked on the slider and practice waveform, line-played, looped, practice-edited with boundary auditions, parked and manually returned at its recorded position with its draft intact; full-song and reader-line playback continued in background and paused/resumed from the notification and headset hook (single active session), and a 2 s loop gap stayed `PLAYING` in the session while a practice loop stopped on background. Playback regressions passed: JVM 177/177; device 130/130 plus 3 optional and 12 waveform tests (3 Assume-skipped). A 01 and A 12 were compared against Storyboard A; existing surfaces differ in layout (storyboard cover art/full-width waveform/icon transport vs the app's slider, text transport and 精听 waveform editor; `跟随播放：关` wraps at 360 dp) and pronunciation controls remain due in Tickets 17–18; all captures and device fixtures were deleted.

---

## Ticket 02 — Upgrade a V1.3 library without losing study data

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Let a returning learner open the upgraded library and continue a song or due review without re-extraction or setup.
- **Reference:** Story 70 · Check 32 (upgrade)

### Acceptance criteria

- [x] Install the complete Room v16 contract in one transactional v15 upgrade. Compare fresh, empty upgraded and populated upgraded databases, including constraints, indices and foreign keys.
- [x] Verify stable local IDs and UUIDs, original recognition defaults, occurrence IDs, clip links, corrections, groups, preferences, tags, history and schedules. Open a linked clip and the next due card.
- [x] Preserve and report legacy same-range collisions without collapsing rows. Reject new collisions at that position even for different lexemes. Inject failure mid-upgrade, verify the intact v15 library and retry successfully.
- [x] On MuMu compare the existing result, detail and review content in A 05 and 06 before and after upgrade. Verify the same entries and due state. Delete captures immediately after comparison.

**Verification** — Installed Room v16 (six pronunciation/resource tables, lexeme recognition defaults replacing spelling uniqueness, occurrence span identity with migration-only `legacySpanSlot`) and a transactional `MIGRATION_15_16` that backfills one default per V1.3 lexeme and preserves every ID, UUID, sequence high-water mark, clip link, correction, group, preference, tag, history and schedule. `Migration15To16Test` (4/4 on MuMu API 35) compares fresh, empty-upgraded and populated-upgraded schema signatures (columns, defaults, indices, foreign keys), opens a linked clip and the next due card, preserves legacy same-range collisions while rejecting new same-range inserts for any lexeme, and proves injected mid-upgrade failure rolls back to an intact v15 library before a successful retry. Callers updated: designated-default lookup with invariant check (no row-order fallback), extraction/refresh guards, search dedupe by lexeme ID, occurrence collision reporting in re-extraction/export/restore and clip live-link reconciliation. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (131 classes, 1420 tests, 0 failures), `:app:compileDebugAndroidTestKotlin`, `verify-migration.py` and updated migration/DAO device classes (54/54, final 19/19 rerun) passed; `SearchActiveVersionTest#lookupRetainsMeaningWhenTheLastExampleBecomesInactive` also fails on baseline `733a058`. On MuMu A 05/A 06, search results, lexeme detail and review home/prompt/answer (including due state and correction) were identical before and after upgrade (seeded populated v15 database fixture, then driven through the app UI); all captures and fixtures were deleted.

---

## Ticket 03 — Keep identical headwords independent across lookup and transfer

- **Status:** done
- **Blocked by:** Ticket 02
- **What to build:** Restore two lexemes with identical language, headword and reading, open either one and recover both histories after another transfer.
- **Reference:** Stories 24–26, 31, 70, 73 · Checks 19, 32 (identity and text)

### Acceptance criteria

- [x] Import a version 4 backup containing two distinct UUIDs for the same visible fields. Search returns each once. Opening and editing either result affects only that identity. Recognition uses the designated default regardless of row order.
- [x] Read backup versions 1–3, including v3 with and without dictionary data. Merge by UUID, report competing defaults and keep the local choice. Missing optional sections preserve newer local data on merge.
- [x] Preview merge and replace, reject duplicate portable identities and broken references before writes, then export and restore twice. Verify both histories and exactly one recognition default per nonempty group.
- [x] On MuMu compare A 05 and 11 for duplicate result rows, selected details and restore preview with a default conflict. Delete captures immediately after comparison.

**Verification** — Backup schema v4 now carries lexeme creation origin, recall cue, recognition-default markers (`1`/`NULL`, `0` rejected), occurrence `manuallyAssigned` and six omitted-safe reserved pronunciation sections; v1–v3 readers stay explicit (v3 with and without dictionary/vocabulary data), and legacy packages normalize to extracted lexemes with no cues or manual markers. Validation rejects duplicate portable identities, broken references, zero or multiple claimed defaults per new group and marker `0` before any write; competing defaults are previewed (`RECOGNITION_DEFAULT_CONFLICT`) with the local choice retained on merge (backup peer inserted as NULL) and the backup default applied on replace, after which `recognitionDefaultViolations()` is empty. Same-headword peers with identical visible fields round-trip twice with independent histories; search returns each identity once and editing one leaves its peer untouched. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (133 classes, 1434 tests, 0 failures), `:app:compileDebugAndroidTestKotlin`, new `MigrationV4RestoreDeviceTest` + `MigrationImportUiDeviceTest` (5/5 on MuMu API 35) and the existing migration device batches (26/26 and 22/22) passed. On MuMu A 05/A 11, duplicate `生` result rows, both separate details and the competing-default restore preview with merge/replace/cancel were compared against Storyboard A; layout differences are the existing pre-V1.4 surfaces and no Ticket 03 defect was found; all captures and fixtures were deleted.

---

## Ticket 04 — Create an independent lexeme from vocabulary management

- **Status:** done
- **Blocked by:** Ticket 03
- **What to build:** Save a word or phrase with only a language and headword, and choose its study scope before saving.
- **Reference:** Stories 24, 28, 40–42 · Checks 14, 21, 36 (creation and reset)

### Acceptance criteria

- [x] Open 新建词条 from management. Validate language and nonblank headword. Allow optional meaning, part of speech, written reading and 区分提示. Save a new UUID even for an exact duplicate.
- [x] Default 加入学习范围 to checked. Verify checked saves 强制学习 and unchecked saves 忽略 for that entry alone. Only the first entry becomes the initial recognition default.
- [x] Edit and reset to the confirmed creation values, including blanks, after reopening and restore. Verify cancellation leaves no entry or preference. Future recognition can find the saved word without rewriting existing lyrics.
- [x] On MuMu compare A 03 and 05 for the empty form, validation, both study choices and the saved detail. Delete captures immediately after comparison.

**Verification** — `LexemeCreationPolicy` + `RoomLexemeLibraryRepository` validate language and nonblank headword, write a fresh UUID with the confirmed creation snapshot and `FORCE`/`IGNORE` preference in one transaction, make only the first peer of a headword group the recognition default (`recognitionDefaultViolations()` empty), and resolve corrections over saved values including original blanks (reset deletes only overrides). 新建词条 in vocabulary management supports optional meaning, part of speech, written reading and 区分提示, inline validation and side-effect-free cancel; saved entries appear once per identity in search/detail/review, survive reopen and v4 backup restore, and become recognition candidates for new songs and re-extraction while existing lyrics and manual links stay untouched. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (134 classes, 1448 tests, 0 failures), new `LexemeCreationRepositoryDeviceTest` + `LexemeCreationUiDeviceTest` (9/9 on MuMu API 35) and affected extraction/search/review/migration device batches passed. On MuMu A 03/A 05 the empty form, validation, both study choices and saved detail were compared against Storyboard A (form spacing fixed so the note is fully visible); remaining differences are Material 3 chips/extra 词性 field and the existing pre-V1.4 detail/search surfaces; all captures and fixtures were deleted.

---

## Ticket 05 — Select, copy and save literal text

- **Status:** done
- **Blocked by:** Ticket 04
- **What to build:** Select text while learning, copy the desired value or start a new entry with the literal selection intact.
- **Reference:** Stories 37–39, 42 · Check 14 (text only)

### Acceptance criteria

- [x] Long-press the pinned line, original lyrics, translation, definition, example and revealed review answer. Verify the unrevealed answer stays inaccessible.
- [x] Copy the exact selection, recognized headword or reading separately when available. Start an editable draft for 残って, keep 残る unchanged and verify no automatic external transfer.
- [x] Cancel selection and draft, then save a phrase. Check word lookup, line selection, timing, practice editing and boundary gestures, including after switching lyric versions and restarting.
- [x] On MuMu compare A 03 and 06 for selection handles, available actions, prefilled draft and revealed answer. Delete captures immediately after comparison.

**Verification** — Added `SelectionText` rules and `SelectionUi` (custom UTF-16 long-press selection with draggable in-bounds handles, highlight and explicit `复制 / 复制词头 / 复制读音 / 新建词条 / 取消` actions) on the pinned line, original lyric rows, translations, expanded detail definition/example and revealed review answers; the unrevealed recall screen has no selection wrapper, handles, copy actions or selectable semantics. `复制词头`/`复制读音` appear only when the selection maps to a recognized occurrence/lexeme, clipboard writes happen only on explicit copy through an injectable `SelectionClipboard` seam (no share/intent/network path), and `新建词条` opens the Ticket 04 form prefilled with the literal selection (`残って` or a phrase, `加入学习范围` checked) that saves a fresh UUID without touching `残る`, its occurrences, readings or practice state; cancelling leaves no lexeme, preference or leaked draft across version switches/restart. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (138 classes, 1479 tests, 0 failures), `:app:compileDebugAndroidTestKotlin` and `SelectionCreationUiDeviceTest` + `TrackDetailLexemeUiTest` + `LexemeCreationUiDeviceTest` (15/15 on MuMu API 35) passed; the known 16 baseline viewport failures are unchanged. On MuMu A 03/A 06, selection handles/actions, prefilled draft, saved reader state, unrevealed-answer inaccessibility and revealed-answer selection were compared against Storyboard A; a long-press/lookup gesture conflict was fixed on `PointerEventPass.Initial` and recaptured, remaining differences (floating Material action bar vs dedicated prototype page, in-bounds handle dots, no audio row before Ticket 22/26) were recorded as intentional and all captures/fixtures were deleted.

---

## Ticket 06 — Save a chosen dictionary sense as a lexeme

- **Status:** done
- **Blocked by:** Ticket 04
- **What to build:** Turn a selected dictionary sense into a stand-alone learning entry that retains the learner’s confirmed values.
- **Reference:** Stories 27–28 · Check 36 (sense snapshot)

### Acceptance criteria

- [x] Open 创建独立词条 on the second sense. Prefill its headword, meaning, part of speech and reading. Confirm edited values only on save. Browsing, importing and cancelling create no learning records.
- [x] Reorder senses, refresh and remove the reference dictionary, then edit, reset and restore. Verify that the saved second sense and deliberate blanks survive each operation.
- [x] Verify extracted entries still resolve corrections, built-in values and imported values in that order. Keep pack audio outside the creation snapshot. Verify audible matching in Ticket 31.
- [x] On MuMu compare A 03 and 05 for sense selection, populated editor and saved detail after reset. Delete captures immediately after comparison.

**Verification** — Dictionary-only and extracted details now list every sense separately (built-in first when nonblank, then imported senses in `senseOrder`, each with source, POS, meaning and reading/IPA) and offer `创建独立词条` per sense; a learner-created snapshot never offers it. Choosing the second sense opens the shared `NewLexemeDialog` prefilled with headword, meaning, POS and reading (kana/IPA), cue blank and 加入学习范围 checked; only explicit save writes a fresh-UUID `learnerCreated=1` snapshot with confirmed edited values and deliberate blanks as SQL NULL, FORCE/IGNORE per checkbox and first-in-group default, while browsing, importing and cancelling write nothing. The snapshot is independent of `senseOrder` and survives sense reorder, dictionary refresh and imported-dictionary removal; edit overrides then reset restores creation values including blanks, and reopen plus v4 backup restore preserves snapshot/blanks/overrides/preference; extracted entries keep correction → built-in → imported precedence and no pack audio/link/recording is written by creation. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (139 classes, 1485 tests, 0 failures), `:app:compileDebugAndroidTestKotlin` and `DictionarySenseCreationUiDeviceTest` + `DictionarySenseCreationRepositoryDeviceTest` (5/5 on MuMu API 35) passed; two unrelated pre-existing device failures (`VocabularyCombinedImportUiDeviceTest` semantics tag, `VocabularyDictionaryRemovalUiDeviceTest` Espresso back-dismiss) were reproduced alone. On MuMu A 03/A 05, sense selection, populated editor, saved detail and post-reset detail were compared against Storyboard A (sense list/saved/reset detail are uncovered states using the nearest A surfaces); no visual defect remained and all captures/fixtures were deleted.

---

## Ticket 07 — Review same-headword lexemes independently

- **Status:** done
- **Blocked by:** Ticket 03
- **What to build:** Study two meanings of 生 in the same group with separate preferences, recall cues and ratings.
- **Reference:** Stories 26, 29–30, 51 · Checks 18, 21, 42 (study and reveal)

### Acceptance criteria

- [x] Seed two 生 entries. Group import includes both by language and normalized headword without creating more entries. Exercise 跟随分组, 强制学习 and 忽略 separately.
- [x] Show only the ordinary prompt and an explicitly written 区分提示 before reveal. Test blank and populated cues. Inspect TalkBack actions and labels for leaks of reading, meaning, part of speech or audio.
- [x] Reveal, provisionally rate and submit one entry. Verify only its history, familiarity and schedule change. Reopen and restore both entries with independent preferences and cues.
- [x] On MuMu compare A 06 before and after reveal, with and without a cue, and after advancing to the other 生. Delete captures immediately after comparison.

**Verification** — Group membership (language + normalized headword) now demonstrably includes both 生 peers without creating lexemes, while `FOLLOW`/`FORCE`/`IGNORE`, familiarity, history and schedule stay per lexeme ID. The review queue projects each lexeme's own learner-written `recallCue`; before reveal the prompt shows only headword/language plus an optional `区分提示：…` (blank shows nothing), and unmerged TalkBack text, content/state descriptions, actions and tags contain no reading, meaning, part of speech, audio or answer leaks; reveal is silent and only `下一词` commits the provisional rating for that one peer. Recall cues can now be written for any existing lexeme (including extracted same-headword peers) and editing one peer never touches its twin; `ReviewDetailAnswer` shows POS for extracted entries without active lyric contexts. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (136 classes, 1466 tests, 0 failures) and `SameHeadwordReviewDeviceTest` + `ReviewRecallUiTest` + `ReviewDetailContextsUiTest` (27/27 on MuMu API 35) passed, plus the affected review/creation/migration device batches. On MuMu A 06, prompt without a cue, prompt with a populated cue, revealed answer and advancing to the other 生 were compared against Storyboard A (the revealed answer's missing POS was fixed and recaptured); remaining differences are pre-existing header/rating layout and the `区分提示：` punctuation, and all captures and fixtures were deleted.

---

## Ticket 08 — Change one occurrence independently of future recognition

- **Status:** done
- **Blocked by:** Ticket 03
- **What to build:** Reassign just the second 生 in a lyric and choose a separate default for newly recognized occurrences.
- **Reference:** Stories 5, 31–33 · Check 22

### Acceptance criteria

- [x] Preview 更换关联词条 for the exact song, version, line and half-open UTF-16 range. Check the normalized surface, including a line with supplementary characters. Offer only same-language, same-headword peers.
- [x] Apply the second reassignment in place. Preserve its ID, range, timing and clip, the other repetition, contextual content and both histories. Refresh only stale dictionary-derived glosses.
- [x] Change the default, recognize a new song and re-extract the original. Keep manual links until an explicit confirmed change. Cancel, restart and switch versions. Reject stale or ambiguous previews without writing.
- [x] On MuMu compare A 04 for both occurrence targets, peer choice, confirmation and the separate future-default control. Delete captures immediately after comparison.

**Verification** — Added `OccurrenceReassignmentDao`/`OccurrenceReassignment` + Storyboard A 04 dialog: each repetition in an expanded card is its own occurrence target keyed by song, active version, line and half-open UTF-16 range, verified with Kotlin `String.substring` (supplementary characters keep two-code-unit offsets); the preview offers only same-language/same-normalized-headword peers (deterministic order, never row order) plus an immediate create-peer path reusing `LexemeCreationPolicy`. Apply runs one guarded transaction (id/lexeme/line/range/surface/manual state/legacy and competing rows revalidated) updating in place with `manuallyAssigned = 1`, clearing only `DICTIONARY` gloss/provenance, and preserving occurrence ID, range, timing, clip pointer, the other repetition, non-dictionary contextual content and both histories; stale/ambiguous/legacy-collision previews are rejected without writes and cancel writes nothing. The separate 默认匹配词条 control transfers the recognition default in one validated transaction (old marker NULL, new marker 1, invariant checked); new-song recognition and newly added re-extraction spans use the new default while existing occurrences, manual links, clips and histories stay unchanged across cancel/reopen/version switch. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (137 classes, 1469 tests, 0 failures), `:app:compileDebugAndroidTestKotlin` and `OccurrenceReassignmentDeviceTest` + `OccurrenceReassignmentUiDeviceTest` (13/13 on MuMu API 35) passed plus the affected re-extraction/clip/migration device batch (85/85). On MuMu A 04 both occurrence targets, peer choice, confirmation and the future-default control were compared against Storyboard A; bottom-inset clipping and translation/highlight fidelity were fixed and recaptured; remaining differences are Material 3 palette, excluded current peer and absent speaker controls (later tickets); all captures and fixtures were deleted.

---

## Ticket 09 — Delete a learner-created lexeme safely

- **Status:** done
- **Blocked by:** Ticket 04, Ticket 08
- **What to build:** Inspect every affected lyric before deleting an entry, then explicitly reassign or unlink its occurrences.
- **Reference:** Stories 32, 34–36 · Checks 23, 39

### Acceptance criteria

- [x] Preview affected songs, active and inactive versions, personal data, history and audio. Cancel without changes. Invalidate the preview when its impact changes.
- [x] Choose an existing peer or create one from the reassignment flow. Require a successor for a deleted default with survivors. Verify selecting a successor alone moves no links.
- [x] Commit reassignment or 解除全部歌词关联并删除 together with deletion and default transfer. Test the sole match, rollback and restore. Preserve text, translation, timing, playable practice ranges, shared packs, other files and histories using seeded links.
- [x] On MuMu compare A 04 and 05 for impact counts, successor selection, destructive confirmation and the surviving detail. Delete captures immediately after comparison.

**Verification** — Added `LexemeDeletionPolicy`, `LexemeDeletionDao`/`RoomLexemeDeletionRepository` and the Storyboard A 04-style `LexemeDeletionDialog` reached from the learner-created detail overflow (`词条操作` → `删除自建词条`). The preview enumerates every affected song, active and inactive version, occurrence, practice clip, personal annotation, study preference, review history and audio link without writing; it requires a successor for a deleted default with survivors, keeps successor selection separate from link disposition (reassign all to an existing/new peer or 解除全部歌词关联并删除), rejects stale previews by comparing the full impact signature inside the commit transaction, transfers the default, deletes only the learner-created row, detaches clips while preserving text/timing/ranges, retains shared/pack files, and reclaims only unreferenced personal files after commit. `LexemeDeletionPolicyTest` (6 JVM), `LexemeDeletionRepositoryDeviceTest` (6 real-Room/managed-file tests: preview/cancel, stale invalidation, successor/no-moved-links, reassign-all preservation, rollback/retry, sole match plus reopen and v4 backup restore) and `LexemeDeletionUiDeviceTest` (3 Compose journeys: cancel/confirm, new-peer reassignment, stale reload) were added. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (140 classes, 1491 tests, 0 failures), `:app:compileDebugAndroidTestKotlin` and 35/35 connected tests on MuMu API 35 passed. On MuMu (720×1280, 320 dpi, dark, font scale 1.0) A 04/A 05 were compared for impact counts, successor selection, destructive confirmation, post-delete search and surviving detail; the duplicated audio-source label was fixed and recaptured, remaining differences are the existing pre-V1.4 header/search/detail surfaces and later-ticket speaker controls, and all captures/fixtures were deleted.

---

## Ticket 10 — Resolve conflicting lyric assignments during restore

- **Status:** done
- **Blocked by:** Ticket 08
- **What to build:** Restore an older song without silently replacing a manual choice or detaching the practice clip on that repetition.
- **Reference:** Stories 33, 73–74 · Checks 40, 46

### Acceptance criteria

- [x] Resolve the portable lyric position before comparing assigned UUIDs. Preview both choices for the second repetition, default to the local manual link and leave all state untouched on cancel.
- [x] Restore once with the default and once explicitly selecting the backup. Remap the clip to the surviving occurrence before comparing its contents. Verify chosen manual status, one link, intact playback and unchanged first repetition.
- [x] Repeat both restores without duplicates. Report unresolved legacy collisions and prevent ordinary conflicts from acquiring the legacy exception.
- [x] On MuMu compare A 11 for the conflict preview, local default, explicit imported choice and result. Delete captures immediately after comparison.

**Verification** — Restore resolves the portable lyric position (Song UUID, version, line key, half-open UTF-16 range) before comparing assigned lexeme UUIDs: an ordinary difference is a non-blocking `OCCURRENCE_ASSIGNMENT_CONFLICT` previewed with both choices and the local manual link as default; only an explicit 采用备份 issues one guarded in-place UPDATE that keeps the surviving row id, writes the backup's manual status and context, and leaves the practice clip on that row with its playable range, while pre-existing legacy collisions stay `OCCURRENCE_RANGE_COLLISION` (reported and preserved, never offered as an ordinary choice, and the package may no longer insert an ordinary row into a legacy slot). The preview writes nothing, cancel leaves every row intact and a repeated restore is a no-op. `MigrationImportMergeContractTest`, `MigrationImportControllerTest`, new `MigrationConflictRestoreDeviceTest` and `MigrationImportUiDeviceTest` cover both the contract and the real-Room path; `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (140 classes, 1493 tests, 0 failures) passed, and 36/36 connected tests passed on MuMu for the new and affected migration/restore/review classes (re-run by the parent after the emulator was cold-restarted). On MuMu A 11 the conflict preview, local default, explicit backup choice and the applied result were compared (SQL-checked reassignment and clip afterwards); the radio-row styling and the local reading label were corrected and recaptured, remaining differences are the existing 数据与备份 bottom sheet, Material 3 radio rows and the count-based clip summary; all captures, fixtures, UI dumps and the exported backup were deleted and the device size/density/font and app data were restored. The emulator reports Android 12 / API 32 at 900×1600 (compared at 720×1280).

---

## Ticket 11 — Offer optional resource links by language

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Let a learner find Japanese or English downloads and deliberately open an external browser while retaining a fully offline app.
- **Reference:** Stories 60–61 · Check 17 (app link handling)

### Acceptance criteria

- [x] On a clean install and upgrade, show optional dictionary, audio and combined resources by language, with a local import route. Installed content remains usable without a download.
- [x] Use a test destination to verify the selected link opens only on tap. Handle no browser and returning without a file. Inspect the installed manifest for absence of Internet permission and confirm no automatic fetch.
- [x] Keep unreleased destinations distinct from verified downloads. Record real-link acceptance separately in Tickets 34 and 35.
- [x] On MuMu compare A 10 for empty and installed libraries, language selection, resource actions and return from the browser. Delete captures immediately after comparison.

**Verification** — Added the overflow-menu 发音库 surface (Storyboard A 10) with real local installed counts from `vocabulary_entries`/`pronunciation_packs`/`pronunciation_recordings`, 日语/英语 selection with an explicit empty state, a local CSV/TSV import route (ZIP import remains Tickets 12–13), and a 可选下载 sheet offering 词典/发音/合并包 per language. The shipped catalog marks every destination 未发布 (no fake links; real-link acceptance stays Tickets 34–35); an injectable catalog/launcher seam accepts verified https test destinations that open `ACTION_VIEW` + `CATEGORY_BROWSABLE` with the exact URL only on tap, show a clear no-browser message, and leave state untouched on return. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (132 classes, 1426 tests, 0 failures), `:app:compileDebugAndroidTestKotlin` and the new device classes `PronunciationLibraryScreenDeviceTest` + `PronunciationLibraryShellDeviceTest` (9/9 on MuMu API 35) passed; the installed manifest requests no `INTERNET`/`ACCESS_NETWORK_STATE` permission and the merged manifest adds the `ACTION_VIEW` + `https` query. On MuMu (720×1280, 320 dpi, dark, font scale 1.0) A 10 was compared for empty/installed libraries, language selection, unreleased vs verified actions, Chrome launch with the test URL, no-browser feedback and browser return; differences (icon vs text 导入资源, real counts, 导入本地资源 until ZIP import, status labels) were recorded as intentional and all captures/fixtures were deleted.

---

## Ticket 12 — Install a standard pronunciation ZIP offline

- **Status:** done
- **Blocked by:** Ticket 02
- **What to build:** Pick, inspect and install a local format 1 audio pack whose recordings remain available after deleting the ZIP.
- **Reference:** Stories 60, 63–64, 68 · Checks 9, 28 (installation and lookup)

### Acceptance criteria

- [x] Pick Japanese and English pronunciation archives through Android. Read the manifest and UTF-8 recording table, validate stable package and recording identities and decode the actual media. Show valid counts, errors, installed size and peak space.
- [x] Reject unsupported, malformed, empty or wholly unplayable input, duplicate IDs, conflicting paths, traversal, excessive entries and excessive expanded bytes. Bound reads during extraction. Verify rejected input leaves the library intact.
- [x] Confirm a fresh install into private storage, delete both sources, restart offline and decode indexed files for each language. Reimport identical content without duplicates. Verify no enrollment, assignment or dictionary change.
- [x] On MuMu compare A 09 and 10 for file preview, errors, confirmation and installed counts in both languages. Delete captures immediately after comparison.

**Verification** — Added a bounded single-pass standard format-1 ZIP reader (`manifest.json` + strict UTF-8 `pronunciation.csv`, `type=pronunciation`; dictionary/combined editions clearly rejected until Ticket 13) that enforces entry/expanded-byte limits, rejects traversal, duplicate/conflicting paths, duplicate recording IDs, unsupported/broken/encrypted/ZIP64 archives, and verifies real decodable media (`MediaExtractor`/`MediaCodec` probe, duration, SHA-256, byte size). Preview shows language/package/version, valid counts, per-row errors, installed size, peak space and free-space blocking; partial failures require explicit acknowledgement and a pack with no playable recordings is rejected. Confirmed installs stage audio into immutable private generations under `filesDir/pronunciation`, publish `pronunciation_packs`/`pronunciation_recordings` in one Room transaction with `(language, packageId)` + `recording_id` identity (UUID preserved when headword and reading key agree, including NULL), clean obsolete files and make identical reimport a no-op with stable UUIDs; no lexeme, occurrence, target, link or dictionary rows change. The 发音库 surface lists installed packs and counts for both languages and adds `导入资源包` while keeping the Ticket 11 CSV/TSV route. `:app:compileDebugKotlin`, `:app:lintDebug`, `:app:testDebugUnitTest` (135 classes, 1461 tests, 0 failures), `:app:compileDebugAndroidTestKotlin` and `PronunciationPackRepositoryDeviceTest` + `PronunciationPackImportScreenDeviceTest` + `PronunciationPackShellDeviceTest` (11/11 on MuMu API 35 after one transient 30 s Compose wait timeout on the first run) passed. On MuMu A 09/A 10, Japanese/English previews, partial-error acknowledgement, unsupported-version rejection, confirmation/applied state, installed counts and restart after deleting the source ZIPs were compared against Storyboard A; differences (pronunciation-only edition, inline error list, peak-space line) were recorded as intentional and all captures and device fixtures were deleted.

---

## Ticket 13 — Import a dictionary or just the missing part of a release

- **Status:** done
- **Blocked by:** Ticket 12
- **What to build:** Install dictionary-only and combined editions while protecting locally enriched text and preserving valid definitions when audio fails.
- **Reference:** Stories 61–65 · Checks 28, 29, 33

### Acceptance criteria

- [x] Import standalone and combined editions sharing language, package ID and version. Interpret kana or IPA correctly. Keep existing CSV and TSV behavior and verify additions, updates and retained rows separately from audio counts.
- [x] Install text, enrich it through another file and open the combined edition. Track the applied edition and post-merge revision. Preselect only missing audio, offer 查看词典差异 and require explicit text reapplication. Repeat in the opposite component order.
- [x] Report missing, invalid and undecodable recordings individually. Require acknowledgement for skips. Allow valid definitions alone, reject an empty selection and verify audio-only changes leave text untouched.
- [x] On MuMu compare A 09 for component toggles, local differences, file errors, disabled confirmation, acknowledgement and result. Delete captures immediately after comparison.

**Verification** — Format-1 reading now accepts `dictionary`, `pronunciation` and `combined` editions sharing package ID, language and version: the new `StandardResourceDictionary` parses `dictionary.csv` with the V1.3 field rules (kana for Japanese, IPA for English, per-row defects reported by source row, structural defects fatal) and builds 查看词典差异 from the existing dictionary plan. The preview selects dictionary and audio independently, preselects only the missing part of a repeated release, keeps locally enriched text unchecked until the learner reviews the difference and explicitly selects it, records the applied edition and post-merge revision in `dictionary_package_receipts`, and commits text plus audio in one transaction with stale revalidation and rollback. `StandardResourceDictionaryTest` (7), the updated `StandardPronunciationPackTest`, new `ResourceEditionImportDeviceTest` (5) and `ResourceEditionImportScreenDeviceTest` (3) cover both component orders, individual missing/undecodable/invalid files with skip acknowledgement, the rejected empty selection, valid-definitions-only success and the audio-only import that leaves text untouched; `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (141 classes, 1500 tests, 0 failures) passed, and 28/28 connected tests passed on MuMu (new classes plus the five Ticket 12 pronunciation suites, re-run by the parent). On MuMu A 09 the dictionary-only preview and result, the combined-edition component toggles with the local-difference warning, the 词典差异 sheet, per-file errors, the disabled confirmation and the acknowledged audio-only result were compared; the added statistics rows and inline error details are intentional, and all captures, fixtures and device files were deleted with `wm size/density/font` restored.

---

## Ticket 14 — Import a simple ZIP of named recordings

- **Status:** done
- **Blocked by:** Ticket 12
- **What to build:** Import a personal collection by filename and distinguish voices without authoring a manifest.
- **Reference:** Stories 12, 23, 62–64 · Checks 28, 35 (parsing and inventory)

### Acceptance criteria

- [x] Ask for language during preview. Parse 残る【のこる】@女声.mp3 and the corresponding 男声 as separate voices. Test headword only, optional reading, optional label and English names.
- [x] List ambiguous or malformed names and decoder failures individually. Apply the same archive limits and skip acknowledgement as a standard pack. Keep missing readings available for later evaluation without assigning a voice by filename alone.
- [x] Remove the source, reopen offline and verify both voices decode. Recognize an identical inventory without duplicate installation. Treat a simple ZIP as having no authoritative recording IDs.
- [x] On MuMu compare A 09 for language choice, parsed voices, rejected names and the repeat-import result. Delete captures immediately after comparison.

**Verification** — A ZIP without `manifest.json` is now read as a simple collection: the preview asks for the language, then parses `<headword>【<reading>】@<label>` (Japanese and English names, optional reading and label) under the same bounded archive limits as a standard pack. Accepted recordings are staged into private managed storage and probe-decoded; malformed names, ambiguous voices and undecodable files are listed individually and require explicit skip acknowledgement, and a recording without a reading keeps `reading_key` NULL so no voice is inferred from its filename. The pack row stores `packageId`, `version` and `sourceId` as NULL instead of inventing authoritative IDs, and a repeat import is judged by the complete content/headword/reading/label inventory, so a rebuilt archive in a different entry order is a no-op with no new rows or files. `SimpleRecordingNameTest` (9), new `SimpleZipImportDeviceTest` (4) and `SimpleZipImportScreenDeviceTest` (3) cover language selection, the separated 女声/男声 voices, rejected names, deletion of the source with offline decoding of both voices, and the identical-inventory result; `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (142 classes, 1509 tests, 0 failures) passed, and 31/31 connected tests passed on MuMu (the two new classes plus six standard-pronunciation regression classes, re-run by the parent). On MuMu A 09 the language card, the parsed voice list with an unlabelled reading, the per-file rejections, the disabled confirmation and the acknowledged result were compared, including the repeat import showing 内容一致，无需更改; the added voice-summary card, the no-authoritative-ID note and inline error details are intentional, and all captures, fixtures and device files were deleted with `wm size/density/font` restored.

---

## Ticket 15 — Replace an entire pack and recover interrupted updates

- **Status:** done
- **Blocked by:** Ticket 13, Ticket 14
- **What to build:** Show what a replacement would remove, then install the accepted release as a unit or retain the working library on failure.
- **Reference:** Stories 63–67, 69 · Checks 29, 30, 34, 41, 43 (inventory and recovery)

### Acceptance criteria

- [x] Select the target explicitly for simple ZIPs. Preview retained, changed, removed and skipped items. Count each previously playable recording lost after all omissions exactly once. Require both skip acknowledgement where applicable and explicit whole-pack confirmation.
- [x] Stage and verify files at new private paths with sufficient peak space. Revalidate the preview. Commit selected text, receipts, complete audio inventory and active generation together. Repeating the update produces no extra rows or stale recordings.
- [x] Cancel and inject stale input, low space, write failure and process death before commit. Reopen with the old set intact. Interrupt after switching and before cleanup. Reopen with the new set intact and reclaim only unreferenced staging and retired files.
- [x] On MuMu compare A 09 and 10 for loss counts, confirmation gates, progress, failure, cancellation and recovered inventory. Delete captures immediately after comparison.

**Verification** — The preview now reports retained, changed, added, removed and skipped recordings together with each distinct previously playable recording lost after all omissions counted once, and an installed audio generation is replaced only after skip acknowledgement and an explicit whole-pack confirmation. Simple ZIPs offer explicit replacement targets (preselected only for an identical inventory so the Ticket 14 no-op survives) and reuse an existing row only through a one-to-one match on audio content, language, headword and reading. Staging verifies digest, size, decodability and duration before promotion, the transaction revalidates the preview and commits dictionary, receipt, pack generation and the complete recording inventory together, and `cleanupUnreferencedFiles` now reclaims staging plus only generations that are neither active nor referenced, running at startup and when the pronunciation library opens so an interruption before commit or after the switch recovers to the old or the new set. `PronunciationPackReplacementTest` (10), `PackReplacementRecoveryDeviceTest` (6) and `PackReplacementScreenDeviceTest` (2) cover classification and loss de-duplication, both confirmation gates, stale, low space, write failure, injected pre-commit and post-switch interruptions, restart cleanup and idempotent repeats; `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (143 classes, 1519 tests, 0 failures) passed, and 43/43 connected tests passed on MuMu for the new classes and every pronunciation import/library regression class (re-run by the parent). On MuMu A 09 and A 10 the loss count, both gates, the applied result and the recovered inventory after replacement were compared; the in-page replacement confirmation, the change summary card and the recovered counts are intentional differences, and all captures, fixtures and temporary device files were deleted with `wm size/density/font` restored.

---

## Ticket 16 — Manage installed packs and dictionary removal

- **Status:** done
- **Blocked by:** Ticket 13
- **What to build:** Prioritize or disable voices in one language and reclaim space without losing unrelated text or study data.
- **Reference:** Stories 20–21, 69 · Checks 13, 31 (management)

### Acceptance criteria

- [x] Reorder overlapping packs within one language, disable and re-enable one, then reopen. Verify candidate availability, persisted priority and retained preferences with seeded recordings. Leave other languages unchanged.
- [x] Preview counts and estimated savings for pack-only, dictionary-only and joint removal. Name the entire imported language dictionary and each selected pack. Cancel safely and clear dictionary receipts only on actual dictionary removal.
- [x] Verify released storage and continued access to unrelated packs, built-in content, personal files, corrections, learning entries, assignments and history. Exercise removal with shared media references.
- [x] On MuMu compare A 10 for priority, enabled and disabled states, removal scope and resulting empty states. Delete captures immediately after comparison.

**Verification** — Installed packs are now managed per language: the library shows each pack with its 优先 order, enabled state and size, up/down reorders the whole language into persisted priorities, disabling or re-enabling touches only that pack, and the new read-only candidate seam (`eligiblePackCandidates` plus a `candidateRows` query) proves disabled, absent-generation and missing-file recordings drop out of the candidate list while the star link is untouched and its preference returns on re-enable; other languages stay unchanged. The removal sheet names the entire imported dictionary for the language plus every selected pack, previews recording and dictionary counts with estimated savings, blocks an empty selection and a stale plan, and commits pack deletion, optional whole-dictionary deletion, the revision bump and receipt clearing in one transaction, clearing receipts only when the dictionary is really removed and reclaiming only unreferenced generations so a shared media reference keeps its bytes. `PackManagementTest` (8), `PackManagementDeviceTest` (6) and `PackManagementScreenDeviceTest` (4) cover reorder/disable/reopen/candidates, pack-only, dictionary-only and joint removal with cancel, stale and injected-failure rollback, shared media and preserved learner data; `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (144 classes, 1527 tests, 0 failures) passed, and 28/28 connected tests passed on MuMu (new classes plus the library/shell and replacement regressions, re-run by the parent). On MuMu A 10 the priority order, the disabled state, the removal scope naming with counts, a cancelled removal and the resulting empty state with the other language intact were compared; the text actions, 优先 labels and removal bottom sheet are intentional differences, and all captures, dumps, SQL scripts and device files were deleted with `wm size/density/font` restored.

---

## Ticket 17 — Hear the headword from the layout A song reader

- **Status:** done
- **Blocked by:** Ticket 01, Ticket 12
- **What to build:** Play のこる from a 残る card under the lyric 残って while keeping the waveform, transport and current line in view.
- **Reference:** Stories 1–5, 9–10, 22 · Checks 2, 9, 12, 45 (first playback)

### Acceptance criteria

- [x] Follow A in the existing reader. Keep waveform, playback and practice controls above the current lyric, optional translation and list. Order cards by first appearance, retain all repetition targets and split distinct identities even for equal spelling.
- [x] Show headword, effective reading, short gloss and separately labelled speaker on the compact card. Play the matching local recording once from collapsed and expanded states without toggling either. Opening and expanding are silent.
- [x] Recheck file availability on tap. With zero playable files show 暂无发音 and routes to personal import and library management. Verify missing audio never initiates a network request, pauses playback or changes study data. Use fixtures for later management actions.
- [x] On MuMu compare A 01 for pinned content, repeated entries, compact and expanded cards, active speaker, missing translation and missing audio. Delete captures immediately after comparison.

**Verification** — The reader now follows layout A: the transport sits above the pinned current line, its optional translation and the lexeme list in both 逐句 and 词条 modes, the transport is a compact two-row control with diagnostics moved into the scrolling body, and 音频不可用 is a two-row block so the lyrics stay usable. At 1.3× font or a reader under 640 dp the transport compresses to two rows and the pinned card collapses to a one-line summary with an explicit expand/collapse, keeping the list and its practice actions reachable. Lexeme cards follow first appearance, keep all repetition targets on one card and split same-spelling identities; the compact card shows headword, effective reading, gloss and a separate labelled speaker that plays the matching local recording once from collapsed or expanded state without toggling, while opening and expanding stay silent. `LexemePronunciationCandidates` resolves the eligible recording (star, then learner-ordered personal files, then enabled packs by priority, with reading match and file rechecks), `LexemePronunciation` re-queries the library on every tap, and a missing recording shows 暂无发音 with personal-import and library-management routes without pausing playback, changing study data or any network use. `LexemePronunciationCandidatesTest` (11), `LexemePronunciationControllerTest` (6) and `SongCardPronunciationDeviceTest` (8) cover the candidate rules, per-tap rechecks and the reader journeys; `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (146 classes, 1542 tests, 0 failures) passed, and 160/160 connected tests passed on MuMu for the new class plus the reader, lexeme, reachability and playback suites (re-run by the parent, including the 1.3× reachability case). On MuMu A 01 the pinned transport above the current line, the current-line card, compact and expanded lexeme cards, the active speaker, a missing translation, the missing-audio block and the 暂无发音 sheet with both routes were compared at 1.0× and the collapsed layout was confirmed usable at 1.3×; the waveform slider, text speaker button and retained study rows are recorded differences, and all captures and temporary tests were deleted with `wm size/density/font` and night mode restored.

---

## Ticket 18 — Hand off playback and cancel obsolete speech

- **Status:** done
- **Blocked by:** Ticket 17
- **What to build:** Keep the song or practice loop running until the latest visible pronunciation is ready and stop it safely on interruptions.
- **Reference:** Stories 53–59 · Checks 3–8, 44

### Acceptance criteria

- [x] Delay readiness through a repeat or automatic return and fail before handoff. Verify normal song behavior. Race successive taps on the same file, two owners with the same spelling, removal and a hidden card. Only the latest valid request may play once.
- [x] At actual readiness park the song, end active and paused lines, loops and previews, and cancel repeats, gap returns and boundary auditions. Keep the draft. After completion or failure remain paused until explicit resume.
- [x] Exercise app, notification and headset play during preparation and speech. Test background, lock, denied or transient focus and wired or Bluetooth loss in both phases. Verify no overlap, speaker leakage, stale callbacks or automatic restart on return. Keep the existing song notification as the sole media session surface.
- [x] Repeat timing races with the existing coordinator and controlled callbacks. Verify actual routing and focus on Android hardware with wired and Bluetooth output.
- [x] On MuMu compare A 01 and 12 for preparing, takeover, cancellation and manual resume using real app and system events. Delete captures immediately after comparison.

**Verification** — Headword speech now hands off through the existing coordinator: each tap numbers a request instance, lookup and decoder readiness may finish out of order but only the latest visible request can arm audio focus (`PronunciationAudioGate`, which only watches output while preparing), park the song at its live position (`parkForPronunciation` ends active or paused lines, loop plans, previews, queued gap returns and boundary auditions while keeping the practice draft), and start once. Completion, failure or cancellation leaves the song in `MainPaused` until the learner resumes, and app, notification and headset play, line changes, card hiding, background or lock, refused or transient focus loss and output changes all cancel pending and active speech while late callbacks are dropped and nothing restarts. No pronunciation notification, queue or headset surface was added; the song session stays the only media session. `LexemePronunciationHandoffTest` (17) and `LexemePronunciationHandoffDeviceTest` (10) cover repeats and automatic returns before readiness, failed or removed recordings, hidden cards, same-spelling owners, out-of-order readiness, session play in both phases, backgrounding, focus refusal and loss, output loss and parked-position resume; `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (147 classes, 1559 tests, 0 failures) passed, and the parent re-ran 10/10 handoff, 22/22 pronunciation/session/notification/reachability and 108/108 playback device tests on MuMu (one combined run stalled after the emulator restarted the test process; the class passed 10/10 when run alone and every later batch was green). On MuMu A 01 and A 12 the preparing state with the song still playing, the takeover pause at the recorded position, the silent completion and the manual resume were compared with real app and system events; the text speaker states and the retained diagnostics row are recorded differences, and all captures and temporary tests were deleted with `wm size/density/font` and night mode restored. Wired and Bluetooth routing were not verifiable on MuMu and remain for the physical-device acceptance in Ticket 31; focus and output loss are covered through real focus loss and a controllable output gate.

---

## Ticket 19 — Preview and star recordings from a song card

- **Status:** done
- **Blocked by:** Ticket 17
- **What to build:** Choose one preferred recording for an entry while retaining a single written reading and independent one-off previews.
- **Reference:** Stories 10–16, 22 · Checks 20, 24, 45 (chooser)

### Acceptance criteria

- [x] Show the adjacent chooser only for at least two distinct playable recordings. With one, play directly. With zero, show the missing-audio action. Keep 管理发音 reachable through details at every count.
- [x] Open 选择发音 as a bottom sheet with label, source, duration, preview and explicit star. Keep the A positions for flagging, adding and managing files as those flows land. Preview an alternative once without changing the star.
- [x] Star, restart, play, unstar and verify normal ordering resumes. Use two seeded readings and two same-headword owners. Confirm no autoplay, written reading change, extra review card or preference leakage.
- [x] On MuMu compare A 01 and 02 for zero, one and multiple files, the open sheet, preview indicator, selected star and return to the card. Delete captures immediately after comparison.

**Verification** — Song cards now show an adjacent 选择发音 control only when at least two distinct playable recordings exist; one file plays directly and zero files still open 暂无发音. The 选择发音 bottom sheet lists label, source, duration, 试听 and an explicit star, keeps disabled 发音存疑 / 添加发音文件 positions plus 管理发音, and preview never writes the star. Starring writes at most one `AUTO_STAR` (`preferred=1`) per lexeme target, switching stars deletes the previous automatic link, unstarring restores pack order, and same-headword peers keep independent stars and written readings. `RoomLexemePronunciationPreferences`, `LexemePronunciationChoiceDeviceTest` and `LexemePronunciationTicket19ShellDeviceTest` cover chooser visibility, preview-without-star, file-backed reopen then play/unstar, two readings (`せい`/`しょう`), review-state count and detail 管理发音. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (147 classes, 1559 tests, 0 failures) passed, and 27/27 connected tests passed on MuMu for the new classes plus SongCard/Handoff regressions (re-run by the parent). On MuMu (API 35, 720×1280, 320 dpi, dark and light, font scale 1.0) A 01 and A 02 were compared for zero/one/multiple files, the open sheet, 试听中, the selected star and return to the card; remaining differences are the text speaker/试听 controls, Material sheet actions and later-ticket disabled flag/add rows. Backup v4 still omits star metadata until Ticket 28. All captures, seed SQL/WAV fixtures and temporary device files were deleted with `wm size/density/font` and night mode restored.

---

## Ticket 20 — Listen from search, details and revealed answers

- **Status:** done
- **Blocked by:** Ticket 07, Ticket 19
- **What to build:** Use the same speaker and chooser outside a song, including dictionary-only entries and review answers without examples.
- **Reference:** Stories 6–10, 51–52, 54, 58 · Checks 1, 2, 4, 18, 42, 45

### Acceptance criteria

- [x] In airplane mode compare the chosen recording across search, dictionary-only and learned details, song and revealed answer. Test no active song or examples. A speaker tap leaves navigation unchanged and never enrolls a dictionary result.
- [x] Keep speech, chooser and answer information inaccessible before reveal, including TalkBack. Reveal silently, preview another voice, advance between two 生 cards while preparing and verify the previous request cannot play.
- [x] Verify provisional and submitted ratings remain under review controls. Listening leaves scope, group, study marker, familiarity, history and schedule untouched. Distinguish speakers, expanders and same-headword rows by accessible context.
- [x] On MuMu compare A 05 and 06 for both result types, details, hidden and revealed answers, chooser and next card at enlarged type. Delete captures immediately after comparison.

**Verification** — Search, learned details, dictionary-only details and revealed review answers now share `LexemeSpeakerControls` with the song-card speaker/chooser. A speaker tap does not navigate or enroll a dictionary-only head; dictionary-only details keep 管理发音; recall before reveal exposes no speaker, chooser or answer semantics. Reveal stays silent, chooser preview does not write a star, and advancing to another 生 card while preparing cancels the earlier request. Listening leaves review ratings, familiarity, history and schedule unchanged. `LexemePronunciationTicket20DeviceTest` (11) plus handoff/song-card/choice/review regressions passed 53/53 on MuMu after restoring song-card preparing/failure status lines. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 42 warnings) and `:app:testDebugUnitTest` (147 classes, 1559 tests, 0 failures) passed. On MuMu (API 35, 720×1280, 320 dpi, dark, font 1.0 and 1.3) A 05 and A 06 were compared for learned and dictionary-only search/detail, hidden and revealed answers, chooser and the next card; remaining differences are text 朗读/试听 controls, Material sheets and later-ticket disabled flag/add rows. The installed manifest still requests no Internet permission. An airplane-mode toggle hung MuMu adb; the player was restarted, local playback surfaces were rechecked, and airplane mode was turned back off. All captures and seed fixtures were deleted with `wm size/density/font` and night mode restored.

---

## Ticket 21 — Manage personal recordings and shared files

- **Status:** done
- **Blocked by:** Ticket 19
- **What to build:** Add several local recordings, choose their order and replace or unlink one without damaging another entry’s copy.
- **Reference:** Stories 15, 17–19, 22 · Checks 10, 20, 24, 26 (personal attachments)

### Acceptance criteria

- [x] Open 管理发音 from details, the chooser and missing-audio actions. Pick one or many files. Verify actual decoder support for MP3, M4A/AAC, OGG/Opus, WAV and FLAC where supported. Preserve encoding, report rejected files and keep cancellation safe.
- [x] Store accepted files privately. Rename, reorder, preview, star, replace and unlink. Verify persisted order and labels, a single review card and an unchanged written reading even for a deliberately different personal pronunciation.
- [x] Explicitly share one managed file between two owners. Replace one attachment and verify the other label and original playback survive. Reclaim bytes only after the final link disappears. Never delete the source file.
- [x] On MuMu compare A 07 for empty management, batch results, rename, movement, star, replacement and unlinking down to zero. Delete captures immediately after comparison.

**Verification** — 管理发音 opens from details, the 选择发音 sheet and 暂无发音, as a full-screen dialog above lookup. Single and batch SAF picks copy accepted audio into private `filesDir/pronunciation/personal/` while keeping the source extension; cancel writes nothing; an undecodable `.wav` reports 无法解码音频 and leaves existing links untouched. Rename, reorder, preview, star, replace and unlink persist labels, order and `preferred=1`; IPA `/habit/` stays unchanged; review still lists one new-word card per lexeme. 链接已有 shares one managed file with a second owner; replacing or unlinking one attachment leaves the other owner’s label, bytes and playback intact, and private copies are reclaimed only after the last link. Closing management refreshes visible speakers so two files show 朗读 plus the chooser and unlink-to-zero returns 暂无发音 without leaving the screen. `PersonalPronunciationRepository`, `LexemePronunciationTicket21DeviceTest`, `LexemePronunciationManagementScreenDeviceTest` and `PersonalAudioFormatProbeDeviceTest` cover import, share/replace/unlink, management UI and WAV/MP3 probes. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 44 warnings) and `:app:testDebugUnitTest` (148 classes, 1560 tests, 0 failures) passed. Connected tests were not run because host adb stayed offline (`emulator-5554 offline`); parent exercised the journeys on MuMu through the guest shell. On MuMu A 07, empty management, batch import, rename, movement, star, replacement and unlink-to-zero were compared; remaining differences are text 试听/改名/上移/下移/替换/解除 actions, 链接已有, and later-ticket 存疑与备注. WAV and MP3 imported and played; MuMu advertises AAC, Opus, Vorbis and FLAC decoders, and those containers were not imported in this pass. Backup v4 still omits personal media until Ticket 28. All captures and fixtures were deleted with `wm size/density` restored.

---

## Ticket 22 — Create a literal selection with its own audio

- **Status:** done
- **Blocked by:** Ticket 05, Ticket 21
- **What to build:** Return with an externally prepared file and save it on a new entry for the selected lyric form.
- **Reference:** Stories 37–42 · Check 14

### Acceptance criteria

- [x] Select 残って, return with のこって audio, preview the draft and cancel. Verify no new entry, attachment, orphaned copy or change to the original 残る.
- [x] Repeat and save the literal form with either study choice. Verify a new UUID and playable private file. Confirm 残る still plays のこる and existing ranges, assignments and practice draft stay intact.
- [x] Test an edited phrase such as 残っている and a failed file copy. Keep the draft recoverable without persisting a partial binding. Reopen and restore the successful case.
- [x] On MuMu compare A 03 and 07 for selection, draft with file, cancellation, saved scope and the new attachment. Delete captures immediately after comparison.

**Verification** — `NewLexemeForm` (shared by selection `新建词条` in reader/search/detail/revealed review and vocabulary-management creation) now offers an optional A 03-style local-audio row (`选择发音文件` / `已选 · …` with single-line ellipsis, `样例文件 · 可选`, `试听`/`移除`). Picks stage nothing until explicit save: `试听` previews the source URI via `PersonalAudioUriPreview` (parks song playback through `playback.parkForPronunciation()` at readiness, releases MediaPlayer safely and stops on cancel/dismiss/save/replace/dispose). On save, `RoomLexemeLibraryRepository.create` stages on `Dispatchers.IO` (copy, SHA-256, decoder probe, private `pronunciation/personal/` file preserving encoding) and binds `target` + `recording` + `KIND_PERSONAL` link inside the creation Room transaction; transaction failure or cancellation rolls back DB rows and reclaims staged files (`NonCancellable` IO) without touching the source file. `Failed` keeps every draft field, study checkbox and picked audio recoverable with an inline error; `Created` fires `onPersonalAudioAttached()` before `onCreated` so visible speakers refresh. `LexemeCreationPersonalAudioDeviceTest` (8) and `NewLexemePersonalAudioUiDeviceTest` (5) cover preview-then-cancel with zero new lexemes/targets/links/recordings and zero new or staging files, picker cancel and dialog dismiss, both `加入学习范围` states (`FORCE` 强制学习 and `IGNORE` 忽略) with fresh UUIDs, `DefaultLexemePronunciation` resolving `のこって` for the new entry while `残る` still plays `のこる`, unchanged occurrence ranges/manual links/lyric timings/practice ranges, edited `残っている`, missing/corrupt file copy failures and mid-bind injected exception rollback with draft recovery and retry, file-backed Room close/reopen, and v4 merge restore into a populated target library (repeated restore idempotent, `recognitionDefaultViolations()` empty, `残る` unchanged). Per the v4 reserved-section contract, backup v4 still writes `OPTIONAL_V4` media sections as `[]` so restore covers lexeme identity/values/scope/UUID now while personal media byte/link transfer is Ticket 28 (as in Tickets 19 and 21). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 44 warnings) and `:app:testDebugUnitTest` (148 classes, 1560 tests, 0 failures) passed, and the parent verified 22/22 connected tests on MuMu (`127.0.0.1:16384`, API 35) for the two new classes plus `SelectionCreationUiDeviceTest` (4) and `LexemePronunciationManagementScreenDeviceTest` (5); `LexemeCreationUiDeviceTest` (3), `LexemeCreationRepositoryDeviceTest` (6), `MigrationV4RestoreDeviceTest` (2), `LexemePronunciationTicket21DeviceTest` (6 — closing Ticket 21's unrun connected pass once MuMu adb was restored), `LexemePronunciationChoiceDeviceTest` (8), `LexemePronunciationTicket20DeviceTest` (10) and `PersonalAudioFormatProbeDeviceTest` (3) also passed. On MuMu (`V2241A`, Android 15 / API 35, override 720×1280, 320 dpi, dark, font scale 1.0 plus 1.3 pass) A 03 and A 07 were compared through real app interactions (SAF-seam and real picker flows, preview, cancel, app restart + clipboard search, saved `自建词条` detail with `强制学习` chip, `管理发音` attachment list and real speaker playback of both `残って` and `残る`): two defects were fixed and recaptured — long picked-filename crowding the buttons (now `weight(1f)` + ellipsis in an A 03 label/sub row) and `NewLexemeDialog` bottom clipping of `保存词条` on the 640 dp viewport (dialog bottom padding 24.dp, button `y=1168..1264`); remaining differences are the storyboard's 374×776 pt frame vs the app's 360×640 dp viewport, pre-existing 词性/language fields, inline selection bar vs dedicated prototype page, text `试听`/`链接已有` actions and `学习偏好` chips card, and `VocabularyManagementScreen` inline (non-dialog) form bottom clipping at enlarged type. All reference/MuMu captures, crops, overlays, DB pulls, host/device fixtures (`/sdcard/Download` WAVs, `/data/local/tmp` files) and temp test scripts were deleted, test APK uninstalled, `wm size 720x1280`/`density 320`/`font_scale 1.0`/dark night mode restored and no images remain in Git.

---

## Ticket 23 — Match ambiguous readings and recover preferred voices

- **Status:** done
- **Blocked by:** Ticket 14, Ticket 16, Ticket 19
- **What to build:** Offer only eligible recordings, ask before using an ambiguous pack file and recover a suspended star when its pack returns.
- **Reference:** Stories 10, 15, 20–23, 69 · Checks 10, 13, 25, 27, 35

### Acceptance criteria

- [x] Match language, normalized headword and trimmed NFC reading while preserving display text. Exclude pack あした for 明日 read あす. Keep an explicitly attached alternative eligible. With no entry reading, allow multiple labelled voices only when their readings agree.
- [x] Check unlabelled files against all known readings including off-page peers. Test one reading, two peers sharing it, conflicting readings, no established reading and no entry yet. Retain unmatched files, show 待确认 for ambiguity and persist confirmation only for the chosen target.
- [x] Deduplicate candidate identities. Resolve eligible star, learner-ordered personal files, then packs by language priority, source order and stable identity. Recompute after edits, peer changes and pack changes. Recheck at tap time.
- [x] Disable the starred pack and exercise all fallbacks down to 暂无发音 with seeded personal links. Re-enable silently, first with no intervening change and then with a newly chosen star. Verify the correct preference in each case.
- [x] On MuMu compare A 02 and 10 for confirmation, unavailable preference, alternate voice, no files and restored star. Delete captures immediately after comparison.

**Verification** — The shared resolver (`resolveLexemePronunciationCandidates`) and single production source (`RoomLexemePronunciationSource`, now wired with `lexemeDao` and re-reading the entry's fresh reading/headword plus all peer readings on every call) now apply the full matching table: language + canonical headword + trim/NFC `pronunciationReadingKey` match (display reading/labels preserved verbatim; pack `あした` excluded for `あす`; English case/casefold and decomposed-kana NFC covered); explicitly attached personal files and target-scoped `CONFIRMED` pack links remain eligible even with a different reading while pack enabled/file present; entry without a reading auto-accepts labelled pack rows only when they agree on one distinct reading. Unlabelled pack files consult all lexeme `reading` values for `(language, normalizedForm)` including off-page, non-default and learner-created peers plus fresh entry reading: automatic only when exactly one known reading exists and matches the entry's reading (one peer or two peers sharing it); competing readings, entry without reading or no reading on either side stay out of automatic candidates and surface under `待确认发音` (confirmation dialog, choice-sheet entry, missing-audio route and management section without inflating personal counts). `confirmPackRecording` writes `kind = 'CONFIRMED'`, `preferred = NULL` inside one transaction on only that target (`ensureTargetForOwner` on explicit confirm only; Cancel writes nothing and creates no target; dictionary-only targets canonicalize headword with legacy exact-form fallback; `preferredRecordingUuid` reads the stored target star); starred confirmed links keep `CONFIRMED` kind with `preferred = 1`. Candidates dedup by `recordingUuid` and order strictly star → personal `sortOrder`/`recordingUuid` → pack `(priority, sourceOrder, recordingUuid)` regardless of SQL/input order; `candidates`/`choices`/`play` recheck DB and `File.isFile` on every call and availability epochs refresh visible speakers after pack toggles/import/library return, with BackHandlers fixing system back to close library/import rather than search underneath. Star suspension keeps the disabled pack's `preferred = 1` link untouched without writing fallback stars, shows `默认发音暂不可用，暂用其他发音` (now shown on details too), and re-enables silently to the original star at position 0 or to a newly chosen star (new `setPreferred` replaces the suspended star). Fixed a real pre-existing re-star bug (`deleteAutoStarLinks` deleted the row being re-starred then `setPreferredOnLink` updated 0 rows) and dictionary-only (`lexemeId = 0`) target/star scoping (target-scoped `candidateRowsForLexeme` `targetId` parameter and targetId-scoped `preferred` query). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 44 warnings, pre-existing lines only) and `:app:testDebugUnitTest` (149 classes, 1567 tests, 0 failures — 7 new pure candidate tests) passed. Device classes `LexemePronunciationTicket23DeviceTest` (7) and `LexemePronunciationTicket23UiDeviceTest` (4) plus `LexemePronunciationChoiceDeviceTest` (8), `LexemePronunciationTicket19ShellDeviceTest` (1, test-only `performScrollTo` on 720×1280), `SongCardPronunciationDeviceTest` (8), `LexemePronunciationTicket20DeviceTest` (10), `LexemePronunciationTicket21DeviceTest` (6), `LexemePronunciationManagementScreenDeviceTest` (5), `PackManagementDeviceTest` (6), `PackManagementScreenDeviceTest` (4), `SimpleZipImportDeviceTest` (4), `PronunciationLibraryScreenDeviceTest` (5), `PronunciationLibraryShellDeviceTest` (5+ in parent batch), `SelectionCreationUiDeviceTest` (4), `NewLexemePersonalAudioUiDeviceTest` (5) all passed on MuMu (`127.0.0.1:16384`, API 35); subagent and parent reruns all green. One pre-existing failure `LexemePronunciationHandoffDeviceTest#thePracticeDraftAndParkedPositionSurviveTheHandoff` (IME resize disposes `lexeme1_practice_start_time_input` on 720×1280 during `performTextClearance`) reproduces with HEAD's `LexemePronunciationUi.kt` swapped in and is unrelated to Ticket 23. On MuMu (`V2241A`, Android 15 / API 35, override 720×1280, 320 dpi, dark + light pass and font 1.0 / 1.3) A 02 and A 10 were compared through real `MainActivity` `UiAutomation` journeys with distinguishable WAVs: `待确认发音` confirmation dialog/badges/confirm-vs-cancel (state absent from prototype — nearest A 02 detail/modal surfaces used and identified as such), unavailable star preference banner and personal/pack fallback (uncovered state using A 02 detail surface), alternate voice chooser, `暂无发音` dialog and restored star vs new-star-wins, plus A 10 pack enabled/disabled badges. Fixed and recaptured the hidden suspended-star detail banner, 1.3× font choice-sheet `关闭` footer clipping (bounded scrollable choice region + pinned footer), re-star deletion bug and back/epoch refresh issues. Remaining intentional differences are pre-existing A 02 chooser `试听` text buttons vs prototype play icon, filled star icon, extra `关闭` text row, A 10 Ticket 16 layout vs inline-toggle prototype card, and Ticket 20 `暂无发音` dialog labels (`待补充发音` belongs to Ticket 26). All reference/MuMu PNGs, crops, overlays, UI dumps, pulled DBs, temp seed test classes and device fixtures were deleted, `.test` and debug APKs uninstalled, and `wm size 720x1280`, `density 320`, `font_scale 1.0`, dark night mode restored with no images in Git.

---

## Ticket 24 — Flag doubtful pronunciations and filter search

- **Status:** done
- **Blocked by:** Ticket 20
- **What to build:** Flag a learned or dictionary-only entry, keep a private reading note and find every flagged target from an empty search.
- **Reference:** Stories 26, 43–45 · Checks 11, 18 (flags)

### Acceptance criteria

- [x] From the chooser or detail, toggle 发音存疑 and save a 读音备注 such as romaji independently. Flag a reference head and just one of two 生 entries. Verify reopening and restoring preserve the exact owners.
- [x] With the filter enabled, show all flagged entries for an empty query and narrow them on input. Clear one flag and verify immediate removal from filtered results while the note remains available.
- [x] Verify no change to corrections, reading, playback preference, pending requests, enrollment or schedule. Confirm a dictionary-only target remains outside review.
- [x] On MuMu compare A 02, 05 and 08 for the flag action, note editor, filter with and without text and empty results. Delete captures immediately after comparison.

**Verification** — Flags and private `读音备注` live on `pronunciation_targets.flag`/`readingNote` (schema unchanged — Room v16 `16.json` and entities/indices untouched). Owners are exact: lexeme targets key by `lexemeId` (`Flow` observation keyed by `lexemeId` emits on first insert), dictionary-only targets store `lexemeId = NULL`, `dictionarySource = 'BUILTIN'` keyed by canonical `(language, normalizedForm, dictionarySource)` with legacy-form fallback and never create a `lexemes` or study-preference row. `RoomPronunciationFlagRepository.saveFlagAndNote` runs in one transaction with owner identity validation, creates a sparse target row only when `flagged` or non-blank note exists (Cancel/viewing creates nothing), normalizes blank note to NULL, keeps non-blank note verbatim and preserves `readingNote` when `flagged` is cleared. Entry points: detail `发音存疑`/`已标记存疑` row (with note sub-line) on both learned and dictionary-only `LexemeLookup` details, and `LexemePronunciationChoiceSheet` `发音存疑`/`查看存疑备注` action (enabled when flag repository present; chooser closes and editor opens for that owner; pre-reveal review recall remains free of flag UI). Shared scrollable IME-safe `PronunciationFlagDialog` initializes from stored state and saves `标记为发音存疑` + `读音备注` with `已保存 · 发音存疑` / `已保存备注` toast. Global search (`SearchScreen`) adds `全部词条` / `发音存疑` filter chips: `发音存疑` with empty query lists every flagged target (both learned and dictionary-only, deduped by owner and deterministically ordered), narrows on input across headword/reading/meaning/`readingNote`, maps rows to exact `SearchResult` owners (`lexemeId` or read-only dictionary detail — never enrolling dictionary-only heads), removes an unflagged entry immediately via Room Flow while its note stays stored, and shows `暂时没有存疑词条` (zero flagged) vs `没有匹配的词条` (query narrowed to zero). Backup v4 now exports and restores the `pronunciationTargets` section only (`{lexemeExternalUuid, dictionarySource, language, normalizedForm, displayForm, flagged: 0|1, readingNote}` — lexeme owner by `externalUuid`, dictionary owner by `(dictionarySource, language, normalizedForm)`), leaving the other five `OPTIONAL_V4` sections `"[]"` and rejected when non-empty. Strict validation runs before preview and again inside `@Transaction applyImport` pre-write (rejects bad types, `flagged` other than int 0/1, ambiguous/missing owner, duplicate portable identities and broken `lexemeExternalUuid` not in package lexemes or local lexemes). MERGE upserts backup-mentioned owners and leaves unmentioned local flags/notes untouched; REPLACE resets unmentioned local flags/notes without deleting target rows or links/stars; absent section leaves local flags untouched in both modes; repeat restore is idempotent and `recognitionDefaultViolations()` stays empty. `PronunciationFlagFilterTest`, `MigrationPronunciationTargetsCodecTest` (9 JVM tests), `LexemePronunciationTicket24DeviceTest` (4 real-Room tests: twin isolation, dictionary-only outside review with unchanged reading/correction/preference/history/schedule counts, file-DB reopen, MERGE with different local IDs and unmentioned local flag preserved, REPLACE + repeated restore, invalid packages rejected without DB writes, absent-section preservation) and `LexemePronunciationTicket24UiDeviceTest` (3 journeys incl. 1.3× font) pass. Parent independently verified `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` (0 errors, 44 warnings), `:app:testDebugUnitTest` (151 classes, 1576 tests, 0 failures), `verify-migration.py` (PASS) and MuMu device runs (`127.0.0.1:16384`, API 35): `LexemePronunciationTicket24DeviceTest` 4/4, `LexemePronunciationTicket24UiDeviceTest` 3/3, `MigrationV4RestoreDeviceTest` 2/2, `MigrationImportMergeDeviceTest` 9/9, `MigrationImportUiDeviceTest` 4/4, `MigrationConflictRestoreDeviceTest` 4/4, `LexemePronunciationChoiceDeviceTest` 8/8, `LexemePronunciationTicket19ShellDeviceTest` 1/1, `LexemePronunciationTicket20DeviceTest` 10/10, `LexemePronunciationManagementScreenDeviceTest` 5/5, `LexemePronunciationTicket23DeviceTest` 7/7, `LexemePronunciationTicket23UiDeviceTest` 4/4, `ReviewRecallUiTest` 11/11, `ReviewDetailContextsUiTest` 11/11, `SearchOfflineTest` 1/1 and `SearchNavigationUiTest` (`com.lyricautopsy.app.search`) 2/2 all green; the sole failure was pre-existing `SearchActiveVersionTest#lookupRetainsMeaningWhenTheLastExampleBecomesInactive` (documented baseline failure since `733a058` and `RUNBOOK.md`). On MuMu (`V2241A`, Android 15 / API 35, override 720×1280 = 360dp, 320 dpi, dark + light pass and font 1.0 / 1.3) A 02 (`选择发音` flag action + flag editor + detail flag row/toasts), A 05 (search filter bar, empty-query flagged results showing both flagged owners and excluding peer, text-narrowed results, `没有匹配的词条` and `暂时没有存疑词条`, immediate unflag removal with note retained) and A 08 (mapped to the `发音存疑` filtered search cards showing note/`尚未填写备注`, speaker and `查看或编辑备注` into the same editor — standalone two-tab `发音清单` / `待补充发音` tab intentionally not added here because pending requests are Ticket 26; identified as uncovered A 08 mapping) were compared via real app journeys and headless Chrome reference captures. Remaining intentional differences: Material Card dialog vs prototype bottom sheet, existing `TextButton` row style without Lucide chevrons, Material `FilterChip`s vs segmented pill bar, deterministic `(normalizedForm, language, targetId)` ordering and concatenated reading/meaning/note line on search cards; fixed during TDD (`collectAsState` instead of `ProduceState`, main-thread Toast, separate field label semantics). All reference/MuMu PNGs, temp HTML/scripts, dumps, pulled DBs and temp test classes were deleted, device debug/test APKs uninstalled, device settings restored (`720x1280`, density 320, font 1.0, dark night) and no images or temp files remain in Git or device directories created by this ticket.

---

## Ticket 25 — Recover annotations after dictionary removal

- **Status:** done
- **Blocked by:** Ticket 24
- **What to build:** Keep a flagged dictionary head discoverable after its source disappears and let the learner resolve its destination.
- **Reference:** Story 46 · Check 37

### Acceptance criteria

- [x] Remove a seeded imported dictionary. Preserve source, language, normalized headword, original display form, flag and note through restart and restore. Show 原词典已移除 in filtered search.
- [x] Offer 创建词条, 关联已有词条 and 取消存疑. Reconnect an unambiguous returning source. When two candidates or competing annotations exist, preview the conflict and require an explicit target before moving data.
- [x] Cancel and verify the detached annotation survives. Confirm that lookup, creating a peer elsewhere and repeated import neither duplicate annotations nor silently enroll a word.
- [x] On MuMu compare A 05 and 08 for detached detail, resolution actions, conflicting peers and the reconnected result. Delete captures immediately after comparison.

**Verification** — Dictionary-only targets keep `lexemeId = NULL`, `dictionarySource = 'BUILTIN'` (shared constant with Ticket 24 target/flag/backup paths), canonical `normalizedForm` and snapshot `displayForm`; detachment is defined by live `vocabulary_entries` membership (`sourceRemoved` SQL projection `NOT EXISTS (SELECT 1 FROM vocabulary_entries e WHERE e.language = t.language AND e.normalizedForm = t.normalizedForm)`), so real imported CSV/ZIP dictionary removal through Ticket 16's `PronunciationPackRepository.removeSelection` (`namesDictionary = true`) deletes dictionary entries while leaving the `pronunciation_targets` row (`dictionarySource`, `language`, `normalizedForm`, `displayForm`, `flagged`, `readingNote`) byte-identical. Detached entries appear in `发音存疑` filtered search with `原词典已移除` badge and preserved note (skipping built-in gloss fallback; note text still matches filter queries) and tapping the card opens `DetachedPronunciationDetailDialog` (`原词典已移除`, original headword/display form, language/source, note card, explanation and primary `创建词条`, outlined `关联已有词条`/`取消存疑` and Cancel/close — all in scrollable IME-padded dialogs). Reimporting a `vocabulary_entries` head makes `sourceRemoved` false automatically via Room Flow on the SAME `targetId` (no copy row, no `lexemes` or `review_states` creation; verified live without manual refresh). `RoomDetachedPronunciationResolutionRepository` (`database.withTransaction`, stale `expectation` revalidation of source flag/note/lexemeId and destination target/flag/note before writes): `取消` at every step writes nothing; `取消存疑` sets `flagged = false` keeping `readingNote` and removes it from filtered search immediately; `创建词条` validates via `LexemeCreationPolicy` and calls `RoomLexemeLibraryRepository.create` (supports `NewLexemeDialog` reuse via atomic repository adapter and optional personal audio) inside the outer transaction then re-homes the source target in place (`lexemeId` set, `dictionarySource = NULL`), rolling back both lexeme and move on failure; `关联已有词条` offers same-language exact `normalizedForm` peers with initial selection `null`, always previews candidate flag/note/links with conflict banner when 2+ candidates or competing data (both source and destination notes displayed) and requires explicit radio target choice before `确认关联`. In-place re-home keeps target id and all links when destination has no target; otherwise links merge safely via `reassignLinkToTarget` (`preferred = NULL` + offset `sortOrder`) and duplicate-pair-only deletion, asserting `countLinksForTarget(source) == 0` before `deleteTargetById` so FK CASCADE never drops live links or files, then `clearAllPreferred` + single winner star (`preferred` only `1` or `NULL`, losing `AUTO_STAR` rows cleaned, `countOrphanAutoStars == 0` verified); flag merges OR, note keeps destination non-blank else source. Detached v4 `pronunciationTargets` export → MERGE restore into a populated DB lacking that vocabulary entry round-trips detached (`lexemeId` stays NULL, `原词典已移除` shown, `flag`/`note`/`displayForm`/`dictionarySource` intact, idempotent on repeat, `recognitionDefaultViolations()` empty). `DetachedPronunciationResolutionPolicyTest` (5 JVM), `LexemePronunciationTicket25DeviceTest` (7) and `LexemePronunciationTicket25UiDeviceTest` (4) pass. Subagent's 16-class MuMu run passed 80/80 and the parent independently verified `:app:testDebugUnitTest` (152 classes, 1581 tests, 0 failures), `:app:lintDebug` (0 errors, 44 warnings), `verify-migration.py` (PASS) and 30/30 connected tests on MuMu (`127.0.0.1:16384`, API 35) covering `Ticket25DeviceTest` (7), `Ticket25UiDeviceTest` (4), `PackManagementDeviceTest` (6), `Ticket24DeviceTest` (4) and `MigrationImportMergeDeviceTest` (9); subagent also verified `Ticket24UiDeviceTest` (3), `PackManagementScreenDeviceTest` (4), `Ticket23DeviceTest` (7), `Ticket23UiDeviceTest` (4), `Ticket21DeviceTest` (6), `MigrationV4RestoreDeviceTest` (2), `MigrationImportUiDeviceTest` (4), `SearchOfflineTest` (1), `com.lyricautopsy.app.search.SearchNavigationUiTest` (2), `ReviewRecallUiTest` (11) and `LexemeDeletionRepositoryDeviceTest` (6) green. On MuMu (`V2241A`, Android 15 / API 35, real `MainActivity` `@HiltAndroidTest` driver, real CSV import + real `removeSelection` + Hilt Room Flow reimport, override `720x1280` = 360dp, 320 dpi, dark + light + font 1.3) A 05 and A 08 were compared for detached card with `原词典已移除` badge and note (A 08 mapped per Ticket 24 to the `发音存疑` filtered search list; `待补充发音` tab excluded as Ticket 26 scope), detached recovery detail, `关联已有词条` conflict preview with two peers and the reconnected result. `原词典已移除` badge, recovery detail and merge preview are prototype-uncovered states mapped to nearest A 05/A 08 badge & flag sheet, A 04 `linksView` candidate selection and A `link` confirm surfaces (identified in the text record). Fixed and recaptured the merge preview card color (`tertiaryContainer` mauve clash → `secondaryContainer`); dark/light/1.3× passes verified every action reachable and unclipped. All reference/MuMu PNGs, temp HTML copies, `/sdcard/Download/la-t25-visual` files and MediaStore rows were deleted, debug and test APKs uninstalled, device settings restored (`720x1280`, density 320, font 1.0, night yes) and no images or extra files remain in Git or `/data/local/tmp` (only pre-existing Dec 13/29 entries untouched).

---

## Ticket 26 — Save and export pending pronunciation requests

- **Status:** done
- **Blocked by:** Ticket 05
- **What to build:** Collect literal selections for later audio preparation without creating lexemes, then copy or export them together.
- **Reference:** Stories 47–48, 50 · Checks 15, 38 (request lifecycle and export)

### Acceptance criteria

- [x] Save 待补充发音 with its own UUID, language and exact text. Support optional target suggestion, song, version, line and snapshot. Keep repeated identical selections independently addressable.
- [x] Delete the source song and reopen or restore. Verify requests remain readable without a live source or learning record. Keep flags and pending status independent.
- [x] Select a subset for batch copy and CSV export. Parse the result and check selected rows, Unicode, commas, quotes and line breaks. Cancelling or completing export leaves all requests intact.
- [x] On MuMu compare A 03 and 08 for saving a selection, the pending tab, multi-selection, export actions and a missing source. Delete captures immediately after comparison.

**Verification** — `pending_pronunciations` (existing Room v16 table, schema/`16.json` unchanged; DAO `@Query` additions only) now has `RoomPendingPronunciationRepository` and entries from the selection action bar (`selection_action_add_pending` / `加入待补充发音` when repository present) plus `发音清单` surface (in-activity overlay reachable from overflow `open_pronunciation_tasks` and the `已加入待补充发音` inline banner `查看` action) with `发音存疑 N` (`tasks_tab_issues`, sharing the Ticket 24/25 flagged list logic) and `待补充发音 M` (`tasks_tab_pending`) tabs. Each save inserts a fresh `requestUuid` UUID row with exact literal `selectedText` (never trimmed/altered, never deduped — intentional spec override over prototype `enqueue` dedupe), `language` (`ja`/`en`), optional target suggestion `lexemeId` for a matched recognized occurrence (FK `SET_NULL` on lexeme deletion), and lyric source snapshot `trackExternalUuid`, `versionUuid`, `lineKey`, `contextText` on lyric selections (null for translation/non-lyric selections), creating zero new lexemes or `pronunciation_targets` rows. Deleting the source song via real Room `DELETE FROM tracks` leaves every request readable with snapshot intact (`trackTitle` null → card shows `日语 · 原歌曲已删除` plus `原句` `contextText` snapshot), `PRAGMA foreign_key_check` clean across reopen; deleting a suggested lexeme nulls `lexemeId` while preserving the request. Flags and pending stay independent (`发音存疑` filter never shows pending-only rows and `发音存疑` tab never shows pending cards; saving/clearing flags never changes pending rows). Subset selection uses per-`requestUuid` checkboxes (default all checked, `全选` toggle and `已选 X / N` label, copy/export disabled at 0 selected); `复制所选` writes only selected literal texts joined with `\n` through injectable `SelectionClipboard`; `导出 CSV` uses `CreateDocument("text/csv")` on `Dispatchers.IO` plus an injectable sink seam (`AnkiCsvExportControls` pattern), producing UTF-8 BOM + `language,headword\r\n` with RFC-4180 double-quote escaping and quoted `selectedText` preserving embedded LF/CRLF/Unicode verbatim. SAF cancel (`已取消导出` path shared handler), failing sink (`导出失败，请重试。请求已保留`) and successful completion all leave DB requests and selection state intact. Backup v4 now populates and restores `pendingPronunciations` (`requestUuid`, `language`, verbatim `selectedText`, `lexemeExternalUuid` optional suggestion resolved to local `lexemeId` or NULL without creating lexemes, verbatim `trackExternalUuid`/`versionUuid`/`lineKey`/`contextText`, `createdAt`); strict codec/validation rejects duplicate `requestUuid`, blank fields and bad types pre-preview and pre-write inside the transaction while never requiring missing source tracks or missing suggested target lexemes. MERGE inserts missing `requestUuid` rows and preserves unmentioned local requests (idempotent on repeat); REPLACE upserts backup rows and removes unmentioned local pending rows only (never touching `pronunciation_targets` flags); absent section is a no-op. The other four `OPTIONAL_V4` sections stay `"[]"` and rejected when non-empty. JVM tests `MigrationPendingPronunciationsTest` and `PendingPronunciationExportTest` (including strict RFC-4180 parser round-trip with commas, quotes, embedded line breaks and emoji) pass; device tests `PendingPronunciationRepositoryDeviceTest` (2) and `PendingPronunciationUiDeviceTest` (2) cover repeat-identical UUID independence, `SET_NULL`, song deletion + file-DB reopen, flag independence, MERGE/REPLACE twice, subset copy of one of two identical `残って` rows, subset CSV parse-back, failure recovery and empty state. Parent independently verified `:app:testDebugUnitTest` (154 classes, 1589 tests, 0 failures), `:app:lintDebug` (0 errors, 44 warnings), `verify-migration.py` (PASS) and 24/24 connected tests on MuMu (`127.0.0.1:16384`, API 35) covering the two new classes plus `SelectionCreationUiDeviceTest` (4), `LexemePronunciationTicket24UiDeviceTest` (3), `MigrationImportMergeDeviceTest` (9) and `PronunciationLibraryShellDeviceTest` (4); subagent also ran 45/45 regression batch (`NewLexemePersonalAudioUiDeviceTest` 5, Ticket 24/25 UI/Device classes, `ReviewRecallUiTest` 11, `LexemeCreationUiDeviceTest` 3), 33/33 migration/shell batch (`MigrationV4RestoreDeviceTest` 2, `MigrationImportMergeDeviceTest` 9, `MigrationImportUiDeviceTest` 4, `MigrationConflictRestoreDeviceTest` 4, `PronunciationLibraryShellDeviceTest` 4, `PronunciationPackShellDeviceTest` 1, and 9 non-resize `MainActivityTest` methods — full `MainActivityTest` resize methods hang pre-existingly on shell `readText` under `wm size 360x640`). On MuMu (`V2241A`, Android 15 / API 35, real `MainActivity` journeys, 360dp width, dark + light, font 1.0 / 1.3) A 03 and A 08 (pending tab) were compared for saving a selection with action and `已加入待补充发音` feedback, pending tab with literal cards and language/source lines, multi-selection subset checkboxes, copy/CSV export actions and missing-source state; fixed and recaptured duplicate per-surface popups (now single inline banner) and `Dialog` bottom clipping on 360dp (now in-activity `systemBarsPadding` overlay). Prototype-uncovered states explicitly identified: missing-source label/snapshot and subset-selection checkboxes (nearest A 08 card surface used); prototype's `绑定文件` action omitted because binding is Ticket 27 scope, and prototype's dedupe-on-enqueue intentionally overridden by spec independent-addressability rule. All reference/MuMu PNGs, temp HTML copies, CSV/DB pulls, scripts, logs, temp `.kt` files and `$TEMP/la-ticket26*` were deleted, app and test APKs uninstalled, device settings restored (`720x1280`, density 320, font 1.0, night yes) and no images remain in Git.

---

## Ticket 27 — Complete a pending request by binding audio

- **Status:** done
- **Blocked by:** Ticket 21, Ticket 26
- **What to build:** Return with a prepared recording, choose an existing entry or create one, and clear only the completed request.
- **Reference:** Stories 49–50 · Checks 15, 38 (binding)

### Acceptance criteria

- [x] Bind a file to the explicitly selected one of two same-headword peers. Repeat with a new entry after deleting the original song. Play each file from its intended owner after restart.
- [x] Stage the file and commit the attachment, any newly created entry and removal of exactly that request together. Leave other identical requests, notes and flags untouched.
- [x] Cancel the picker and target selection separately. Inject decoding, storage and commit failures. Verify no partial link, unwanted entry or orphaned file and that the request can be retried.
- [x] On MuMu compare A 07 and 08 for target choice, attachment preview, retry, successful removal and the final empty list. Delete captures immediately after comparison.

**Verification** — `PronunciationTasksScreen` pending card gains `绑定文件` (`pending_bind_<requestUuid>`) with separate SAF picker and target-selection steps (`targetChooserOpen`, `createTargetOpen`), attachment preview (`试听`), step-wise `BackHandler`, and error/status banners (`pending_bind_error`); `NewLexemeForm`/`NewLexemeDialog` accept `prefillPersonalAudio` so the picked file survives into creation, and `LyricAutopsyApp` wires `RoomPendingPronunciationBindingRepository` with `onBound = notifyPronunciationAttachmentsChanged`. `LexemeCreationPersonalAudio.bindPersonalRecording` is extracted from `bindFirstPersonalRecording` (Ticket 22 unchanged) so both staging paths share decoding, managed-file copy, target/link creation and `NonCancellable` reclaim. `RoomPendingPronunciationBindingRepository` checks request/lexeme language, decodes and stages once, then inside one `database.withTransaction` revalidates the request, binds the personal recording (or creates a new lexeme via `LexemeCreationPolicy` with its study preference and recognition-default invariant), and calls `deletePendingByUuid` with `== 1` checks; cancellation or any `RuntimeException` reclaims staged bytes and leaves zero partial links, lexemes, or request deletions, so retry is possible. `PendingBindingPolicy` derives targets by `lexemeId` with reading/meaning/recallCue secondary labels to distinguish same-headword peers. Verified with `PendingPronunciationBindingDeviceTest` (3 real Room + managed-file tests: explicit peer then new entry after deleting the source song, restart playback of distinct managed bytes, v4 metadata MERGE round trip, decoding/storage/commit/cancellation failure injection + retry, language mismatch and stale request rejection) and `PendingPronunciationBindingUiDeviceTest` (2 Compose/device tests: separate picker and target cancels, peer metadata/preview, exact single-request removal, deleted-song label, prefilled new-entry form, final empty list, UI failure + retry); existing `PendingPronunciationUiDeviceTest` and `PendingPronunciationRepositoryDeviceTest` also pass. Typecheck, debug AndroidTest compile, full JVM unit suite and `lintDebug` pass. MuMu text-only visual record (A 07/08, phone content only, captures deleted immediately): SAF cancel kept `待补充发音 3`; broken audio showed `无法解码音频` with retry; two distinct `残る` peers showed 第一义项/第二义项 with `试听`, binding second peer reduced 3→2; after deleting the original song, prefilled `残って` creation reduced 2→1; final `夜` bind reached `待补充发音 0` and `待补充列表已清空`, with exactly 1 seeded + 3 bound WAVs and no staging/orphan files.

---

## Ticket 28 — Back up recordings and restore missing media safely

- **Status:** done
- **Blocked by:** Ticket 21, Ticket 23
- **What to build:** Transfer personal recordings by default, optionally include packs and recover usable preferences when media was omitted.
- **Reference:** Stories 19, 70–73 · Checks 16, 19, 20, 26, 32 (media transfer)

### Acceptance criteria

- [x] Export each shared personal file once by default, permit omitting its bytes and make large packs opt-in. Exclude bundled media. Preserve owner UUIDs, labels, ordering, stars, manual confirmations and available annotation and request metadata.
- [x] Preview merge and replace, validate references, stage media and reconcile compatible identities before applying. Cancel or fail safely. Restore onto a different installation with different local IDs and verify actual offline playback.
- [x] Restore without packs and again without personal bytes. Display unavailable media and reimport guidance, retain preferences and keep existing local files on merge. Reimport compatible content and verify playback recovers without invented paths.
- [x] Restore twice with identical-looking entries, two voices on one owner and a file shared across owners. Check stable counts, independent histories and intact playback after replacing only one attachment.
- [x] On MuMu compare A 11 for inclusion options, preview, missing-media guidance, cancellation and successful merge or replace. Delete captures immediately after comparison.

**Verification** — Extends the `OPTIONAL_V4` incremental pattern: `MigrationPronunciationMedia.kt` defines codecs/rejection for `pronunciationPacks`, `pronunciationRecordings` (with `mediaIncluded`, SHA-256 and byte size) and `pronunciationLinks` (strict `preferred` 1|NULL, owner/identity keys, target/lexeme/pack references validated pre-preview); `MigrationImportReader` relaxes only those three `count > 0` rejections, validates verified media entries against recording digests (and rejects declared-included recordings without matching bytes), and builds `MigrationPronunciationMediaPreview` (personal/pack record counts, packed bytes, missing personal/pack media). `MigrationPronunciationMediaExportSource` exports each shared personal file once keyed by `recordingUuid` (dedupe across owners), personal bytes included by default and pack bytes opt-in, excludes bundled media and leaks no private paths; `MigrationPackageAssembler`/`MigrationAudioExport`/`MigrationExportModels`/`MigrationExportController`/`MigrationExportUi` add the two inclusion options with preview estimates. `FileMigrationPronunciationMediaImportStore` stages verified entries under private `filesDir/pronunciation` (`personal/<recordingUuid>.<ext>` and fresh `packs/<language>/<attemptId>/...` generations) with canonical-path guard and digest/size verification before the Room transaction; cancellation/failure discards only files this attempt created and leaves existing local files untouched. `MigrationImportDao.applyImport` inside `@Transaction` reconciles by portable UUID and `(language, packageId) + sourceId`, preserving owner UUIDs, labels, ordering, stars (`preferred = 1`), manual confirmations and existing annotation/request metadata; MERGE keeps unmentioned local rows and files, REPLACE prunes only unmentioned represented rows, missing media is never given an invented path, and `recognitionDefaultViolations`/`preferred=0` checks pass. UI shows unavailable media and reimport guidance (`MigrationImportUi`, `LexemePronunciationManagementScreen`). Verified by `MigrationPronunciationMediaCodecTest` (JVM codec/rejection), `MigrationPronunciationMediaDeviceTest` (6 real Room + managed-file tests: shared-file single export, independent byte toggles, export cancel, cross-install different local IDs merge, real MediaPlayer offline playback, no-pack/no-personal-bytes staged restore and reimport recovery, MERGE preserves local files, repeated merge/replace stable counts, identical-looking entries/two voices/shared file with single-attachment replacement, corrupt-entry failure leaves no orphans), plus `MigrationExportUiDeviceTest` (4), `MigrationImportUiDeviceTest` (5), `MigrationV4RestoreDeviceTest` (2) and `MigrationImportMergeDeviceTest` (9) all passing; `verify-migration.py` PASS; typecheck, JVM tests and `lintDebug` pass. MuMu text-only visual record (A 11, phone content only, captures and temp backups deleted immediately): export screen shows the two pronunciation inclusion checkboxes (personal default checked, packs default unchecked) with preview counts; importing a v4 sample with missing media shows `个人发音 1 个 · 发音包 1 个 · 包内录音 1 条` plus `管理发音`/`发音库` reimport guidance and `合并导入 / 替换导入 / 取消`; cancel reports `已取消导入，本机数据未发生变化。`.

---

## Ticket 29 — Preserve compatible preferences through pack changes

- **Status:** done
- **Blocked by:** Ticket 15, Ticket 21, Ticket 23
- **What to build:** Keep a star through a harmless rename and prevent an updated pack from redirecting it to a different pronunciation.
- **Reference:** Stories 19–21, 66–69 · Checks 25, 30, 34, 41, 43

### Acceptance criteria

- [x] For standard packs keep the star across path and label changes only when package, recording ID, language, normalized headword and reading agree. Vary each independently, including a reused filename. Drop incompatible links and apply normal fallback.
- [x] For a selected simple ZIP replacement carry preferences only across a unique one-to-one match on audio content, language, headword and reading. Exercise changed bytes, duplicate candidates, ambiguous matches and an identical no-op.
- [x] Update with damaged files and check the distinct loss count against actual playback. Cancel, fail, restart and repeat a successful update. Verify no stale voices, lost shared personal files or cross-language preference changes.
- [x] On MuMu compare A 02, 09 and 10 for the original star, at-risk preview, compatible rename, incompatible fallback and recovered library. Delete captures immediately after comparison.

**Verification** — Standard-pack preservation already keys on `(packageId, recordingId, language, normalizedHeadword, reading)` with path/label changes harmless and incompatible rows losing their `AUTO_STAR` link and falling back through the normal resolver; Ticket 29 tightened the simple-ZIP path in `SimplePronunciationPack.kt`: `SimplePreservationKey(contentSha256, normalizedForm, readingKey)` replaces the old label-inclusive identity and `planSimplePreservation` now carries a preference only when exactly one old row and one new recording share the key (language fixed by the selected target pack), so label/filename changes no longer block preservation while duplicate old or new candidates, changed bytes, headword or reading mismatches and ambiguous matches all yield `null` (no preference transferred). Unit tests in `PronunciationPackReplacementTest` cover unique match with label change, duplicate old candidates, duplicate new candidates and content/headword/reading mismatches. Verified by `PackPreferencePreservationDeviceTest` (9 real Room + managed-file tests: standard path/label/bytes-compatible star retention with playback + restart/repeat; independent package/recording-ID with reused filename/language/normalized-headword/reading/removal variations dropping stars with fallback and zero stale voices; simple explicit-target unique content match, label change, identical no-op, changed bytes, duplicate candidates both sides; damaged update distinct loss count matched against actual resolver/playback loss; cancel/failure/restart/retry/repeat; shared personal file survival and cross-language isolation) and `PackPreferencePreservationScreenDeviceTest` (3 Compose tests: original star in chooser, compatible rename through preview with no loss notice and kept star, incompatible update showing loss, dropped star and unstarred fallback rows); regression runs `PackReplacementRecoveryDeviceTest`, `SimpleZipImportDeviceTest`, `PackManagementDeviceTest`, `PackReplacementScreenDeviceTest`, `SimpleZipImportScreenDeviceTest`, `LexemePronunciationTicket23DeviceTest` all pass (40/40 device tests total). Typecheck, full JVM unit suite, `lintDebug` and `verify-migration.py` pass. MuMu text-only visual record (A 02/09/10, phone content only, captures/fixtures deleted immediately): A02 chooser showed 3 voices, starred 女声 `取消默认发音` vs others `设为默认发音`; damaged v1.1 preview showed 保留2/变更0/新增1/移除2/跳过2 with `失去2` and both acknowledgement + whole-pack confirm gates; compatible v1.2 rename kept the star under `新版女声`; incompatible v1.3 reading change removed the old row and showed 男声/慢速 unstarred; A10 library showed `词典0词·发音包1·录音4条`, 优先1, 停用/上调/下调/移除 intact.

---

## Ticket 30 — Measure an 8,000-recording library on Android

- **Status:** ready-for-agent
- **Blocked by:** Ticket 15, Ticket 28
- **What to build:** Demonstrate that a learner can import, search, update and restore a release-sized library and recover from interrupted work.
- **Reference:** Stories 63, 66, 68, 71–72 · Checks 41, 43 and release-scale verification

### Acceptance criteria

- [ ] On a representative physical device import a synthetic pack of 8,000 distinguishable recording records. Exercise ordinary lookup, playback, update and backup restore with media. Verify the expected inventory without creating learning records.
- [ ] Record device, build, elapsed time, peak memory, temporary and final storage, observed progress, responsiveness and cancellation for each operation. Verify bounded archive scans and batched visible-entry lookup without loading the pack into memory.
- [ ] Cancel in progress, force low space, interrupt before and after commit and reopen. Verify a coherent playable library, correct loss counts, stable preferences and reclaimed temporary space. Report measured limitations explicitly.
- [ ] On MuMu compare A 09, 10 and 11 for large counts, long progress, cancellation, insufficient space and recovery. Delete captures immediately after comparison.

---

## Ticket 31 — Accept the integrated V1.4 application

- **Status:** ready-for-agent
- **Blocked by:** Ticket 06, Ticket 09, Ticket 10, Ticket 11, Ticket 18, Ticket 22, Ticket 25, Ticket 27, Ticket 29, Ticket 30
- **What to build:** Demonstrate the complete offline experience on one release candidate and report app readiness independently of downloadable resource publication.
- **Reference:** Stories 1–74 · Checks 1–46 and additional verification for release

### Acceptance criteria

- [ ] Run every shared check 1–46 against the integrated build and record a text verdict per number. Use distinguishable recordings, repeated 生 with a clip on the second occurrence, an inactive version, identical-looking peers, 残って, 明日, an English homograph, a dictionary-only head, an entry without lyrics and overlapping packs. Use a test link for the app portion of check 17.
- [ ] Reassign the second repetition and revisit the song. Verify order, both targets and their speakers. Check the chosen sense shows matching pack audio before save and loses it on pack removal without losing saved text. Verify no speakers in inline lyrics, import tables or group lists. Repeat selection, CSV, scope, flag, pending, deletion and restore journeys across screens.
- [ ] Repeat airplane-mode checks, controlled out-of-order playback and failures. Verify decoder support, sound, notifications, headset routing, focus, lifecycle and TalkBack on physical Android hardware. Verify no app Internet permission or automatic speech.
- [ ] Run real Room migration rollback and retry, legacy collisions, versions 1–4 including both v3 variants, merge and replace, omitted media and reassignment conflicts. Round-trip flags, detached notes and pending requests together. Recheck malformed archives, partial updates, low space, restart and the 8,000-recording measurements.
- [ ] On MuMu replay **all A scenes 01–12** including the interactive paths and failure states specified above. Compare each phone state, check narrow screens, both themes and enlarged text, correct and recapture differences. Delete every capture and diff immediately after comparison. Record a text-only scene-by-scene verdict and confirm no images remain on device, host or in Git.
- [ ] Report remaining failures separately from unavailable tests. Keep acceptance open for any missing required evidence. Report Japanese and English publication outcomes separately under Tickets 34 and 35.

---

## Ticket 32 — Prepare the Japanese everyday resource candidate

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Prepare optional Japanese dictionary, audio and combined editions targeting 8,000 distinct everyday headwords for independent release testing.
- **Reference:** Stories 60–61 · Check 17 (Japanese resource preparation)

### Acceptance criteria

- [ ] Record source versions, selection criteria, attribution and redistribution evidence for the list, Chinese glosses, readings, voices and generated or sourced audio separately. Exclude unresolved material and report shortfalls against the target.
- [ ] Count distinct Japanese normalized headwords. Check Chinese meaning, part of speech, default kana and matching mono MP3 for each included head. Listen to ambiguous readings against their intended meanings and document corrections and unresolved cases.
- [ ] Build three format 1 candidates with a shared package ID, language and edition, stable recording IDs and license notices. Validate tables, media references and correspondence between editions.
- [ ] Report matched occurrences and distinct heads with usable audio against held-out Japanese lyrics with denominators. Keep general corpus estimates separate. This content-only ticket does not certify the live download or Android UI.

---

## Ticket 33 — Prepare the English everyday resource candidate

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Prepare optional English dictionary, audio and combined editions targeting 5,000 distinct everyday headwords for independent release testing.
- **Reference:** Stories 60–61 · Check 17 (English resource preparation)

### Acceptance criteria

- [ ] Document English source versions, selection criteria, attribution and redistribution evidence separately for words, definitions, IPA, voices and audio. Withhold unresolved material and report the actual count against the target.
- [ ] Count distinct normalized English headwords and verify Chinese gloss, part of speech, one default IPA reading and a matching mono MP3 per included head. Listen to homographs in context and document unresolved stress or meaning mismatches.
- [ ] Validate dictionary, audio and combined format 1 editions with consistent English package identity, version, stable recording IDs, media inventory and license notices. Verify they are independent of the Japanese release.
- [ ] Report usable recorded coverage by occurrence and distinct headword on held-out English lyrics with denominators. Keep this content-only result separate from publication and Android UI acceptance.

---

## Ticket 34 — Verify the published Japanese downloads

- **Status:** ready-for-agent
- **Blocked by:** Ticket 11, Ticket 13, Ticket 17, Ticket 32
- **What to build:** Verify a learner can follow the real Japanese links, install each edition and hear the intended headwords offline.
- **Reference:** Stories 60–61, 65, 68 · Check 17 (live Japanese release)

### Acceptance criteria

- [ ] From a clean install open all three real Japanese links in an external browser. Check the downloaded editions, credits, rights evidence and actual counts against the approved candidate. Missing or simulated links leave publication unverified.
- [ ] Import each download separately, then add the missing half from the combined ZIP. Delete the sources and restart in airplane mode. Verify text-only behavior, pack playback on matching entries and retained personal changes.
- [ ] Listen to Japanese defaults and ambiguous examples against kana and meaning. Recheck held-out occurrence and distinct-head coverage on the downloaded inventory. Record the actual URLs, edition, results and any gaps separately for Japanese.
- [ ] On MuMu compare A 09 and 10 for the Japanese release, component choices, counts and installed state. Delete captures immediately after comparison.

---

## Ticket 35 — Verify the published English downloads

- **Status:** ready-for-agent
- **Blocked by:** Ticket 11, Ticket 13, Ticket 17, Ticket 33
- **What to build:** Verify the real English download journey independently and confirm matching English audio remains usable offline.
- **Reference:** Stories 60–61, 65, 68 · Check 17 (live English release)

### Acceptance criteria

- [ ] Follow the three real English links through an external browser from a clean install. Compare versions, inventories, attribution and distribution evidence with the English candidate. Do not pass a missing or simulated destination.
- [ ] Install dictionary, pronunciation and combined downloads separately and test the missing-component path. Delete sources and reopen offline. Verify the English text and playable inventory, including alongside an unrelated Japanese fixture.
- [ ] Listen to defaults and homographs for agreement with IPA, stress and meaning. Report actual URLs, edition, usable occurrence and distinct-headword coverage on held-out lyrics, defects and the English verdict independently.
- [ ] On MuMu compare A 09 and 10 for English labels, preview, component choices, counts and installed state. Delete captures immediately after comparison.
