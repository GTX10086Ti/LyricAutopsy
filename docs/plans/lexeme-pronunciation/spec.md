# V1.4 · Offline lexeme pronunciation

## Goal

Learners can tap a speaker button beside a lexeme's headword to hear it spoken offline. The same action works for a personal study entry that has never appeared in a song.

## Where learners can listen

- Show one speaker button beside the headword on lexeme cards, including cards opened from a song. Give it an accessible label such as `朗读原形：残る`.
- In review, show the button only after the learner reveals the answer. Opening a card or revealing an answer never starts speech.
- Listening leaves learning groups, personal choices, ratings and review schedules unchanged.

## What the button reads

Use the lexeme's language and headword. Reuse V1.3 reading resolution, including learner edits. A song recording and lyric timing are optional.

| Entry | Speech input | Example |
| --- | --- | --- |
| English | Headword spelling. Display IPA separately when available. | Speak `beautiful` even if IPA is missing. |
| Japanese with a verified headword reading | Resolved kana reading | For `残る` in a line containing `残って`, speak `のこる`. |
| Japanese without a verified reading, kana only | Headword itself | Speak `ありがとう` directly. |
| Other Japanese entries without a verified reading | Disable speech and explain why | For `生`, show `缺少假名读音`. Never ask the engine to guess. |

## Offline speech

Use Android's system TextToSpeech engine. Choose an installed voice matching the lexeme's language that works without a network connection. Respect system voice preferences among eligible voices and use the system speech rate. Voice quality and accent depend on the installed engine.

If the engine is unavailable or no matching offline voice is installed, explain how to enable system speech or install the language's offline voice pack. Keep the card usable. Never fall back to a network voice. No API key, bundled speech model or in-app accent and speed settings are required.

## Playback

- Start speech only on a tap. Once the request is ready to play, pause any playing song at its current position and stop any preview or practice loop, including pending repeats.
- A new request replaces the previous utterance. Leaving the card cancels pending and active speech. Starting recording playback stops speech.
- Keep the song paused after speech finishes, fails or is cancelled. Only an explicit play action resumes it.

## Acceptance checks

1. In airplane mode with matching voices installed, play an English entry without IPA and a Japanese personal entry without a song. Check the audible output and system speech rate.
2. Open `残る` from `残って` and verify `のこる` is spoken. Check a learner-edited reading, a kana-only headword and a kanji headword missing its reading. Confirm the last case sends no speech request.
3. Remove the matching offline voice or disable the engine. Verify the guidance, no network fallback and continued access to the card and song.
4. Reveal a review answer, tap repeatedly and advance to the next card. Check for silence before the first tap, no queued or stale speech and no change to the rating or review schedule from listening.
5. Tap during song playback and during a practice loop gap. Verify no overlap or delayed restart. Resume the song manually from its parked position. Repeat with a speech failure after pausing.

## Out of scope

Lyric-form speech, arbitrary lyric selections, occurrence-specific readings, sung comparisons, new timing or practice-clip controls, automatic pronunciation and cloud TTS are outside V1.4. Existing listening practice remains available independently.
