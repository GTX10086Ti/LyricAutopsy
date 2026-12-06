package com.lyricautopsy.app.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A seeding failure must stay observable instead of being silently swallowed. */
class LanguagePackRepositoryTest {
    @Test
    fun `seeding failure is returned and leaves an explicit empty state`() = runBlocking {
        val repository = LanguagePackRepositoryImpl(FailingLanguagePackDao())

        val result = repository.ensureSeeded()

        assertTrue(result.isFailure)
        assertEquals("模拟播种失败", result.exceptionOrNull()?.message)
        // Collecting still completes instead of crashing, and the empty list is
        // what the UI renders as the explicit "尚未初始化或状态读取失败" state.
        assertEquals(emptyList<LanguagePackEntity>(), repository.packs.first())
    }

    @Test
    fun `successful seeding reports success`() = runBlocking {
        val dao = InMemoryLanguagePackDao()
        val repository = LanguagePackRepositoryImpl(dao)

        assertTrue(repository.ensureSeeded().isSuccess)
        assertEquals(listOf("en", "ja"), repository.packs.first().map { it.language })
    }

    private class FailingLanguagePackDao : LanguagePackDao {
        override fun observePacks(): Flow<List<LanguagePackEntity>> = flowOf(emptyList())

        override suspend fun packs(): List<LanguagePackEntity> = emptyList()

        override suspend fun find(language: String): LanguagePackEntity? = null

        override suspend fun insertIfAbsent(packs: List<LanguagePackEntity>): List<Long> =
            throw IllegalStateException("模拟播种失败")
    }

    private class InMemoryLanguagePackDao : LanguagePackDao {
        private val rows = linkedMapOf<String, LanguagePackEntity>()

        override fun observePacks(): Flow<List<LanguagePackEntity>> = flow {
            emit(rows.values.sortedBy { it.language })
        }

        override suspend fun packs(): List<LanguagePackEntity> =
            rows.values.sortedBy { it.language }

        override suspend fun find(language: String): LanguagePackEntity? = rows[language]

        override suspend fun insertIfAbsent(packs: List<LanguagePackEntity>): List<Long> =
            packs.map { pack ->
                if (rows.containsKey(pack.language)) {
                    -1L
                } else {
                    rows[pack.language] = pack
                    rows.size.toLong()
                }
            }
    }
}
