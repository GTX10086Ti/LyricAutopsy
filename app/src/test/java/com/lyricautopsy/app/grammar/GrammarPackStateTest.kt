package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * T14.10 pure state derivation: no Android, no Room, no Flow. The input is
 * exactly what [RoomGrammarPackStateSource] assembles, so these tests pin the
 * rule set the screens rely on.
 */
class GrammarPackStateTest {
    @Test
    fun noPackIsNone() {
        val state = deriveGrammarPackState(
            GrammarPackStateInput(
                pack = null,
                currentLyricsFingerprint = "fp",
                currentLineKeys = setOf("en|a|1", "en|b|1"),
                coveredLineKeys = emptySet(),
            ),
        )
        assertEquals(GrammarPackState.NONE, state)
    }

    @Test
    fun aFingerprintMismatchIsStaleEvenWhenCoverageLooksComplete() {
        val state = deriveGrammarPackState(
            input(
                pack = pack(lyricsFingerprint = "fingerprint-of-old-lyrics"),
                currentFingerprint = "fingerprint-of-new-lyrics",
                current = setOf("en|a|1", "en|b|1"),
                covered = setOf("en|a|1", "en|b|1"),
            ),
        )
        assertEquals(GrammarPackState.STALE, state)
        assertEquals("语法提示已过期（歌词已变化）", state.label)
    }

    @Test
    fun matchingFingerprintWithEveryLineCoveredIsReady() {
        val state = deriveGrammarPackState(
            input(
                current = setOf("en|a|1", "en|b|1"),
                covered = setOf("en|a|1", "en|b|1"),
            ),
        )
        assertEquals(GrammarPackState.READY, state)
        assertEquals("语法提示已就绪", state.label)
    }

    @Test
    fun matchingFingerprintWithSomeLinesCoveredIsPartial() {
        val state = deriveGrammarPackState(
            input(
                current = setOf("en|a|1", "en|b|1", "en|c|1"),
                covered = setOf("en|a|1"),
            ),
        )
        assertEquals(GrammarPackState.PARTIAL, state)
        assertEquals("语法提示部分覆盖", state.label)
    }

    @Test
    fun matchingFingerprintWithZeroCoverageAndExistingLinesIsNone() {
        // Readable lines exist but the pack covers none of them: the learner
        // would see no hint anywhere, so "partial" would overstate the pack.
        val state = deriveGrammarPackState(
            input(current = setOf("en|a|1"), covered = emptySet()),
        )
        assertEquals(GrammarPackState.NONE, state)
    }

    @Test
    fun matchingFingerprintWithNoCurrentLinesIsNone() {
        // No readable line means no hint can be shown, so the pack is not
        // "ready" — it is simply unused until the lyrics come back.
        val state = deriveGrammarPackState(
            input(current = emptySet(), covered = emptySet()),
        )
        assertEquals(GrammarPackState.NONE, state)
    }

    @Test
    fun coverageIgnoresPackLineKeysThatNoLongerExistInTheLyrics() {
        // A covered key that is not a current line cannot count towards coverage,
        // so one real line out of two stays PARTIAL even though the pack holds
        // two covered keys.
        assertEquals(
            GrammarPackState.PARTIAL,
            deriveGrammarPackState(
                input(
                    current = setOf("en|a|1", "en|b|1"),
                    covered = setOf("en|a|1", "en|deleted-line|1"),
                ),
            ),
        )
    }

    @Test
    fun rejectedImportWithoutAnExistingPackIsRejected() {
        val state = stateAfterRejectedImport(
            existingPack = null,
            input = input(current = setOf("en|a|1"), covered = emptySet()),
        )
        assertEquals(GrammarPackState.REJECTED, state)
        assertEquals("语法提示导入被拒绝", state.label)
    }

    @Test
    fun rejectedImportWithAnExistingPackKeepsThatPacksState() {
        val existing = pack()
        val input = input(
            pack = existing,
            current = setOf("en|a|1"),
            covered = setOf("en|a|1"),
        )
        // The old pack still covers everything, so a rejected new attempt must
        // not turn a working song into REJECTED.
        assertEquals(GrammarPackState.READY, stateAfterRejectedImport(existing, input))
        assertEquals(
            GrammarPackState.PARTIAL,
            stateAfterRejectedImport(
                existing,
                input(current = setOf("en|a|1", "en|b|1"), covered = setOf("en|a|1")),
            ),
        )
        assertEquals(
            GrammarPackState.STALE,
            stateAfterRejectedImport(
                existing,
                input(
                    currentFingerprint = "changed",
                    current = setOf("en|a|1"),
                    covered = emptySet(),
                ),
            ),
        )
    }

    @Test
    fun importedAtAndPackGeneratedAtDoNotChangeTheState() {
        val early = pack(importedAt = 1_700_000_000_000L, packGeneratedAt = 1_699_999_000_000L)
        val late = pack(importedAt = 1_800_000_000_000L, packGeneratedAt = 1_799_999_000_000L)
        val stateInput = input(current = setOf("en|a|1"), covered = setOf("en|a|1"))
        val earlyState = deriveGrammarPackState(stateInput.copy(pack = early))
        val lateState = deriveGrammarPackState(stateInput.copy(pack = late))
        assertEquals(GrammarPackState.READY, earlyState)
        assertEquals(earlyState, lateState)
    }

    @Test
    fun lineOrderAndTextChangesAloneMakeAPackStale() {
        // Same lines, different fingerprint: this is the "lyrics changed" case.
        val state = deriveGrammarPackState(
            input(
                currentFingerprint = "reordered",
                current = setOf("en|a|1", "en|b|1"),
                covered = setOf("en|a|1", "en|b|1"),
            ),
        )
        assertEquals(GrammarPackState.STALE, state)
    }

    @Test
    fun aLanguageChangeAloneMakesThePackStale() {
        // Same text, same order, same count: only the language segment of the
        // line differs, and the fingerprint must still notice it.
        val english = listOf(lyricLine(language = "en"))
        val french = listOf(lyricLine(language = "fr"))
        val englishFingerprint = lyricsFingerprintOf(english)
        assertNotEquals(englishFingerprint, lyricsFingerprintOf(french))

        val state = deriveGrammarPackState(
            GrammarPackStateInput(
                pack = pack(lyricsFingerprint = englishFingerprint),
                currentLyricsFingerprint = lyricsFingerprintOf(french),
                currentLineKeys = french.map { it.lineKey }.toSet(),
                coveredLineKeys = french.map { it.lineKey }.toSet(),
            ),
        )
        assertEquals(GrammarPackState.STALE, state)
    }

    private fun input(
        pack: GrammarPackEntity? = pack(),
        currentFingerprint: String = FINGERPRINT,
        current: Set<String>,
        covered: Set<String>,
    ) = GrammarPackStateInput(
        pack = pack,
        currentLyricsFingerprint = currentFingerprint,
        currentLineKeys = current,
        coveredLineKeys = covered,
    )

    private fun lyricLine(language: String) = LyricLineEntity(
        trackId = 1L,
        lineOrder = 1,
        rawStartTimeMs = 0L,
        rawEndTimeMs = null,
        rawLineNumber = 1,
        rawText = "[00:00.00]a",
        startTimeMs = 0L,
        endTimeMs = 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = TEXT,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of(language, TEXT, 1),
    )

    private fun pack(
        lyricsFingerprint: String = FINGERPRINT,
        importedAt: Long = 1_700_000_100_000L,
        packGeneratedAt: Long? = 1_699_999_900_000L,
    ) = GrammarPackEntity(
        id = 1L,
        trackExternalUuid = TRACK_UUID,
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
        model = "model-x",
        promptVersion = "grammar-request-v2",
        explanationLanguage = "zh",
        lyricsFingerprint = lyricsFingerprint,
        trackFingerprint = "track-fingerprint",
        primaryLanguage = "en",
        batchIndex = 1,
        batchTotal = 1,
        packGeneratedAt = packGeneratedAt,
        importedAt = importedAt,
        versionUuid = TRACK_UUID,
    )

    private companion object {
        const val FINGERPRINT = "fingerprint-of-current-lyrics"
        const val TRACK_UUID = "11111111-1111-2222-3333-444444444444"
        const val TEXT = "linger here"
    }
}
