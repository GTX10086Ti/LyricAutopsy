package com.lyricautopsy.app.audioimport

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.lyricimport.LyricImportPreferences
import com.lyricautopsy.app.lyricimport.LyricSplitRule
import com.lyricautopsy.app.lyricimport.LyricSplitRules

/** The three fixed steps of the guided single-Song import. */
enum class SingleSongImportStep(val label: String) {
    AUDIO("音频"),
    LYRICS("歌词"),
    REVIEW("核对"),
}

/** Why repeated file actions / navigation are temporarily blocked. */
enum class ImportBusy {
    CHOOSING_AUDIO,
    VALIDATING_AUDIO,
    CHOOSING_LYRICS,
    LOADING_LYRICS,
    SAVING,
}

/** Immutable result shown on the success screen after exactly one saved Song. */
data class ImportedSongSuccess(
    val trackId: Long,
    val externalUuid: String,
    val title: String,
    val languageTag: String,
    val isMixedLanguage: Boolean,
    val message: String,
)

const val SAVE_INTERRUPTED_MESSAGE: String = "上次保存已中断，草稿已保留，请重试导入。"

/**
 * Ticket 20 · S4.07, S4.10 · Database §5 Add: the existing Song and the active
 * version displayed when 歌词管理 opened the lyrics-only flow. The expected
 * selection travels with the draft so the commit can reject a stale target.
 */
data class LyricsOnlyTarget(
    val trackId: Long,
    val songTitle: String? = null,
    val expectedActiveVersionUuid: String,
)

/**
 * One explicit single-Song draft owned above the picker callbacks.
 *
 * Picker callbacks and file reads only submit candidates to this draft through
 * the token-guarded transitions below. The draft never touches stored Songs;
 * persistence stays in [com.lyricautopsy.app.library.TrackImportRepository].
 *
 * Ticket 20 reuses this same single-Song draft for the narrower lyrics-only
 * add-version flow: [lyricsOnlyTarget] skips audio selection while the rule,
 * preview, language confirmation, cancellation and token guards stay shared.
 */
data class SingleSongImportDraft(
    val step: SingleSongImportStep = SingleSongImportStep.AUDIO,
    val audio: AudioImportDraft? = null,
    val lrcUri: String? = null,
    val lrcFileName: String? = null,
    val lrcRawText: String? = null,
    val languageTag: String? = null,
    val mixedLanguage: Boolean = false,
    val languageConfirmed: Boolean = false,
    val busy: ImportBusy? = null,
    val audioError: String? = null,
    val lrcError: String? = null,
    val saveError: String? = null,
    val languageSheetOpen: Boolean = false,
    val languageSheetChoice: String? = null,
    val languageSheetMixed: Boolean = false,
    val discardConfirmOpen: Boolean = false,
    val success: ImportedSongSuccess? = null,
    val requestToken: Long = 0L,
    val audioRequestId: Long = 0L,
    val lrcRequestId: Long = 0L,
    /** Route that launched the in-flight audio pick; persisted only on success. */
    val audioPendingRoute: PickerRoute = PickerRoute.SYSTEM,
    /** Route that launched the in-flight LRC pick; persisted only on success. */
    val lrcPendingRoute: PickerRoute = PickerRoute.SYSTEM,
    /** Non-null while the split-action arrow's source sheet is open. */
    val routeSheetKind: ImportFileKind? = null,
    /** In-place explanation such as the S1.06 missing-handler fallback notice. */
    val pickerNotice: String? = null,
    /** File-wide split rule selected for this draft; starts at 不拆分 or remembered. */
    val splitRule: String = LYRIC_SPLIT_RULE_NONE,
    /** Exact literal CUSTOM separator text, preserved including intentional spaces. */
    val customSeparator: String = "",
    /** Ticket 20: non-null while adding a lyric version to this existing Song. */
    val lyricsOnlyTarget: LyricsOnlyTarget? = null,
) {
    /** True for the narrower lyrics-only (add version) action; no audio selection. */
    val isLyricsOnly: Boolean get() = lyricsOnlyTarget != null

    /** The separator active for the current rule: CUSTOM only, otherwise null. */
    val activeSeparator: String?
        get() = if (splitRule == LYRIC_SPLIT_RULE_CUSTOM) customSeparator else null

    /** Recoverable rule error such as a missing custom separator. */
    val splitRuleError: String?
        get() = LyricSplitRules.validationError(splitRule, activeSeparator)
    /** True when no accepted selection exists, so closing needs no discard dialog. */
    val isEmptyDraft: Boolean get() = audio == null && lrcRawText == null

    val hasAcceptedAudio: Boolean get() = audio?.canProceedToLyrics == true

    val hasAcceptedLyrics: Boolean get() = lrcRawText != null

    /**
     * Advances to a fresh empty flow while bumping every token so callbacks
     * from the previous run can never publish into the new draft.
     */
    fun freshRun(): SingleSongImportDraft = SingleSongImportDraft(
        requestToken = requestToken + 1,
        audioRequestId = audioRequestId + 1,
        lrcRequestId = lrcRequestId + 1,
    )

    fun requestAudioPick(
        route: PickerRoute = PickerRoute.SYSTEM,
        notice: String? = null,
    ): SingleSongImportDraft =
        if (busy != null || success != null || discardConfirmOpen || languageSheetOpen ||
            routeSheetKind != null
        ) {
            this
        } else {
            copy(
                audioRequestId = audioRequestId + 1,
                busy = ImportBusy.CHOOSING_AUDIO,
                audioError = null,
                audioPendingRoute = route,
                routeSheetKind = null,
                pickerNotice = notice,
            )
        }

    fun cancelAudioPick(): SingleSongImportDraft =
        if (busy == ImportBusy.CHOOSING_AUDIO) copy(busy = null) else this

    fun beginAudioValidation(): SingleSongImportDraft =
        if (busy == ImportBusy.CHOOSING_AUDIO) {
            copy(busy = ImportBusy.VALIDATING_AUDIO)
        } else {
            this
        }

    fun completeAudioValidation(
        requestId: Long,
        candidate: AudioImportDraft,
    ): SingleSongImportDraft {
        if (requestId != audioRequestId || busy != ImportBusy.VALIDATING_AUDIO) return this
        if (!candidate.canProceedToLyrics) return this
        val changed = candidate != audio
        return copy(
            audio = candidate,
            // Step 1 always advances on success; a replacement made from the
            // lyrics step stays there with the accepted lyrics preserved.
            step = if (step == SingleSongImportStep.AUDIO) {
                SingleSongImportStep.LYRICS
            } else {
                step
            },
            busy = null,
            audioError = null,
            saveError = if (changed) null else saveError,
            languageConfirmed = if (changed) false else languageConfirmed,
            pickerNotice = null,
        )
    }

    fun failAudioValidation(requestId: Long, reason: String): SingleSongImportDraft {
        if (requestId != audioRequestId || busy != ImportBusy.VALIDATING_AUDIO) return this
        return copy(busy = null, audioError = reason, pickerNotice = null)
    }

    fun requestLrcPick(
        route: PickerRoute = PickerRoute.SYSTEM,
        notice: String? = null,
    ): SingleSongImportDraft =
        if (busy != null || success != null || discardConfirmOpen || languageSheetOpen ||
            routeSheetKind != null || (audio?.canProceedToLyrics != true && !isLyricsOnly)
        ) {
            this
        } else {
            copy(
                lrcRequestId = lrcRequestId + 1,
                busy = ImportBusy.CHOOSING_LYRICS,
                lrcError = null,
                lrcPendingRoute = route,
                routeSheetKind = null,
                pickerNotice = notice,
            )
        }

    fun cancelLrcPick(): SingleSongImportDraft =
        if (busy == ImportBusy.CHOOSING_LYRICS) copy(busy = null) else this

    fun failLrcPick(requestId: Long, reason: String): SingleSongImportDraft =
        if (requestId != lrcRequestId || busy !in setOf(null, ImportBusy.CHOOSING_LYRICS)) this
        else copy(busy = null, lrcError = reason, pickerNotice = null)

    fun beginLrcLoad(): SingleSongImportDraft =
        if (busy == ImportBusy.CHOOSING_LYRICS) copy(busy = ImportBusy.LOADING_LYRICS) else this

    fun completeLrcLoad(
        requestId: Long,
        uriString: String,
        fileName: String,
        rawText: String,
        suggestedLanguageTag: String?,
        suggestedMixed: Boolean,
    ): SingleSongImportDraft {
        if (requestId != lrcRequestId || busy != ImportBusy.LOADING_LYRICS) return this
        return copy(
            lrcUri = uriString,
            lrcFileName = fileName,
            lrcRawText = rawText,
            languageTag = suggestedLanguageTag,
            mixedLanguage = suggestedMixed,
            languageConfirmed = false,
            languageSheetOpen = false,
            step = SingleSongImportStep.REVIEW,
            busy = null,
            lrcError = null,
            saveError = null,
            pickerNotice = null,
        )
    }

    fun failLrcLoad(requestId: Long, reason: String): SingleSongImportDraft {
        if (requestId != lrcRequestId || busy != ImportBusy.LOADING_LYRICS) return this
        // A rejected replacement preserves the accepted selection, preview and step.
        return copy(busy = null, lrcError = reason, pickerNotice = null)
    }

    /** Arrow beside a primary picker action: choose system or other-app route. */
    fun openRouteSheet(kind: ImportFileKind): SingleSongImportDraft {
        if (busy != null || success != null || discardConfirmOpen || languageSheetOpen) return this
        val matchesStep = (kind == ImportFileKind.AUDIO && step == SingleSongImportStep.AUDIO) ||
            (kind == ImportFileKind.LYRICS && step == SingleSongImportStep.LYRICS)
        return if (matchesStep) copy(routeSheetKind = kind) else this
    }

    fun dismissRouteSheet(): SingleSongImportDraft =
        if (routeSheetKind != null) copy(routeSheetKind = null) else this

    /** Back button / system back while no sheet or dialog is open. */
    fun goPreviousStep(): SingleSongImportDraft {
        if (busy != null || success != null || routeSheetKind != null) return this
        // The lyrics-only flow has no earlier audio step; leaving it is an
        // explicit exit back to 歌词管理 handled by the host.
        if (isLyricsOnly) return this
        return when (step) {
            SingleSongImportStep.REVIEW -> copy(step = SingleSongImportStep.LYRICS)
            SingleSongImportStep.LYRICS -> copy(step = SingleSongImportStep.AUDIO)
            SingleSongImportStep.AUDIO -> this
        }
    }

    /** Continue actions revisit accepted files without launching another picker. */
    fun continueToNextStep(): SingleSongImportDraft {
        if (busy != null || success != null || discardConfirmOpen || languageSheetOpen ||
            routeSheetKind != null
        ) {
            return this
        }
        return when {
            isLyricsOnly && step == SingleSongImportStep.LYRICS && hasAcceptedLyrics ->
                copy(step = SingleSongImportStep.REVIEW, lrcError = null)
            step == SingleSongImportStep.AUDIO && hasAcceptedAudio ->
                copy(step = SingleSongImportStep.LYRICS, audioError = null)
            step == SingleSongImportStep.LYRICS && hasAcceptedAudio && hasAcceptedLyrics ->
                copy(step = SingleSongImportStep.REVIEW, lrcError = null)
            else -> this
        }
    }

    /** Close (X) or first-step Back: empty drafts exit, nonempty drafts confirm discard. */
    fun requestClose(): SingleSongImportDraft {
        if (busy != null || success != null || routeSheetKind != null) return this
        return if (isEmptyDraft) {
            copy(discardConfirmOpen = false)
        } else {
            copy(discardConfirmOpen = true)
        }
    }

    fun dismissDiscardConfirm(): SingleSongImportDraft = copy(discardConfirmOpen = false)

    fun openLanguageSheet(): SingleSongImportDraft =
        if (step != SingleSongImportStep.REVIEW || busy != null || success != null ||
            routeSheetKind != null || !hasAcceptedLyrics
        ) {
            this
        } else {
            copy(
                languageSheetOpen = true,
                languageSheetChoice = languageTag,
                languageSheetMixed = mixedLanguage,
            )
        }

    fun chooseSheetLanguage(tag: String): SingleSongImportDraft =
        if (languageSheetOpen) copy(languageSheetChoice = tag) else this

    fun toggleSheetMixed(): SingleSongImportDraft =
        if (languageSheetOpen) copy(languageSheetMixed = !languageSheetMixed) else this

    /** Applying the sheet keeps prior confirmation only when nothing changed. */
    fun applyLanguageSheet(): SingleSongImportDraft {
        if (!languageSheetOpen) return this
        val choice = languageSheetChoice ?: return this
        val changed = choice != languageTag || languageSheetMixed != mixedLanguage
        return copy(
            languageTag = choice,
            mixedLanguage = languageSheetMixed,
            languageConfirmed = if (changed) false else languageConfirmed,
            saveError = if (changed) null else saveError,
            languageSheetOpen = false,
        )
    }

    /** Dismissing the sheet without 完成 keeps the previous choices. */
    fun dismissLanguageSheet(): SingleSongImportDraft =
        if (languageSheetOpen) copy(languageSheetOpen = false) else this

    fun confirmLanguage(): SingleSongImportDraft =
        if (step == SingleSongImportStep.REVIEW && busy == null && success == null &&
            languageTag != null && !languageSheetOpen
        ) {
            copy(languageConfirmed = true)
        } else {
            this
        }

    fun beginSaving(): SingleSongImportDraft =
        if (step == SingleSongImportStep.REVIEW && busy == null && success == null &&
            (hasAcceptedAudio || isLyricsOnly) && hasAcceptedLyrics && languageTag != null &&
            languageConfirmed && splitRuleError == null &&
            !languageSheetOpen && !discardConfirmOpen && routeSheetKind == null
        ) {
            copy(busy = ImportBusy.SAVING, saveError = null)
        } else {
            this
        }

    /**
     * Ticket 20: an exact-match offer is decided by the learner. The save
     * attempt ends without an error so the review stays editable if declined.
     */
    fun returnToReviewAfterReuseOffer(): SingleSongImportDraft =
        if (busy == ImportBusy.SAVING) copy(busy = null) else this

    fun failSaving(message: String): SingleSongImportDraft =
        if (busy == ImportBusy.SAVING) copy(busy = null, saveError = message) else this

    fun completeSaving(result: ImportedSongSuccess): SingleSongImportDraft =
        if (busy == ImportBusy.SAVING) {
            copy(
                busy = null,
                success = result,
                saveError = null,
                discardConfirmOpen = false,
                languageSheetOpen = false,
                routeSheetKind = null,
                pickerNotice = null,
            )
        } else {
            this
        }

    /** Apply the last successfully saved rule and separator to a fresh flow. */
    fun withRememberedRule(rule: String, separator: String?): SingleSongImportDraft {
        val sanitized = LyricImportPreferences.sanitized(rule, separator)
        return copy(
            splitRule = sanitized.splitRule,
            customSeparator = if (sanitized.splitRule == LYRIC_SPLIT_RULE_CUSTOM) {
                sanitized.separator.orEmpty()
            } else {
                ""
            },
        )
    }

    /** Selecting a file-wide rule rebuilds preview later and invalidates language confirmation. */
    fun selectSplitRule(rule: String): SingleSongImportDraft {
        if (busy != null || success != null || step != SingleSongImportStep.REVIEW ||
            discardConfirmOpen || languageSheetOpen || routeSheetKind != null
        ) {
            return this
        }
        val normalized = LyricSplitRule.fromStorageKey(rule)?.storageKey ?: return this
        if (normalized == splitRule) return this
        return copy(
            splitRule = normalized,
            languageConfirmed = false,
            saveError = null,
        )
    }

    /** Editing the literal CUSTOM separator also invalidates language confirmation. */
    fun changeCustomSeparator(value: String): SingleSongImportDraft {
        if (busy != null || success != null || step != SingleSongImportStep.REVIEW ||
            discardConfirmOpen || languageSheetOpen || routeSheetKind != null ||
            splitRule != LYRIC_SPLIT_RULE_CUSTOM || value == customSeparator
        ) {
            return this
        }
        return copy(
            customSeparator = value,
            languageConfirmed = false,
            saveError = null,
        )
    }

    /** Success → 继续导入 returns to a fresh empty flow with fresh request tokens. */
    fun startAnotherImport(): SingleSongImportDraft = freshRun()
}

internal const val PERMISSION_PERSISTED = "persisted"
internal const val PERMISSION_NOT_PERSISTABLE = "not_persistable"
internal const val PERMISSION_ERROR = "error"

internal fun AudioUriPermissionState.permissionStorageKey(): String = when (this) {
    AudioUriPermissionState.Persisted -> PERMISSION_PERSISTED
    AudioUriPermissionState.NotPersistable -> PERMISSION_NOT_PERSISTABLE
    is AudioUriPermissionState.Error -> PERMISSION_ERROR
}

internal fun restorePermissionFromStorage(
    key: String,
    message: String?,
): AudioUriPermissionState = when (key) {
    PERMISSION_PERSISTED -> AudioUriPermissionState.Persisted
    PERMISSION_NOT_PERSISTABLE -> AudioUriPermissionState.NotPersistable
    PERMISSION_ERROR -> AudioUriPermissionState.Error(message ?: "读取权限状态未知。")
    else -> AudioUriPermissionState.Error("读取权限状态未知。")
}

private const val SAVER_VERSION = "draft-v1"
private const val FLAG_TRUE = "1"
private const val FLAG_FALSE = "0"

/**
 * Saves every accepted choice and the review state across configuration or
 * process recreation. In-flight work is never resumed as if still running:
 * tokens are bumped and a write that was in flight becomes an explicit retry.
 */
val SingleSongImportDraftSaver: Saver<SingleSongImportDraft, Any> =
    listSaver<SingleSongImportDraft, String>(
        save = { draft ->
            val audio = draft.audio
            val success = draft.success
            listOf(
                SAVER_VERSION,
                draft.step.name,
                flag(audio != null),
                audio?.uriString.orEmpty(),
                audio?.fileName.orEmpty(),
                audio?.permissionState?.permissionStorageKey().orEmpty(),
                (audio?.permissionState as? AudioUriPermissionState.Error)?.message.orEmpty(),
                audio?.durationMs?.toString().orEmpty(),
                draft.lrcUri.orEmpty(),
                draft.lrcFileName.orEmpty(),
                draft.lrcRawText.orEmpty(),
                draft.languageTag.orEmpty(),
                flag(draft.mixedLanguage),
                flag(draft.languageConfirmed),
                draft.busy?.name.orEmpty(),
                draft.audioError.orEmpty(),
                draft.lrcError.orEmpty(),
                draft.saveError.orEmpty(),
                flag(draft.languageSheetOpen),
                draft.languageSheetChoice.orEmpty(),
                flag(draft.languageSheetMixed),
                flag(draft.discardConfirmOpen),
                flag(success != null),
                success?.trackId?.toString().orEmpty(),
                success?.externalUuid.orEmpty(),
                success?.title.orEmpty(),
                success?.languageTag.orEmpty(),
                flag(success?.isMixedLanguage == true),
                success?.message.orEmpty(),
                draft.requestToken.toString(),
                draft.audioRequestId.toString(),
                draft.lrcRequestId.toString(),
                draft.audioPendingRoute.name,
                draft.lrcPendingRoute.name,
                draft.routeSheetKind?.name.orEmpty(),
                draft.pickerNotice.orEmpty(),
                draft.splitRule,
                draft.customSeparator,
            )
        },
        restore = { values ->
            fun value(index: Int): String = values.getOrNull(index).orEmpty()
            fun flag(index: Int): Boolean = value(index) == FLAG_TRUE

            val restoredStep = entryOrNull<SingleSongImportStep>(value(1))
                ?: SingleSongImportStep.AUDIO
            val hasAudio = flag(2)
            val audio = if (hasAudio && value(3).isNotEmpty()) {
                AudioImportDraft(
                    uriString = value(3),
                    fileName = value(4),
                    permissionState = restorePermissionFromStorage(
                        key = value(5),
                        message = value(6).takeIf { it.isNotEmpty() },
                    ),
                    durationMs = value(7).toLongOrNull(),
                )
            } else {
                null
            }
            val restoredBusy = entryOrNull<ImportBusy>(value(14))
            val interruptedSave = restoredBusy == ImportBusy.SAVING
            val savedError = value(17).takeIf { it.isNotEmpty() }
            val success = if (flag(22) && value(23).toLongOrNull() != null) {
                ImportedSongSuccess(
                    trackId = value(23).toLong(),
                    externalUuid = value(24),
                    title = value(25),
                    languageTag = value(26),
                    isMixedLanguage = flag(27),
                    message = value(28),
                )
            } else {
                null
            }
            SingleSongImportDraft(
                step = restoredStep,
                audio = audio,
                lrcUri = value(8).takeIf { it.isNotEmpty() },
                lrcFileName = value(9).takeIf { it.isNotEmpty() },
                lrcRawText = value(10).takeIf { it.isNotEmpty() },
                languageTag = value(11).takeIf { it.isNotEmpty() },
                mixedLanguage = flag(12),
                languageConfirmed = flag(13),
                // Old jobs belong to the destroyed composition; ignore their results.
                busy = null,
                audioError = value(15).takeIf { it.isNotEmpty() },
                lrcError = value(16).takeIf { it.isNotEmpty() },
                saveError = if (interruptedSave) SAVE_INTERRUPTED_MESSAGE else savedError,
                languageSheetOpen = flag(18),
                languageSheetChoice = value(19).takeIf { it.isNotEmpty() },
                languageSheetMixed = flag(20),
                discardConfirmOpen = flag(21),
                success = success,
                requestToken = (value(29).toLongOrNull() ?: 0L) + 1L,
                audioRequestId = (value(30).toLongOrNull() ?: 0L) + 1L,
                lrcRequestId = (value(31).toLongOrNull() ?: 0L) + 1L,
                audioPendingRoute = entryOrNull<PickerRoute>(value(32)) ?: PickerRoute.SYSTEM,
                lrcPendingRoute = entryOrNull<PickerRoute>(value(33)) ?: PickerRoute.SYSTEM,
                routeSheetKind = entryOrNull<ImportFileKind>(value(34)),
                pickerNotice = value(35).takeIf { it.isNotEmpty() },
                splitRule = value(36).ifEmpty { LYRIC_SPLIT_RULE_NONE },
                customSeparator = value(37),
            )
        },
    )

private fun flag(value: Boolean): String = if (value) FLAG_TRUE else FLAG_FALSE

private inline fun <reified T : Enum<T>> entryOrNull(raw: String): T? =
    enumValues<T>().firstOrNull { it.name == raw }
