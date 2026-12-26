# LyricAutopsy

LyricAutopsy connects learning a song line by line with reviewing vocabulary across songs.

## Language

**歌曲（Song）**:
A learning item that brings together a recording and its timed lyrics.

**歌词版本（Lyric version）**:
One set of confirmed original lines, their timing and any paired translations for a song. Each song has one active version for reading and study.

**词条（Lexeme）**:
A word, phrase or fixed expression that a learner studies in one language. Each lexeme has its own learning history across songs and lyric versions, even when another lexeme has the same headword.
_Avoid_: 单词 as the general name, Surface

**自建词条（Learner-created lexeme）**:
A lexeme the learner explicitly adds to the library, including a phrase selected from a lyric or a sense chosen from a dictionary. Its original meaning, part of speech and reading are the values the learner confirmed at creation.

**词头（Headword）**:
The form that names a lexeme, such as `残る` for the sung form `残って`. Multiple lexemes can share a headword within one language.

**同名词条（Lexemes sharing a headword）**:
Distinct lexemes in one language that have the same headword, such as `生` read as `なま` and `生` read as `せい`. They remain independent even if their readings also coincide.

**默认匹配词条（Default lexeme for recognition）**:
The lexeme used for a new lyric occurrence when several lexemes share the matching headword. A learner can choose a different lexeme for a particular occurrence.

**区分提示（Recall cue）**:
An optional hint the learner writes to tell same-headword lexemes apart before revealing a review answer.

**词头读音（Headword reading）**:
The pronunciation of a lexeme's headword, such as `のこる` for `残る`. It is independent of how a particular lyric is sung.

**默认读音（Default reading）**:
The written reading shown for a lexeme across songs, lookup and review, such as Japanese kana or English IPA. Choosing a different recording leaves this reading unchanged.

**词头发音音频（Headword audio）**:
A spoken example of a headword. Several recordings can belong to one lexeme and share its learning history.

**默认发音音频（Preferred recording）**:
The recording a learner chooses for a lexeme's speaker button across songs, lookup and review. A learner can preview other recordings without changing this choice.

**本地发音库（Local pronunciation library）**:
A collection of spoken examples available on the learner's device, organized by language, headword and reading. A reading can have several examples or none.

**资源包（Resource package）**:
A separately distributed collection of dictionary entries, pronunciation recordings or both for one language. A combined package lets a learner add the dictionary and its companion recordings together.

**发音包（Pronunciation pack）**:
A set of headword recordings managed together as one source in the local pronunciation library. Several packs may cover the same reading, and each remains usable independently of the dictionary it accompanied.

**个人发音音频（Personal pronunciation audio）**:
A recording the learner explicitly attaches to one or more lexemes. Each lexeme has its own choice of recordings, even when two lexemes share the same file.

**读音备注（Pronunciation note）**:
A learner's free-form reminder about how a particular entry sounds, such as `nokoru` for `残る`. It leaves the headword reading and the choice of audio unchanged.

**发音存疑（Pronunciation flag）**:
A learner's reminder to check one entry's pronunciation. It is independent of familiarity, study scope and any correction the learner has already saved.

**待补充发音（Pending pronunciation）**:
A learner's explicit request to supply audio later for an entry or a selection that has no entry yet. A request can exist before the learner decides which lexeme will receive the recording.

**参考词典（Reference dictionary）**:
A source of headwords, meanings, parts of speech and pronunciations for lookup and lyric recognition. Several entries can describe the same lexeme without creating separate learning histories.

**导入词典（Imported dictionary）**:
The learner's reference dictionary for one language, built up across imports. It can be removed independently of the built-in dictionary and the learner's corrections.

**词条纠正（Lexeme correction）**:
A learner's preferred meaning, English IPA or Japanese kana reading for a lexeme across songs. Resetting a correction restores the original field for a learner-created lexeme or the current dictionary value for other lexemes.

**分组词表（Group membership list）**:
A list of headwords belonging to a learning group in one language, such as English IELTS or Japanese N5. All lexemes sharing a listed headword inherit that membership while keeping individual study preferences.

**学习范围（Learning scope）**:
The set of lexemes a learner wants to study in a language, based on group selection and individual exceptions. A lexeme can be in scope before its next review is due.

**学习偏好（Study preference）**:
A learner's choice for one lexeme across songs. **跟随分组** follows the language's group selection, **强制学习** includes the lexeme regardless of groups and **忽略** excludes it from automatic study.

**熟悉度（Familiarity）**:
A learner's assessment of a lexeme as **未知**, **学习中** or **已掌握**. A mastered lexeme needs no new introduction but can still have scheduled reviews.

**学习标记（Study marker）**:
An indication that a lexeme in the lyrics belongs to the learner's current scope and has yet to be marked as mastered.

**歌词原句（Lyric line）**:
One timed line of the song's original lyrics. It preserves the wording as sung, including the original form of any lexeme that appears in it.

**词条出现位置（Occurrence）**:
One specific appearance of a lexeme in an original line of a particular lyric version. Two repetitions of the same word in one line are separate occurrences.

**有歌词的词条（Lexeme with lyric context）**:
A lexeme with at least one occurrence in the active lyric version of any song. A word found only in an inactive version currently has no lyric context.

**重新提取词条（Lexeme re-extraction）**:
A learner-approved revision of which lexemes appear where in an existing lyric version. The confirmed lines, translations and timing stay the same.
