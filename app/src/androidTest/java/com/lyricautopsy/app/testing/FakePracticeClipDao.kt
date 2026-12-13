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

    override suspend fun insert(clip: PracticeClipEntity): Long {
        val id = nextId++
        rows.value = rows.value + clip.copy(id = id)
        return id
    }

    override suspend fun renameById(clipId: Long, name: String) {
        rows.value = rows.value.map { clip ->
            if (clip.id == clipId) clip.copy(name = name) else clip
        }
    }

    override suspend fun deleteById(clipId: Long) {
        rows.value = rows.value.filterNot { it.id == clipId }
    }
}
