# V1.4 · Offline pronunciation and sung occurrences

Draft for discussion

## Problem Statement

A learner wants to compare the pronunciation of a lexeme with the way a singer performs it. A lyric line can contain several occurrences of the same lexeme, each with different timing. A Japanese occurrence may even have a different ending from the dictionary form. Hearing the entire line makes a short sound hard to isolate.

## Solution

Let learners compare the spoken dictionary form, the spoken form in the lyric when a reliable reading exists, and the singer's actual performance. Label each action with the text it will play. Where timing is too coarse, open the practice editor with the surrounding phrase or lyric line ready to adjust.

## User Stories

1. As a learner, I want to hear a lexeme from its card, so that I can connect spelling and sound.
2. As a learner, I want the spoken form labelled, so that I know which form I am hearing.
3. As a learner, I want to hear the singer's version separately, so that I can compare it with ordinary speech.
4. As a learner, I want to select the second occurrence of a repeated word, so that I can hear its specific phrasing.
5. As a learner, I want to listen to a phrase spanning several timed syllables, so that I can practice connected sounds.
6. As a learner, I want to select text outside the extracted lexemes, so that I can practice a skipped word.
7. As a learner, I want to see when only a phrase or line can be located, so that I know how precise the playback will be.
8. As a learner, I want to refine and loop the suggested selection, so that I can isolate a difficult sound.
9. As a learner, I want to replay a saved practice clip separately from the timed occurrence, so that I can compare my own selection with the original performance.
10. As a learner, I want to switch between speech and singing without overlap, so that I can compare them clearly.
11. As a learner, I want to hear downloaded voices offline, so that I can practice without connectivity.
12. As a learner, I want an explanation when a matching voice is missing, so that I can keep practicing with the recording.
13. As a learner, I want spoken pronunciation when a recording is unavailable, so that I can still review the lexeme.
14. As a learner, I want to hear pronunciations after revealing a review answer, so that I can attempt recall unaided.
15. As a learner, I want playback to stop when I leave a card, so that I never hear the previous answer over a new one.
16. As a learner, I want to hear the Japanese dictionary form and the inflected lyric form separately, so that I can recognize both when listening.
17. As a learner, I want to see which reading was chosen and where it came from, so that I can resolve conflicting dictionary entries.
18. As a learner, I want to hear an imported study entry before it appears in a song, so that I can practice its pronunciation immediately.
19. As a learner, I want to audition words outside my current learning groups, so that I can explore a song without changing my study plan.

## Implementation Decisions

### Speech and recording choices

| Action | Example | Behavior |
| --- | --- | --- |
| 朗读原形 | 残る · のこる | Use the headword and its resolved reading. A personal entry without a song can use this action. |
| 朗读歌词词形 | 残って · のこって | Speak the actual form in the selected lyric when supported. Show one spoken action when both forms and readings agree. |
| 听原唱 | 残って · second chorus | Use the selected occurrence's recording and supported interval. Label a phrase or full-line fallback before playing it. |
| 练习片段 | Learner's named clip | Play the chosen saved interval independently or reopen it in 精听. |

- Use Android text-to-speech with an available offline voice matching the lexeme language. Speak English spelling and display IPA separately. For Japanese, use a verified reading for the requested form. Follow V1.3 lookup precedence, including learner edits, and display the chosen source. If a headword reading is unavailable, label any headword fallback explicitly.
- When the inflected reading is uncertain, explain the limitation and keep the available headword and recording actions. Never substitute the dictionary reading for a different lyric form. A missing local voice leaves original playback usable. Missing audio leaves speech usable. Keep all actions offline.
- Offer actions on the song's lexeme cards and after revealing a review answer. Resolve the recording from the chosen context. Allow manual lookup and listening outside active groups without changing learning choices, ratings or review eligibility.

### Timing and playback

- Reuse V1.1 validated Enhanced LRC and external annotation mappings against the V1.2 confirmed original text. Resolve repeated occurrences by UTF-16 text position. Keep translations outside those positions. Label estimates and let learners audition conflicting candidates.
- Select an exact interval only when both boundaries are supported. Otherwise label the larger selection and allow manual refinement. Keep older imports usable without inventing timing from character counts.
- Refining and saving creates an independent practice clip. Keep original lyric timing, occurrence boundaries, normal line playback and prior clips intact. If a replacement recording is too short, retain the clip and explain the unavailable range.
- Route speech and clip requests through the same playback coordination policy. Stop the previous audio, cancel queued auditions and loop gaps, preserve the parked full-song position and ignore late completions. Returning from practice requires explicit song resume. Leaving a card stops its audio.

## Testing Decisions

- Extend the existing song detail playback and review context scenarios. Judge the labelled form, audible selection and playback state through the card controls.
- Tap each “go” in a timed “go go home” line. Save a wider clip for the second “go”. Reopen it, then compare the saved clip, the second occurrence and the complete line. Verify three independent intervals. Repeat with line-only timing and check the fallback label.
- Compare 残る, 残って and the second chorus recording. Inspect the selected reading and its source after a learner edit and a dictionary removal. Remove evidence for the inflected reading and verify that the app never speaks のこる as 残って.
- Speak an imported entry without a recording, then link it to a song. Try a word outside the enabled groups and switch to speech during a practice gap. Verify one audio source, no delayed restart and unchanged study choices.
- Compare a Japanese dictionary form with its inflected occurrence. In airplane mode, try a working voice, a missing voice and a missing recording. Check rapid switching, stopping and leaving the card.
- Confirm that revealing the answer makes the actions available and that listening leaves the rating and review schedule unchanged.

## Out of Scope

Automatic forced alignment, permanent lyric timing edits, recording the learner, pronunciation scoring, cloud voices and vocabulary file import.

## Further Notes

Reuse V1.1 practice playback, V1.2 original-text preservation and audio relinking, and V1.3 dictionary readings and personal choices. Apply the same selection and fallback rules to timed formats added in V1.5.
