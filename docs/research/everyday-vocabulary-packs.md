# Sizing optional English and Japanese vocabulary packs

Start with **6,000–8,000 Japanese headwords** and **4,000–5,000 English headwords** in separate downloads. If the first release has a combined budget of 10,000 entries, try 6,000 Japanese and 4,000 English. These are editorial targets. Count distinct language and normalized headword pairs, with one reviewed default reading and a matching audio file per entry.

## How much coverage does a larger list buy?

The [New General Service List 1.2](https://www.newgeneralservicelist.com/new-general-service-list) authors report about 92% average token coverage of general English texts for their 2,809-word list. Start with that core and use remaining slots for everyday vocabulary, common phrases and gaps found in lyrics. The project separately lists 52 supplementary items such as weekdays.

For Japanese, I calculated these figures from the National Institute for Japanese Language and Linguistics' [Corpus of Everyday Japanese Conversation (CEJC), September 2022 short-unit frequency tables](https://www2.ninjal.ac.jp/conversation/cejc/cejc-wc.html).

| First N rows | Token count | Share of all tokens |
| ---: | ---: | ---: |
| 3,000 | 2,290,407 | 94.68% |
| 5,000 | 2,332,607 | 96.42% |
| 6,000 | 2,345,790 | 96.97% |
| 8,000 | 2,364,639 | 97.75% |
| 10,000 | 2,377,724 | 98.29% |

To reproduce, open the first vocabulary ZIP (語彙素のみ・語形別), read `2_cejc_frequencylist_suw_token.tsv`, skip the header and sum the first N values of `frequency` in file order. Divide by the sum across all 29,534 rows, 2,419,171. Counting rows avoids including an entire tied rank at a cutoff.

The totals above include particles and interjections. For a closer approximation to vocabulary study, keep rows whose first hyphen-delimited part of `品詞` is 名詞, 動詞, 形容詞, 形状詞 or 副詞. Exclude rows containing 固有名詞 or 数詞 anywhere in that field. Rank the remaining 22,686 rows by descending frequency. The denominator now consists of 826,563 tokens in these categories.

| First N qualifying rows | Share of qualifying tokens |
| ---: | ---: |
| 3,000 | 90.138% |
| 5,000 | 93.729% |
| 6,000 | 94.825% |
| 8,000 | 96.380% |
| 10,000 | 97.439% |

Expanding from 8,000 to 10,000 rows adds 0.54 percentage points overall and about 1.06 points in the filtered comparison. Both analyses use the same corpus for ranking and measurement. Short units can separate readings or parts of speech for one spelling. The app merges some of these and omits others. Neither these figures nor the English study measure comprehension or predict lyric coverage. Test the candidate packs on held-out songs with the app's own extraction rules. Count both matched occurrences and distinct headwords with usable audio before expanding.

## What can go into a release?

| Source | Practical use and limits |
| --- | --- |
| [NGSL 1.2](https://www.newgeneralservicelist.com/new-general-service-list) | English selection list under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). Credit the authors, link the license, document changes and share adaptations under compatible terms. The list alone does not provide Chinese meanings and matched voice files. |
| [CEJC](https://www2.ninjal.ac.jp/conversation/cejc/guideline.html) and [BCCWJ](https://clrd.ninjal.ac.jp/bccwj/freq-list.html) | Use for evaluation of conversation and writing respectively. The CEJC guidelines restrict redistribution of corpus data. The BCCWJ frequency page specifies research and educational use. Verify specific permission before bundling a ranked extract from either. |
| [JMdict](https://www.edrdg.org/jmdict/j_jmdict.html) | Candidate for Japanese spellings, readings and senses. The [EDRDG license](https://www.edrdg.org/edrdg/licence.html) covers Japanese and English components under CC BY-SA 4.0. Follow the attribution, documentation, in-app acknowledgement and update requirements. Other translations have separate rights. |
| [Wiktextract's Chinese Wiktionary data](https://kaikki.org/dictionary/rawdata.html) | Candidate for Chinese glosses. The extractor describes editions beyond English as works in progress. Verify sense alignment and [Wikimedia reuse terms](https://foundation.wikimedia.org/wiki/Policy:Terms_of_Use#7._Licensing_of_Content) for the selected material. Review missing fields manually. |
| [ECDICT](https://github.com/skywind3000/ECDICT/blob/master/README.md) | English phonetics and Chinese meanings are available. Its author describes multiple upstream dictionaries and scraped material. Check the provenance of selected entries before relying on the [repository license](https://github.com/skywind3000/ECDICT/blob/master/LICENSE) for redistribution. |

None of the reviewed sources supplies a verified, ready-to-import pack with the target vocabulary, Chinese glosses, default readings and matching pre-generated TTS audio. For each optional download, record the source versions, attributions and audio redistribution terms for the chosen voice. Review ambiguous words such as `明日` and `read` against the intended meaning and actual recording. No speech engine or voice has been cleared by this review.
