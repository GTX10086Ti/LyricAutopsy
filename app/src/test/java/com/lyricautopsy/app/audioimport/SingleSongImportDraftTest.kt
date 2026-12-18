package com.lyricautopsy.app.audioimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.runtime.saveable.SaverScope
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.NO_OTHER_APP_HANDLER_MESSAGE
import com.lyricautopsy.app.fileimport.PickerRoute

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

    @Test
    fun `unavailable registry reports retryable error without entering busy state`() {
        val initial = SingleSongImportDraft().copy(step = SingleSongImportStep.LYRICS)
        val failed = initial.failLrcPick(initial.lrcRequestId, "无法打开歌词选择器，请重试。")
        assertNull(failed.busy)
        assertEquals("无法打开歌词选择器，请重试。", failed.lrcError)
    }

    @Test
    fun `picker launch failure clears choosing state and preserves accepted lyrics`() {
        var draft = draftAtReview()
        draft = draft.goPreviousStep()
        draft = draft.requestLrcPick()
        val failed = draft.failLrcPick(draft.lrcRequestId, "无法打开歌词选择器，请重试。")
        assertNull(failed.busy)
        assertEquals(draft.lrcUri, failed.lrcUri)
        assertEquals(draft.lrcRawText, failed.lrcRawText)
        assertEquals("无法打开歌词选择器，请重试。", failed.lrcError)
    }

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

    @Test
    fun `pick requests carry route and ignore repeat launches while busy`() {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick(PickerRoute.OTHER_APP)
        assertEquals(PickerRoute.OTHER_APP, draft.audioPendingRoute)
        assertEquals(PickerRoute.SYSTEM, draft.lrcPendingRoute)
        val token = draft.audioRequestId

        val repeated = draft.requestAudioPick(PickerRoute.SYSTEM)
        assertEquals(draft, repeated)
        assertEquals(token, repeated.audioRequestId)
        assertEquals(PickerRoute.OTHER_APP, repeated.audioPendingRoute)

        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(token, persistedAudio)
        assertEquals(SingleSongImportStep.LYRICS, draft.step)

        draft = draft.requestLrcPick(PickerRoute.OTHER_APP)
        assertEquals(PickerRoute.OTHER_APP, draft.lrcPendingRoute)
        assertEquals(PickerRoute.OTHER_APP, draft.audioPendingRoute)
        val lrcToken = draft.lrcRequestId
        draft = draft.beginLrcLoad()
        val completed = draft.completeLrcLoad(
            requestId = lrcToken,
            uriString = "content://fixture/lrc/1",
            fileName = "fixture.lrc",
            rawText = validLrc,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        assertEquals(SingleSongImportStep.REVIEW, completed.step)
        assertEquals(PickerRoute.OTHER_APP, completed.lrcPendingRoute)
    }

    @Test
    fun `fallback notice is stored in place and clears only on completion or rejection`() {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick(PickerRoute.SYSTEM, NO_OTHER_APP_HANDLER_MESSAGE)
        assertEquals(NO_OTHER_APP_HANDLER_MESSAGE, draft.pickerNotice)
        assertEquals(PickerRoute.SYSTEM, draft.audioPendingRoute)

        draft = draft.cancelAudioPick()
        assertEquals(NO_OTHER_APP_HANDLER_MESSAGE, draft.pickerNotice)
        assertNull(draft.busy)
        assertNull(draft.audio)

        draft = draft.requestAudioPick(PickerRoute.SYSTEM)
        assertNull(draft.pickerNotice)
        draft = draft.beginAudioValidation()
        draft = draft.failAudioValidation(draft.audioRequestId, "bad.flac：无法读取")
        assertNull(draft.pickerNotice)
        assertNull(draft.audio)
        assertEquals(SingleSongImportStep.AUDIO, draft.step)

        // A fallback notice on step 2 keeps the accepted audio card and step.
        draft = draft.requestAudioPick(PickerRoute.SYSTEM)
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, persistedAudio)
        draft = draft.requestLrcPick(PickerRoute.SYSTEM, NO_OTHER_APP_HANDLER_MESSAGE)
        draft = draft.cancelLrcPick()
        assertEquals(persistedAudio, draft.audio)
        assertEquals(SingleSongImportStep.LYRICS, draft.step)
        assertEquals(NO_OTHER_APP_HANDLER_MESSAGE, draft.pickerNotice)
    }

    @Test
    fun `route sheet opens only at its matching step and blocks navigation while open`() {
        var draft = SingleSongImportDraft()
        draft = draft.openRouteSheet(ImportFileKind.LYRICS)
        assertNull(draft.routeSheetKind)
        draft = draft.openRouteSheet(ImportFileKind.AUDIO)
        assertEquals(ImportFileKind.AUDIO, draft.routeSheetKind)
        assertEquals(draft, draft.goPreviousStep())
        assertEquals(draft, draft.requestClose())
        assertEquals(draft, draft.requestAudioPick())

        val dismissed = draft.dismissRouteSheet()
        assertNull(dismissed.routeSheetKind)
        assertEquals(dismissed, dismissed.dismissRouteSheet())
        assertEquals(SingleSongImportStep.AUDIO, dismissed.step)

        var atLyrics = draftAtReview()
        atLyrics = atLyrics.goPreviousStep()
        atLyrics = atLyrics.openRouteSheet(ImportFileKind.LYRICS)
        assertEquals(ImportFileKind.LYRICS, atLyrics.routeSheetKind)
        assertEquals(atLyrics, atLyrics.openLanguageSheet())
        assertEquals(atLyrics, atLyrics.continueToNextStep())
    }

    @Test
    fun `saver round trips pending routes notice and route sheet`() {
        var draft = draftAtReview()
        draft = draft.goPreviousStep()
        draft = draft.openRouteSheet(ImportFileKind.LYRICS)
        val restoringSheet = restoreDraft(draft)
        assertEquals(ImportFileKind.LYRICS, restoringSheet.routeSheetKind)
        assertEquals(SingleSongImportStep.LYRICS, restoringSheet.step)

        val withNotice = draft.dismissRouteSheet().copy(
            audioPendingRoute = PickerRoute.OTHER_APP,
            lrcPendingRoute = PickerRoute.SYSTEM,
            pickerNotice = NO_OTHER_APP_HANDLER_MESSAGE,
        )
        val restored = restoreDraft(withNotice)
        assertEquals(SingleSongImportStep.LYRICS, restored.step)
        assertEquals(PickerRoute.OTHER_APP, restored.audioPendingRoute)
        assertEquals(PickerRoute.SYSTEM, restored.lrcPendingRoute)
        assertEquals(NO_OTHER_APP_HANDLER_MESSAGE, restored.pickerNotice)
        assertNull(restored.routeSheetKind)
        assertEquals(validLrc, restored.lrcRawText)
    }

    @Test
    fun `stale picker token after cancel and relaunch cannot complete the new request`() {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick(PickerRoute.OTHER_APP)
        val staleToken = draft.audioRequestId
        draft = draft.cancelAudioPick()

        draft = draft.requestAudioPick(PickerRoute.SYSTEM)
        val currentToken = draft.audioRequestId
        assertTrue(currentToken > staleToken)
        draft = draft.beginAudioValidation()

        // A late validation completion from the superseded token is ignored.
        val staleCompletion = draft.completeAudioValidation(staleToken, persistedAudio)
        assertNull(staleCompletion.audio)
        assertEquals(SingleSongImportStep.AUDIO, staleCompletion.step)
        assertEquals(ImportBusy.VALIDATING_AUDIO, staleCompletion.busy)
        assertEquals(PickerRoute.SYSTEM, staleCompletion.audioPendingRoute)

        val completed = draft.completeAudioValidation(currentToken, persistedAudio)
        assertEquals(persistedAudio, completed.audio)
        assertEquals(SingleSongImportStep.LYRICS, completed.step)
        assertNull(completed.busy)
    }
}
