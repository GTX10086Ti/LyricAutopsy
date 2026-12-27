package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 19 pure contract: refreshed recognition is compared against stored
 * occurrences without writing. Additions, replacements (including a changed end
 * at the same start), removals, ambiguous overlaps, unavailable languages and
 * no-change results are classified explicitly.
 */
class ReextractionPreviewPlannerTest {
    private val japanese = JapaneseLanguagePack.INSTANCE
    private val english = EnglishLanguagePack.INSTANCE

    @Test
    fun `shinzo no oto at 0014 replaces shin with shinzo and reports one affected clip`() = runBlocking {
        val input = ReextractionPreviewInput(
            trackId = 1L,
            songTitle = "夜の空",
            versionUuid = "version-a",
            versionName = "原版.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    startMs = 1_000L,
                    text = "夜の空",
                    occurrences = listOf(
                        occurrence(11L, 1L, "夜", "夜", 0, 1, "夜", "よる"),
                        occurrence(12L, 2L, "空", "空", 2, 3, "空", "そら"),
                    ),
                ),
                line(
                    lineId = 2L,
                    order = 2,
                    startMs = 14_000L,
                    text = "心臓の音",
                    occurrences = listOf(
                        occurrence(21L, 3L, "心", "心", 0, 1, "心", "こころ"),
                    ),
                ),
                line(
                    lineId = 3L,
                    order = 3,
                    startMs = 18_000L,
                    text = "夜の心",
                    occurrences = listOf(
                        occurrence(31L, 1L, "夜", "夜", 0, 1, "夜", "よる"),
                        occurrence(32L, 3L, "心", "心", 2, 3, "心", "こころ"),
                    ),
                ),
            ),
            readyPacks = mapOf("ja" to japanese),
            importedHeadwords = mapOf("ja" to listOf("心臓")),
            clips = listOf(
                ReextractionClipSnapshot(
                    clipId = 9L,
                    externalUuid = "clip-9",
                    name = "心の音",
                    occurrenceId = 21L,
                    lineKey = "ja|心臓の音|1",
                    contextText = "心臓の音",
                    selectedText = "心",
                    startMs = 14_000L,
                    endMs = 16_000L,
                ),
            ),
        )
        val fields = mapOf(
            ("ja" to "心臓") to ImportedLexemeFields(
                meaning = "心脏",
                reading = "しんぞう",
                partOfSpeech = "名詞",
            ),
        )

        val preview = ReextractionPreviewPlanner.plan(input) { language, form ->
            fields[language to form]
        }

        assertEquals("夜の空", preview.songTitle)
        assertEquals("原版.lrc", preview.versionName)
        assertEquals(1, preview.replacements.size)
        assertTrue(preview.additions.isEmpty())
        assertTrue(preview.removals.isEmpty())
        assertTrue(preview.unresolved.isEmpty())
        assertEquals(1, preview.affectedClips.size)

        val change = preview.replacements.single()
        assertEquals(ReextractionChangeKind.REPLACEMENT, change.kind)
        assertEquals(2, change.lineOrder)
        assertEquals(14_000L, change.startTimeMs)
        assertEquals("心臓の音", change.originalText)
        assertEquals("心", change.before?.surface)
        assertEquals("心", change.before?.normalizedForm)
        assertEquals(0, change.before?.utf16Start)
        assertEquals(1, change.before?.utf16End)
        assertEquals("こころ", change.before?.reading)
        assertEquals(21L, change.before?.occurrenceId)
        assertEquals("心臓", change.proposed?.surface)
        assertEquals("心臓", change.proposed?.normalizedForm)
        assertEquals(0, change.proposed?.utf16Start)
        assertEquals(2, change.proposed?.utf16End)
        assertEquals("しんぞう", change.proposed?.reading)
        assertEquals("心脏", change.proposed?.meaning)
        assertEquals(RecognitionSource.IMPORTED, change.proposed?.source)
        assertEquals(listOf(9L), change.affectedClips.map { it.clipId })
        assertEquals("心の音", change.affectedClips.single().name)

        // The other 心 on line three is identical and never appears as a change.
        assertFalse(preview.changes.any { it.lineOrder == 3 })
    }

    @Test
    fun `same start with a changed end is a replacement even with the same head`() = runBlocking {
        val pack = FixedPack(
            language = SupportedLanguage.JAPANESE,
            spansByText = mapOf(
                "abcd" to listOf(TokenSpan("ab", 0, 2, "ab", "ab")),
            ),
        )
        val input = ReextractionPreviewInput(
            trackId = 2L,
            songTitle = "End Test",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    startMs = 1_000L,
                    text = "abcd",
                    language = "ja",
                    occurrences = listOf(
                        occurrence(5L, 7L, "a", "a", 0, 1, "ab"),
                    ),
                ),
            ),
            readyPacks = mapOf("ja" to pack),
            clips = listOf(
                ReextractionClipSnapshot(
                    clipId = 3L,
                    externalUuid = "clip-3",
                    name = "ab",
                    occurrenceId = 5L,
                    lineKey = "ja|abcd|1",
                    contextText = "abcd",
                    selectedText = "a",
                    startMs = 1_000L,
                    endMs = 2_000L,
                ),
            ),
        )

        val preview = ReextractionPreviewPlanner.plan(input)

        val change = preview.changes.single()
        assertEquals(ReextractionChangeKind.REPLACEMENT, change.kind)
        assertEquals(0, change.before?.utf16Start)
        assertEquals(1, change.before?.utf16End)
        assertEquals(0, change.proposed?.utf16Start)
        assertEquals(2, change.proposed?.utf16End)
        assertEquals(5L, change.before?.occurrenceId)
        assertEquals(listOf(3L), change.affectedClips.map { it.clipId })
        assertEquals(1, preview.replacements.size)
        assertTrue(preview.additions.isEmpty())
        assertTrue(preview.removals.isEmpty())
    }

    @Test
    fun `additions removals and replacements are distinguished on separate lines`() = runBlocking {
        val pack = FixedPack(
            language = SupportedLanguage.ENGLISH,
            spansByText = mapOf(
                "keep" to listOf(TokenSpan("keep", 0, 4, "keep", "keep")),
                "new" to listOf(TokenSpan("new", 0, 3, "new", "new")),
                "old" to emptyList(),
                "oldnew" to listOf(TokenSpan("oldnew", 0, 6, "oldnew", "newer")),
            ),
        )
        val input = ReextractionPreviewInput(
            trackId = 3L,
            songTitle = "Kinds",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    text = "keep",
                    language = "en",
                    occurrences = listOf(occurrence(1L, 1L, "keep", "keep", 0, 4, "keep", language = "en")),
                ),
                line(
                    lineId = 2L,
                    order = 2,
                    text = "new",
                    language = "en",
                    occurrences = emptyList(),
                ),
                line(
                    lineId = 3L,
                    order = 3,
                    text = "old",
                    language = "en",
                    occurrences = listOf(occurrence(3L, 3L, "old", "old", 0, 3, "old", language = "en")),
                ),
                line(
                    lineId = 4L,
                    order = 4,
                    text = "oldnew",
                    language = "en",
                    occurrences = listOf(occurrence(4L, 4L, "old", "old", 0, 3, "old", language = "en")),
                ),
            ),
            readyPacks = mapOf("en" to pack),
            clips = listOf(
                ReextractionClipSnapshot(
                    clipId = 8L,
                    externalUuid = "clip-8",
                    name = "old clip",
                    occurrenceId = 3L,
                    lineKey = "en|old|1",
                    contextText = "old",
                    selectedText = "old",
                    startMs = 2_000L,
                    endMs = 3_000L,
                ),
            ),
        )

        val preview = ReextractionPreviewPlanner.plan(input)

        assertEquals(listOf(2), preview.additions.map { it.lineOrder })
        assertEquals("new", preview.additions.single().proposed?.surface)
        assertNull(preview.additions.single().before)
        assertEquals(listOf(3), preview.removals.map { it.lineOrder })
        assertEquals("old", preview.removals.single().before?.surface)
        assertNull(preview.removals.single().proposed)
        assertEquals(listOf(8L), preview.removals.single().affectedClips.map { it.clipId })
        assertEquals(listOf(4), preview.replacements.map { it.lineOrder })
        assertEquals("newer", preview.replacements.single().proposed?.normalizedForm)
        assertEquals("oldnew", preview.replacements.single().proposed?.surface)
        // Line one is identical and yields no change entry.
        assertFalse(preview.changes.any { it.lineOrder == 1 })
        assertEquals(3, preview.pendingChangeCount)
        assertTrue(preview.hasApplicableChanges)
    }

    @Test
    fun `ambiguous imported heads stay unchanged and are reported as unresolved overlaps`() = runBlocking {
        val input = ReextractionPreviewInput(
            trackId = 4L,
            songTitle = "Ambiguous",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    startMs = 2_000L,
                    text = "ﾊｰﾄが痛む",
                    language = "ja",
                    occurrences = listOf(
                        occurrence(44L, 2L, "ﾊｰﾄ", "ﾊｰﾄ", 0, 3, "ハート", "はーと"),
                    ),
                ),
            ),
            readyPacks = mapOf("ja" to japanese),
            importedHeadwords = mapOf("ja" to listOf("ハート", "はーと")),
            clips = listOf(
                ReextractionClipSnapshot(
                    clipId = 12L,
                    externalUuid = "clip-12",
                    name = "heart",
                    occurrenceId = 44L,
                    lineKey = "ja|ﾊｰﾄが痛む|1",
                    contextText = "ﾊｰﾄが痛む",
                    selectedText = "ﾊｰﾄ",
                    startMs = 2_000L,
                    endMs = 3_000L,
                ),
            ),
        )

        val preview = ReextractionPreviewPlanner.plan(input)

        assertTrue(preview.additions.isEmpty())
        assertTrue(preview.removals.isEmpty())
        assertTrue(preview.replacements.isEmpty())
        val unresolved = preview.unresolved.single()
        assertEquals(44L, unresolved.before?.occurrenceId)
        assertTrue(unresolved.note.orEmpty().contains("ハート"))
        assertTrue(unresolved.note.orEmpty().contains("はーと"))
        assertTrue(unresolved.affectedClips.isEmpty())
        assertTrue(preview.affectedClips.isEmpty())
        assertFalse(preview.hasApplicableChanges)
    }

    @Test
    fun `partial overlap with a built-in phrase is unresolved and keeps the existing hit`() = runBlocking {
        val input = ReextractionPreviewInput(
            trackId = 5L,
            songTitle = "Partial",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    text = "in the dark",
                    language = "en",
                    occurrences = listOf(
                        occurrence(
                            51L, 6L, "in the dark", "in the dark", 0, 11, "in the dark",
                            language = "en",
                        ),
                    ),
                ),
            ),
            readyPacks = mapOf("en" to english),
            importedHeadwords = mapOf("en" to listOf("dark", "in the")),
        )

        val preview = ReextractionPreviewPlanner.plan(input)

        assertTrue(preview.additions.isEmpty())
        assertTrue(preview.removals.isEmpty())
        assertTrue(preview.replacements.isEmpty())
        assertTrue(preview.unresolved.isNotEmpty())
        assertTrue(
            preview.unresolved.all { it.kind == ReextractionChangeKind.UNRESOLVED_OVERLAP },
        )
    }

    @Test
    fun `unavailable packs unsupported lines and unconfirmed language keep existing occurrences`() = runBlocking {
        val input = ReextractionPreviewInput(
            trackId = 6L,
            songTitle = "Unavailable",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    text = "心臓の音",
                    language = "ja",
                    occurrences = listOf(occurrence(61L, 1L, "心", "心", 0, 1, "心", "こころ")),
                ),
                line(
                    lineId = 2L,
                    order = 2,
                    text = "안녕하세요",
                    language = "ko",
                    occurrences = emptyList(),
                ),
                line(
                    lineId = 3L,
                    order = 3,
                    text = "unknown",
                    language = null,
                    occurrences = listOf(occurrence(63L, 3L, "unknown", "unknown", 0, 7, "unknown")),
                ),
            ),
            readyPacks = emptyMap(),
            importedHeadwords = mapOf("ja" to listOf("心臓")),
        )

        val preview = ReextractionPreviewPlanner.plan(input)

        assertTrue(preview.changes.isEmpty())
        assertEquals(3, preview.unavailableLanguages.size)
        val byReason = preview.unavailableLanguages.associateBy { it.reason }
        assertEquals(
            ReextractionUnavailableReason.PACK_NOT_INSTALLED,
            byReason[ReextractionUnavailableReason.PACK_NOT_INSTALLED]?.reason,
        )
        assertEquals("日语", byReason[ReextractionUnavailableReason.PACK_NOT_INSTALLED]?.displayName)
        assertTrue(
            byReason[ReextractionUnavailableReason.PACK_NOT_INSTALLED]
                ?.explanation.orEmpty().contains("未安装"),
        )
        assertEquals(
            ReextractionUnavailableReason.UNSUPPORTED_LANGUAGE,
            byReason[ReextractionUnavailableReason.UNSUPPORTED_LANGUAGE]?.reason,
        )
        assertTrue(
            byReason[ReextractionUnavailableReason.UNSUPPORTED_LANGUAGE]
                ?.explanation.orEmpty().contains("暂不支持"),
        )
        assertEquals(
            ReextractionUnavailableReason.LANGUAGE_UNCONFIRMED,
            byReason[ReextractionUnavailableReason.LANGUAGE_UNCONFIRMED]?.reason,
        )
        assertEquals(3, preview.unavailableLanguages.sumOf { it.lineCount })
        assertFalse(preview.hasApplicableChanges)
    }

    @Test
    fun `removed imported dictionary keeps existing positions and explains how to continue`() = runBlocking {
        val input = ReextractionPreviewInput(
            trackId = 61L,
            songTitle = "Removed",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    text = "心臓の音",
                    language = "ja",
                    occurrences = listOf(occurrence(61L, 1L, "心臓", "心臓", 0, 2, "心臓", "しんぞう")),
                ),
            ),
            readyPacks = mapOf("ja" to japanese),
            importedHeadwords = emptyMap(),
            removedDictionaryLanguages = setOf("ja"),
        )

        val preview = ReextractionPreviewPlanner.plan(input)

        assertTrue(preview.changes.isEmpty())
        val unavailable = preview.unavailableLanguages.single()
        assertEquals(ReextractionUnavailableReason.DICTIONARY_REMOVED, unavailable.reason)
        assertTrue(unavailable.explanation.contains("词典已移除"))
        assertTrue(unavailable.explanation.contains("导入词典后再检查"))
        assertFalse(preview.hasApplicableChanges)
    }

    @Test
    fun `no changes when stored occurrences already match refreshed recognition`() = runBlocking {
        val input = ReextractionPreviewInput(
            trackId = 7L,
            songTitle = "No Change",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    startMs = 14_000L,
                    text = "心臓の音",
                    language = "ja",
                    occurrences = listOf(occurrence(71L, 1L, "心臓", "心臓", 0, 2, "心臓", "しんぞう")),
                ),
            ),
            readyPacks = mapOf("ja" to japanese),
            importedHeadwords = mapOf("ja" to listOf("心臓")),
        )

        val preview = ReextractionPreviewPlanner.plan(input) { language, form ->
            if (language == "ja" && form == "心臓") {
                ImportedLexemeFields(meaning = "心脏", reading = "しんぞう")
            } else {
                null
            }
        }

        assertTrue(preview.changes.isEmpty())
        assertTrue(preview.unavailableLanguages.isEmpty())
        assertFalse(preview.hasApplicableChanges)
        assertEquals(0, preview.pendingChangeCount)
    }

    @Test
    fun `invalid stored substring is reported and kept instead of removed`() = runBlocking {
        val input = ReextractionPreviewInput(
            trackId = 8L,
            songTitle = "Invalid",
            versionUuid = "v",
            versionName = "v.lrc",
            lines = listOf(
                line(
                    lineId = 1L,
                    order = 1,
                    text = "心臓の音",
                    language = "ja",
                    occurrences = listOf(occurrence(81L, 1L, "x", "x", 0, 1, "x")),
                ),
            ),
            readyPacks = mapOf("ja" to japanese),
            importedHeadwords = mapOf("ja" to listOf("心臓")),
        )

        val preview = ReextractionPreviewPlanner.plan(input)

        assertTrue(preview.removals.isEmpty())
        val unresolved = preview.unresolved.single()
        assertEquals(81L, unresolved.before?.occurrenceId)
        assertTrue(unresolved.note.orEmpty().contains("不一致"))
    }

    @Test
    fun `legacy same-range collision stays unresolved and is never reassigned or duplicated`() =
        runBlocking {
            val input = ReextractionPreviewInput(
                trackId = 1L,
                songTitle = "重複",
                versionUuid = "version-a",
                versionName = "orig",
                lines = listOf(
                    line(
                        lineId = 5L,
                        order = 1,
                        text = "生",
                        occurrences = listOf(
                            occurrence(10L, 1L, "生", "生", 0, 1, "生", "なま"),
                            occurrence(12L, 2L, "生", "生", 0, 1, "生", "せい")
                                .copy(legacySpanSlot = 12L),
                        ),
                    ),
                ),
                readyPacks = mapOf("ja" to japanese),
            )

            val preview = ReextractionPreviewPlanner.plan(input)

            assertTrue(preview.additions.isEmpty())
            assertTrue(preview.replacements.isEmpty())
            assertTrue(preview.removals.isEmpty())
            val unresolved = preview.unresolved.single()
            assertEquals(10L, unresolved.before?.occurrenceId)
            assertEquals(0, unresolved.before?.utf16Start)
            assertEquals(1, unresolved.before?.utf16End)
            assertTrue(unresolved.note.orEmpty().contains("旧版重复"))
        }

    private fun line(
        lineId: Long,
        order: Int,
        text: String,
        language: String? = "ja",
        startMs: Long = order * 1_000L,
        occurrences: List<ReextractionOccurrenceSnapshot> = emptyList(),
    ) = ReextractionLineSnapshot(
        lyricLineId = lineId,
        lineKey = "$language|$text|1",
        lineOrder = order,
        startTimeMs = startMs,
        endTimeMs = startMs + 1_000L,
        language = language,
        text = text,
        occurrences = occurrences,
    )

    private fun occurrence(
        occurrenceId: Long,
        lexemeId: Long,
        surface: String,
        normalizedForm: String,
        start: Int,
        end: Int,
        head: String,
        reading: String? = null,
        language: String = "ja",
    ) = ReextractionOccurrenceSnapshot(
        occurrenceId = occurrenceId,
        lexemeId = lexemeId,
        language = language,
        surface = surface,
        utf16Start = start,
        utf16End = end,
        normalizedForm = normalizedForm.ifEmpty { head },
        reading = reading,
    )

    private class FixedPack(
        override val language: SupportedLanguage,
        private val spansByText: Map<String, List<TokenSpan>>,
    ) : LanguagePack {
        override val version: String = "test-pack"
        override val stopWords: Set<String> = emptySet()
        override val phrases: List<String> = emptyList()

        override fun tokenize(text: String): List<TokenSpan> = spansByText[text].orEmpty()
        override fun normalize(surface: String): String = surface
        override fun lemmatize(surface: String): String = surface
        override fun ipa(lemma: String): String? = null
        override fun meaning(lemma: String): String? = null
        override fun partOfSpeech(lemma: String): String? = null
    }
}
