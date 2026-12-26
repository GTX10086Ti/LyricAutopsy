# V1.4 resource packages

[Feature specification](spec.md) · [Delivery sequence](implementation.md)

The app accepts a standard ZIP for distribution, a simple ZIP for personal collections and the existing V1.3 CSV and TSV dictionary files. A resource package supplies reference material. Importing one does not create a learning record, assign a rating or change an existing lyric occurrence.

## Standard ZIP, format 1

A combined Japanese distribution could contain these files.

```text
manifest.json
dictionary.csv
pronunciation.csv
audio/ja_000001.mp3
audio/ja_000002.mp3
audio/ja_000003.mp3
LICENSE.txt
```

| Manifest type | Dictionary table | Pronunciation table and referenced files |
| --- | --- | --- |
| `dictionary` | Required | Omitted |
| `pronunciation` | Omitted | Required |
| `combined` | Required | Required |

`manifest.json` describes the archive. The format version selects the reader. The dictionary-only, audio-only and combined editions of the same release share a package ID, language and version. Track dictionary and audio installation separately. A display name or renamed ZIP cannot establish identity. Supply the credits and redistribution terms for the included resources in `LICENSE.txt`.

```json
{
  "formatVersion": 1,
  "packageId": "lyricautopsy.ja.everyday",
  "version": "1.0.0",
  "name": "日语日常词汇",
  "language": "ja",
  "type": "combined",
  "author": "LyricAutopsy"
}
```

Use the manifest language (`ja` or `en`) for the following UTF-8 CSV tables. The dictionary table follows the [V1.3 field and import rules](../vocabulary-import/spec.md#L137). The examples show a Japanese dictionary and three recordings for two readings.

```csv
headword,kana,meaning,pos
残る,のこる,留下；剩下,动词
明日,あした,明天,名词
```

```csv
recording_id,headword,reading,label,audio
ja-00001-f,残る,のこる,女声,audio/ja_000001.mp3
ja-00001-m,残る,のこる,男声,audio/ja_000002.mp3
ja-00002-f,明日,あした,女声,audio/ja_000003.mp3
```

Map dictionary columns to the [existing import fields](../../../app/src/main/java/com/lyricautopsy/app/vocabulary/VocabularyImportModels.kt#L46) using `kana` for Japanese and `ipa` for English. The pronunciation table's `reading` column holds the corresponding IPA or Japanese reading for matching. A reference to audio is a relative path within the archive.

Require a nonempty `recording_id` unique within the package. Keep it stable when renaming or moving a recording. Preserve a star only when the package ID, recording ID, language, headword and reading still match. Never assign the star to a different reading by row number, filename or label. A removed or incompatible recording follows the [normal fallback](spec.md#playing-and-choosing-a-recording).

## Simple ZIP

Ask for the language during preview. Parse the headword, optional reading in `【】` and optional display label after `@`. Examples include `残る【のこる】.mp3`, `残る【のこる】@女声.mp3`, `残る【のこる】@男声.mp3`, `beautiful.mp3` and `beautiful@英式.mp3`. Report unparseable names individually. Use the standard format when a name is ambiguous. Keep recordings with distinct voices available separately.

Official recordings use mono MP3. Accept audio the device can decode, including MP3, M4A/AAC, OGG/Opus, WAV and FLAC where supported. Verify the media itself. A filename extension or reported MIME type cannot establish playability. Preserve the original encoding.

Simple ZIPs carry no stable recording IDs. Preserve a preference on replacement only when the same audio content and compatible headword and reading can be identified unambiguously. A reused filename alone is insufficient.

## Matching a recording with no reading

Search within the recording's language and normalized headword. Recheck matches after dictionary, reading or library changes. Never write a personal preference or create a lexeme as a side effect.

| Known target | Result for an unlabelled reading |
| --- | --- |
| One known reading, including several lexemes with that same reading | Offer the recording for the matching entries. |
| Multiple readings, such as two pronunciations of `record` | Show **待确认** and allow explicit assignment to a chosen entry. |
| No corresponding entry yet | Keep the file in the pack. Re-evaluate it when an entry becomes available. |
| An entry exists but no reading can be established on either side | Keep the file for manual confirmation. |

When the entry lacks a reading but the pack supplies readings, use the [one unambiguous reading rule](spec.md#playing-and-choosing-a-recording). A matching label identifies a voice for display only.

## Preview, commit and recovery

1. Identify the format and language. Reject an unreadable archive, unsupported format version, invalid structure or empty usable result. Reject paths outside the package, duplicate destination paths and ambiguous recording IDs. Bound entry counts and actual expanded bytes during reading. Keep validation and temporary files separate from installed content.
2. Offer separate dictionary and audio selections for a combined release. For a repeat of the same release, preselect only missing parts. If its dictionary has since been edited or enriched by another import, leave it unchecked and offer **查看词典差异** before explicit reapplication. Report dictionary additions, updates and retained entries separately from audio additions, replacements, removals and errors. Display peak storage needs, including staging while the previous release remains installed. Let the learner inspect each rejected row or file and why it failed.
3. Missing, undecodable and misnamed audio can be skipped only after explicit acknowledgement. A valid definition remains eligible even when its recording fails. For an upgrade, show the number of previously playable recordings that would disappear after skips and removals. Count distinct lost recordings once and require explicit confirmation of whole-pack replacement. Cancelling retains the old pack. A standalone pronunciation pack with no valid recordings cannot be installed.
4. On confirmation, apply the accepted changes together. Stage playable audio in app-managed storage. A cancellation, stale preview, insufficient space or write failure must leave the previous dictionary, recordings and preferences usable. Release superseded files after a successful switch. Deleting the source ZIP is safe.
5. For an update, merge dictionary data under V1.3 rules and replace the selected pronunciation pack as a unit. Keep existing personal content and eligible recording preferences. Repeating the same successful import adds no duplicates.
6. Removing audio leaves dictionary entries available. Removing the imported dictionary leaves audio available. V1.3 merges contributions into one imported dictionary per language. An optional joint removal must name the **entire imported dictionary for the language** and the specific packs selected. Never imply that the app can undo a single file's dictionary contribution. Show the affected counts and estimated space savings before confirmation. The built-in dictionary, personal files, learning records and corrections survive.

Exercise these rules through [acceptance checks 13, 28–31 and 33–35 and 43](spec.md#shared-acceptance-checks) with small fixtures before evaluating the published resources.
