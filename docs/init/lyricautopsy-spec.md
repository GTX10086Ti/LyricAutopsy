# LyricAutopsy MVP Specification

- Status: ready for implementation planning
- Source: approved low-fidelity prototype and product direction review
- Product shape: scheme C — dual modes with one shared lyric-context card
- Initial languages: English and Japanese
- Data strategy: local-first, no cloud sync or account dependency

## Problem Statement

People who want to learn a language through songs face two disconnected workflows: they can listen to a song and read its lyrics, or they can review isolated vocabulary cards. The first workflow preserves emotion, pronunciation and authentic usage but does not create a durable review loop. The second workflow supports spaced repetition but usually loses the song, the sentence and the sound that made the word memorable.

The product also needs to work across languages with different writing and word-boundary systems. English uses whitespace and inflected forms; Japanese does not use whitespace and needs readings, conjugation and particle explanations. A single English-oriented dictionary or tokenization pipeline is not sufficient.

The user wants a local-first Android application that turns songs into a personal lyric-context vocabulary library. The application should support local audio and lyric import first, provide an immersive song-learning mode, provide a global review mode, preserve the original lyric sentence and audio slice, and allow optional externally generated grammar hints to be imported without requiring a cloud service.

## Solution

Build a native Android application with two primary modes:

- **学歌 / Song Learning**: focus on one song, its lyric timeline, sentence-level audio clips, lexemes and optional grammar hints.
- **背词 / Global Review**: review lexemes across all imported songs using a recall-first flow and spaced repetition.

Both modes use one shared **lyric-context card**. A lexeme is not treated as an isolated dictionary item. Every occurrence retains its song, lyric line, surface form, contextual meaning, grammar hints, original audio slice and user annotations.

The first release supports English and Japanese through separate Language Packs. The application remains local-first. Users can export and import a versioned local migration package, export Anki/CSV data, and optionally export a Grammar Pack request for an external LLM. The application validates the returned Grammar Pack before importing it.

The review interaction follows the approved prototype:

1. Show only the lexeme and language.
2. The user chooses **认识**, **模糊** or **忘记**.
3. Expand the detail view in place.
4. Show part of speech, pronunciation or reading, base meaning, surface-to-lexeme mapping, lyric contexts, contextual meanings, grammar hints and other song contexts.
5. Allow the user to change the rating after seeing the detail.
6. Record the final result only when the user advances to the next lexeme.

## User Stories

1. As a learner, I want to import a local MP3 or FLAC file, so that I can learn from music already on my device.
2. As a learner, I want to choose an external LRC file during import, so that the application can build a lyric timeline without requiring embedded lyrics.
3. As a learner, I want the application to read title, artist and duration metadata, so that imported songs are recognizable in my library.
4. As a learner, I want the application to detect the main language of a song, so that I do not need to configure every import manually.
5. As a learner, I want to confirm or correct the detected language, so that the wrong tokenizer or dictionary is not used silently.
6. As a learner, I want to mark a song as containing multiple languages, so that mixed-language lyrics can be processed by line or occurrence.
7. As a learner, I want to see all imported songs in a local library, so that I can return to previous material.
8. As a learner, I want a continue-learning card, so that I can resume the most relevant song quickly.
9. As a learner, I want to filter songs by English or Japanese, so that I can focus on one language at a time.
10. As a learner, I want to see the current, previous and next lyric lines, so that I understand the sentence in musical and narrative context.
11. As a learner, I want to play one lyric line as an audio slice, so that I can hear the original performance of the sentence.
12. As a learner, I want to loop one lyric line, so that I can repeat a difficult phrase while learning to sing it.
13. As a learner, I want the application to preserve the main player state while a line preview plays, so that a short preview does not destroy my full-song playback.
14. As a learner, I want to see which words in a lyric line are lexemes, so that I can identify what is worth learning.
15. As a learner, I want to expand a lexeme inside a song, so that I can see its original lyric sentence without leaving the song.
16. As a learner, I want to see the contextual meaning of a lexeme, so that I learn the meaning used in this song rather than only a dictionary gloss.
17. As a learner, I want to see grammar hints for a lyric line when available, so that I can understand structure, usage and pronunciation.
18. As a learner, I want a clear “no grammar hint” state, so that a song without a Grammar Pack still feels complete.
19. As a learner, I want to browse the lexemes from one song in a shuffled order, so that I can learn the song’s vocabulary without relying on lyric order.
20. As a learner, I want to play the original lyric line from a lexeme card, so that the word remains connected to its sound.
21. As a learner, I want to add a note to a lexeme, so that I can record a personal explanation or memory.
22. As a learner, I want to add tags to a lexeme, so that I can organize vocabulary by my own themes.
23. As a learner, I want to hide or mark a lexeme as familiar, so that my personal library reflects my current learning state.
24. As a learner, I want to search songs, lyrics, lexemes, grammar hints and notes, so that I can find a word or sentence across my library.
25. As a learner, I want Japanese search to work with Japanese text, so that I can search for `残る` or its surface form without relying on whitespace.
26. As a learner, I want English lexemes to show pronunciation, so that I can connect spelling, sound and lyric audio.
27. As a learner, I want Japanese lexemes to show readings, so that I can connect kanji, kana and the original song.
28. As a learner, I want to choose English or Japanese before starting global review, so that one session does not constantly switch languages.
29. As a learner, I want to see due and new counts per language, so that I can decide what to study now.
30. As a learner, I want a recall page that shows only the lexeme, so that I must retrieve the meaning before seeing context.
31. As a learner, I want to choose “认识”, “模糊” or “忘记” before seeing the answer, so that I can make an honest first judgment.
32. As a learner, I want the detail page to open in place after my judgment, so that I can immediately verify my memory.
33. As a learner, I want the detail page to show part of speech, so that I understand how the lexeme functions grammatically.
34. As a learner, I want the detail page to show pronunciation or reading, so that I can connect the lexeme to spoken and sung language.
35. As a learner, I want the detail page to show the base meaning, so that I can compare the general meaning with the song-specific meaning.
36. As a learner, I want the detail page to show the surface form and lexeme mapping, so that I understand inflected or conjugated forms.
37. As a learner, I want the detail page to show every relevant lyric context, so that I can reinforce the lexeme across songs.
38. As a learner, I want each lyric context to show its contextual meaning, so that I can compare how the same lexeme changes by sentence.
39. As a learner, I want each lyric context to show grammar hints when available, so that I can understand the sentence structure.
40. As a learner, I want to play or return to any context from the detail page, so that I can verify the word in its original song.
41. As a learner, I want to change my rating after seeing the detail, so that an initial guess does not permanently misclassify my memory.
42. As a learner, I want the application to record the final rating only when I advance, so that the review event represents my considered judgment.
43. As a learner, I want the application to record response time and whether I changed my rating, so that future scheduling can use meaningful review data.
44. As a learner, I want one review state per lexeme, so that multiple songs do not create duplicate SRS cards.
45. As a learner, I want to export a Grammar Pack request, so that I can use an external LLM without giving the application an API key or cloud account.
46. As a learner, I want the request to contain stable line keys and text hashes, so that returned hints can be matched safely.
47. As a learner, I want a prewritten language-specific prompt, so that I do not need to design the LLM instructions myself.
48. As a learner, I want to choose whether to send lyrics to an external model, so that I remain in control of my data.
49. As a learner, I want the application to validate a returned Grammar Pack, so that malformed or mismatched content cannot corrupt my library.
50. As a learner, I want an import preview showing valid, invalid and uncovered lines, so that I can decide whether to import partial results.
51. As a learner, I want grammar hints to show their source and prompt version, so that I can distinguish generated content from my own notes.
52. As a learner, I want stale hints to be marked after lyric text changes, so that I do not trust outdated explanations.
53. As a learner, I want to delete or hide an incorrect grammar hint, so that generated content remains editable at the user-content layer.
54. As a learner, I want to export my complete local library, so that I can back up my songs, lexemes, reviews, notes and grammar packs.
55. As a learner, I want to choose whether to include audio files in an export, so that I can trade portability against archive size.
56. As a learner, I want an import preview for a local backup, so that I can see duplicates, missing media and conflicts before changing data.
57. As a learner, I want to choose merge or replace during migration, so that I control how a new device receives existing data.
58. As a learner, I want stable external IDs in exported data, so that re-import does not depend on database row numbers.
59. As a learner, I want to export Anki or CSV data, so that I can use my vocabulary in other local tools.
60. As a learner, I want local data to remain usable without an account or network, so that the application works as a private personal library.
61. As a learner, I want local media sources to show whether they are healthy or need relinking, so that a lost file permission does not silently break playback.
62. As a learner, I want to correct a generated meaning, grammar hint or timing value without destroying the source data, so that my corrections remain reversible.
63. As a learner, I want the application to preserve raw imported lyrics separately from normalized or corrected timing, so that reprocessing does not erase the original import.
64. As a learner, I want the application to keep an append-only review event history, so that future statistics and scheduling changes can be reconstructed.
65. As a learner, I want accessibility labels and non-color-only status indicators, so that rating, playback and grammar states remain understandable.

## Implementation Decisions

### Product and navigation

- Use scheme C: two primary destinations, Song Learning and Global Review.
- Keep language as an internal first-level partition in both destinations.
- Keep grammar packs, local migration, language-pack management and data tools out of primary navigation; expose them through song menus and settings.
- Use one shared lyric-context card across song learning, single-song lexeme browsing and global review.
- Keep the application local-first. Do not require accounts, cloud sync, remote media or managed LLM services in the first release.

### Domain model

- Use **Lexeme** as the learning and review unit. A Lexeme may represent a word, phrase or fixed expression.
- Keep **Surface** as the exact form found in lyrics.
- Keep **Occurrence** as the association between a Lexeme and a specific lyric line. Occurrence stores language, surface form, UTF-16 text offsets, contextual meaning and provenance.
- Do not model Track-to-Lexeme as a bare many-to-many relation. Occurrence is a payload-bearing association entity.
- Use one Review State per Lexeme, not one per song or occurrence.
- Keep an append-only Review Event history in addition to the current Review State.
- Store user notes, tags, hidden state, familiarity and user corrections in a separate user-content/override layer.
- Preserve raw lyrics, normalized line timing, optional word timing and manual corrections as separate timing layers.
- Use internal database IDs for local joins and external UUIDs or stable keys for export, migration and future merging.
- Use a stable line key based on language, normalized text and duplicate ordinal rather than a database auto-increment ID.
- Use lyrics fingerprints as the authoritative content match for Grammar Packs; use track metadata fingerprints to warn about metadata differences.

### Language packs

- Support English and Japanese first.
- A Language Pack owns tokenization, normalization, lemmatization, stop words, dictionary data, pronunciation or reading fields, grammar prompt templates and grammar point type constraints.
- Keep dictionary assets physically separate by language and record version, size, license and installation state.
- Do not assume English whitespace tokenization applies to Japanese.
- English lexemes may expose IPA; Japanese lexemes may expose kana readings and later pitch-accent data.
- Record the explanation language separately from the target language. The first release uses Chinese explanations but retains the field for future expansion.
- For mixed-language songs, store the song’s primary language separately from each line or occurrence’s actual language.

### Local import

- Define a common Track Importer contract that returns a standardized Track Bundle containing title, artist, duration, media locator and raw lyric lines.
- Keep importers responsible for reading and normalization only; persistence belongs to the repository/use-case layer.
- Start with local MP3/FLAC and LRC import through SAF.
- Persist readable URI permissions where the provider allows it.
- Read metadata through a content-URI-compatible metadata path.
- Prefer explicit LRC selection for the first release; sidecar matching and embedded lyrics can be added without changing the importer contract.
- Parse multiple timestamps, offsets, metadata tags, empty lines and final-line boundaries.
- Treat ordinary LRC end times as derived values and preserve their timing source.
- Detect language, show confidence, require user confirmation and allow manual correction.
- Allow mixed-language import and process language per line or occurrence.

### Playback

- Use AndroidX Media3/ExoPlayer for the main player and a separate short-lived preview player for lyric-line clips.
- Use Media Item clipping configuration for start and end positions instead of relying only on playback-state callbacks.
- Use a Player Listener for ended and error states; do not rely on it as a continuous position callback.
- Pause the main player before a line preview and restore its prior position and play state only when appropriate.
- Preserve the main player’s resume state across consecutive line previews.
- Stop a preview when its context card is collapsed or the user leaves the relevant learning surface.
- Keep all player operations on the player’s required thread.
- Treat clip playback as sentence-level precision, not sample-level precision; codec delay, LRC timing and Bluetooth latency remain possible.

### Song learning and lexeme browsing

- Show the current lyric line prominently, with previous and next lines as context.
- Highlight lexemes in the current line and allow a lexeme to expand into its lyric context.
- Provide separate actions for play-once, loop, grammar hints, return-to-lyrics and user notes.
- Single-song lexeme browsing uses a stable shuffled order for the current session; it does not mutate global SRS due dates.
- Use Animated Visibility or equivalent state-driven expansion for in-place context cards.
- Avoid database queries directly from composable recomposition; expose Flow/StateFlow from the data layer.

### Global review

- The review state machine is:

  - `recall → detail` when the user selects 认识, 模糊 or 忘记.
  - `detail → detail` when the user changes the rating.
  - `detail → recall` when the user advances to the next lexeme.
  - `detail → review home` when the queue is complete.

- The recall page shows only the lexeme and language. It does not show meaning, pronunciation, lyrics or grammar.
- The detail page shows part of speech, pronunciation or reading, base meaning, surface-to-lexeme mapping, lyric contexts, contextual meanings, grammar hints and other song contexts.
- Each context supports original-line playback, return-to-lyrics and Grammar Pack access.
- The initial rating is provisional. The final rating is recorded only on next.
- Record response time, initial rating, final rating, whether the detail was opened and whether the rating changed.
- Keep one review card per Lexeme and aggregate all occurrences across songs.
- Default to one language per session. Mixed-language review is an explicit mode.
- Keep the scheduler behind a strategy boundary and record the algorithm version with each review event.

### Grammar Pack

- Grammar hints are optional song-level data, not a prerequisite for importing or reviewing a song.
- The application exports a versioned JSON request and provides a language-specific prewritten prompt.
- The request includes format, schema version, track and lyrics fingerprints, primary language, prompt version, explanation language, generator metadata, batch information and stable lyric lines.
- Each line includes a stable line key, text, text hash and actual language.
- Each grammar point includes a type, exact quote, explanation and order.
- Do not ask the LLM to produce character offsets; locate exact quotes during import.
- The prompt must preserve line keys and text, output JSON only, limit points per line, omit uncertain points, use exact quotes and use plain-text explanations.
- Support batches of approximately 20 lines for long songs and merge returned packs by line key.
- Validate schema version, lyrics fingerprint, line keys, text hashes, language, exact quotes, types, lengths, duplicates and unsafe content.
- Reject a lyrics mismatch at package level. Allow metadata-only differences after an explicit warning. Allow line-level invalid points to be skipped after preview.
- Maintain states for no pack, ready, partial, stale and rejected import.
- Mark hints stale when lyric text, order or language changes; do not mark them stale solely because timestamps change.
- Show source, model if provided, prompt version and import time.
- Keep user corrections and hidden points in the override layer.
- Do not automatically upload lyrics or call an LLM from the application.

### Local migration and interoperability

- Use SAF Create Document/Open Document for local export and import.
- Export a versioned package containing a manifest, stable IDs, lyrics, lexemes, occurrences, review states/events, user content, Grammar Packs and language-pack version information.
- Allow metadata-only export or export with audio files.
- Do not assume a local content URI remains valid on another device; copy audio or require relinking.
- Show import previews for version, counts, duplicates, missing media and conflicts.
- Require an explicit merge, replace or cancel choice.
- Preserve UUIDs and content fingerprints during migration.
- Warn that the first export format is plaintext and should be stored carefully.
- Provide Anki and CSV export using the same stable IDs, contexts and review data.
- Treat Anki/CSV as interoperability exports, not a replacement for a complete backup.

### Search and user content

- Search songs, lyrics, lexemes, grammar hints, notes and tags.
- Use normalized search fields and a Japanese-capable tokenizer or N-gram index.
- Keep user notes, tags, hidden state and familiarity separate from generated or imported source data.
- Allow user corrections to override displayed meaning, grammar or timing without mutating the original source layer.
- Keep search local and available without network access.

### Persistence and query strategy

- Use Room for the local relational model and Flow for reactive reads.
- Use flat SQL projections for song lexeme lists and cross-song context lists.
- Use nested relations only for bounded detail views.
- Avoid recursive Track-to-Line-to-Occurrence-to-Lexeme object graphs for large screens.
- Use transactions for import, Grammar Pack replacement and migration.
- Add indexes for foreign keys, line ordering, lexeme lookup, occurrence lookup and review due queries.
- Keep schema migrations explicit and test them against representative local data.

## Testing Decisions

Testing should focus on externally visible behavior and stable contracts rather than implementation details. The repository currently has no production code or existing test suite, so the following are proposed as the highest-level seams.

### Highest-priority seams

1. **Track Importer contract**: local audio plus LRC produces a valid Track Bundle, including language confirmation and mixed-language lines.
2. **Import repository transaction**: a successful import persists a consistent Track, Media Source, lyric lines and timing provenance; a failed import leaves no partial data.
3. **Review state machine**: recall, detail, rerating, next and completion follow the approved transitions and record events only at the correct time.
4. **Grammar Pack validator**: valid, malformed, mismatched, stale and partially invalid packages produce the expected preview and persistence behavior.
5. **Playback coordinator**: line clipping, loop, consecutive previews, main-player restoration and cancellation preserve the expected player state.
6. **Local migration service**: export/import preserves stable identities, previews conflicts and handles missing media without silent data loss.
7. **Compose screen behavior**: the main user flows expose the correct state and actions without querying the database during recomposition.

### Test data

Use the four fictional songs and shared lexemes from the approved prototype:

- Two English songs sharing `linger`.
- Two Japanese songs sharing `残る`, with surface form `残って`.
- One mixed-language song containing Japanese and English lines.
- Grammar Pack fixtures for valid, wrong-fingerprint, invalid-quote and stale cases.
- Migration fixtures with duplicate UUIDs, missing audio and metadata differences.

### Test types

- Pure unit tests for LRC parsing, line-key generation, fingerprints, language normalization, grammar validation, search normalization and review transitions.
- Room DAO tests using an in-memory database for relations, indexes, cascade behavior, due queries and cross-song context aggregation.
- Repository tests for atomic import, Grammar Pack replacement, user overrides and migration merge/replace behavior.
- Media3 instrumentation tests for clipping boundaries, loop behavior, main-player restoration and preview cancellation.
- Compose UI tests for the approved review flow, language selection, context expansion, grammar states and migration preview.
- Contract tests for Grammar Pack and local migration schemas, including unsupported versions and malformed input.
- Accessibility checks for labels, keyboard focus, non-color status indicators and screen-reader announcements.

### Behavioral assertions

- Selecting a rating opens detail but does not record a completed review.
- Changing a rating updates the provisional result but does not create a second event.
- Advancing records exactly one final event for the lexeme.
- A line preview does not reset the main player position.
- A lyrics fingerprint mismatch cannot import a Grammar Pack.
- A timestamp-only change does not make a Grammar Pack stale.
- A user override does not overwrite the imported source value.
- A migration import previews conflicts before modifying the local database.
- Japanese search finds both normalized lexemes and lyric surface forms.

## Out of Scope

- Cloud synchronization, accounts, multi-device real-time collaboration and remote conflict resolution.
- YouTube/Bilibili or other remote media ingestion in the first release.
- Managed LLM calls, API-key management, token quotas and server-side generation.
- Whisper or other ASR/forced-alignment model execution in the first release; only timing layers and provider boundaries are reserved.
- Recording, singing practice, pronunciation scoring and latency calibration.
- Full artist, album, live/remix/cover metadata graph and duplicate-track resolution beyond basic fingerprints.
- Grammar Pack marketplace, sharing, moderation, signing and license distribution.
- Multiple explanation languages in the first release.
- Tablet and foldable-specific layouts beyond basic responsiveness.
- Social features, streaks, achievements, reminders, widgets and advanced analytics UI.
- Encrypted backup in the first release.
- Production implementation of the low-fidelity HTML prototype itself.

## Further Notes

- The approved prototype is the interaction source of truth for the review flow, context card, Grammar Pack states, local migration preview and state panel.
- The review flow intentionally differs from a conventional answer-first flashcard: the user makes a recall judgment first, then sees the detail and may revise that judgment.
- The product should treat missing grammar hints, missing audio and unavailable language packs as explicit states rather than errors or empty content.
- The first implementation should favor stable contracts and reversible data layers over broad feature count.
- Before production implementation, review the proposed test seams and confirm whether the first release should include the complete local migration package or only metadata export/import.
- The issue should be labeled `ready-for-agent` and should remain the implementation source until the spec is superseded by an accepted architecture decision.
