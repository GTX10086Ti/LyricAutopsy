package com.lyricautopsy.app.audioimport

import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_TAB
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 20 · S2.07, S2.12–13, S4.07, S4.10 · Database §§4–5.
 *
 * Pure state transitions of the lyrics-only single-Song draft: starts on the
 * LRC step with no audio row, reuses the same rule/language/token transitions
 * as the guided import, requires confirmation before 保存并启用, clears an
 * exact-match offer back to an editable review and never fabricates an audio
 * step or a success state on cancellation/failure.
 */
class LyricsOnlyDraftTest {
    private val target = LyricsOnlyTarget(
        trackId = 7L,
        songTitle = "Riverbend",
        expectedActiveVersionUuid = "v-active",
    )

    private fun newDraft(rule: String = LYRIC_SPLIT_RULE_NONE, separator: String? = null) =
        SingleSongImportDraft(
            step = SingleSongImportStep.LYRICS,
            lyricsOnlyTarget = target,
        ).withRememberedRule(rule, separator)

    private fun loadedDraft(
        language: String? = "en",
        mixed: Boolean = false,
        source: String = "[00:01.00]Hello\n",
    ): SingleSongImportDraft {
        var draft = newDraft()
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        return draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = "added.lrc",
            rawText = source,
            suggestedLanguageTag = language,
            suggestedMixed = mixed,
        )
    }

    @Test
    fun startsOnLyricsStepWithoutAudioAndKeepsTargetIdentity() {
        val draft = newDraft(rule = LYRIC_SPLIT_RULE_TAB, separator = "ignored")
        assertTrue(draft.isLyricsOnly)
        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        assertNull(draft.audio)
        assertTrue(draft.isEmptyDraft)
        assertEquals(target, draft.lyricsOnlyTarget)
        assertEquals(LYRIC_SPLIT_RULE_TAB, draft.splitRule)
        assertNull(draft.activeSeparator)
        assertEquals("Riverbend", draft.lyricsOnlyTarget?.songTitle)
        assertEquals("v-active", draft.lyricsOnlyTarget?.expectedActiveVersionUuid)
    }

    @Test
    fun lyricsPickerIsAllowedWithoutAudioAndSuccessAdvancesToReview() {
        var draft = newDraft()
        draft = draft.requestLrcPick()
        assertEquals(ImportBusy.CHOOSING_LYRICS, draft.busy)
        val token = draft.lrcRequestId

        // Cancelled picker leaves the draft empty and idle.
        draft = draft.cancelLrcPick()
        assertNull(draft.busy)
        assertTrue(draft.isEmptyDraft)

        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        // A stale token cannot publish a result into the newer attempt.
        val unchanged = draft.completeLrcLoad(
            requestId = token,
            uriString = "content://fixture/lrc/old",
            fileName = "old.lrc",
            rawText = "[00:01.00]Old\n",
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        assertEquals(draft, unchanged)

        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/2",
            fileName = "added.lrc",
            rawText = "[00:01.00]Hello\n",
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        assertEquals(SingleSongImportStep.REVIEW, draft.step)
        assertNull(draft.busy)
        assertFalse(draft.languageConfirmed)
        assertEquals("added.lrc", draft.lrcFileName)
        assertEquals("en", draft.languageTag)
        assertFalse(draft.hasAcceptedAudio)
        assertTrue(draft.hasAcceptedLyrics)

        // A failed replacement preserves the accepted selection and preview.
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.failLrcLoad(draft.lrcRequestId, "added2.lrc：无法读取该 LRC 文件。")
        assertEquals(SingleSongImportStep.REVIEW, draft.step)
        assertEquals("added.lrc", draft.lrcFileName)
        assertEquals("[00:01.00]Hello\n", draft.lrcRawText)
        assertNotNull(draft.lrcError)
    }

    @Test
    fun saveRequiresConfirmedLanguageValidRuleAndIsSingleFlight() {
        var draft = loadedDraft()
        // Language unconfirmed: beginSaving is a no-op.
        assertEquals(draft, draft.beginSaving())

        draft = draft.confirmLanguage()
        assertTrue(draft.languageConfirmed)

        // Changing the rule invalidates confirmation and blocks saving.
        draft = draft.selectSplitRule(LYRIC_SPLIT_RULE_TAB)
        assertFalse(draft.languageConfirmed)
        assertEquals(LYRIC_SPLIT_RULE_TAB, draft.splitRule)
        assertEquals(draft, draft.beginSaving())

        draft = draft.confirmLanguage()
        draft = draft.beginSaving()
        assertEquals(ImportBusy.SAVING, draft.busy)
        // Repeated submission while saving is a no-op (same request).
        assertEquals(draft, draft.beginSaving())

        draft = draft.failSaving("保存失败：磁盘已满")
        assertNull(draft.busy)
        assertEquals("保存失败：磁盘已满", draft.saveError)
        // Retry re-enters saving and clears the old error.
        draft = draft.beginSaving()
        assertEquals(ImportBusy.SAVING, draft.busy)
        assertNull(draft.saveError)
    }

    @Test
    fun customSeparatorChangeInvalidatesConfirmationAndEmptySeparatorBlocksSave() {
        var draft = loadedDraft()
        draft = draft.confirmLanguage()
        draft = draft.selectSplitRule(LYRIC_SPLIT_RULE_CUSTOM)
        assertEquals(LYRIC_SPLIT_RULE_CUSTOM, draft.splitRule)
        assertFalse(draft.languageConfirmed)
        assertNotNull(draft.splitRuleError)

        draft = draft.changeCustomSeparator(" | ")
        assertEquals(" | ", draft.customSeparator)
        assertEquals(" | ", draft.activeSeparator)
        assertNull(draft.splitRuleError)
        assertFalse(draft.languageConfirmed)

        draft = draft.confirmLanguage()
        draft = draft.beginSaving()
        assertEquals(ImportBusy.SAVING, draft.busy)

        // Changing the separator invalidates confirmation again; an empty
        // separator then blocks saving before any request.
        var second = draft.failSaving("x")
        second = second.confirmLanguage()
        second = second.changeCustomSeparator("")
        assertFalse(second.languageConfirmed)
        assertEquals("", second.customSeparator)
        assertNotNull(second.splitRuleError)
        assertEquals(second, second.beginSaving())
    }

    @Test
    fun reuseOfferReturnsToEditableReviewWithoutSuccess() {
        var draft = loadedDraft()
        draft = draft.confirmLanguage()
        draft = draft.beginSaving()
        val offered = draft.returnToReviewAfterReuseOffer()
        assertNull(offered.busy)
        assertNull(offered.saveError)
        assertNull(offered.success)
        assertTrue(offered.languageConfirmed)
        assertEquals(SingleSongImportStep.REVIEW, offered.step)
        // After the learner declines, the same submission can be retried.
        val retried = offered.beginSaving()
        assertEquals(ImportBusy.SAVING, retried.busy)
    }

    @Test
    fun lyricsOnlyFlowHasNoAudioStepAndNoFabricatedLanguage() {
        var draft = loadedDraft(language = null, mixed = true)
        assertNull(draft.languageTag)
        assertTrue(draft.mixedLanguage)
        // Without a confirmed language, saving never starts.
        assertEquals(draft, draft.confirmLanguage().beginSaving())
        // Back does not advance into an audio step or discard the selection.
        assertEquals(SingleSongImportStep.REVIEW, draft.goPreviousStep().step)
        // Explicit sheet choice then confirmation permits saving.
        draft = draft.openLanguageSheet()
        draft = draft.chooseSheetLanguage("ja")
        draft = draft.applyLanguageSheet()
        assertEquals("ja", draft.languageTag)
        draft = draft.confirmLanguage()
        assertEquals(ImportBusy.SAVING, draft.beginSaving().busy)
    }

    @Test
    fun freshGuidedRunStaysAudioFirstWithNoLyricsOnlyTarget() {
        val fresh = SingleSongImportDraft().freshRun()
        assertFalse(fresh.isLyricsOnly)
        assertEquals(SingleSongImportStep.AUDIO, fresh.step)
        assertNull(fresh.lyricsOnlyTarget)
        // A regular draft still cannot select lyrics before audio.
        assertEquals(fresh, fresh.requestLrcPick())
    }
}
