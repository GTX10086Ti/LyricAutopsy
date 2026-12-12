# V1.5 · Additional timed lyric formats

Draft for discussion

## Problem Statement

A learner may have a subtitle file with precise line ends, a lyric file with timed syllables or a separate synchronized translation. Converting everything to plain LRC can discard useful boundaries and language information. A file extension alone may give little indication of what is inside.

## Solution

Let the learner select a supported lyric or subtitle file in the existing song import flow. Preview the detected format, original lyrics, available translations and timing detail. Preserve reliable boundaries for practice and clearly identify anything that needs manual adjustment.

## User Stories

1. As a learner, I want to keep importing ordinary and enhanced LRC, so that my existing collection remains usable.
2. As a learner, I want to import timed SPL lyrics, so that I can practice their marked syllables.
3. As a learner, I want to use TTML lyrics with timed spans, so that I can select a sung phrase.
4. As a learner, I want to use SRT and WebVTT files, so that I can study from subtitles I already have.
5. As a learner, I want to see the detected format, so that I can catch a mislabeled file.
6. As a learner, I want to check text decoding in the preview, so that I can fix unreadable lyrics before saving.
7. As a learner, I want to see whether timing covers lines, phrases or individual sounds, so that I know what I can select.
8. As a learner, I want explicit line ends preserved, so that a pause before the next lyric stays outside the loop.
9. As a learner, I want overlapping voices to remain visible, so that I can choose which part to study.
10. As a learner, I want translations and transliterations displayed separately, so that they do not become sung text.
11. As a learner, I want to attach a synchronized translation file, so that I can read it beside the original.
12. As a learner, I want unmatched translations flagged, so that I can avoid pairing the wrong lines.
13. As a learner, I want to hear the selected occurrence when timing supports it, so that I can use the same practice controls across formats.
14. As a learner, I want to adjust a line-only selection manually, so that I can still practice with coarse timing.
15. As a learner, I want a clear warning about unsupported or malformed input, so that I can choose a different file without losing my audio selection.
16. As a learner, I want translations and timing to survive a transfer, so that I can continue studying on another device.

## Implementation Decisions

- Extend the existing import preview. Separate text decoding, content recognition and format parsing. Treat the extension as a hint and let the learner inspect uncertain results.
- First cover SPL and a documented TTML lyric subset with line and span times. Add basic SRT and WebVTT cues independently. Record supported conventions and known omissions for each format.
- Convert each format into original lyric lines, source references, optional translations and transliterations, timing provenance and optional timed text ranges. Preserve explicit ends, silence and overlapping cues.
- Match companion translations by reliable identifiers or unambiguous timestamps. Surface missing or conflicting matches. Keep original text positions stable for lexeme extraction and occurrence playback.
- Reuse the existing correction, practice and transfer behavior. Keep old imports readable and require a preview before reinterpreting saved lyrics.
- Consider YRC, QRC and other provider variants individually once representative files and expected playback results are available. Report unsupported variants by name when identifiable.

## Testing Decisions

- Use the existing import-to-playback acceptance flow with small equivalent songs in each supported format. Check preview, saved lyric lines, selected clips and review playback through learner actions.
- Follow the LRC parser and lyric mapping tests for format examples that are awkward to diagnose on a device. Compare visible text and playable time ranges.
- Include an explicit pause, overlapping singers, repeated words, timed syllables, a missing translation and a subtitle with multiple text lines. Try a wrong extension, malformed timing and an unsupported variant.
- Transfer a song with a correction and timed text. Reopen it and play the same occurrence. Recheck a previously imported LRC song for regressions.

## Out of Scope

Universal compatibility with every provider variant, full subtitle styling, lyric downloads, automatic translation, audio-based alignment and synchronized karaoke animation.

## Further Notes

This expands V1.2 import and V1.3 occurrence playback. Each additional format can ship independently once the supported subset is clear. Use real examples from the learner's collection to prioritize subsequent formats.
