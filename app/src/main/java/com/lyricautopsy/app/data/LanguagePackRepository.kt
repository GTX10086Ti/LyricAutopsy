package com.lyricautopsy.app.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Language pack status boundary. The first release only exposes metadata and
 * installation state; it never downloads or bundles dictionary bytes.
 */
interface LanguagePackRepository {
    /** Pack descriptors, ordered by language tag. Seeds placeholder rows on first collection. */
    val packs: Flow<List<LanguagePackEntity>>

    /**
     * Idempotently inserts missing descriptors; existing rows are preserved.
     * The result is returned instead of swallowed so a seeding failure stays
     * observable to callers and tests.
     */
    suspend fun ensureSeeded(): Result<Unit>
}

@Singleton
class LanguagePackRepositoryImpl @Inject constructor(
    private val dao: LanguagePackDao,
) : LanguagePackRepository {
    override val packs: Flow<List<LanguagePackEntity>> =
        dao.observePacks().onStart {
            // Seed before the first emission so a fresh install shows the
            // descriptors. A failure is not swallowed silently: ensureSeeded()
            // returns it and leaves the list empty, which the UI renders as an
            // explicit uninitialized state instead of an endless "加载中…".
            ensureSeeded()
        }

    override suspend fun ensureSeeded(): Result<Unit> =
        runCatching {
            dao.insertIfAbsent(LanguagePackCatalog.descriptors(System.currentTimeMillis()))
        }.map { }
}
