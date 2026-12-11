# LyricAutopsy Implementation TODO

- Status: approved for implementation planning
- Source specification: `docs/init/lyricautopsy-spec.md`
- Parent issue: https://github.com/GTX10086Ti/LyricAutopsy/issues/1
- Product shape: scheme C — dual modes with one shared lyric-context card
- Initial languages: English and Japanese
- Data strategy: local-first; no cloud sync, account or managed LLM dependency
- Required commit identity: `GTX10086ti <gtx10086@qq.com>`

## Working rules

- Each ticket is a vertical slice with an observable behavior and its own tests.
- A ticket must not be considered complete if it only adds a layer without a usable path through the app.
- Keep source data, generated data and user overrides separate.
- Keep raw lyrics, normalized timing, optional word timing and manual corrections separate.
- Use stable external IDs and content fingerprints for import, Grammar Packs and migration.
- Do not introduce cloud sync, remote media, managed LLM, ASR model execution or recording features into the first release.
- Do not record a review result until the user advances from the detail page.

## Dependency overview

```text
T01
└─ T02.1 ─ T02.2 ─ T02.3 ─ T02.4 ─ T02.5 ─ T02.6 ─ T02.7 ─ T02.8
   ├─ T03 ─ T04 ─ T05
   │          ├─ T06 ─ T07
   │          └─ T08 ─ T09 ─ T10
   ├─ T11.1 ─ T11.2 ─ T11.3 ─ T11.4 ─ T11.5
   │                              ├─ T11.6 ─ T11.7 ─ T11.8 ─ T11.9
   │                              └─ T11.10 ─ T11.11
   ├─ T13 ─ T14.1 ─ T14.2 ─ T14.3 ─ T14.4 ─ T14.5 ─ T14.6
   │                              └─ T14.7 ─ T14.8 ─ T14.9 ─ T14.10
   │                                                  ├─ T14.11 ─ T14.12 ─ T14.13
   │                                                  └─ T15
   └─ T16.1 ─ T16.2 ─ T16.3 ─ T16.4 ─ T16.5 ─ T16.6 ─ T16.7
                                      └─ T16.8 ─ T16.9 ─ T16.10 ─ T17

T05 + T08 + T11.11 → T12
T11.11 + T12 → T18
T08 + T09 + T10 + T12 + T15 + T17 + T18 → T19
T19 → T20
```

## T01 — Android 工程与质量基线 ✅

**Blocked by:** None

**What to build:** A runnable Android project with Kotlin, Jetpack Compose, Hilt, Room, Media3, two primary destinations and a test baseline.

**Acceptance criteria:**

- [x] App launches and shows 学歌 and 背词.
- [x] Compose, Room, Hilt and Media3 dependencies are configured.
- [x] Unit, instrumentation and lint commands are available.
- [x] Test fixtures and fake data can be injected without production services.
- [x] No cloud, account or remote service dependency is introduced.

## T02 — 本地歌曲与 LRC 导入 ✅

### T02.1 — 选择本地音频并建立导入草稿 ✅

**Blocked by:** T01

**What to build:** The user selects an MP3/FLAC through SAF and sees an import draft with a persisted URI.

**Acceptance criteria:**

- [x] MP3, FLAC and common audio MIME types are accepted.
- [x] Read permission is persisted where supported.
- [x] File name, URI state and cancel action are visible.
- [x] The next import step is unavailable until audio is selected.

### T02.2 — 选择 LRC 并预览解析结果 ✅

**Blocked by:** T01

**What to build:** The user selects an LRC file and sees parsed lyric lines before persistence.

**Acceptance criteria:**

- [x] Multiple timestamps, offsets, metadata tags and empty lines are handled.
- [x] Start time and text are shown in a preview.
- [x] Parse failures identify the cause.
- [x] Preview does not write to the database.

### T02.3 — 读取音频元数据并生成 Track Bundle ✅

**Blocked by:** T02.1, T02.2

**What to build:** Audio metadata, media locator and raw lyric lines are combined into the standard Track Bundle.

**Acceptance criteria:**

- [x] Title, artist and duration are read.
- [x] Raw lyric lines and media URI are preserved.
- [x] A stable import draft is produced.
- [x] Missing metadata is explicitly represented or surfaced.

### T02.4 — 持久化 Track 与 Media Source ✅

**Blocked by:** T02.3

**What to build:** The import draft is transactionally persisted as a Track and Media Source and appears in the library.

**Acceptance criteria:**

- [x] Internal IDs and external UUIDs are both stored.
- [x] Source kind, locator and health state are stored.
- [x] The library shows title, artist, duration and language state.
- [x] Duplicate detection does not rely only on title.

### T02.5 — 持久化歌词行与时间来源 ✅

**Blocked by:** T02.4

**What to build:** Lyric lines are persisted and available to the track detail with raw and normalized timing.

**Acceptance criteria:**

- [x] Line order, start time, derived end time and timing source are stored.
- [x] Raw and normalized lyric layers remain separate.
- [x] The final line does not exceed track duration.
- [x] Invalid timing is marked or rejected explicitly.

### T02.6 — 导入事务与失败回滚 ✅

**Blocked by:** T02.4, T02.5

**What to build:** A failed import leaves no partial Track, Media Source or lyric data.

**Acceptance criteria:**

- [x] Track, Media Source and Lyric Lines are written in one transaction.
- [x] Any failure rolls back the complete import.
- [x] Retrying does not create partial duplicates.
- [x] Errors can be recovered by reselecting files.

### T02.7 — 重复导入、媒体健康与重新关联 ✅

**Blocked by:** T02.4

**What to build:** The user can identify duplicate songs, detect broken local sources and relink audio without losing learning data.

**Acceptance criteria:**

- [x] UUID, content fingerprint and media information participate in duplicate detection.
- [x] Invalid URI permissions produce a visible health state.
- [x] Audio can be relinked while lyrics, lexemes and user content remain.
- [x] Relinking does not change external track identity.

### T02.8 — 导入状态、取消与错误恢复 ✅

**Blocked by:** T02.6, T02.7

**What to build:** Import exposes progress, cancellation and recoverable failure states.

**Acceptance criteria:**

- [x] Waiting, parsing, writing, success and failure states are visible.
- [x] Cancellation leaves no partial data.
- [x] Errors identify the stage and next action.
- [x] Valid, malformed and interrupted fixtures are covered.

## T03 — 语言检测、确认与 Language Pack 状态 ✅

**Blocked by:** T02.8

**What to build:** Import detects language, shows confidence, requires confirmation and displays English/Japanese pack state.

**Acceptance criteria:**

- [x] The user can manually select English or Japanese.
- [x] Mixed-language songs can be marked.
- [x] Track primary language, line language and occurrence language are distinct.
- [x] Missing packs show an explicit state.
- [x] Pack version, size, license and installation state are visible.

## T04 — 歌词时间轴与逐句浏览 ✅

**Blocked by:** T02.5, T03

**What to build:** Track detail shows current, previous and next lyric lines and supports line selection.

**Acceptance criteria:**

- [x] Current and neighboring lines have clear hierarchy.
- [x] Raw and normalized timing layers are available.
- [x] Derived LRC end times retain their source.
- [x] Word timing and manual correction layers can be added later without overwriting raw data.

## T05 — 主播放器与原句切片 ✅

**Blocked by:** T04

**What to build:** Full-song playback, line preview, line looping and main-player state restoration.

**Acceptance criteria:**

- [x] Media3 clipping uses the line start and end positions.
- [x] Consecutive previews do not repeatedly resume the main player.
- [x] Preview ends, card collapse and page exit stop the preview correctly.
- [x] A previously playing full song resumes at its prior position when appropriate.
- [x] Playback errors do not corrupt learning state.

## T06 — 英语词条提取与词典 ✅

**Blocked by:** T03, T04

**What to build:** English lyrics produce Lexemes and Occurrences that are highlighted in the lyric line.

**Acceptance criteria:**

- [x] Tokenization, normalization and lemmatization are language-pack driven.
- [x] Phrases and fixed expressions can be Lexemes.
- [x] Surface, UTF-16 offsets, language and contextual meaning are stored.
- [x] English IPA is available.
- [x] Multiple occurrences do not create duplicate review units.

## T07 — 日语词条提取与读音 ✅

**Blocked by:** T03, T04, T06

**What to build:** Japanese lyrics produce Lexemes, readings and Occurrences without relying on whitespace.

**Acceptance criteria:**

- [x] Kanji and kana normalization is supported.
- [x] `残って` can normalize to `残る`.
- [x] Readings and Occurrences are stored.
- [x] Japanese lexemes do not merge with English homographs.

## T08 — 单曲词条与共享语境卡 ✅

**Blocked by:** T05, T06, T07

**What to build:** Single-song lexeme browsing supports stable shuffling, in-place expansion, lyric context and line playback.

**Acceptance criteria:**

- [x] Session shuffle order is stable.
- [x] Expansion shows original line, Surface, contextual meaning and grammar state.
- [x] Line playback and return-to-lyrics are available.
- [x] Missing Grammar Pack is a normal state.
- [x] Single-song browsing does not change global SRS due dates.

## T09 — 用户内容与覆盖层 ✅

**Blocked by:** T08

**What to build:** Users can add notes, tags, hidden state and familiarity, and override incorrect generated content.

**Acceptance criteria:**

- [x] User content is stored separately from source/generated data.
- [x] Overrides do not mutate original lyrics, dictionary or Grammar Pack data.
- [x] Individual grammar points or lexemes can be hidden.
- [x] Overrides can be exported and restored.

## T10 — 本地多语言搜索 ✅

**Blocked by:** T06, T07, T09

**What to build:** Search songs, lyrics, lexemes, grammar hints, notes and tags and navigate back to context.

**Acceptance criteria:**

- [x] English search finds Lemma and Surface.
- [x] Japanese search finds kanji, kana and normalized lexemes.
- [x] Results identify their content type.
- [x] Notes and tags are searchable.
- [x] Search works without network access.

## T11 — 全局复习状态机与 SRS 事件 ✅

### T11.1 — 按语言生成复习队列 ✅

**Blocked by:** T06, T07

**What to build:** Review home shows due/new counts by language and creates the selected queue.

**Acceptance criteria:**

- [x] English and Japanese queues are separate.
- [x] Due and new counts are visible.
- [x] Completed lexemes do not re-enter the current queue.
- [x] Mixed-language review requires explicit selection.

### T11.2 — 判断页只显示词条 ✅

**Blocked by:** T11.1

**What to build:** The recall page shows only the lexeme and language.

**Acceptance criteria:**

- [x] Meaning, pronunciation, lyrics, grammar and context are hidden.
- [x] Progress and exit actions are visible.
- [x] The lexeme is accessible to screen readers.
- [x] Queue state is not regenerated during recomposition.

### T11.3 — 三档判断进入详情状态 ✅

**Blocked by:** T11.2

**What to build:** Selecting 认识, 模糊 or 忘记 enters detail with a provisional rating.

**Acceptance criteria:**

- [x] All three options have clear semantics and labels.
- [x] Selection changes state to `detail`.
- [x] The initial rating is provisional.
- [x] No completed Review Event or Review State update occurs yet.

### T11.4 — 详情页改判 ✅

**Blocked by:** T11.3

**What to build:** The user can change the rating after inspecting the detail.

**Acceptance criteria:**

- [x] Current rating is visible.
- [x] Rerating updates only the provisional value.
- [x] Rerating does not create a second event.
- [x] Rerating does not advance the queue.

### T11.5 — 下一词与队列完成 ✅

**Blocked by:** T11.3

**What to build:** Advancing records the final result and moves to the next lexeme or completion state.

**Acceptance criteria:**

- [x] The final result is submitted only on next.
- [x] The next lexeme returns to `recall`.
- [x] Queue completion returns to review home.
- [x] Exiting does not mark the current lexeme complete.

### T11.6 — 写入 Review Event ✅

**Blocked by:** T11.5

**What to build:** Each final submission writes one append-only Review Event.

**Acceptance criteria:**

- [x] Lexeme, final rating and timestamp are stored.
- [x] Initial rating and rerating flag are stored.
- [x] Detail-opened state is stored.
- [x] Events are not overwritten by ordinary updates.

### T11.7 — 更新 Review State ✅

**Blocked by:** T11.6

**What to build:** The final rating updates the Lexeme’s current scheduling state.

**Acceptance criteria:**

- [x] Each Lexeme has one Review State.
- [x] State and event update in one transaction.
- [x] Scheduling failure leaves event and state consistent.
- [x] Multiple songs do not create multiple states.

### T11.8 — 记录响应时间与算法版本 ✅

**Blocked by:** T11.6

**What to build:** Review Events record response time and scheduler version.

**Acceptance criteria:**

- [x] Time from recall display to first rating is recorded.
- [x] Detail expansion and rerating are recorded.
- [x] Scheduler algorithm version is recorded.
- [x] Old events remain interpretable after scheduler changes.

### T11.9 — 调度器策略边界 ✅

**Blocked by:** T11.7

**What to build:** Review scheduling is behind a replaceable strategy boundary.

**Acceptance criteria:**

- [x] The scheduler does not depend on UI.
- [x] Scheduling results are testable.
- [x] The current algorithm can be replaced.
- [x] FSRS-specific parameters are not hard-coded into screens.

### T11.10 — 复习中断与恢复 ✅

**Blocked by:** T11.5, T11.6

**What to build:** Review state survives interruption, exit and recoverable data errors.

**Acceptance criteria:**

- [x] Current lexeme and queue position can be restored.
- [x] Unsubmitted provisional ratings are not recorded as complete.
- [x] Submitted events are not duplicated.
- [x] Recovery failure returns safely to review home.

### T11.11 — 复习状态机集成验证 ✅

**Blocked by:** T11.4, T11.5, T11.6, T11.7, T11.8, T11.9, T11.10

**What to build:** English, Japanese and mixed queues validate the complete review state machine.

**Acceptance criteria:**

- [x] `recall → detail → detail → recall` is covered.
- [x] Completion and interruption recovery are covered.
- [x] Exactly one final event is recorded per completed lexeme.
- [x] Cross-song Lexemes retain one Review State.

## T12 — 复习详情与跨歌曲语境 ✅

**Blocked by:** T05, T08, T11.11

**What to build:** Review detail shows part of speech, pronunciation/reading, base meaning, lyric contexts, contextual meanings, grammar and cross-song examples.

**Acceptance criteria:**

- [x] Surface → Lexeme mapping is visible.
- [x] All relevant contexts for the selected language are shown.
- [x] Each context supports playback, return-to-lyrics and Grammar Pack access.
- [x] Notes and tags are reachable.
- [x] Mixed-language review remains explicit.
- [x] No answer content appears before the initial judgment.

## T13 — Grammar Pack 请求导出与 Prompt ✅

**Blocked by:** T03, T04

**What to build:** Export a standardized Grammar Pack request and language-specific prompt.

**Acceptance criteria:**

- [x] Request includes schema version, fingerprints, language, prompt version and stable line keys.
- [x] Each line includes text, text hash and actual language.
- [x] Long songs can be exported in batches.
- [x] Export warns that lyrics may be sent to an external model.
- [x] The app does not upload or call an LLM.

## T14 — Grammar Pack 校验、预览与导入 ✅

### T14.1 — Grammar Pack Schema 与解析

**Blocked by:** T13

**What to build:** Parse supported Grammar Pack JSON.

**Acceptance criteria:**

- [x] Format and schema version are recognized.
- [x] Manifest, Line and Point structures parse.
- [x] Unsupported versions and invalid JSON are rejected.
- [x] Parse failure does not modify the database.

### T14.2 — Manifest 与指纹校验

**Blocked by:** T14.1

**What to build:** Validate whether the package matches the current song and lyrics.

**Acceptance criteria:**

- [x] Lyrics fingerprint is checked.
- [x] Track fingerprint is checked.
- [x] Lyrics mismatch rejects the package.
- [x] Metadata-only mismatch produces a warning.

### T14.3 — 歌词行匹配

**Blocked by:** T14.2

**What to build:** Match returned lines to current lyric lines using stable keys.

**Acceptance criteria:**

- [x] Line key, text hash and language are used.
- [x] Database auto-increment IDs are not required.
- [x] Duplicate lyric lines use a duplicate ordinal.
- [x] Unmatched lines appear as invalid or uncovered.

### T14.4 — Grammar Point 校验

**Blocked by:** T14.3

**What to build:** Validate type, quote, explanation and order for each point.

**Acceptance criteria:**

- [x] Quotes locate in the original line.
- [x] Types are allowed for the language.
- [x] Length, order and duplicates are checked.
- [x] HTML, scripts and excessive content are rejected.

### T14.5 — 包级与行级错误策略

**Blocked by:** T14.2, T14.4

**What to build:** Distinguish package rejection, metadata warning, invalid lines and uncovered lines.

**Acceptance criteria:**

- [x] Lyrics mismatch cannot import.
- [x] Metadata warning requires confirmation.
- [x] Line-level errors can be skipped.
- [x] Errors identify line and reason.

### T14.6 — 导入预览模型

**Blocked by:** T14.5

**What to build:** Show valid, invalid and uncovered lines before import.

**Acceptance criteria:**

- [x] Valid and invalid point counts are visible.
- [x] Invalid quotes and reasons are visible.
- [x] Total lyric line count is visible.
- [x] Preview does not write data.

### T14.7 — 仅导入有效行

**Blocked by:** T14.6

**What to build:** Confirming import persists only validated points.

**Acceptance criteria:**

- [x] Invalid lines do not overwrite existing hints.
- [x] Valid lines can be imported.
- [x] Result matches the preview.
- [x] Cancel leaves existing data unchanged.

### T14.8 — Grammar Pack 持久化与来源信息

**Blocked by:** T14.7

**What to build:** Persist valid points with source, model, prompt version and import time.

**Acceptance criteria:**

- [x] Song, line and point relations are stored.
- [x] Source and version metadata are stored.
- [x] Import is transactional.
- [x] Detail can show provenance.

### T14.9 — 导入失败原子性

**Blocked by:** T14.8

**What to build:** Failed import cannot create partial packs or damage the previous pack.

**Acceptance criteria:**

- [x] Parse, validation and write failures roll back.
- [x] Reimport does not duplicate points.
- [x] Previous valid pack remains usable.
- [x] Errors can be retried safely.

### T14.10 — Grammar Pack 状态

**Blocked by:** T14.8, T14.9

**What to build:** Maintain NONE, READY, PARTIAL, STALE and REJECTED states.

**Acceptance criteria:**

- [x] State matches valid line coverage.
- [x] Partial import shows PARTIAL.
- [x] Rejected import creates no data.
- [x] Song and detail screens can consume the state.

### T14.11 — 多批次合并

**Blocked by:** T14.8

**What to build:** Merge multiple Grammar Packs by line key.

**Acceptance criteria:**

- [x] Duplicate batches do not duplicate points.
- [x] Different batches merge into one song.
- [x] Missing batches show uncovered lines.
- [x] Merge failure preserves the existing valid pack.

### T14.12 — 重新导入与替换预览

**Blocked by:** T14.8

**What to build:** Reimport shows added, replaced and removed point differences before replacement.

**Acceptance criteria:**

- [x] Current pack is not replaced before confirmation.
- [x] Differences are visible.
- [x] Cancel is available.
- [x] Provenance updates after replacement.

### T14.13 — Grammar Pack 契约测试

**Blocked by:** T14.9, T14.10, T14.11, T14.12

**What to build:** Validate the complete import chain with valid, wrong-fingerprint, invalid-quote, stale and multi-batch fixtures.

**Acceptance criteria:**

- [x] All error classes are covered.
- [x] Partial import and cancel are covered.
- [x] Reimport and batch merge are covered.
- [x] Failed import preserves old data.

## T15 — Grammar Pack 过期、覆盖与用户控制 ✅

**Blocked by:** T09, T14.13

**What to build:** Handle stale hints and allow users to hide, delete or override generated points.

**Acceptance criteria:**

- [x] Text, order or language changes mark hints STALE.
- [x] Timestamp-only changes do not mark hints stale.
- [x] Stale hints remain viewable with a warning.
- [x] User overrides do not mutate source packs.
- [x] Re-export is available.

## T16 — 本地迁移包导出

### T16.1 — 迁移 Manifest 与包骨架 ✅

**Blocked by:** T02.8

**What to build:** Establish the versioned migration package skeleton and Manifest.

**Acceptance criteria:**

- [x] Format, schema version, export time and app version are included.
- [x] Package checksums are included.
- [x] Data summary and media policy are included.
- [x] Empty packages can be identified and rejected.

### T16.2 — 导出歌曲、媒体源与歌词 ✅

**Blocked by:** T16.1, T02.5

**What to build:** Export Tracks, Media Sources, lyric lines and timing layers.

**Acceptance criteria:**

- [x] UUIDs, metadata and media sources are preserved.
- [x] Raw and normalized lyrics are preserved.
- [x] Timing source and correction layers are preserved.
- [x] Local URIs are not treated as portable paths.

### T16.3 — 导出词条、出现位置与语言包信息 ✅

**Blocked by:** T16.1, T06, T07

**What to build:** Export Lexemes, Occurrences, languages and language-pack versions.

**Acceptance criteria:**

- [x] Lexeme UUID, language and normalized form are preserved.
- [x] Surface, offsets and contextual meanings are preserved.
- [x] Language-pack version and license information are preserved.
- [x] English and Japanese data remain distinguishable.

### T16.4 — 导出用户内容与覆盖层 ✅

**Blocked by:** T16.1, T09

**What to build:** Export notes, tags, hidden state, familiarity and user overrides.

**Acceptance criteria:**

- [x] User content remains separate from source data.
- [x] Overrides retain their source association.
- [x] Hidden and familiar states survive export.
- [x] User corrections can be restored.

### T16.5 — 导出 Review State 与 Review Event ✅

**Blocked by:** T16.1, T11.11

**What to build:** Export current review state and complete event history.

**Acceptance criteria:**

- [x] Each Lexeme Review State is preserved.
- [x] Event order, ratings and algorithm versions are preserved.
- [x] Response time and rerating data are preserved.
- [x] Imported data can continue scheduling.

### T16.6 — 导出 Grammar Pack ✅

**Blocked by:** T16.1, T14.13, T15

**What to build:** Export Grammar Packs, provenance, state and user overrides.

**Acceptance criteria:**

- [x] Ready, partial and stale states are preserved.
- [x] Source, prompt version and import time are preserved.
- [x] Hidden and corrected points are preserved.
- [x] Exported packs can be revalidated.

### T16.7 — 可选音频打包与重关联信息 ✅

**Blocked by:** T16.2

**What to build:** Let the user export metadata only or include audio files.

**Acceptance criteria:**

- [x] Metadata-only mode does not copy audio.
- [x] Audio mode stores files, source and relinking information.
- [x] Estimated size is visible.
- [x] Missing or uncopyable audio is recorded.

### T16.8 — 校验和、版本与来源 ✅

**Blocked by:** T16.2, T16.3, T16.4, T16.5, T16.6, T16.7

**What to build:** Generate complete checksums, versions and provenance for the package.

**Acceptance criteria:**

- [x] Every data section can be verified.
- [x] Schema version is identifiable.
- [x] Export app version is identifiable.
- [x] Corrupted packages are detected before import.

### T16.9 — 导出预览、进度、取消与错误恢复 ✅

**Blocked by:** T16.8

**What to build:** Export shows summary, progress, cancellation and recoverable errors.

**Acceptance criteria:**

- [x] Song, lexeme, event and audio counts are shown before export.
- [x] Large exports can be cancelled.
- [x] Cancellation does not leave a corrupt package.
- [x] Failed export can be retried.

### T16.10 — 迁移包契约测试 ✅

**Blocked by:** T16.9

**What to build:** Validate export contracts with complete, empty, missing-audio, corrupted and incompatible-version fixtures.

**Acceptance criteria:**

- [x] Manifest and checksums are verified.
- [x] UUID preservation is verified.
- [x] Metadata-only and audio modes are verified.
- [x] Cancel and failure recovery are verified.
- [x] T17 can recognize the exported package.

## T17 — 本地迁移导入、冲突预览与重新关联 ✅

**Blocked by:** T16.10

**What to build:** Import a migration package with preview, merge/replace/cancel and media relinking.

**Acceptance criteria:**

- [x] Import does not modify the database before confirmation.
- [x] UUIDs and fingerprints are preserved.
- [x] Missing audio shows relinking state.
- [x] Merge and replace behavior is explicit.
- [x] Failed import can be retried safely.

## T18 — Anki/CSV 互操作导出 ✅

**Blocked by:** T11.11, T12

**What to build:** Export lexemes, contexts, meanings and review data for other local tools.

**Acceptance criteria:**

- [x] Stable ID, Lemma, Surface, lyric line and contextual meaning are preserved.
- [x] Review State and required review information are included.
- [x] Format and field mapping are documented.
- [x] Anki/CSV is clearly distinguished from a complete backup.

## T19 — 可访问性、错误恢复与性能护栏 ✅

**Blocked by:** T08, T09, T10, T12, T15, T17, T18

**What to build:** Add accessibility, recoverable errors and local-data performance safeguards across core screens.

**Acceptance criteria:**

- [x] Rating, playback and Grammar states do not rely only on color.
- [x] Key actions have semantic labels and keyboard/screen-reader support.
- [x] Import, playback, search and migration failures have recovery states.
- [x] Large libraries do not repeatedly query during recomposition.
- [x] Missing audio, language packs and Grammar Packs have explicit states.

## T20 — 端到端验收与发布候选 ✅

**Blocked by:** T19

**What to build:** Validate the complete MVP with the approved fictional songs and fixtures.

**Acceptance criteria:**

- [x] Local import, lyrics, playback, lexemes, review and search work end to end.
- [x] English and Japanese both complete the core loop.
- [x] The three-rating review flow and Review Event behavior are correct.
- [x] Valid, invalid, partial and stale Grammar Pack cases pass.
- [x] Local migration and Anki/CSV export pass.
- [x] Core tests, instrumentation tests and lint pass.
- [x] No cloud sync, remote media or managed LLM dependency is introduced.

## Review checkpoints

- [ ] Confirm T02.1-T02.8 granularity.
- [ ] Confirm T11.1-T11.11 state-machine granularity.
- [ ] Confirm T14.1-T14.13 validation/import granularity.
- [ ] Confirm T16.1-T16.10 export granularity.
- [ ] Confirm whether T17 should be split after the export contract is stable.
- [ ] Confirm whether T19 should be split by accessibility, recovery and performance.
