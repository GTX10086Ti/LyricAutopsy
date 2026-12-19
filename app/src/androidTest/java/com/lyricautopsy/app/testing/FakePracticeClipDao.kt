package com.lyricautopsy.app.testing

import com.lyricautopsy.app.data.PracticeClipDao
import com.lyricautopsy.app.data.PracticeClipEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory [PracticeClipDao] for app-shell tests; no Room database needed. */
class FakePracticeClipDao : PracticeClipDao {
    private val rows = MutableStateFlow<List<PracticeClipEntity>>(emptyList())
    private var nextId = 1L

    /** Ticket 16 seam: the next batch write throws before touching any row. */
    var failNextWrite = false

    val all: List<PracticeClipEntity>
        get() = rows.value.sortedByDescending { it.createdAt }

    override fun observeTrackClips(trackId: Long): Flow<List<PracticeClipEntity>> =
        rows.map { all ->
            all.filter { it.trackId == trackId }.sortedWith(
                compareByDescending<PracticeClipEntity> { it.createdAt }.thenByDescending { it.id },
            )
        }

    override suspend fun countForLine(trackId: Long, lyricLineId: Long): Int =
        rows.value.count { it.trackId == trackId && it.lyricLineId == lyricLineId }

    override suspend fun clipsForTrack(trackId: Long): List<PracticeClipEntity> =
        all.filter { it.trackId == trackId }

    override suspend fun insert(clip: PracticeClipEntity): Long {
        val id = nextId++
        rows.value = rows.value + clip.copy(id = id)
        return id
    }

    /** One atomic batch: either every row lands or none does. */
    override suspend fun insertAll(clips: List<PracticeClipEntity>) {
        if (failNextWrite) {
            failNextWrite = false
            throw IllegalStateException("injected annotation write failure")
        }
        var id = nextId
        val incoming = clips.map { it.copy(id = id++) }
        nextId = id
        rows.value = rows.value + incoming
    }

    override suspend fun renameById(clipId: Long, name: String) {
        rows.value = rows.value.map { clip ->
            if (clip.id == clipId) clip.copy(name = name) else clip
        }
    }

    override suspend fun deleteById(clipId: Long) {
        rows.value = rows.value.filterNot { it.id == clipId }
    }

    override suspend fun detachOccurrence(occurrenceId: Long): Int {
        var detached = 0
        rows.value = rows.value.map { clip ->
            if (clip.occurrenceId == occurrenceId) {
                detached += 1
                clip.copy(occurrenceId = null)
            } else {
                clip
            }
        }
        return detached
    }
}
