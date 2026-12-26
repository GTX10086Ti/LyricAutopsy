# V1.4 · Offline lexeme pronunciation

**Scope frozen · 2026-12-27.** Each lexeme has one default written reading and can have several local recordings. Same-headword lexemes remain independent.

The scope includes decisions Q1–Q71. Use the [database design](database.md) and [delivery sequence](implementation.md) for implementation.

## Approved UI · A · 词条列表

Keep the waveform and transport above the current lyric and translation. Below the line, list the matching lexemes with headword, reading, short gloss and a separate speaker. A tap on the row opens the selected entry. A tap on the speaker plays its preferred recording. Show the adjacent expander only for two or more playable recordings. Use the **选择发音** bottom sheet for previews, stars, flagging, adding files and entry into **管理发音**. Keep management available in details when the expander is hidden.

This layout keeps the current lyric, playback controls and several headwords visible together. It is the implementation baseline for V1.4. The offline storyboard is archived on local branch `codex/prototype-lexeme-pronunciation` at `958e479`, file `docs/plans/lexeme-pronunciation/STORYBOARD.html`. Open it with `?variant=A&scene=1` for the reader and `?variant=A&scene=2` for the chooser. Scenes 3–12 cover shared flows. B, C, the prototype switcher, simulation controls and walkthrough sidebar stay outside the app. Use the existing Android player and styles. The storyboard illustrates interactions with sample data.

## Goal

Learners can tap a speaker beside a headword to hear its default pronunciation offline, even without a song recording, lyric timing or learning record. They can flag a pronunciation that sounds wrong for later checking.

## Independent lexemes sharing a headword

- [Each explicitly created lexeme has its own identity](../../adr/0004-keep-same-headword-lexemes-independent.md). Allow multiple entries in the same language with the same normalized headword, including entries with identical readings. Creating one never overwrites an existing entry. Repeated lyrics or dictionary senses alone do not create duplicates.
- For example, `生` (`なま`, raw) and `生` (`せい`, life) each have one default pronunciation. Editing the meaning, correction, audio, notes, tags, flag, pending request, preference, familiarity, rating or review schedule of one leaves the other unchanged.
- Search must expose each independent lexeme and open the chosen one. Scope personal actions, playback requests and review answers to the selected lexeme even when the next card displays the same spelling. Switching to a same-headword card cancels pending and active audio.
- Preserve existing lexemes, occurrence links and history on upgrade. Keep reference dictionaries and group membership lists keyed by language and headword. A spelling match alone never authorizes moving personal data between entries.
- A group headword matches every same-language lexeme sharing it. Apply **跟随分组**, **强制学习** or **忽略** separately for each lexeme.
- Importing multiple dictionary senses keeps them as reference data. Offer **创建独立词条** on an individual sense to prefill the headword, meaning, reading and matching audio for review before saving. Only an explicit save creates a learning record through this action. Save the headword, meaning, part of speech and reading the learner confirms, independent of later changes to the source dictionary. Pack recordings remain managed by their pack.
- A learner may write a **区分提示** for a same-headword card, such as `动词` for `lead`. On recall show only the normal prompt and any learner-supplied cue. Never generate a hint from the meaning, pronunciation, audio label or part of speech. Keep the same boundary for accessibility output.

### Lyric recognition and reassignment

- Maintain one **默认匹配词条** per same-language headword with multiple lexemes. Preserve the existing match on upgrade and when another lexeme is created. Let learners change the default for future recognition without moving existing occurrences.
- **更换关联词条** lets the learner reassign one occurrence to a same-headword lexeme or create one. Preview and confirm the specific occurrence. Preserve the original text, range, timing, practice clips, other occurrences and both review histories. Protect the manual choice during later re-extraction and require explicit confirmation to change it.
- Before deleting a learner-created lexeme, preview the affected songs and occurrences across **all lyric versions**, personal content, history and audio. Let the learner reassign links to an existing or new same-headword lexeme, or explicitly confirm **解除全部歌词关联并删除**. If peers remain, appoint a successor to a deleted recognition default. A choice of successor alone never moves existing links.
- Apply reassignment or unlinking and deletion together. Preserve occurrence identity on reassignment. On unlinking, remove the lexeme association while preserving the lyric text, timing, translations, saved practice clips and their ranges. Leave other entries' histories and shared recordings intact. Cancel or re-preview if the affected data changes before confirmation.

## Where learners can listen

- Place the speaker on collapsed and expanded song cards, global search lexeme rows, regular details and dictionary-only details. Keep it separate from the action that opens or expands the card. A group membership alone still creates no card. Give the speaker an accessible label such as `朗读词头：残る`.
- Leave inline lyric text, import preview tables and group membership lists free of speaker buttons.
- In review, show the speaker only after the learner reveals the answer. Opening a card or revealing an answer never starts audio.
- Listening creates no learning record and leaves groups, study preferences, familiarity, ratings and review schedules unchanged.

## Default reading and multiple recordings

- Resolve the written reading for the selected lexeme consistently across lookup, songs and revealed review answers, including entries with no active lyric example. For dictionary-backed entries use V1.3 precedence (saved correction, built-in dictionary, imported dictionary). For a learner-created entry, corrections override the fields saved at creation. Reset restores those fields, including a field originally left blank. A later dictionary refresh must never replace the chosen sense. Preserve alternate senses and their readings as reference text. Opening `残る` from `残って` still displays `のこる`.
- Allow several personal files per lexeme, including recordings of different readings. For example, a learner can attach files labelled `あした` and `あす` to one `明日` card. The app does not infer the spoken content. Playing or starring either file leaves the written reading, dictionary senses, lyric association and learning history unchanged.

### Playing and choosing a recording

- A tap on the speaker plays the preferred recording if available. Keep compact cards to a speaker and a **选择发音** expander, with the expander visible only for two or more playable recordings. Use one panel for preview, stars, flagging, adding and managing audio. Keep **管理发音** accessible from details even with one or zero recordings. Hide all pronunciation controls until review reveal.
- Show personal recordings explicitly attached to this lexeme and matching recordings from all enabled packs. Display the label, source and duration. Previewing a row plays it once. Only **设为默认** (star) changes the persistent preference. Keep the choice for this lexeme across screens and restarts. A change of preference alone never starts playback.
- Match pack recordings by language, headword and effective reading. When an entry lacks a reading, match only a single unambiguous pack reading. Multiple voices for that reading remain selectable. When the file lacks a reading, apply the [unlabelled recording rules](resource-packs.md#matching-a-recording-with-no-reading). Leave conflicting candidates for explicit confirmation. Never offer an unrelated personal file just because the spelling matches.
- If there is no usable preference, try available personal files in the learner's order, then eligible enabled packs in priority order. If none is playable, show **暂无发音** and offer library management and personal import. A disabled pack temporarily suspends its preferred recording. Restore that preference on re-enable unless the learner chose another in the meantime. Never start playback on re-enable.

## Flagging and finding pronunciation issues

- Let learners set or clear **发音存疑** and save a free-form **读音备注** such as `nokoru`, a mnemonic or an explanation. Treat the flag, note and formal correction as independent. Neither a flag nor a note changes the default, selects a recording or modifies the study marker.
- Allow flags and notes on dictionary-only entries without creating a learning record, changing the dictionary or enabling ratings. Keep annotations on the selected entry across surfaces. Never copy a dictionary-only flag or note to every same-headword lexeme.
- Global search offers a **发音存疑** filter. With an empty query, show all flagged entries, including independent entries with the same spelling. With a query, narrow those results. Clearing a flag removes just that result without erasing its note or correction.
- Preserve dictionary-only flags and notes after removal. Show **原词典已移除** in filtered results, retain the original language and headword, and offer **创建词条**, **关联已有词条** and **取消存疑**. Reconnect a returning dictionary entry when unambiguous. Let the learner choose the target if there are several. Creating a same-headword entry elsewhere never silently moves annotations.

## Local pronunciation library

Use a [local pronunciation library](../../adr/0003-use-local-audio-for-headword-pronunciation.md) for ordinary speaker actions. Publish the everyday dictionaries and matching pre-generated TTS audio separately from the APK. Provide links that learners can open in a browser to download and import the resources they choose. The app does not download files itself. Support English and Japanese libraries independently and prioritize Japanese resource preparation. Learners can supplement the default set with their own packs and individual files.

The current built-in vocabulary contains 58 [English headwords](../../../app/src/main/java/com/lyricautopsy/app/lexicon/EnglishLanguagePack.kt#L328) with IPA and 41 [Japanese headwords](../../../app/src/main/java/com/lyricautopsy/app/lexicon/JapaneseLanguagePack.kt#L356) with kana. These 99 entries are the small bundled core. The optional everyday dictionaries must cover substantially more vocabulary. Rule-based extraction and learner imports can produce additional headwords.

The [everyday vocabulary research](../../research/everyday-vocabulary-packs.md) informs the first release targets of 8,000 Japanese and 5,000 English headwords, each with a Chinese meaning, part of speech, one default reading and matching audio. Count distinct language and normalized headword pairs for resource coverage only. Offer separate dictionary and audio downloads plus a combined package for each language. Validate coverage on held-out lyrics before expanding. Confirm redistribution rights for the word list, definitions and synthesized recordings separately.

### Packs and personal audio

- Follow the [resource package format and import rules](resource-packs.md). A standard ZIP has a manifest, a dictionary table, a pronunciation table or both, plus the referenced audio. Keep existing CSV and TSV dictionary import and accept simple ZIPs of recordings named by convention.
- Preview valid content, errors, space required and changes before writing. Keep usable dictionary entries even when their recordings fail. Require explicit acknowledgement to skip invalid items. On an upgrade, show how many previously playable recordings would be lost, including losses caused by skipped errors. Only explicit confirmation replaces the whole pack. Never blend old rows into the replacement. Cancellation or failure leaves installed resources unchanged.
- Identify standard updates by package ID and version. Merge dictionary updates using V1.3 rules and replace the updated audio pack as a unit. Keep valid preferences and personal data. Reimporting the same release creates no duplicates.
- Keep dictionary and pack removal independent. Offer an explicit choice to also remove the companion resources, with scope and expected space savings shown before confirmation. Retain personal files, corrections, learner-created entries, links and learning history.
- Show estimated storage use before import. Copy accepted audio to app-managed storage so the learner can delete the source ZIP. Manage each pack independently within its language. Support reordering, disabling, replacing and removing packs. Removing a pack releases its storage.
- In **管理发音**, allow single and batch file selection, custom labels, previews, starring, reordering, replacement and unlinking. Keep each lexeme's labels, ordering and preference independent. No in-app recording, trimming or speech recognition is included.
- Allow the same personal file to be explicitly linked to several lexemes. Replacing or unlinking it on one lexeme preserves all other links and their playback. Deleting a lexeme follows the same rule. Release an app-managed personal file only after the last link is gone. Leave the learner's original file untouched.

### Optional third-party resource

An example of an optional learner import is [Tofugu and WaniKani's Japanese vocabulary audio](https://github.com/tofugu/japanese-vocabulary-pronunciation-audio/tree/9725e0e7d628ab616e8b14e126d3daa33eba8d36) (CC BY-SA 4.0). Its 6,355 MP3 files total about 165 MB. Exact filename matches for `headword【reading】` cover 34 of the 41 [built-in Japanese entries](../../../app/src/main/java/com/lyricautopsy/app/lexicon/JapaneseLanguagePack.kt), including `残る【のこる】` and `明日【あした】`. The collection lacks `明日【あす】`. This is a filename comparison only. Audio quality and coverage of learner dictionaries remain unverified.

## Create a lexeme from selected text

Long-press to select text in the pinned line, original lyrics, translations, definitions, examples and revealed review answers. Preserve recall without hints and keep the practice editor's existing gestures. Online translation is outside V1.4.

1. Let the learner copy selected text, a recognized headword or its reading for use in an external tool of their choice. Copy only on request. The app neither calls a cloud service nor supplies a generator.
2. Offer **待补充发音** for later work, even without a lexeme. Save the language and original selection, optionally with its source song and line. Allow batch copy and CSV export. On return, let the learner create an entry or choose an existing one. Remove only the corresponding request after the attachment is saved. Cancellation, a failed import or a missing source song leaves the request available. Keep **发音存疑** independent.
3. Open **新建词条** from the selection or vocabulary management. Prefill the literal selection and allow editing before saving. Only language and headword are required. A meaning, one default reading and local audio files can be added now or later. The confirmed action creates an independent lexeme even if the same headword exists. A selection by itself never edits the library or the review queue.
4. The text and its pronunciation belong together. A file generated for `残って` must never silently replace the pronunciation of `残る`. An unrecognized phrase can be a headword in its own right. Preserve existing lyric positions and the practice draft.
5. Default **加入学习范围** to checked. Save **强制学习** when checked and **忽略** when unchecked. Apply this choice only to the new lexeme.
6. Include learner-created headwords in future lyric recognition. Revisit existing lyrics only through [confirmed re-extraction](../../adr/0002-require-confirmation-for-lexeme-re-extraction.md). A spelling match with several candidates must never select a record just because it was returned first.

Preserve both existing constraints.

- The [MVP](../../../app/src/androidTest/java/com/lyricautopsy/app/T20MvpAcceptanceTest.kt#L274), [search](../../../app/src/androidTest/java/com/lyricautopsy/app/search/SearchOfflineTest.kt#L23) and [external annotation](../../../app/src/androidTest/java/com/lyricautopsy/app/library/ExternalAnnotationDeviceTest.kt#L91) tests all check that the installed app lacks the Internet permission. The learner controls any transfer to an external tool.
- [Existing lyric gestures](../vocabulary-import/spec.md#L200) open a recognized word or select a line. Practice selection edits a draft and can start an audition. A separate text selection must preserve these interactions.

## Backup and restore

Include learner-created lexemes with their original fields, unresolved dictionary annotations, recall cues, default recognition choices, manual occurrence links, pronunciation flags, notes, existing reading corrections and pending requests by default. Preserve each lexeme's recording links, labels, order and preferred recording. Include shared personal audio once by default with an option to omit audio files. Large imported pronunciation packs are opt-in. Avoid duplicating bundled resources. Preserve personal settings if a pack is absent on restore and explain how to reimport it.

Use the external UUID as the learning identity across backup, restore and merge. Apply the existing merge or replace policy to the same identity. Preserve different UUIDs as separate entries even when their visible fields are identical. Keep each entry's own audio, corrections, occurrence links and history. Never merge histories by spelling. Reimporting the same backup must not duplicate entries. If two default recognition choices conflict, retain the local choice and report the conflict in preview.

Compare lyric associations by song, version, line and exact original text range before applying an imported link. An older assignment to the same occurrence can conflict with a manual reassignment even if both lexeme UUIDs are valid. Show the conflict in restore preview. Keep the local manual assignment by default. Use the backup assignment only on explicit selection. Keep a single association, its manual status and the matching practice clip link together. Never duplicate the occurrence or discard the clip just to satisfy a different lexeme ID.

### Upgrade constraints

Upgrade V1.3 automatically. Preserve UUIDs, occurrences, study settings, corrections, reviews and schedules. Use each existing lexeme as its headword's initial recognition default and start with no pronunciation files. No song reimport, re-extraction or study setup is required. Continue to read legacy backups and apply the same identity rules on restore.

V1.3 enforces a [unique language and headword pair](../../../app/src/main/java/com/lyricautopsy/app/data/LexemeEntity.kt#L41). [Extraction](../../../app/src/main/java/com/lyricautopsy/app/data/LexemeDao.kt#L250) selects a single match and [search](../../../app/src/main/java/com/lyricautopsy/app/search/SearchRepository.kt#L160) collapses matches. [Backup validation](../../../app/src/main/java/com/lyricautopsy/app/migration/MigrationLexemeExport.kt#L290) and [restore planning](../../../app/src/main/java/com/lyricautopsy/app/migration/MigrationImportMerge.kt#L185) also assume that the pair is unique. Update all four paths together and test an upgrade with existing learning history and a legacy backup. Preserve stable external identifiers and reject duplicate identities within a backup.

## Playback

The playback baseline is `main` at `fb0502e` (background playback and waveform changes). Verify ancestry before implementing against the feature branch.

- Start pronunciation only on a tap. During preparation, existing playback follows its normal rules, including automatic repeats and any scheduled return to the song. These automatic transitions leave the pronunciation request pending. If preparation fails, leave playback alone.
- Only hand off once the audio for the latest request on the current card is prepared for playback. A successful file lookup or submission to the player is insufficient. At handoff, pause the song at its current position and end any active or paused line, loop or preview. Preserve the parked song position and practice draft. Cancel pending repeats, automatic returns and boundary auditions.
- Pronunciation is foreground-only. Leaving the card, locking the screen or switching apps cancels pending and active pronunciation. It has no media notification or headphone controls of its own.
- A new pronunciation request replaces the previous one. An explicit recording play, resume or line change from the app, notification or headphones cancels pending and active pronunciation before the recording plays.
- On headphone or Bluetooth output loss, audio focus denial or focus loss (including transient interruption), cancel pending and active pronunciation. Never continue the utterance on the speaker, restart it on reconnection or automatically resume a paused song.
- Once pronunciation takes over, keep the song paused after completion, failure or cancellation. Only an explicit play action resumes it.

## Shared acceptance checks

1. In airplane mode, play a matching recording from a dictionary-only detail and from a learned lexeme with no active lyric context. Verify that the first has no learning record and the second keeps its learning history.
2. Open `残る` from `残って` and verify `のこる` is spoken. Compare the same headword's default reading across song, detail and revealed review, including a review without examples.
3. Delay preparation past a scheduled repeat. Verify the next pass starts normally, then stops when pronunciation takes over. Fail preparation in a separate run and verify the existing loop continues.
4. Reveal a review answer, tap repeatedly and advance to the next card. Check for silence before the first tap, no queued or stale speech and no change to the rating or review schedule from listening.
5. Tap during song playback and during a practice loop gap. Verify no overlap or delayed restart. Resume the song manually from its parked position. Repeat with a speech failure after pausing.
6. Request speech during a single-line loop, on a paused line and with a boundary audition pending. Verify no stale audio starts and the draft and parked song position survive.
7. Lock the screen or switch apps during speech. Verify silence on return. Check that losing audio focus during speech never restarts the song or line automatically.
8. Resume a paused song from the notification or headphones during speech and while the pronunciation is being prepared. Verify only the song plays, even after preparation completes.
9. Import an English library and a Japanese library. Replace one and verify the other still works offline. Play from a collapsed song card and a search result without triggering navigation.
10. With a written reading of `あす` and only a pack recording of `あした` for `明日`, verify the pack recording is excluded. Explicitly attach a personal file labelled `あした` and star it. Verify it plays while the written reading stays `あす`.
11. Flag a dictionary-only entry and a learned lexeme. Add a romaji note, reopen search, find both with the flag filter and narrow the list with a query. Clear one flag and verify its note survives. Confirm no new review, correction or playback change.
12. Remove a recording and verify an ordinary tap never sends a cloud request, interrupts existing playback or changes study data.
13. Import both ZIP formats, delete the source archives and reopen the app offline. Reorder two overlapping packs, then disable and remove the preferred one. Verify that the next matching recording plays for the same reading.
14. Select `残って` and return with a file saying `のこって`. Cancel once, then create a new entry. Verify the original `残る` still plays `のこる`, and that the lyric positions and practice draft are unchanged.
15. Save a pending request, flag the pronunciation separately, export the pending list and bind a file. Verify that only the pending request clears.
16. Restore a backup with personal files and without optional packs. Verify personal playback and the reimport guidance for absent packs. Repeat with personal files omitted.
17. On a clean install, verify the resource links are optional. Download through an external browser, import locally, then play the matching default audio in airplane mode.
18. Create two `生` entries with different readings. Flag one, attach separate files, play both, and rate only one. Verify search, pending requests, learning scope and scheduling remain independent. Advance between the two while audio is preparing and check for stale playback.
19. Create two entries with identical language, headword and reading. Back up and restore twice. Verify that both remain, each with its own history and file, with no extra copies.
20. Attach two recordings to one lexeme. Play each, replace one and remove it. Check that the other still plays, the written reading is unchanged and the review queue still has one card for this lexeme. Restore a backup taken with both files attached.
21. Import a group list and a dictionary containing several senses of one headword. Verify no extra learning records appear until a learner explicitly creates one from a sense. Both same-headword lexemes inherit group membership, but ignoring one leaves the other eligible. Verify only a manually supplied recall cue is visible before reveal.
22. Recognize two occurrences of the same headword. Reassign just the second, then change the default for future songs. Verify the first occurrence is untouched, the second keeps its manual choice through re-extraction and a new song uses the new default.
23. Preview deletion of a learner-created default with linked occurrences. Cancel and check that nothing changed. Repeat with a successor and explicit reassignment. Verify the successor retains its own history and personal recordings and the shared pack survives.
24. Batch-add two recordings, rename and reorder them, then star one. Preview the other and verify that a speaker tap still plays the starred one from search, a song and a revealed review answer after restart. With one playable file, hide the chooser and keep file management available.
25. Disable a starred pack and check the fallback first to personal audio, then to the next eligible pack and finally to **暂无发音**. Re-enable it and verify the star returns without autoplay. Repeat after explicitly starring a different file and verify that choice wins.
26. Link the same file to two lexemes and restore a backup. Replace the file on just one. Check that the other still plays the original and keeps its label. Release the managed copy only after its last link is removed. Verify the source file survives.
27. With no written reading, offer two voices from enabled packs for the same unambiguous reading. Enable a pack with a competing reading and check that automatic headword-only matching stops. Explicit personal bindings remain available.
28. Import each standard package type, a simple ZIP with two labelled voices, and a legacy CSV or TSV. Verify the preview and the expected dictionary and audio counts. Delete the original files and play offline.
29. Preview a combined package containing valid definitions, missing audio, undecodable audio and an invalid name. Confirm only after acknowledging the skipped items. Verify the valid definitions survive. Reject an unsupported format, a broken archive and a package with no usable content.
30. Apply an update twice. Verify no duplicates, unchanged personal data and retention of compatible starred files. Cancel an update and simulate a write failure. Reopen the app and check that the original dictionary and recordings are still usable.
31. Remove a dictionary alone, a pack alone and both by explicit choice. Check the preview scope and verify that unrelated packs, personal files, independent entries and review histories survive.
32. Upgrade a populated V1.3 library and restore a legacy backup. Verify old links, corrections and review schedules without re-extraction. Merge a different UUID for the same spelling and restore again. Verify two histories and a reported default conflict with the local selection retained.
33. Install the standalone dictionary, then import a correction to its contents through another dictionary file. Open the same release's combined ZIP. Verify only the missing audio is preselected, text changes require an explicit choice and the existing dictionary survives an audio-only import.
34. Rename a starred standard recording while retaining its ID and reading. Check that the star survives. Reuse the filename for a different ID or reading and verify no accidental transfer. For simple ZIPs verify ambiguous replacements never inherit a star.
35. Try an unlabelled file with one reading, two entries sharing a reading, competing readings and no matching headword. Check the automatic, pending confirmation and later matching cases. Manually assign an ambiguous recording to a single target.
36. Create a lexeme from the second dictionary sense. Reorder and remove the source dictionary, edit the new entry and reset the edit. The second sense's original values must survive restore and reset. Removing its audio pack can still leave it without a playable example.
37. Flag a dictionary-only entry and remove the dictionary. Find the flag and note, reimport the dictionary and explicitly resolve a collision with two same-headword targets. Verify no copy or new review is created by lookup alone.
38. Save a pending selection without a lexeme, then remove the source song. Cancel or fail an attachment and confirm the request remains. Complete once with a new entry and once with a chosen existing entry.
39. Delete the sole learner-created match with links in active and inactive versions. Cancel, then confirm explicit unlinking. Switch versions and restore a backup. Original lyrics, translations, timing and saved practice ranges must survive. Repeat with a newly created successor.
40. Restore an older assignment after manually reassigning one repeated word with a linked practice clip. Preview the conflict, cancel and then resolve it. Verify one link at that position, the other repetition unchanged and the clip playable. Repeat the restore.
41. Recover after interruption during staging, after the index switch and before cleanup. Verify a coherent old or new resource set, no lost personal files and no stranded temporary data after recovery.
42. Use narrow screens, enlarged text, both themes and TalkBack. Distinguish the speaker from opening or expanding a card, distinguish same-headword rows, and confirm no hidden review answer leaks through labels or available actions.
43. Upgrade a working pack with a replacement containing damaged files. Verify the exact count of previously usable recordings at risk. Cancel and play the originals. Confirm in a second run and verify the new pack contains no stale files.
44. Disconnect wired headphones and Bluetooth during preparation and playback. Repeat with a transient focus loss. Verify silence on speaker, reconnection and regained focus, with no automatic song restart.
45. Check compact cards with zero, one and several recordings. Only the last shows an expander. Verify management remains reachable through details and previewing never changes the star.
46. Restore a conflicting assignment once with the default local choice and once with the explicit backup choice. Confirm a single occurrence and an intact clip in both cases.

## Delivery

Use the [implementation sequence](implementation.md) to track the seven stages. Develop and verify application behavior with small fixtures while the optional dictionaries and recordings are prepared separately. Report app readiness and resource readiness independently.

## Out of scope

The headword speaker excludes lyric-form speech, occurrence-specific readings, sung comparisons, new timing or practice-clip controls and automatic pronunciation. Existing listening practice remains available independently. V1.4 excludes direct cloud calls, online translation, a desktop generation tool, on-device speech synthesis and plugin management.

<details>
<summary>Deferred design notes · Android TTS after V1.4</summary>


Deferred beyond V1.4. The following proposal and checks apply only if on-device TTS is implemented. A settings section would let learners install or replace plugins and select a preferred engine per language without changing Android's default.

### TTS input

| Entry | Speech input | Example |
| --- | --- | --- |
| English | Headword spelling. Display IPA separately when available. | Speak `beautiful` even if IPA is missing. |
| Japanese with a verified headword reading | Resolved kana reading | For `残る` in a line containing `残って`, speak `のこる`. |
| Japanese without a verified reading, kana only | Headword itself | Speak `ありがとう` directly. |
| Other Japanese entries without a verified reading | Disable speech and explain why | For `生`, show `缺少假名读音`. Never ask the engine to guess. |

### Android engine selection

Use Android's `TextToSpeech` API. Resolve English and Japanese independently on demand. Use the learner’s chosen engine for that language when configured. With no explicit preference, try the system default engine first, then a compatible installed TTS plugin by package name without changing the device default. Respect system voice preferences among eligible voices and use the system speech rate.

Check the actual language and offline voice after engine initialization, including when Android falls back to another engine. Never send a headword to a network voice. Only use installed offline voices. A missing voice for one language leaves the other language and the rest of the card usable.

### Optional offline TTS plugin

- A plugin is a separately installed Android APK that implements `TextToSpeechService`. It supplies its own synthesis runtime and voice data. LyricAutopsy ships without speech models or a model runtime and requires no Google services for plugin playback.
- If a tap finds no suitable voice, offer **安装离线发音插件**, **前往系统语音设置** and **暂不安装**. Link to the compatible engine's official distribution page or explain how to install its offline voice data. The learner controls installation through Android. No setup prompt appears at app launch.
- Recheck availability on return from setup and after engine changes. Require a fresh tap to speak. If a plugin is removed or disabled, use another eligible offline voice or show the same guidance. Preserve the system default, learning data and playback position.

### Engine evaluation

Start with the existing sherpa-onnx Supertonic 3 Android TTS engine APKs for [Japanese](https://k2-fsa.github.io/sherpa/onnx/tts/all/Japanese/supertonic-3-ja.html) and [English](https://k2-fsa.github.io/sherpa/onnx/tts/all/English/supertonic-3-en.html). Before recommending a build, verify which languages it exposes through Android, whether separate builds can coexist, and which devices it supports. Test isolated English words and Japanese kana on a device without Google services. Record pronunciation quality, installation size, first and repeated tap latency, and memory use. Keep the engine choice open until these checks pass.

### Additional TTS checks

- In airplane mode, play English without IPA and Japanese without a song. Check the audible output and system speech rate.
- Check a learner-edited reading, a kana-only headword and a kanji headword missing its reading. Confirm the last case sends no speech request.
- Remove the matching offline voice or disable the engine. Verify the guidance, no network fallback and continued access to the card and song.
- With only English available offline, dismiss the Japanese setup prompt and verify English still works. Install a compatible Japanese engine, return to the card and confirm silence until the next tap. Verify both languages in airplane mode without changing the system default.
- Disable or uninstall the plugin. Verify that the next tap uses a matching offline alternative or offers setup again. Check that a network-only fallback stays silent and that playback position and learning data survive.

Building or redistributing a LyricAutopsy Voice APK, importing raw model files and adding in-app accent or speed controls are separate future decisions.

</details>
