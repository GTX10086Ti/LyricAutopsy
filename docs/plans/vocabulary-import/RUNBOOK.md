# V1.3 · Vocabulary management and personalized learning — Execution Runbook

- **Baseline commit (`docs_commit_sha`)** — `060cc2d5c7b33c036810b8f616c9011a6b6d2b16`
- **Spec** — `docs/plans/vocabulary-import/spec.md`
- **TODO** — `docs/plans/vocabulary-import/TODO.md`
- **Total tickets** — 24
- **Initial frontier** — Tickets 01, 03 and 04
- **Batch policy** — Default 8–12 tickets per session (5–8 for heavy tickets), subject to the session cap. Use 1 ticket = 1 commit. Work sequentially in a shared working tree. Parallel execution is enabled in up to three isolated Git worktrees.

## References & Standards

- **Domain glossary** — [CONTEXT.md](../../../CONTEXT.md)
- **ADRs** — [0001 · Separate reference data from study records](../../adr/0001-separate-reference-data-from-study-records.md) and [0002 · Require confirmation for Lexeme re-extraction](../../adr/0002-require-confirmation-for-lexeme-re-extraction.md)
- **Coding standards** — No tracked `AGENTS.md` or `CODING_STANDARDS.md` at baseline. Follow existing Kotlin and Compose patterns in `app/src/main` and the [test precedents](spec.md#prior-art-and-device-checks) in `app/src/test` and `app/src/androidTest`.
- **Build** — Gradle 8.9 wrapper, Kotlin DSL, AGP 8.7.3, Kotlin 2.0.21, JVM 17, Android min/compile/target 26/35/35. Compose BOM 2024.10.00, Material 3, Room 2.6.1, KSP 2.0.21-1.0.27, Hilt 2.52 and Media3 1.4.1. Use JUnit 4 and AndroidX instrumentation with `com.lyricautopsy.app.LyricAutopsyTestRunner`.
- **Prototype pointer** — [STORYBOARD.html](STORYBOARD.html), archived on `codex/prototype-vocabulary-import` at `7b32bd6`. Use only the phone interior of A · 逐句卡片 as the working assumption. B, C and desktop controls stay in the demo.
- **Storage** — [Database guide](database.md), [reference migration](migration-14-15.sql) and [study projection](study-projection.sql). Ticket 01 owns the coordinated Room 14 → 15 migration and schema export. Portable package v3 is separate.

## Parallel execution

Read [TODO.md](TODO.md) at the current integrated revision. `ready-for-agent` describes specification readiness. Start a ticket only when every direct blocker is complete and integrated. The table covers all 36 edges. Rows are possible parallel starts, with blockers in parentheses. Batch boundaries are suggestions. Fill open slots from the current frontier without waiting for unrelated work.

| Batch | Slot 1 | Slot 2 | Slot 3 |
| --- | --- | --- | --- |
| 1 | 01 Upgrade | 03 Line lookup | 04 Review counts |
| 1 | 02 First recognition (01) | 05 Preview (01) | 10 Corrections (03) |
| 1 | 06 Dictionary (03, 05) | 08 Memberships (05) | |
| 2 | 07 Senses (06) | 12 Search (06) | 13 Scope (04, 08) |
| 2 | 09 Combined import (07, 08) | 14 Preferences (03, 13) | 18 Recognition (02, 07) |
| 2 | 19 Preview changes (18) | 21 Export (07, 10, 14) | |
| 3 | 20 Apply changes (19) | 22 Restore (21) | 15 Markers (14) |
| 3 | 11 Removal (06, 10) | 16 Review session (13) | 17 Annotation (14) |
| 3 | 23 Device checks (09, 11, 12, 15, 16, 17, 20, 22) | | |
| 3 | 24 Release checks (23) | | |

1. Keep `feat/vocabulary-import` as the integration branch. From its current tip, use a separate branch and directory per concurrent ticket, e.g. `git worktree add -b codex/v13-01 ..\LA-v13-01 HEAD`. Keep build outputs local to each tree. If worktrees are unavailable, execute sequentially.
2. Agree on shared interfaces before concurrent edits. In particular, 06 and 08 share the preview from 05, and 07 and 12 share dictionary lookup. Serialize overlapping edits when necessary. Reserve MuMu exclusively for one ticket at a time, including installs, connected tests and screenshots.
3. Integrate one verified ticket at a time. Rebase the ticket branch onto the latest local integration tip, resolve overlaps, rerun affected checks and fast-forward the integration branch. Include the ticket's own TODO status, criteria, commands, results, UI evidence paths and gaps in its commit. Preserve other tickets' updates. Recompute readiness after integration.
4. Run the integrated checks before closing a batch. Record cross-ticket notes with the last ticket. Keep intermediate builds private until backup and recognition safeguards are complete.

## Verification Commands

Run from the repository root in PowerShell 7. On the prepared host `JAVA_HOME=C:\LAENV\jdk-17`, `ANDROID_HOME=C:\LAENV\android-sdk` and `GRADLE_USER_HOME=C:\LAENV\gradle`. Use `adb` and `sqlite3` on PATH.

- **Typecheck** — `.\gradlew.bat :app:compileDebugKotlin`
- **Lint** — `.\gradlew.bat :app:lintDebug`
- **Single JVM test class** — `.\gradlew.bat :app:testDebugUnitTest --tests "com.lyricautopsy.app.review.ReviewQueueTest"`
- **Single device test class** — `.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.search.SearchActiveVersionTest"`
- **Full debug suite** — `.\gradlew.bat :app:testDebugUnitTest :app:connectedDebugAndroidTest`
- **Supplemental SQLite checks** — `pwsh -NoProfile -File docs/plans/vocabulary-import/verify-migration.ps1`

### Local host environment (Windows)

- **OS / shell** — Windows 10, Windows PowerShell 5.1; `pwsh` 7 is not installed, so the optional `verify-migration.ps1` cannot run as written. `sqlite3` is not on PATH.
- **JDK** — `D:\Software\Java-jdk` (Oracle JDK 21.0.1, JVM target 17). The inherited `JAVA_HOME` points to the non-existent `C:\Program Files\Java\jdk-17`; set `$env:JAVA_HOME = 'D:\Software\Java-jdk'` in each session before running Gradle.
- **Android SDK** — `D:\Code\AndroidSDK`, wired through the untracked `local.properties` (`sdk.dir=D\:\\Code\\AndroidSDK`); `ANDROID_HOME` is not set. Installed: `cmdline-tools;latest` (`cmdline-tools\latest\bin\sdkmanager.bat`), `platforms;android-35` (r2), `build-tools;35.0.0`, `platform-tools` 37.0.3; all SDK licenses accepted. `D:\Software\AS_SDK` holds an older SDK (platforms 36/36.1 only) and is not used by this project.
- **adb** — `D:\Code\AndroidSDK\platform-tools\adb.exe` (not on PATH; use the full path or add it to PATH).
- **Gradle** — `GRADLE_USER_HOME=D:\Software\AS_SDK\Gradle`. The wrapper downloads Gradle 8.9 on first run (only 8.14.5 and 9.5.0 are cached there); AGP 8.7.3, Kotlin 2.0.21 and Hilt 2.52 are not cached yet, so the first build needs network access to `services.gradle.org`, `dl.google.com`, Maven Central and the Gradle Plugin Portal (all verified reachable).
- **Emulator** — Nox 7.0.5.9 (`D:\Software\Nox\bin\Nox.exe`), Android 7.1.2 / API 25, adb endpoint `127.0.0.1:62025`. This is below the project's minSdk 26, so debug APKs fail to install and connected tests cannot run on it; the MuMu procedure below does not apply to this host. Use an Android 8.0+ emulator or device for device checks; compilation and JVM unit tests need no device.

### MuMu

Use a disposable test library. Preserve existing learner data. Before running connected tests, ensure the intended test instance is the only connected device. Check the actual port in `info` before using the example endpoint.

```powershell
$mumu = 'C:\Program Files\Netease\MuMu\nx_main\MuMuManager.exe'
& $mumu info -v 0
# If stopped, run: & $mumu control -v 0 launch
$env:ANDROID_SERIAL = '127.0.0.1:16384'
adb connect $env:ANDROID_SERIAL
adb devices -l
adb -s $env:ANDROID_SERIAL shell getprop sys.boot_completed
```

Wait for `1`. Baseline device was Android 15, API 35, V2241A. Store evidence outside the repo under `C:\code\LA_screenshot\` by ticket and revision. Record the tested revision, theme, font size, device and scenario.

### Real dictionary inputs

Test only. Keep these third-party files outside Git and the APK. Local inputs are in `C:\code\LA_vocabulary_fixtures\LA-v13\` and MuMu's `/sdcard/Download/LA-v13/`. Use the system picker. Retain upstream notices for [ipa-dict and its English source](https://github.com/open-dict-data/ipa-dict/tree/972cd67dd5f96bc5660e28070cde26e3928abcd7) and [JMdict via jmdict-simplified](https://github.com/scriptin/jmdict-simplified/releases/tag/3.6.2%2B20261215195728) with the [EDRDG licence](https://www.edrdg.org/edrdg/licence.html).

| Files | Mapping and expected checks |
| --- | --- |
| `en-sample.tsv` | English, no headings, Headword and IPA. Seven entries including *happy*, *habit*, *bank* and *saw*. Check preview, corrections and repeat updates. |
| `en-ipa.tsv` | Same mapping, 125,927 source heads. Seed active *happy* and *harbor* first. Check **ha** across pages with lyric hits first and quieter remaining results. Record timings, responsiveness, rejected rows and duplicates in 23. |
| `group-5000.csv` and `group-300.csv` | English, `headword` header, group only. Assign both to the same empty test group. These synthetic lists overlap by 200. Follow T06 for 5,000 → cancel → 5,000 → apply twice → 5,100 → clear → reload 300. They carry no exam classification. |
| `ja-senses.tsv` | Japanese with headings. Map Headword, kana reading, English gloss and part of speech. 50 rows across eight spellings. Check multiple senses for 心臓 / しんぞう and one learner identity. For a T09 variant, establish the old 心 occurrence before importing. |

Keep bulk tests separate from the [reset acceptance fixture](spec.md#storyboard-acceptance-fixture). The English sample already contains *harmony*, which T05 must add. Keep the original commute CSV, invalid-row cases, polysemy tests and seeded group memberships for T01–T12.

<details>
<summary>Rebuild the five files in an external scratch directory with PowerShell 7 and Node.js</summary>

```powershell
$ipa = 'https://raw.githubusercontent.com/open-dict-data/ipa-dict/972cd67dd5f96bc5660e28070cde26e3928abcd7'
$jp = 'https://github.com/scriptin/jmdict-simplified/releases/download/3.6.2%2B20261215195728/jmdict-eng-common-3.6.2%2B20261215195728.json.zip'
Invoke-WebRequest "$ipa/data/en_US.txt" -OutFile en_US.txt
Invoke-WebRequest "$ipa/LICENSE" -OutFile ipa-LICENSE
Invoke-WebRequest $jp -OutFile jm-common.zip
if ((Get-FileHash en_US.txt).Hash -ne '2af6f154a5c363275f052d1f85acedef38ed185ca9745aa4314be77f6b70de67') { throw 'IPA checksum mismatch' }
if ((Get-FileHash jm-common.zip).Hash -ne '622e354aa0023d95781e17161bd15a64d59cbe5e18510750105e5247c7d744a2') { throw 'JMdict checksum mismatch' }
Expand-Archive jm-common.zip -DestinationPath .
@'
const fs=require('node:fs'), out='LA-v13/';
fs.mkdirSync(out,{recursive:true});
const en=fs.readFileSync('en_US.txt','utf8').trimEnd().split(/\r?\n/);
const entry=s=>s.split('\t')[0];
const save=(name,rows)=>fs.writeFileSync(out+name,rows.join('\n')+'\n');
save('en-ipa.tsv',en);
save('en-sample.tsv',en.filter(r=>['bank','habit','happy','harbor','harmony','rain','saw'].includes(entry(r))));
const heads=en.map(entry).filter(w=>/^[a-z]+$/.test(w));
save('group-5000.csv',['headword',...heads.slice(0,5000)]);
save('group-300.csv',['headword',...heads.slice(4800,5100)]);
const ja=['headword\treading\tmeaning\tpartOfSpeech'];
const wanted=new Set(['心','心臓','空','夜','桜','残る','生','フィルム']);
const allows=(a,t)=>a.includes('*')||a.includes(t);
for(const w of require('./jmdict-eng-common-3.6.2.json').words){
  const h=w.kanji[0]?.text??w.kana[0].text;
  if(!wanted.has(h))continue;
  for(const r of w.kana.filter(k=>allows(k.appliesToKanji,h)))
    for(const s of w.sense.filter(x=>allows(x.appliesToKanji,h)&&allows(x.appliesToKana,r.text)))
      ja.push([h,r.text,s.gloss.map(g=>g.text).join(' / '),s.partOfSpeech.join(', ')].join('\t'));
}
save('ja-senses.tsv',ja);
'@ | node -
if ($LASTEXITCODE -ne 0) { throw 'Fixture generation failed' }
adb -s $env:ANDROID_SERIAL push LA-v13 /sdcard/Download/
adb -s $env:ANDROID_SERIAL shell "sha256sum /sdcard/Download/LA-v13/*"
Get-FileHash .\LA-v13\*
```

</details>

### Baseline evidence

At the planning baseline, Kotlin compilation, lint (37 warnings), four `ReviewQueueTest` tests and 11 SQLite checks passed. The existing matching debug APKs passed 14 tests across `SearchActiveVersionTest` and `LexemeExtractionServiceTest` on MuMu. All five pushed files matched host hashes. A direct SQLite load against the proposed migration found 125,927 English heads, 1,861 raw **ha** matches, eight Japanese heads, 50 Japanese sense rows, 5,100 merged memberships and zero new Lexemes. Integrity and foreign keys passed. This bypassed the Android importer. App-level import, timings and the full regression suite remain pending.

## Pre-Agreed Constraints

- **Testing seams** — Start at 学歌 or 背词 with a populated library and real repositories. Reuse existing file picker, playback, clock and clipboard substitutes. Assert visible text, accessible states, selected passages, clipboard output and durable records after reopening. Cover cancel, interruption, stale previews and failure. Use real language packs separately from explicitly seeded Occurrences. Compare counts at a fixed instant.
- **Upgrade and portability** — Exercise fresh, populated and multi-hop upgrades. Verify v1/v2 package reads and full and reduced v3 exports, merge, replace, rollback and restart through the existing database and package seams. Preserve confirmed originals, file selection, annotation timing, listening practice, clips, learning history and field provenance.
- **Learning behavior** — Fresh installs and upgrades default to all encountered Lexemes. Only the demo starts with IELTS and N5 + N4. Dictionary and group imports alone create no learning records. Update existing sources directly. Prioritize active lyric context before pagination, preserve default ordering within each set and keep muted results readable. Require confirmation to change existing recognition.
- **Out of scope** — Bulk enrollment from personal lists, separate rated single-word practice, arbitrary lyric-span card creation, user-managed source versions, manual ranking, bundled third-party dictionaries or exam memberships, arbitrary binary formats, full Anki collections, tokenizer replacement, scheduler changes, direct LLM calls, automatic lyric revision, spoken pronunciation, a third destination, general settings page, runtime layout selector and desktop demo controls.
- **Release checks** — Ticket 23 covers all ten scenes in both themes, narrow screens, larger text, keyboard, Back, unavailable audio and large inputs. Ticket 24 reruns [T01–T12](spec.md#end-to-end-scenarios) and regressions on the integrated candidate.

## Cross-Ticket Notes

<!-- Append only. At each batch end, record 1–5 concise conventions, gotchas or helper discoveries for the next session. -->

- **Vocabulary import pipeline (05–08):** Pure preview/draft lives in `vocabulary/VocabularyImportModels|Preview.kt` (`VocabularyHeadwordNormalizer`, `VocabularyGroupPolicy`, ack reset on any config change). Dictionary plan/apply is `VocabularyDictionaryPlan.kt` + `VocabularyDictionaryImportRepository` (`data/VocabularyDictionaryDao`); membership is `VocabularyMembershipPlan.kt` + `VocabularyMembershipRepository` (`data/VocabularyMembershipDao`); all apply paths recheck a snapshot/revision inside one transaction and roll back on failure. Combined dictionary+membership confirmation is still explicitly blocked for Ticket 09. `dictionaryRevision` bumps once per affected language on dictionary change only (never on membership-only or scope edits).
- **Lookup / corrections (06, 07, 10):** Effective field order is correction → built-in → imported → missing in `usercontent/LexemeFieldResolution.kt`; imported data stays only in `vocabulary_entries`/`vocabulary_senses` (ordered paired tuples, all alternatives on detail). `UserOverrideField` is MEANING/IPA/READING; IPA is en-only, READING ja-only. Standalone usercontent transfers stay meaning-only and must not clear/copy pronunciation; full-package overrides carry all three.
- **Study eligibility (13–17):** Use the single shared projection in `study/StudyProjection.kt` + `StudyEligibilityRepository`/`StudyScopeDao` (mirrors `study-projection.sql`, bound to one `:now`). Absent `vocabulary_language_state` = ALL; SELECTED + zero selected groups = explicit empty scope; ALL keeps `vocabulary_groups.selected` flags. Review counts/queues, scope previews and Song/lexeme scope queries already use it; Ticket 14 controls only add `lexeme_study_preferences` (FORCE/IGNORE/FOLLOW) and the projection already honors it. Ticket 16 still needs session freeze across scope edits.
- **First recognition (02):** New Lyric versions schedule `pending_lexeme_extractions` per confirmed original language in the creating transaction. Automatic callers (startup backfill, detail entry, activation) must call `LexemeExtraction.finishInitialPass` (pending-only, consumes rows atomically even for zero hits, leaves unavailable packs pending); `extractTrack` remains explicit-only. Imported dictionary heads already feed candidate lookup via `LexemeDao.importedHeadwordsFor`; group memberships never supply recognition candidates.
- **Verification gotcha:** `connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=...` accepts only `androidTest` class names — including a JVM `src/test` class in the filter makes the run fail. Test classes/fixtures for scope live under `app/src/androidTest/.../study/` (e.g. `StudyScopeFixture`).
- **Song reader & annotation filters (15–17):** `StudyEligibilityRepository` (`observeScopeRows`, `observeTrackScope`) feeds reader underlines, 词条-tab status/effective meaning, zero-count reason and `externalAnnotationTargetsForScope` (IN_SCOPE = `isInScope`, UNMASTERED = `isMarked`); `StudyMarkerPreferenceStore` (`study_reader_preferences`, default on) is display-only. Passing `studyEligibilityRepository = null` to `TrackDetailScreen` keeps pre-Ticket-15 rendering for older tests. External annotation prompt wording now follows Song/lyrics language (English/Japanese).
- **Review session freeze (16):** `ReviewHomeScreen` freezes a started round's `ReviewLexemeEntry` list via `ReviewSessionEntriesSaver` (flat `(lexemeId, languageTag, normalizedForm)` triples) so scope edits and recreation keep stage/current card/completed set; header scope entry tags are `review_recall_scope` / `review_detail_scope`, and the session scope language comes from the current card.
- **Imported-head recognition & re-extraction (18–20):** `LexemeExtractor.extract(pack, text, importedHeadwords)` already merges dictionary heads (longer match replaces fully covered built-in spans; ambiguous/partial/equal-range conflicts surface as `unresolved`). `ReextractionPreviewPlanner` is pure; `ReextractionApplyValidator` compares snapshot (`lines`, `dictionaryRevisions`, `processedLanguages`, `changes`); `RoomReextractionPreviewSource.apply` revalidates all Songs then writes in one transaction (reuse `(language, normalizedForm)` Lexeme, `LexemeDao.deleteOccurrence`, `PracticeClipDao.detachOccurrence` only clears `occurrenceId`, consumes processed-language pending rows). Entry points: Song overflow `menu_reextraction_preview`, management `open_reextraction_batch`.
- **Portable package v3 (21–22):** `MIGRATION_PACKAGE_SCHEMA_VERSION = 3` adds sections `vocabularySettings/vocabularyGroups/vocabularyMemberships/vocabularyEntries/studyPreferences`; export checkbox `migration_export_include_dictionaries` defaults on (omitted dictionaries still write settings with `dictionaryIncluded=false`); unfinished `pending_lexeme_extractions` blocks export. `MigrationVocabularyRestore` plans MERGE/REPLACE and `MigrationImportDao.applyImport` revalidates + writes in one transaction (`dictionaryRevision` bumps only on dictionary change). Migration tests pin legacy fixtures to v2 so v1/v2 restore paths stay covered.
- **Local device gap (15–22):** this host has no Android 8.0+ device/emulator (Nox is API 25 < minSdk 26); androidTest classes for tickets 15–22 compile via `compileDebugAndroidTestKotlin` but connected runs remain unverified until executed on an API 26+ device/MuMu.
