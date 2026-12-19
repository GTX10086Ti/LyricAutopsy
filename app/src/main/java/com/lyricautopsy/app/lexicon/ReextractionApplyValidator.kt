package com.lyricautopsy.app.lexicon

/** Whether a reviewed re-extraction preview still matches the live library. */
sealed interface ReextractionValidation {
    data object Valid : ReextractionValidation

    /** The live inputs changed; the caller must obtain a fresh preview. */
    data class Stale(val reason: String) : ReextractionValidation
}

/**
 * Ticket 20 pure revalidation: compares the accepted preview with a fresh
 * snapshot of the same Song before any write. Active version, original lines,
 * stored spans, relevant dictionary revisions, processed languages, affected
 * clip links and the resulting diff must all match exactly.
 */
object ReextractionApplyValidator {
    fun validate(
        expected: ReextractionPreview,
        fresh: ReextractionPreview,
    ): ReextractionValidation {
        if (expected.trackId != fresh.trackId) {
            return ReextractionValidation.Stale("所选歌曲已变化，请重新预览。")
        }
        if (expected.versionUuid != fresh.versionUuid) {
            return ReextractionValidation.Stale("当前歌词版本已切换，此预览已失效，请重新预览。")
        }
        if (expected.lines != fresh.lines) {
            return ReextractionValidation.Stale("歌词原句、时间或已有词条位置已变化，请重新预览。")
        }
        if (expected.dictionaryRevisions != fresh.dictionaryRevisions) {
            return ReextractionValidation.Stale("相关导入词典已更新或移除，请重新预览。")
        }
        if (expected.processedLanguages != fresh.processedLanguages) {
            return ReextractionValidation.Stale("可用语言数据已变化，请重新预览。")
        }
        if (expected.unavailableLanguages != fresh.unavailableLanguages) {
            return ReextractionValidation.Stale("语言数据可用性已变化，请重新预览。")
        }
        if (expected.changes != fresh.changes) {
            return ReextractionValidation.Stale("预览中的位置或受影响的精听片段关联已变化，请重新预览。")
        }
        return ReextractionValidation.Valid
    }
}
