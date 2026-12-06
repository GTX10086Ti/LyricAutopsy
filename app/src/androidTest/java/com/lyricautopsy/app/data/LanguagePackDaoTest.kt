package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguagePackDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var dao: LanguagePackDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.languagePackDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun seedingInsertsEnglishAndJapaneseMissingPacksOnce() = runBlocking {
        val descriptors = LanguagePackCatalog.descriptors(1_700_000_000_000L)
        val firstInsert = dao.insertIfAbsent(descriptors)
        // Second seed must be ignored, not duplicated.
        val secondInsert = dao.insertIfAbsent(descriptors)

        assertEquals(2, firstInsert.count { it >= 0L })
        assertTrue(secondInsert.all { it == -1L })
        val packs = dao.packs()
        assertEquals(listOf("en", "ja"), packs.map { it.language })
        packs.forEach { pack ->
            assertEquals(
                LanguagePackInstallationState.MISSING.storageKey,
                pack.installationState,
            )
            assertFalse(pack.isInstalled)
            assertTrue(pack.version.isNotBlank())
            assertTrue(pack.license.isNotBlank())
            assertTrue(pack.sizeBytes > 0L)
            assertNotNull(pack.installation)
        }
    }

    @Test
    fun repositorySeedsPlaceholderDescriptorsOnFirstCollection() = runBlocking {
        val repository = LanguagePackRepositoryImpl(dao)

        val packs = repository.packs.first()

        assertEquals(2, packs.size)
        assertEquals(
            listOf(
                LanguagePackInstallationState.MISSING.storageKey,
                LanguagePackInstallationState.MISSING.storageKey,
            ),
            packs.map { it.installationState },
        )
        assertEquals(
            LanguagePackCatalog.ENGLISH_SIZE_BYTES,
            packs.first { it.language == "en" }.sizeBytes,
        )
        assertEquals(
            LanguagePackCatalog.JAPANESE_SIZE_BYTES,
            packs.first { it.language == "ja" }.sizeBytes,
        )
        // Repeated collection stays at two rows.
        assertEquals(2, repository.packs.first().size)
    }
}
