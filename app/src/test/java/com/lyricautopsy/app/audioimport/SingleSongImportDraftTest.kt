package com.lyricautopsy.app.audioimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.runtime.saveable.SaverScope

class SingleSongImportDraftTest {
    private val persistedAudio = AudioImportDraft(
        uriString = "content://fixture/audio/1",
        fileName = "Harbor Lights.flac",
        permissionState = AudioUriPermissionState.Persisted,
        durationMs = 225_000L,
    )
    private val secondAudio = AudioImportDraft(
        uriString = "content://fixture/audio/2",
        fileName = "Second.flac",
        permissionState = AudioUriPermissionState.NotPersistable,
        durationMs = 200_000L,
    )
    private val validLrc = "[00:03.00]Hello\n[00:05.00]World\n"

    private fun saveDraft(draft: SingleSongImportDraft): Any =
        with(SingleSongImportDraftSaver) {
            SaverScope { true }.save(draft)
        }!!

    private fun restoreDraft(draft: SingleSongImportDraft): SingleSongImportDraft =
        SingleSongImportDraftSaver.restore(saveDraft(draft))!!
    private val otherLrc = "[00:07.00]Goodbye\n"

    private fun draftAtReview(
        languageTag: String? = "en",
        mixed: Boolean = false,
    ): SingleSongImportDraft {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, persistedAudio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = "fixture.lrc",
            rawText = validLrc,
            suggestedLanguageTag = languageTag,
            suggestedMixed = mixed,
        )
        return draft
    }

    @Test
    fun `empty draft is idle and close exits without a discard dialog`() {
        val draft = SingleSongImportDraft()

        assertTrue(draft.isEmptyDraft)
        assertEquals(SingleSongImportStep.AUDIO, draft.step)
        assertNull(draft.busy)
        val afterClose = draft.requestClose()
        assertFalse(afterClose.discardConfirmOpen)
        assertTrue(afterClose.isEmptyDraft)
    }

    @Test
    fun `audio pick ignores repeated launches and advances only on accepted candidate`() {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        assertEquals(ImportBusy.CHOOSING_AUDIO, draft.busy)
        val requestId = draft.audioRequestId

        // Repeated launches while busy are rejected without a new token.
        val repeated = draft.requestAudioPick()
        assertEquals(draft, repeated)
        assertEquals(requestId, repeated.audioRequestId)

        draft = draft.beginAudioValidation()
        assertEquals(ImportBusy.VALIDATING_AUDIO, draft.busy)
        val wrongToken = draft.completeAudioValidation(requestId + 99, persistedAudio)
        assertNull(wrongToken.audio)
        assertEquals(SingleSongImportStep.AUDIO, wrongToken.step)
        assertEquals(ImportBusy.VALIDATING_AUDIO, wrongToken.busy)

        draft = draft.completeAudioValidation(requestId, persistedAudio)
        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        assertNull(draft.busy)
        assertEquals(persistedAudio, draft.audio)
    }

    @Test
    fun `valid audio advances directly to lyrics while rejected audio keeps previous selection`() {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, persistedAudio)

        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        assertNull(draft.busy)
        assertEquals(persistedAudio, draft.audio)
        assertNull(draft.audioError)

        // Wrong token and failed validation leave the accepted audio and step intact.
        draft = draft.requestAudioPick()
        val rejectedToken = draft.audioRequestId
        draft = draft.beginAudioValidation()
        val staleComplete = draft.completeAudioValidation(rejectedToken - 1, secondAudio)
        assertEquals(persistedAudio, staleComplete.audio)
        assertEquals(ImportBusy.VALIDATING_AUDIO, staleComplete.busy)

        draft = draft.failAudioValidation(rejectedToken, "所选文件不是可识别的音频文件")
        assertEquals(persistedAudio, draft.audio)
        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        assertEquals("所选文件不是可识别的音频文件", draft.audioError)
        assertNull(draft.busy)
    }

    @Test
    fun `cancelled picker preserves accepted selection and step`() {
        var draft = draftAtReview().let { review ->
            review.copy(step = SingleSongImportStep.LYRICS)
        }
        draft = draft.requestAudioPick()
        draft = draft.cancelAudioPick()
        assertNull(draft.busy)
        assertEquals(persistedAudio, draft.audio)
        assertEquals(SingleSongImportStep.LYRICS, draft.step)

        draft = draft.requestLrcPick()
        val lrcToken = draft.lrcRequestId
        // Cancelled picker does not advance or clear the accepted LRC preview.
        draft = draft.cancelLrcPick()
        assertNull(draft.busy)
        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        val stale = draft.completeLrcLoad(
            lrcToken,
            "content://fixture/lrc/stale",
            "stale.lrc",
            otherLrc,
            "ja",
            false,
        )
        assertEquals("fixture.lrc", stale.lrcFileName)
        assertEquals("en", stale.languageTag)
        assertEquals(SingleSongImportStep.LYRICS, stale.step)
    }

    @Test
    fun `lrc success advances to review with suggestion and requires confirmation`() {
        val draft = draftAtReview(languageTag = "ja", mixed = true)

        assertEquals(SingleSongImportStep.REVIEW, draft.step)
        assertEquals("fixture.lrc", draft.lrcFileName)
        assertEquals(validLrc, draft.lrcRawText)
        assertEquals("ja", draft.languageTag)
        assertTrue(draft.mixedLanguage)
        assertFalse(draft.languageConfirmed)
        assertNull(draft.busy)
        assertNull(draft.lrcError)
    }

    @Test
    fun `rejected lrc replacement keeps review preview and language confirmation`() {
        var draft = draftAtReview()
        draft = draft.confirmLanguage()
        val accepted = draft
        draft = draft.requestLrcPick()
        val requestId = draft.lrcRequestId
        draft = draft.beginLrcLoad()
        draft = draft.failLrcLoad(requestId, "新歌词.lrc：第 2 行：时间戳无效")

        assertEquals(accepted.lrcFileName, draft.lrcFileName)
        assertEquals(accepted.lrcRawText, draft.lrcRawText)
        assertEquals(SingleSongImportStep.REVIEW, draft.step)
        assertTrue(draft.languageConfirmed)
        assertEquals("新歌词.lrc：第 2 行：时间戳无效", draft.lrcError)
        assertNull(draft.busy)

        // A late success from the superseded request must also be ignored.
        val late = draft.completeLrcLoad(
            requestId,
            "content://fixture/lrc/late",
            "late.lrc",
            otherLrc,
            "ja",
            false,
        )
        assertEquals(accepted.lrcRawText, late.lrcRawText)
        assertEquals(accepted.lrcFileName, late.lrcFileName)
        assertTrue(late.languageConfirmed)
    }

    @Test
    fun `back and continue reuse accepted files without relaunching pickers`() {
        var draft = draftAtReview()
        draft = draft.goPreviousStep()
        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        assertEquals(validLrc, draft.lrcRawText)
        draft = draft.continueToNextStep()
        assertEquals(SingleSongImportStep.REVIEW, draft.step)

        draft = draft.goPreviousStep()
        draft = draft.goPreviousStep()
        assertEquals(SingleSongImportStep.AUDIO, draft.step)
        assertEquals(persistedAudio, draft.audio)
        assertEquals(validLrc, draft.lrcRawText)

        draft = draft.continueToNextStep()
        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        assertNotNull(draft.lrcRawText)
        draft = draft.continueToNextStep()
        assertEquals(SingleSongImportStep.REVIEW, draft.step)
    }

    @Test
    fun `close asks to discard a nonempty draft and dismiss keeps it`() {
        val draft = draftAtReview()
        val closing = draft.requestClose()
        assertTrue(closing.discardConfirmOpen)
        assertEquals(validLrc, closing.lrcRawText)

        val dismissed = closing.dismissDiscardConfirm()
        assertFalse(dismissed.discardConfirmOpen)
        assertEquals(validLrc, dismissed.lrcRawText)
        assertEquals(SingleSongImportStep.REVIEW, dismissed.step)
    }

    @Test
    fun `language sheet dismiss keeps prior choices while changed apply reconfirms`() {
        var draft = draftAtReview()
        draft = draft.confirmLanguage()
        assertTrue(draft.languageConfirmed)
        draft = draft.openLanguageSheet()
        assertTrue(draft.languageSheetOpen)
        draft = draft.chooseSheetLanguage("ja")
        draft = draft.toggleSheetMixed()
        draft = draft.dismissLanguageSheet()
        assertEquals("en", draft.languageTag)
        assertFalse(draft.mixedLanguage)
        assertTrue(draft.languageConfirmed)
        assertFalse(draft.languageSheetOpen)

        draft = draft.openLanguageSheet()
        draft = draft.chooseSheetLanguage("ja")
        draft = draft.toggleSheetMixed()
        draft = draft.applyLanguageSheet()
        assertEquals("ja", draft.languageTag)
        assertTrue(draft.mixedLanguage)
        assertFalse(draft.languageConfirmed)
        assertFalse(draft.languageSheetOpen)

        draft = draft.openLanguageSheet()
        draft = draft.applyLanguageSheet()
        draft = draft.confirmLanguage()
        assertTrue(draft.languageConfirmed)
        assertEquals("ja", draft.languageTag)
        assertTrue(draft.mixedLanguage)
    }

    @Test
    fun `confirm language enables one guarded save and success resets to fresh flow`() {
        var draft = draftAtReview()
        // Unconfirmed: save cannot start.
        assertEquals(draft, draft.beginSaving())
        draft = draft.confirmLanguage()
        draft = draft.openLanguageSheet()
        assertEquals(draft, draft.beginSaving())
        draft = draft.dismissLanguageSheet()

        draft = draft.beginSaving()
        assertEquals(ImportBusy.SAVING, draft.busy)
        // Repeated save attempts while busy are ignored.
        assertEquals(draft, draft.beginSaving())
        // Navigation while saving is blocked.
        assertEquals(draft, draft.goPreviousStep())

        draft = draft.failSaving("磁盘已满")
        assertNull(draft.busy)
        assertEquals("磁盘已满", draft.saveError)
        assertTrue(draft.languageConfirmed)
        assertEquals(SingleSongImportStep.REVIEW, draft.step)

        draft = draft.beginSaving()
        assertEquals(ImportBusy.SAVING, draft.busy)
        assertNull(draft.saveError)
        val success = ImportedSongSuccess(
            trackId = 42L,
            externalUuid = "uuid-42",
            title = "Harbor Lights",
            languageTag = "en",
            isMixedLanguage = false,
            message = "歌曲已保存到本机曲库。",
        )
        draft = draft.completeSaving(success)
        assertNull(draft.busy)
        assertEquals(success, draft.success)
        val tokens = Triple(draft.requestToken, draft.audioRequestId, draft.lrcRequestId)

        val fresh = draft.startAnotherImport()
        assertNull(fresh.success)
        assertEquals(SingleSongImportStep.AUDIO, fresh.step)
        assertTrue(fresh.isEmptyDraft)
        assertNull(fresh.languageTag)
        assertFalse(fresh.languageConfirmed)
        assertTrue(fresh.requestToken > tokens.first)
        assertTrue(fresh.audioRequestId > tokens.second)
        assertTrue(fresh.lrcRequestId > tokens.third)
    }

    @Test
    fun `saver round trips accepted review and resets interrupted work for retry`() {
        var draft = draftAtReview(languageTag = "ja", mixed = true)
        draft = draft.confirmLanguage()
        val restored = restoreDraft(draft)

        assertEquals(SingleSongImportStep.REVIEW, restored.step)
        assertEquals(persistedAudio, restored.audio)
        assertEquals("fixture.lrc", restored.lrcFileName)
        assertEquals(validLrc, restored.lrcRawText)
        assertEquals("ja", restored.languageTag)
        assertTrue(restored.mixedLanguage)
        assertTrue(restored.languageConfirmed)
        assertNull(restored.busy)
        assertNull(restored.saveError)
        assertEquals(draft.audioRequestId + 1, restored.audioRequestId)
        assertEquals(draft.lrcRequestId + 1, restored.lrcRequestId)

        val saving = draft.beginSaving()
        val interrupted = restoreDraft(saving)
        assertNull(interrupted.busy)
        assertEquals(SAVE_INTERRUPTED_MESSAGE, interrupted.saveError)
        assertEquals(SingleSongImportStep.REVIEW, interrupted.step)
        assertTrue(interrupted.languageConfirmed)
        assertEquals(validLrc, interrupted.lrcRawText)
    }

    @Test
    fun `saver round trips success and language sheet state`() {
        val success = ImportedSongSuccess(
            trackId = 9L,
            externalUuid = "uuid-9",
            title = "Harbor Lights",
            languageTag = "en",
            isMixedLanguage = true,
            message = "已找到这首歌曲的本机记录。",
        )
        val draft = draftAtReview().copy(
            success = success,
            languageSheetOpen = true,
            languageSheetChoice = "ja",
            languageSheetMixed = true,
        )
        val restored = restoreDraft(draft)
        assertEquals(success, restored.success)
        assertTrue(restored.languageSheetOpen)
        assertEquals("ja", restored.languageSheetChoice)
        assertTrue(restored.languageSheetMixed)
    }

    @Test
    fun `not persistable flag and duration survive saver round trip`() {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, secondAudio)
        val restored = restoreDraft(draft)
        assertEquals(secondAudio, restored.audio)
        assertEquals(SingleSongImportStep.LYRICS, restored.step)
    }
}
