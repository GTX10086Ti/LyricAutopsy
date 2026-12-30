package com.lyricautopsy.app.library

import android.content.Context
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.PersonalAudioImport
import com.lyricautopsy.app.pronunciation.PersonalAudioImportAccepted
import com.lyricautopsy.app.pronunciation.PersonalAudioImportItem
import com.lyricautopsy.app.pronunciation.PronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.RoomLexemePronunciationPreferences
import com.lyricautopsy.app.pronunciation.ensureTargetForOwner
import com.lyricautopsy.app.pronunciation.personalRowsForOwner
import com.lyricautopsy.app.pronunciation.pronunciationReadingKey
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Ticket 22: optional personal audio chosen before an explicit 新建词条 save. */
data class NewLexemePersonalAudio(
    val uriString: String,
    val displayName: String,
)

/**
 * Ticket 22: stage a picked URI into private storage, then bind it to a freshly
 * created lexeme inside the creation transaction. Reclaim staged bytes when the
 * transaction rolls back; never delete the learner's source file.
 */
open class LexemeCreationPersonalAudio(
    context: Context,
    private val environment: PronunciationPackEnvironment,
) {
    private val importer = PersonalAudioImport(context, environment)

    open suspend fun stage(uriString: String, displayName: String): PersonalAudioImportItem =
        withContext(Dispatchers.IO) { importer.importUri(uriString, displayName) }

    open suspend fun bindFirstPersonalRecording(
        dao: PronunciationPackDao,
        lexemeId: Long,
        language: String,
        normalizedForm: String,
        reading: String?,
        displayForm: String,
        staged: PersonalAudioImportAccepted,
    ) {
        bindPersonalRecording(
            dao = dao,
            lexemeId = lexemeId,
            language = language,
            normalizedForm = normalizedForm,
            reading = reading,
            displayForm = displayForm,
            staged = staged,
            sortOrder = 0,
        )
    }

    /**
     * Ticket 27: bind one staged personal file to an existing or freshly created
     * lexeme. Called inside the caller's Room transaction; on rollback the staged
     * bytes are reclaimed by [reclaim]. Returns the bound recording UUID.
     */
    open suspend fun bindPersonalRecording(
        dao: PronunciationPackDao,
        lexemeId: Long,
        language: String,
        normalizedForm: String,
        reading: String?,
        displayForm: String,
        staged: PersonalAudioImportAccepted,
        sortOrder: Int? = null,
    ): String {
        val owner = LexemePronunciationOwner(
            lexemeId = lexemeId,
            language = language,
            normalizedForm = normalizedForm,
            reading = reading,
        )
        val targetId = dao.ensureTargetForOwner(owner, displayForm)
        val order = sortOrder
            ?: (dao.personalRowsForOwner(owner).maxOfOrNull { it.sortOrder }?.plus(1) ?: 0)
        val readingKey = pronunciationReadingKey(owner.reading)
        dao.insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = staged.recordingUuid,
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = normalizedForm,
                    readingKey = readingKey,
                    label = staged.label,
                    sourceOrder = 0,
                    contentSha256 = staged.contentSha256,
                    byteSize = staged.byteSize,
                    durationMs = staged.durationMs,
                    relativePath = staged.relativePath,
                ),
            ),
        )
        dao.insertLink(
            PronunciationLinkEntity(
                targetId = targetId,
                recordingUuid = staged.recordingUuid,
                kind = RoomLexemePronunciationPreferences.KIND_PERSONAL,
                customLabel = null,
                sortOrder = order,
                preferred = null,
            ),
        )
        return staged.recordingUuid
    }

    open suspend fun reclaim(relativePath: String) {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { File(environment.pronunciationRoot(), relativePath).delete() }
        }
    }
}