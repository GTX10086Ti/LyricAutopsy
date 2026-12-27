# V1.4 · Offline lexeme pronunciation

**Scope frozen · 2026-12-27.** Layout A · 词条列表 is approved. This specification covers decisions Q1–Q71. It describes the intended release, including the upgrade from V1.3.

## Problem Statement

A learner hears 残って in a song and opens the lexeme 残る. The recording contains the inflected form, sung at the artist’s pace. The learner wants to hear のこる in isolation, then continue from the same place in the song. Later, the same learner may encounter 残る in search or review without a playable song or a timed example.

A single spelling can represent different learning tasks. Someone studying 生 may know なま in a food context and still struggle with せい in a different line. Sharing one rating conceals that difference. Conversely, someone comparing two recordings of 明日 may want just one card and one review schedule. Changing voices, changing a written reading and choosing a different lexeme have different consequences.

The bundled vocabulary is small. Learners need a way to add useful offline recordings, question a pronunciation without losing it, and carry their choices to another device. Listening must work without granting network access, installing a speech engine or trusting a match based only on spelling.

## Solution

Give each eligible entry a speaker. A tap plays the preferred available local recording of its headword. In the song reader, keep the waveform, playback controls, current lyric and translation above a list of the line’s lexemes. A second control opens a recording chooser when several voices are playable. Previewing a voice plays it once. Starring it changes the voice used on future taps.

Let learners decide whether a difference deserves another recording or another learning history. They can attach several files to one lexeme, create an independent lexeme from selected text or a dictionary sense, and assign a specific lyric occurrence to the right entry. They can flag doubtful pronunciations, save a note and collect missing recordings for later import.

Offer optional everyday dictionaries and matching pre-generated audio separately from the app. Learners choose what to download in a browser and what to import locally. Once installed, the library works offline. Personal content survives resource changes and can travel in a backup.

## User Stories

### Listening while learning a song

1. As a learner, I want to hear the headword behind an inflected lyric, so that I can practise the form I will encounter in the dictionary.
2. As a learner, I want to see the waveform, playback controls, current line, translation and lexeme list together, so that I can check a word without losing my place.
3. As a learner, I want to play a collapsed or expanded card directly, so that I can listen without opening or closing the card.
4. As a learner, I want to open a card separately from its speaker, so that I can read its meaning in silence.
5. As a learner, I want to see repeated words grouped by learning identity in the list, so that I can distinguish two meanings while still locating each repetition in the lyric.
6. As a learner, I want to hear the same entry from search, details and a revealed review answer, so that I can build a consistent association across activities.
7. As a learner, I want to listen to a reference dictionary entry without enrolling it, so that I can explore unfamiliar vocabulary without filling my review queue.
8. As a learner, I want to hear a lexeme even when it has no active lyric example, timing or playable song, so that I can continue learning away from the original recording.
9. As a learner, I want to identify the speaker, chooser and selected entry with TalkBack or enlarged text, so that I can operate them independently on a small screen.

### Choosing recordings and managing files

10. As a learner, I want to see one default written reading across the app, so that I can tell which reading I am learning.
11. As a learner, I want to open a chooser only when multiple recordings can play, so that I can use a simple control for the common case.
12. As a learner, I want to compare labels, sources and durations before previewing recordings, so that I can identify a useful voice.
13. As a learner, I want to preview a recording once without changing the star, so that I can compare voices without losing my preference.
14. As a learner, I want to star a recording for one entry and keep that choice after restart, so that I can hear my usual voice in every view.
15. As a learner, I want to attach あした and あす to one 明日 card, so that I can compare readings while keeping one written default and one schedule.
16. As a learner, I want to remove a preference and use the normal order again, so that I can let my library choose an available recording.
17. As a learner, I want to add one or several personal files even when no recording is playable, so that I can fill gaps in the library.
18. As a learner, I want to rename, reorder, replace and unlink attachments independently, so that I can organise each entry around the examples I find helpful.
19. As a learner, I want to share a personal file between entries, so that I can reuse the audio without coupling their labels or preferences.
20. As a learner, I want to know when a preferred recording is unavailable and hear a suitable alternative, so that I can continue studying while a pack is disabled.
21. As a learner, I want to recover my original star when a pack returns unless I chose another voice, so that I can temporarily disable a pack without reconfiguring my cards.
22. As a learner, I want to see an explicit missing-audio message with actions to import or manage recordings, so that I can resolve silence without interrupting a playing song.
23. As a learner, I want to confirm an ambiguous recording for one entry, so that I can use an unlabelled file without assigning it to unrelated meanings.

### Independent lexemes and lyric occurrences

24. As a learner, I want to create separate entries for the same language and headword, even with identical readings, so that I can track different senses independently.
25. As a learner, I want to find every matching entry in search and open exactly the one I chose, so that I can work on a less familiar meaning.
26. As a learner, I want to keep personal notes, corrections, tags, familiarity, recordings and ratings separate, so that I can edit one entry without changing another.
27. As a learner, I want to create a lexeme from a specific dictionary sense after reviewing its fields, so that I can study the meaning I selected.
28. As a learner, I want to reset a correction to the values I originally saved, including a blank field, so that I can undo an edit after the source dictionary changes.
29. As a learner, I want to let a group membership include all matching entries and override study eligibility individually, so that I can ignore a familiar sense and study its peer.
30. As a learner, I want to write my own recall cue for an ambiguous headword, so that I can distinguish cards without seeing the answer.
31. As a learner, I want to choose the default lexeme for future recognition, so that I can influence new songs without changing past assignments.
32. As a learner, I want to preview and reassign only the second occurrence of a repeated word, so that I can correct one line while preserving the other occurrence and both review histories.
33. As a learner, I want to retain a manually chosen link through later re-extraction, so that I can update my dictionary without undoing earlier work.
34. As a learner, I want to see affected songs, inactive versions, history and audio before deleting a learner-created entry, so that I can judge the consequences before committing.
35. As a learner, I want to choose a successor for recognition separately from moving existing occurrences, so that I can decide which links to preserve.
36. As a learner, I want to explicitly unlink occurrences when deleting the only matching lexeme, so that I can keep lyrics, timing, translations and practice clips intact.

### Selection, flags and review

37. As a learner, I want to select text in lyrics, translations, definitions, examples and revealed answers, so that I can capture a word or phrase where I notice it.
38. As a learner, I want to copy a literal selection, recognised headword or reading on demand, so that I can prepare audio in an external tool of my choice.
39. As a learner, I want to save 残って as a new headword with its own file, so that I can study the lyric form without replacing the recording for 残る.
40. As a learner, I want to create a lexeme with only its language and headword, so that I can add the meaning, reading and audio later.
41. As a learner, I want to decide whether a new lexeme joins my learning scope before saving, so that I can collect reference material without changing unrelated entries.
42. As a learner, I want to cancel text selection or creation without side effects, so that I can return to the lyric and my practice draft.
43. As a learner, I want to flag a doubtful pronunciation and write a romaji note independently, so that I can defer a decision without editing the official reading.
44. As a learner, I want to filter all flagged entries with an empty search or narrow them with a query, so that I can resolve problems in batches.
45. As a learner, I want to keep a note after clearing its flag, so that I can retain the explanation after checking the sound.
46. As a learner, I want to find an annotated dictionary head after removing its dictionary, so that I can reconnect it, create a lexeme or clear the flag later.
47. As a learner, I want to save a pending pronunciation without first creating a card, so that I can collect work while listening.
48. As a learner, I want to copy pending selections together or export a CSV, so that I can prepare recordings in batches outside the app.
49. As a learner, I want to finish a request by attaching audio to a new or existing entry, so that I can remove just that request while retaining other reminders.
50. As a learner, I want to keep unfinished requests across a failed attachment or deletion of the source song, so that I can resume my work later.
51. As a learner, I want to see the pronunciation controls only after revealing a review answer, so that I can test recall without audible or visual hints.
52. As a learner, I want to preview several voices after reveal and submit my rating separately, so that I can listen without scheduling another review by accident.

### Playback and interruptions

53. As a learner, I want to keep listening while a pronunciation prepares, so that I can continue a loop or song if preparation fails.
54. As a learner, I want to hear only the last requested pronunciation for the visible card, so that I can tap quickly or advance between identical-looking cards without hearing stale audio.
55. As a learner, I want to pause the song at the actual handoff and preserve my practice draft, so that I can listen in isolation and resume deliberately.
56. As a learner, I want to end pending repeats and boundary auditions when pronunciation takes over, so that I can hear the word without overlapping playback.
57. As a learner, I want to resume a song explicitly from the app, notification or headphones, so that I can return to the recording even during pronunciation preparation.
58. As a learner, I want to stop pronunciation when I leave the card, switch apps or lock the screen, so that I can control when the word is audible.
59. As a learner, I want to cancel speech on a disconnected headset, Bluetooth loss or interrupted audio focus, so that I can avoid unexpected sound from the speaker or after reconnection.

### Resources, upgrades and transfer

60. As a learner, I want to choose Japanese and English resources separately, so that I can use storage for the languages I study.
61. As a learner, I want to download a dictionary, its audio or a combined package outside the app, so that I can choose the resources I need and keep the app offline.
62. As a learner, I want to import a simple ZIP of named recordings or a legacy vocabulary table, so that I can keep using my existing collection.
63. As a learner, I want to review changes, errors, recordings at risk and peak storage before importing, so that I can decide whether an update is worthwhile.
64. As a learner, I want to accept usable dictionary entries even when some audio fails validation, so that I can keep useful definitions after acknowledging skipped files.
65. As a learner, I want to install only the missing half of a release, so that I can preserve dictionary changes made since the first import.
66. As a learner, I want to cancel or recover from an interrupted update, so that I can keep using a consistent library.
67. As a learner, I want to retain compatible stars across renamed recordings and avoid silently transferring them to different readings, so that I can trust my saved choices.
68. As a learner, I want to delete the original ZIP after import, so that I can reclaim space without breaking offline playback.
69. As a learner, I want to prioritise, disable, update and remove packs independently of the dictionary, so that I can manage storage and voice choices without losing personal work.
70. As a learner, I want to upgrade my existing library without reimporting songs or reconfiguring review, so that I can continue studying immediately.
71. As a learner, I want to include shared personal audio once and choose whether to include large packs, so that I can control backup size.
72. As a learner, I want to restore preferences when audio was omitted and see how to supply the files later, so that I can recover the library in stages.
73. As a learner, I want to merge repeated backups by stable identity, so that I can keep independent same-headword histories without accumulating duplicates.
74. As a learner, I want to review conflicting occurrence assignments and retain my local manual choice by default, so that I can restore an older backup without detaching practice clips.

## Implementation Decisions

### Approved UI · A · 词条列表

- Use the existing Android song reader. Place the waveform and transport above the current lyric, its translation when available and the line’s lexeme list. Preserve existing song, line, loop, practice and waveform controls. The alternative layouts and storyboard navigation remain prototype-only.
- Order cards by first appearance. Render a repeated lexeme once while retaining all its occurrence IDs for reassignment. Distinct lexemes with the same spelling have separate cards. A compact card presents the headword, effective reading, short gloss and speaker.
- Support both collapsed and expanded song cards, lexeme rows in global search, ordinary details, dictionary-only details and revealed review answers. Keep inline lyric text, import preview tables and group membership lists free of speakers. Group membership alone creates no card.
- Tapping a row opens or expands that entry. The speaker and expander are separate accessible controls with labels identifying their entry. Distinguish same-headword rows through the visible context and accessible descriptions. Before review reveal, expose only the ordinary prompt and a learner-written **区分提示**. Never derive that cue from a gloss, part of speech, reading or audio label. Hide pronunciation controls and answer content from accessibility services too.
- Revealing an answer, opening a card, changing a preference and enabling a pack are silent. Listening never creates a learning record or changes group membership, learning scope, the study marker, familiarity, ratings or the review schedule. Keep provisional and submitted review ratings under the existing review workflow.

### Responsibilities and boundaries

Use the existing application modules. Each operation acts on the selected entry’s identity. A spelling or the position of a row in a list is insufficient to identify a learning record.

| Responsibility | Contract exposed to callers |
| --- | --- |
| Lexeme library and search | Resolve one entry, list all matching identities, create an independent lexeme, edit a correction and preview deletion. Return a dictionary-only result without requiring enrollment. |
| Lyric recognition | Resolve the default for a new occurrence, preview a reassignment and apply only confirmed changes to the specified version and range. |
| Pronunciation library | Return the ordered playable candidates, their count, explicit star and current fallback. Manage attachments, manual confirmations, flags, notes and pending requests for the specified target. |
| Resource import | Identify the resource, validate and preview changes, then commit the accepted parts together or cancel. Both ZIP formats feed the same matching rules. |
| Playback coordinator | Accept a user request for an entry and recording, prepare it, hand off when ready and cancel obsolete requests. The Android adapter owns decoding, focus and output changes. |
| Backup and restore | Preview identity conflicts and missing media, then apply the selected merge or replace policy consistently across learning records, occurrences, clips and files. |

### Three independent choices

| Choice | Owner and initial value | Effect of changing it |
| --- | --- | --- |
| Default lexeme for recognition | One per language and normalized headword with learning entries. The existing V1.3 record or first new entry is the initial default. | Future recognition uses that lexeme. Existing occurrences, stars and schedules stay in place. |
| Default reading | One effective written reading per entry when known. Japanese uses kana and English uses IPA. | Changes display and automatic recording eligibility. Explicit personal attachments remain available. |
| Preferred recording | At most one explicit star per pronunciation target. With no eligible star the library uses the playback order below. | Selects the audio for a speaker tap. Leaves the written reading, dictionary senses, links to lyrics and learning history intact. |

- A lexeme has a local join ID and a stable external UUID. Allow distinct UUIDs for identical language, headword and reading. Keep notes, tags, corrections, study preferences, familiarity, review events, schedules, personal recordings and pronunciation state independent. Search returns each matching identity once. A dictionary head or a repeated lyric never creates extra learning records by itself.
- Group membership continues to use language and normalized headword. Every matching lexeme inherits membership. Apply **跟随分组**, **强制学习** and **忽略** individually. Leave the existing scheduling rules intact.
- For an extracted entry resolve each supported field using its saved correction, then built-in data, then imported reference data. Keep alternate senses and readings available as reference text. For a learner-created entry use corrections over the values confirmed at creation. Reset restores those original values, even a blank. Reordering senses, re-extraction and dictionary refresh cannot overwrite that snapshot.
- Offer **创建独立词条** for a selected sense. Prefill its headword, meaning, part of speech and reading, and show matching audio for review. Only an explicit save creates the entry. Matching pack recordings retain their pack ownership.

### Playing and choosing a recording

| Playable recordings | Speaker action | Adjacent chooser |
| --- | --- | --- |
| None | Show **暂无发音** with personal import and library management. Preserve existing playback. | Hidden |
| One | Play that recording once. | Hidden |
| Two or more | Play the preferred available recording once. | Open **选择发音** in a bottom sheet. |

Keep **管理发音** accessible from details at every count. The chooser lists label, source, duration and explicit star, with actions to preview, star, flag, add files and open management. A row preview plays once. Only a deliberate change to the star updates the preference. A temporary fallback never replaces it.

Resolve candidates for each visible entry using the following rules. Use the same resolver for song cards, search, details and revealed answers. Batch visible headwords by language and links by owner. Recheck availability at tap time.

| Evidence | Eligibility |
| --- | --- |
| Personal attachment | Eligible for that owner when playable, including a recording of a different reading. Do not infer its content from its name or share it by spelling. |
| Pack and entry both have a reading | Require the same language, normalized headword and reading. Exclude conflicting readings. |
| Entry lacks a reading | Use labelled candidates automatically only if the available labelled voices agree on one distinct reading. Multiple voices for it remain eligible. |
| Recording lacks a reading | Consult all known readings for that language and headword, including peers outside the current result page. With one known reading offer it to matching entries. With multiple readings or no established reading on either side, require explicit confirmation. |
| No matching entry | Keep the recording in its pack. Re-evaluate when an entry or reading becomes available. |
| Explicitly confirmed ambiguous pack file | Offer it for the selected target while its source is available. Other targets still follow their own matching rules. |

Normalize reading keys by trimming and applying Unicode NFC. Treat an empty key as missing. Preserve the displayed reading. Exclude unavailable files, disabled packs and absent media. Count each recording identity once. Prefer the eligible star, then personal recordings in learner order, then eligible packs in language priority and source order with stable identity as a tie-breaker. Recompute after changes to the reading, dictionary, peers, media or pack availability. Re-enabling a pack restores its suspended preference unless the learner selected another.

### Personal audio, flags and pending work

- Support single and batch selection, labels, reordering, preview, starring, replacement and unlinking. Copy accepted files into private managed storage. Keep labels, order and preferences on the attachment. Sharing one managed file requires an explicit link for each owner. Replace one link without rewriting shared bytes. Reclaim managed personal media after its final link disappears. Never delete the learner’s source file.
- Keep **发音存疑**, **读音备注**, a formal lexeme correction and **待补充发音** independent. Clearing a flag retains the note. Neither a flag nor a note selects a voice. Let an empty **发音存疑** search return all flagged entries and use a nonempty query to narrow the results.
- A dictionary-only annotation belongs to the source, language and normalized headword. Retain the original display form. After source removal show **原词典已移除**, **创建词条**, **关联已有词条** and **取消存疑**. Reconnect an unambiguous returning reference. Ask the learner to select among conflicting targets and preview competing personal data before moving it. Creating a same-headword lexeme elsewhere never moves annotations.
- Save each pending pronunciation with its own UUID, language and literal selection. The suggested lexeme and source song, version, line and text snapshot are optional. A missing source does not cancel the request. Support batch copy and quoted CSV export. On return, let the learner choose an existing target or create a new one. Persist the attachment and clear exactly that request in the same transaction. Retain unfinished requests on cancellation or failure.

### Selection and creation

1. Support long-press selection in the pinned line, original lyrics, translations, definitions, examples and revealed review answers. Preserve word lookup, line selection, practice draft editing and boundary audition gestures. Copy only the requested selection, headword or reading. Transfer to any external tool stays under the learner’s control.
2. Open **新建词条** from selection or vocabulary management. Prefill the literal selection, allow edits and require only language and headword. Allow an optional meaning, part of speech, default reading, recall cue and local audio. A phrase can stand alone. Audio prepared for 残って can accompany that new entry without changing 残る.
3. Check **加入学习范围** initially. Saving checked writes **强制学习** and saving unchecked writes **忽略** for that entry. A cancelled draft has no effect. Explicit creation always gives the entry a new UUID, including when the same spelling already exists.
4. Make learner-created headwords available to future recognition. Changes to existing lyrics require a separate re-extraction preview and confirmation. Cancelling remains effective across restart and version switches.

### Lyric assignment and deletion

- Identify an occurrence by song, lyric version, line and exact start-inclusive, end-exclusive UTF-16 range in the displayed normalized original text. Verify the surface before applying a change. Repeated words at different offsets remain distinct. Resolve an occurrence independently of its assigned lexeme.
- **更换关联词条** previews the specific occurrence and same-language, same-headword candidates, including the option to create a peer. Update the confirmed association in place. Preserve its ID, text, range, timing, practice clip references, other repetitions and both review histories. Refresh stale dictionary-derived glosses without discarding independent contextual content.
- Preserve manual assignments through recognition and re-extraction. A later change needs explicit confirmation. Recheck the preview and abort stale or ambiguous writes. Never choose a peer by database order.
- Before deleting a learner-created lexeme, preview personal data, history, audio and affected occurrences across every song and all active and inactive versions. Offer reassignment to an existing or newly created peer, or **解除全部歌词关联并删除**. If a deleted recognition default has peers, require a successor. Selecting it alone moves no links.
- Apply confirmed link changes, default transfer and deletion atomically. Explicit unlinking preserves lyric text, translations, timing, clips and their playable ranges. Retain other histories and shared recordings. A changed impact list requires a fresh preview.

### Foreground playback and interruptions

Extend the existing coordinator for waveform, song, line and background playback. Pronunciation is foreground-only and has no independent media notification, queue or headset controls. Identify the latest request by visible owner, recording and request instance. Even two consecutive taps on the same recording can finish preparation out of order.

| Event | Required outcome |
| --- | --- |
| Tap speaker or preview | Replace earlier pending or active pronunciation. Begin preparing the selected file. Existing recording playback and automatic transitions keep their normal behavior. |
| Line repeat, practice gap or scheduled return while preparing | Keep the pronunciation pending. An automatic transition alone does not cancel it. |
| Lookup, decoding or preparation fails before handoff | Report unavailability or failure. Leave the song, loop, draft and automatic returns under normal playback rules. |
| Latest request is ready, still visible and allowed to play | Pause the song at its current position. End active or paused lines, loops and previews. Cancel repeats, automatic returns and boundary auditions. Preserve the parked song position and practice draft. Start the pronunciation once. File lookup or submission to a player alone is insufficient. |
| Request finishes, fails or is cancelled after handoff | Keep the song paused. Only explicit playback resumes it. |
| User plays, resumes or changes a line through the app, notification or headphones | Cancel pending and active pronunciation before playing the recording. Ignore late callbacks. |
| Card leaves the screen, review advances, app backgrounds or screen locks | Cancel pending and active pronunciation. Existing background song policy still applies. |
| Wired or Bluetooth output disappears, audio focus is denied or focus is lost, even transiently | Cancel pending and active pronunciation. Never route the remaining utterance to the speaker or restart on reconnection or focus regain. |

### Resource formats and distribution

- Keep the installed app free of Internet permission. Offer optional external-browser links for each language. The learner chooses, downloads and imports a local resource. A fresh installation, upgrade or missing recording never initiates a network request or a setup prompt.
- Support separately released dictionary, pronunciation and combined editions. Editions of one release share a package ID, language and version. Track the applied dictionary edition independently from the installed audio generation. A display name or ZIP filename cannot establish identity.
- Standard resource format 1 carries a manifest, attribution and redistribution terms, and the tables required by the selected edition. The manifest supplies format version, package ID, release version, display name, language, type and author. Accept Japanese and English. Use the existing dictionary fields for headword, kana or IPA, Chinese meaning and part of speech. Each audio row supplies a stable recording ID unique within its pack, a headword, optional reading, display label and relative archive location.
- Keep V1.3 CSV and TSV dictionary imports. For simple audio ZIPs, obtain the language at preview. Parse a headword, optional reading in 【】 and optional label following @. For example, 残る【のこる】@女声 and 残る【のこる】@男声 identify separate voices. Report ambiguous or unparseable names. A simple archive has no authoritative package or recording ID.
- Official media uses mono MP3. For personal imports accept actual device-decodable audio, including MP3, M4A/AAC, OGG/Opus, WAV and FLAC where supported. Verify media content and preserve the encoding. An extension or reported MIME type alone cannot establish playability.

### Import, replacement and recovery

| Phase | Required behavior |
| --- | --- |
| Validate | Use a ZIP-capable picker and bounded streaming or indexed access. Reject unsupported formats, broken structure, traversal outside the package, conflicting destinations, ambiguous recording IDs and an empty usable result. Enforce entry and actual expanded-byte limits while reading. Avoid loading a whole archive into memory or scanning it once per recording. |
| Preview | Show the language, selected components, valid rows, additions, updates, retentions, removals, individual errors, estimated installed size and peak space including staging. List each distinct previously playable recording lost after all omissions once. |
| Choose | Allow independent dictionary and audio selection. Preselect only missing parts of a repeated release. Show **查看词典差异** before reapplying locally changed or enriched text. An audio-only import leaves text untouched. Require explicit acknowledgement to skip invalid files and explicit confirmation to replace an existing audio pack. Valid definitions can survive rejected audio. Reject an audio-only install with no playable recordings. |
| Stage | Decode and verify accepted files in a fresh private location. Check space, finish publishing complete files under unique managed paths and revalidate the preview before exposing the new index. Keep old files available until commit. |
| Commit | Use the existing dictionary merge rules for text. Replace the selected audio pack as a complete set in the same transaction. Retain compatible identities, remove obsolete rows, update the applied edition and switch the active generation together. Repeating an identical import creates no duplicates. |
| Recover | Cancellation, a stale preview or a failure before commit preserves the old state. After a committed switch, finish cleanup on restart. Reconcile unreferenced staging and retired generations against committed paths without deleting active, shared or user-owned files. |
| Manage | Support per-language ordering, disabling, re-enabling, replacement and removal. Disabling preserves preferences. Removal frees the pack’s managed storage. Show affected counts and space savings. A joint removal must name the entire imported dictionary for the language and the selected packs because text contributions have already been merged. Preserve built-in data, personal attachments, corrections, learning entries, assignments and history. |

Preserve a standard recording’s identity across updates only when the package, recording ID, language, normalized headword and reading still agree. A renamed file or changed label alone does not break a compatible star. For a simple archive, require an explicit replacement target and a unique one-to-one match on audio content, language, headword and reading. A reused filename alone cannot transfer a preference. Reinstalling an identical inventory should offer a no-op. A removed or incompatible recording loses its old link and falls back through the normal ordering.

### Database and upgrade contract

Adopt Room schema version 16 in one transactional upgrade from version 15. Keep the existing reference, group, review, tag, correction, study preference and practice clip stores. Extend two existing entities and introduce six tables, each with a distinct lifetime.

| Data | Rule |
| --- | --- |
| Lexemes | Keep local IDs and unique external UUIDs. Replace spelling uniqueness with one designated recognition default per nonempty language and headword group. Persist learner-created origin and optional recall cue. |
| Occurrences | Keep existing row identities and clip references. Store manual assignment status. Guard ordinary writes by line and exact range, independently of the assigned lexeme. Preserve any pre-existing same-range collisions as protected legacy rows for review. Do not use the legacy exception for new writes or merge conflicts. |
| Dictionary package receipts | Record the last applied edition and post-merge dictionary revision by language and package. Clear receipts when removing that language’s imported dictionary. |
| Pronunciation packs | Store logical pack identity, language, edition, enabled state, priority and active generation separately from the dictionary. |
| Pronunciation recordings | Store durable recording identity, optional pack owner, source identity, match keys, label, order, digest, size, duration and managed location. Keep audio bytes in private file storage. |
| Pronunciation targets | Create a row only for a personal write. Own it by one lexeme or one dictionary source and headword. Retain a display snapshot, independent flag and note. |
| Pronunciation links | Store personal attachments, explicit pack confirmations and starred automatic matches. Enforce at most one star per target. Derive ordinary automatic matches on demand. |
| Pending pronunciations | Retain the request and literal selection when the optional source lexeme or song disappears. |

- Make every existing V1.3 lexeme the initial recognition default of its group. Preserve all existing identifiers, lyrics, occurrences, corrections, group settings, study preferences, reviews, schedules and clips. Start without pronunciation files or newly scheduled extraction. Upgrade requires no song reimport or study setup.
- Keep foreign keys enabled. Apply schema and backfill together. On failure leave a retryable V1.3 library. A fresh install and an upgraded library must enforce the same constraints. Never use destructive migration.
- Update every caller that assumed one result per spelling, including extraction, search, review, dictionary refresh, export validation and restore planning. A default transfer, star change, reassignment or deletion is one validated write. A failed write cannot leave an intermediate state visible to the reader.

### Backup and restore

Use portable backup version 4 with explicit readers for versions 1–3. Keep resource format and database schema versions independent. Validate the reference graph before applying changes. Reject duplicate portable identities within a backup. Read legacy vocabulary and study preferences when present. Absent optional sections in an older or partial backup do not erase newer local content during merge.

| Data | Restore behavior |
| --- | --- |
| Learning records | Resolve by external UUID. Apply the existing merge or replace policy to the same identity. Keep distinct UUIDs independent even with identical visible fields. Restore creation snapshots, cues, corrections, preferences, history and schedules. |
| Recognition defaults | For a new legacy group use its original entry. Report competing local and imported defaults in preview and retain the local choice on merge. |
| Occurrences and practice clips | Resolve the portable position before comparing assigned lexeme identities. Preview conflicting assignments. Keep the local manual assignment unless the learner explicitly selects the backup. Reconcile the clip with the surviving occurrence before comparing clip content. Keep one link, the chosen manual status and the playable range. Preserve and report unresolved pre-existing legacy conflicts. |
| Pronunciation state | Include flags, reading notes, detached dictionary annotations, confirmations, attachment labels, ordering, stars and pending requests by default. Resolve local IDs again on the receiving device. Preserve the selected owner without copying data to peers. |
| Media | Include each shared personal file once by default, with an option to omit bytes. Large packs are opt-in. Do not duplicate built-in resources. Restore missing-media metadata and relevant preferences without inventing playable paths. Keep existing local media on merge and explain how to supply missing files or packs. |

Stage included media before applying the verified graph. Reconcile compatible pack identities before restoring links. Repeatedly importing the same backup must leave entry counts, playback choices, history and assignments stable. Show the effects of merge or replace before confirmation. Cancellation leaves the current library intact.

## Testing Decisions

### Test boundaries

Use the highest existing boundary that can demonstrate the behavior reliably. Begin with a learner action and assert an observable outcome, including what must remain unchanged after navigation, restart or restore. Assert the selected sound, displayed reading, retained position, review outcome and exported or reopened data. Avoid assertions about private method calls, internal collection order or transient widget structure. The storyboard is a design reference. The Android app is the acceptance target.

| Boundary | What to exercise | Prior art |
| --- | --- | --- |
| Android user journeys, primary | Drive the real song reader, search, details, review, selection, resource previews, management and transfer screens. Check discoverability, accessible labels, offline behavior, consent and preservation across navigation. | SearchNavigationUiTest, SearchOfflineTest, ReviewRecallUiTest, ReviewAdvanceUiTest, PracticeWordGestureTest, VocabularyCombinedImportUiDeviceTest |
| Existing playback coordinator | Use controllable recording engines for delayed readiness, failed preparation, cancellation, loop gaps, repeated taps and out-of-order completions. Assert what becomes audible, the parked position and whether anything restarts. Verify actual notification, headset, focus and lifecycle behavior on Android. | DefaultPlaybackCoordinatorTest, PracticeGapPlaybackTest, BoundaryAuditionSchedulerTest, PlaybackCoordinatorInstrumentedTest, PlaybackNotificationReturnDeviceTest |
| Existing repositories with real Room and managed files | Exercise fresh install, upgrade, reassignment, deletion, import, rollback and restore through their public operations. Reopen the library and verify usable data, retained files and integrity. Use controlled storage failures only where they cannot be induced reliably from the UI. | Migration14To15Test, ReextractionApplyRepositoryTest, PracticeClipVersionIsolationDeviceTest, VocabularyCombinedImportRepositoryTest, MigrationV3RestoreDeviceTest, MigrationImportMergeDeviceTest |

Use a small shared library with two occurrences of 生 in one line, a clip on the second, an inactive lyric version, two different readings and a third identical-looking lexeme. Include 残って and 残る, competing readings for 明日, an English homograph, a dictionary-only head, a lexeme without lyrics, shared personal media and overlapping packs. Give fixture recordings distinguishable sounds. Test both orderings of an old and a new playback completion without relying on arbitrary sleeps.

Run the same cross-screen checks in airplane mode. Verify the app lacks Internet permission independently of optional browser links. Use a real device for audible output, supported decoders, headset routing, notification controls, focus loss and TalkBack. Simulate neither final audio quality nor link availability when signing off a published resource.

### Coverage by workflow

Story numbers and acceptance check numbers are separate. The check numbers below remain stable across the delivery plan and resource contract.

| User stories | Main workflow | Acceptance checks |
| --- | --- | --- |
| 1–9 | Reader, search, detail, offline listening and accessibility | 1–2, 9, 12, 42, 45 |
| 10–23 | Chooser, personal files, matching and fallback | 10, 12–13, 20, 24–27, 34–35, 45 |
| 24–36 | Independent identities, recognition, reassignment and deletion | 18–19, 21–23, 32, 36, 39–40, 46 |
| 37–52 | Selection, creation, flags, pending requests and review | 4, 11, 14–15, 18, 21, 36–38, 42 |
| 53–59 | Playback handoff and interruption | 3–8, 18, 44 |
| 60–74 | Resource delivery, import, upgrade and restore | 13, 16–17, 19, 26, 28–35, 39–41, 43, 46 |

### Shared acceptance checks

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

### Additional verification for release

- Walk layout A with the same lexeme repeated, then reassign the second occurrence. Verify card order, separate access to both positions and the right speaker after navigating away and back. Verify no speaker appears inside inline lyrics, group membership lists or import preview tables.
- Exercise text selection on every supported surface. Copy each supported value, inspect a batch CSV containing commas and quotes, cancel a draft, then save with each study choice. Verify that practice editing still works, only the intended file is attached and the existing lyric stays unchanged.
- Import malformed, oversized, path-escaping and duplicate-ID archives. Verify the rejected input cannot modify installed content. Reopen after cancellation, low storage and a process interruption. Check the learner’s original files and the availability of previous recordings.
- Verify migration rollback and retry against an empty library, a populated library and legacy same-range collisions. Compare fresh and upgraded behavior. Restore versions 1–4, including a v3 backup with and without optional dictionary data. Exercise merge and replace, duplicate identities, omitted media and incompatible package updates.
- Exercise a synthetic pack with 8,000 recordings on a representative device. Measure elapsed time, peak memory, temporary and final storage, progress and cancellation during import, update and restore. Confirm that one pack does not enroll thousands of cards and that ordinary lookup remains usable. Record device and measurements alongside the results.
- Verify each released language separately using actual downloads, licensing evidence, matching audio and held-out lyrics. Count matched occurrences and distinct headwords with usable recordings. Check ambiguous readings against the intended meaning by listening. A valid archive and a filename match alone cannot certify pronunciation quality.

## Out of Scope

- Automatic pronunciation, synthesis of the current lyric form from a headword, occurrence-specific readings, sung comparisons and new timing or practice-clip editing tools. A learner may explicitly save the literal lyric form as a separate lexeme.
- Online translation, cloud TTS, direct downloads by the app, a desktop audio generator, Android speech-engine installation, plugin management, on-device synthesis and speech-engine settings.
- In-app microphone recording, trimming, speech recognition, automatic content identification and automatic disambiguation of competing readings from context.
- Automatically enrolling a dictionary or group list, moving learning history by spelling, bulk reassignment of old lyrics on import, or reversing one source file’s contribution to a merged language dictionary.
- Shipping the prototype layout switcher, mock system controls or additional reader variants. Existing song playback, listening practice and review scheduling continue under their own policies.

## Further Notes

### Delivery and supporting decisions

The approved reader and chooser are preserved in the standalone storyboard on the local branch `codex/prototype-lexeme-pronunciation` at `958e479`. Open layout A, scenes 1 and 2, for the reader and chooser. Scenes 3–12 cover the shared workflows. The sample speech is audible. Song playback, imports, interruptions and restore use simulated state.

The playback integration baseline is the waveform and background playback merge on main at `fb0502e`. Verify that the implementation branch contains it before wiring the coordinator. The seven-stage [implementation sequence](implementation.md) keeps dependent changes together and adds backup coverage as each persistent feature lands. Use the [database design](database.md), [reference migration](migration-15-16.sql), [SQLite verification](verify-migration.py) and [resource package contract](resource-packs.md) for the detailed storage and interchange rules.

The governing decisions are [separate reference and learning data](../../adr/0001-separate-reference-data-from-study-records.md), [confirm changes to existing occurrences](../../adr/0002-require-confirmation-for-lexeme-re-extraction.md), [use local headword audio](../../adr/0003-use-local-audio-for-headword-pronunciation.md) and [keep same-headword lexemes independent](../../adr/0004-keep-same-headword-lexemes-independent.md). The earlier design snapshot at `0883012` retains the deferred engine exploration.

### Everyday vocabulary releases

The bundled core contains 41 Japanese and 58 English headwords. The [coverage research](../../research/everyday-vocabulary-packs.md) supports initial optional targets of **8,000 Japanese headwords** and **5,000 English headwords**, with Japanese prepared first. Count distinct language and normalized headword pairs for coverage. Include a Chinese gloss, part of speech, one default written reading and matching pre-generated audio for each selected headword. Validate held-out lyric coverage before increasing the targets.

Treat application readiness and publication of each resource as separate results. Verify the word list, meanings, voice output, attribution requirements and redistribution rights independently. Offer dictionary-only, audio-only and combined downloads for each published language. No candidate source or engine is approved for distribution by this specification.

The [Tofugu and WaniKani Japanese vocabulary audio collection](https://github.com/tofugu/japanese-vocabulary-pronunciation-audio/tree/9725e0e7d628ab616e8b14e126d3daa33eba8d36) is an optional learner-import example under CC BY-SA 4.0. Its 6,355 MP3s total approximately 165 MB. Exact filenames matched 34 of the 41 bundled Japanese entries, including 残る【のこる】 and 明日【あした】. The collection lacked 明日【あす】. This comparison assessed filenames only.
