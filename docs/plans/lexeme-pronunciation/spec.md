# V1.3 · Spoken lexemes and sung occurrences

Draft for discussion

## Problem Statement

A learner wants to compare the pronunciation of a lexeme with the way a singer performs it. A lyric line can contain several occurrences of the same lexeme, each with different timing. A Japanese occurrence may even have a different ending from the dictionary form. Hearing the entire line makes a short sound hard to isolate.

## Solution

Give each lexeme a clearly labelled spoken pronunciation. Give each occurrence a way to hear the selected part of the recording. Where timing is too coarse, open the practice editor with the surrounding phrase or lyric line ready to adjust.

## User Stories

1. As a learner, I want to hear a lexeme from its card, so that I can connect spelling and sound.
2. As a learner, I want the spoken form labelled, so that I know which form I am hearing.
3. As a learner, I want to hear the singer's version separately, so that I can compare it with ordinary speech.
4. As a learner, I want to select the second occurrence of a repeated word, so that I can hear its specific phrasing.
5. As a learner, I want to listen to a phrase spanning several timed syllables, so that I can practice connected sounds.
6. As a learner, I want to select text outside the extracted lexemes, so that I can practice a skipped word.
7. As a learner, I want to see when only a phrase or line can be located, so that I know how precise the playback will be.
8. As a learner, I want to refine and loop the suggested selection, so that I can isolate a difficult sound.
9. As a learner, I want saved timing corrections reflected in playback, so that selecting text still finds the right audio.
10. As a learner, I want to switch between speech and singing without overlap, so that I can compare them clearly.
11. As a learner, I want to hear downloaded voices offline, so that I can practice without connectivity.
12. As a learner, I want an explanation when a matching voice is missing, so that I can keep practicing with the recording.
13. As a learner, I want spoken pronunciation when a recording is unavailable, so that I can still review the lexeme.
14. As a learner, I want to hear pronunciations after revealing a review answer, so that I can attempt recall unaided.
15. As a learner, I want playback to stop when I leave a card, so that I never hear the previous answer over a new one.

## Implementation Decisions

- Use Android text-to-speech with an available offline voice matching the lexeme language. Speak the English headword or a verified Japanese reading with a labelled headword fallback. Display IPA separately.
- Distinguish the lexeme 残る, read のこる, from the sung occurrence 残って. Keep each action tied to the form it represents.
- Use enhanced LRC markers to map time ranges to positions in the confirmed original text. Preserve repeated occurrences and account for whitespace, syllables and phrases.
- Select an exact interval only when both boundaries are supported. Otherwise label the larger selection and allow manual refinement. Keep older imports usable without inventing timing from character counts.
- Route speech and clip requests through the same playback coordination policy. Stop the previous audio, preserve the full-song position and ignore late completions from earlier requests.

## Testing Decisions

- Extend the existing song detail playback and review context scenarios. Judge the labelled form, audible selection and playback state through the card controls.
- Tap each “go” in a timed “go go home” line. Verify the second selection plays only its own occurrence. Repeat after a timing correction and with line-only lyrics.
- Compare a Japanese dictionary form with its inflected occurrence. In airplane mode, try a working voice, a missing voice and a missing recording. Check rapid switching, stopping and leaving the card.
- Confirm that revealing the answer makes the actions available and that listening leaves the rating and review schedule unchanged.

## Out of Scope

Automatic forced alignment, recording the learner, pronunciation scoring, cloud voices and vocabulary file import.

## Further Notes

Spoken pronunciation can ship once audio interruption behavior is settled. Sung selection builds on V1.1 practice and V1.2 original-text preservation. The same selection rules apply to timed formats added in V1.5.
