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
    fun seedingInsertsBothCorePacksOnce() = runBlocking {
        val descriptors = LanguagePackCatalog.descriptors(1_700_000_000_000L)
        val firstInsert = dao.insertIfAbsent(descriptors)
        // Second seed must be ignored, not duplicated.
        val secondInsert = dao.insertIfAbsent(descriptors)

        assertEquals(2, firstInsert.count { it >= 0L })
        assertTrue(secondInsert.all { it == -1L })
        val packs = dao.packs()
        assertEquals(listOf("en", "ja"), packs.map { it.language })
        packs.forEach { pack ->
            assertTrue(pack.version.isNotBlank())
            assertTrue(pack.license.isNotBlank())
            assertTrue(pack.sizeBytes > 0L)
            assertNotNull(pack.installation)
        }

        // The built-in English core pack is really installed...
        val english = packs.first { it.language == "en" }
        assertTrue(english.isInstalled)
        assertEquals(LanguagePackCatalog.ENGLISH_CORE_VERSION, english.version)
        assertEquals(LanguagePackCatalog.ENGLISH_CORE_LICENSE, english.license)
        assertEquals(LanguagePackCatalog.ENGLISH_CORE_SIZE_BYTES, english.sizeBytes)

        // ...and so is the Japanese one: T07 ships a real (if small) core pack.
        val japanese = packs.first { it.language == "ja" }
        assertTrue(japanese.isInstalled)
        assertEquals(LanguagePackCatalog.JAPANESE_CORE_VERSION, japanese.version)
        assertEquals(LanguagePackCatalog.JAPANESE_CORE_LICENSE, japanese.license)
        assertEquals(LanguagePackCatalog.JAPANESE_CORE_SIZE_BYTES, japanese.sizeBytes)
    }

    /**
     * AC4 does not depend on today's seeding: a descriptor whose pack ships no
     * assets still stores an explicit MISSING state that the UI can state.
     */
    @Test
    fun aPackWithoutAssetsKeepsAnExplicitMissingState() = runBlocking {
        dao.insertIfAbsent(
            listOf(
                LanguagePackEntity(
                    language = "ja",
                    version = LanguagePackCatalog.PLACEHOLDER_VERSION,
                    sizeBytes = 11_010_048L,
                    license = LanguagePackCatalog.PLACEHOLDER_LICENSE,
                    installationState = LanguagePackInstallationState.MISSING.storageKey,
                    updatedAt = 1_700_000_000_000L,
                ),
            ),
        )

        val japanese = dao.find("ja")!!

        assertFalse(japanese.isInstalled)
        assertEquals(LanguagePackInstallationState.MISSING.storageKey, japanese.installationState)
        assertEquals(LanguagePackCatalog.PLACEHOLDER_VERSION, japanese.version)
        // Re-seeding the installed catalog must not overwrite an existing row.
        dao.insertIfAbsent(LanguagePackCatalog.descriptors(1_700_000_100_000L))
        assertFalse(dao.find("ja")!!.isInstalled)
    }

    @Test
    fun repositorySeedsTwoInstalledCorePacksOnFirstCollection() = runBlocking {
        val repository = LanguagePackRepositoryImpl(dao)

        val packs = repository.packs.first()

        assertEquals(2, packs.size)
        assertEquals(
            listOf(
                LanguagePackInstallationState.INSTALLED.storageKey,
                LanguagePackInstallationState.INSTALLED.storageKey,
            ),
            packs.map { it.installationState },
        )
        assertEquals(
            LanguagePackCatalog.ENGLISH_CORE_SIZE_BYTES,
            packs.first { it.language == "en" }.sizeBytes,
        )
        assertEquals(
            LanguagePackCatalog.JAPANESE_CORE_SIZE_BYTES,
            packs.first { it.language == "ja" }.sizeBytes,
        )
        // Repeated collection stays at two rows.
        assertEquals(2, repository.packs.first().size)
    }
}
