package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PendingPronunciationEntity
import com.lyricautopsy.app.data.PendingPronunciationRow
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * Draft of a new pending pronunciation request. Every save creates a fresh
 * [UUID] so two identical literal selections stay independently addressable.
 */
data class PendingPronunciationDraft(
    val language: String,
    val selectedText: String,
    val lexemeId: Long? = null,
    val trackExternalUuid: String? = null,
    val versionUuid: String? = null,
    val lineKey: String? = null,
    val contextText: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Public write/read seam for **待补充发音** requests. Saving never creates a
 * `lexemes` row, a `pronunciation_targets` flag or a review record, and deleting
 * a source song never removes a request (`trackExternalUuid` has no FK).
 */
interface PendingPronunciationRepository {
    suspend fun save(draft: PendingPronunciationDraft): String
    fun observePending(): Flow<List<PendingPronunciationRow>>
    suspend fun pendingByRequestUuid(requestUuid: String): PendingPronunciationEntity?
    suspend fun allPending(): List<PendingPronunciationEntity>
    suspend fun delete(requestUuid: String): Boolean
}

class RoomPendingPronunciationRepository(
    database: LyricAutopsyDatabase,
    private val newRequestUuid: () -> String = { UUID.randomUUID().toString() },
) : PendingPronunciationRepository {
    private val dao = database.pronunciationPackDao()

    override suspend fun save(draft: PendingPronunciationDraft): String {
        require(draft.selectedText.isNotBlank()) { "待补充发音文字不能为空" }
        require(draft.language.isNotBlank()) { "待补充发音语言不能为空" }
        val uuid = newRequestUuid()
        dao.insertPending(
            PendingPronunciationEntity(
                requestUuid = uuid,
                language = draft.language,
                selectedText = draft.selectedText,
                lexemeId = draft.lexemeId,
                trackExternalUuid = draft.trackExternalUuid,
                versionUuid = draft.versionUuid,
                lineKey = draft.lineKey,
                contextText = draft.contextText,
                createdAt = draft.createdAt,
            ),
        )
        return uuid
    }

    override fun observePending(): Flow<List<PendingPronunciationRow>> = dao.observePendingRows()

    override suspend fun pendingByRequestUuid(requestUuid: String): PendingPronunciationEntity? =
        dao.pendingByRequestUuid(requestUuid)

    override suspend fun allPending(): List<PendingPronunciationEntity> = dao.allPending()

    override suspend fun delete(requestUuid: String): Boolean = dao.deletePendingByUuid(requestUuid) > 0
}
