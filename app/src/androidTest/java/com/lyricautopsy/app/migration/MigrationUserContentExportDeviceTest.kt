package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.HiddenGrammarPointEntity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.UserOverrideField
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T16.4 end-to-end against real Room: seed two lexemes with user content (one
 * carrying a note, tags, a meaning override and `hidden`, one carrying only a
 * tag), plus an untouched lexeme and a hidden grammar point. Export through the
 * read-only DAO seam and round-trip the section through T16.1's Manifest.
 *
 * Two things this test exists to prove: every kind of user content survives the
 * round trip attached to the right lexeme, and exporting writes nothing — the
 * source tables *and* the user tables are compared before and after. The hidden
 * grammar point must not appear in the section (it belongs to T16.6).
 */
@RunWith(AndroidJUnit4::class)
class MigrationUserContentExportDeviceTest {
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun userContentSurvivesTheMigrationPackageRoundTripWithoutTouchingSourceData() =
        runBlocking {
            seedLexemes()
            seedUserContent()
            seedHiddenGrammarPoint()

            val dao = database.migrationUserContentExportDao()
            val lexemeDao = database.lexemeDao()
            val userContentDao = database.userContentDao()
            val beforeLexemes = lexemeDao.lexemes()
            val beforeContents = userContentDao.contents()
            val beforeTags = userContentDao.tags()
            val beforeLexemeTags = userContentDao.lexemeTags()
            val beforeOverrides = userContentDao.overrides()
            val beforePoints = userContentDao.hiddenGrammarPoints()
            assertEquals(3, beforeLexemes.size)
            assertEquals(1, beforeContents.size)
            assertEquals(3, beforeTags.size)
            assertEquals(3, beforeLexemeTags.size)
            assertEquals(1, beforeOverrides.size)
            assertEquals(1, beforePoints.size)

            // The foreign keys hold on a healthy database: no user row is
            // missing its lexeme, so nothing would be dropped by the export.
            assertEquals(0, dao.orphanRowCount())

            val exported = RoomMigrationUserContentExportSource(dao).snapshot()

            // AC3 — only lexemes that actually carry user content become rows;
            // the untouched lexeme is not padded with an empty one.
            assertEquals(
                listOf(ANNOTATED_UUID, TAGGED_ONLY_UUID),
                exported.entries.map { it.externalUuid },
            )

            val sections = MigrationUserContentExport.sectionsOf(exported)
            val summary = MigrationDataSummary.fromSections(sections)!!
            assertEquals(2, summary.userContent)
            assertEquals(0, summary.lexemes)

            val packageValue = MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = 1_700_000_100_000L,
                    appVersionName = "1.0",
                    appVersionCode = 1L,
                    checksums = MigrationChecksums.compute(sections),
                    dataSummary = summary,
                    mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                ),
                sections = sections,
            )
            val text = when (val result = MigrationManifestCodec.encode(packageValue)) {
                is MigrationPackageEncode.Valid -> result.text
                is MigrationPackageEncode.Rejected -> throw AssertionError(result.reason)
            }
            val decodedPackage = when (val result = MigrationManifestCodec.decode(text)) {
                is MigrationPackageDecode.Valid -> result.migrationPackage
                is MigrationPackageDecode.Rejected -> throw AssertionError(result.reason)
            }
            assertTrue(
                MigrationChecksums.verify(
                    decodedPackage.sections,
                    decodedPackage.manifest.checksums,
                ).isEmpty(),
            )

            // AC4 — the section decodes back into an equal snapshot.
            val restored = MigrationUserContentExport.decodeSnapshot(
                decodedPackage.sections,
            )
            assertEquals(exported, restored)

            // AC2 — the override keeps the field it corrects, attached to the
            // right lexeme, and never carries the dictionary's own meaning.
            val annotated = restored.entries.single { it.externalUuid == ANNOTATED_UUID }
            val override = annotated.overrides.single()
            assertEquals(UserOverrideField.MEANING.storageKey, override.field)
            assertEquals("自己改的释义", override.value)
            assertEquals(1_700_000_020_000L, override.updatedAt)
            assertEquals(
                mapOf(
                    ANNOTATED_UUID to
                        mapOf(UserOverrideField.MEANING.storageKey to "自己改的释义"),
                ),
                MigrationUserContentExport.overridesByLexeme(restored.entries),
            )

            // AC3 — note, familiarity, hidden and tags are preserved verbatim.
            assertEquals(NOTE, annotated.note)
            assertEquals(Familiarity.LEARNING.storageKey, annotated.familiarity)
            assertTrue(annotated.hidden)
            assertEquals(listOf("grammar", "jlpt-n5"), annotated.tags)
            assertEquals(1_700_000_020_000L, annotated.updatedAt)

            // A lexeme that only carries a tag: a row, but no invented content.
            val taggedOnly = restored.entries.single { it.externalUuid == TAGGED_ONLY_UUID }
            assertEquals(listOf("japanese"), taggedOnly.tags)
            assertNull(taggedOnly.note)
            assertEquals(Familiarity.UNKNOWN.storageKey, taggedOnly.familiarity)
            assertFalse(taggedOnly.hidden)
            assertTrue(taggedOnly.overrides.isEmpty())
            assertNull(taggedOnly.updatedAt)

            // AC1 — no source field, local id or hidden grammar point leaks into
            // the user-content section. The last two belong to T16.6.
            val sectionText = decodedPackage.sections
                .getValue(MigrationSections.USER_CONTENT)
            listOf(
                "baseMeaning", "partOfSpeech", "contextualMeaning",
                "lexemeId", "tagId", "overrideId",
                "hiddenGrammarPoints", "pointKey", "lineKey", TRACK_UUID,
            ).forEach { forbidden ->
                assertFalse("userContent 段泄漏了 $forbidden", sectionText.contains(forbidden))
            }

            // The export path is read-only: both layers are unchanged.
            assertEquals(beforeLexemes, lexemeDao.lexemes())
            assertEquals(beforeContents, userContentDao.contents())
            assertEquals(beforeTags, userContentDao.tags())
            assertEquals(beforeLexemeTags, userContentDao.lexemeTags())
            assertEquals(beforeOverrides, userContentDao.overrides())
            assertEquals(beforePoints, userContentDao.hiddenGrammarPoints())

            // The override did not mutate the dictionary layer it replaces.
            assertEquals(
                "日本清酒",
                lexemeDao.lexemes().single { it.externalUuid == ANNOTATED_UUID }.baseMeaning,
            )
        }

    /**
     * A damaged database can hold user rows whose lexeme is gone. The export's
     * `JOIN lexemes` would drop them without a trace, so the source must refuse
     * instead of writing a backup that silently lost the learner's note, tag or
     * correction: dropping one is worse than not exporting at all.
     */
    @Test
    fun anOrphanUserRowRefusesTheExportInsteadOfBeingDropped() = runBlocking {
        seedLexemes()
        seedUserContent()
        val dao = database.migrationUserContentExportDao()
        assertEquals(0, dao.orphanRowCount())

        insertOrphanUserRows()

        // All three sub-counts fire: content, tag link and override.
        assertEquals(3, dao.orphanRowCount())

        val rejection = try {
            RoomMigrationUserContentExportSource(dao).snapshot()
            null
        } catch (failure: MigrationUserContentExportRejection) {
            failure
        }
        assertTrue("孤儿行必须拒绝导出，不能静默丢弃", rejection != null)
        val reason = rejection!!.message.orEmpty()
        assertTrue("拒绝理由必须说明有多少行找不到词条：$reason", reason.contains("3 条"))
        assertTrue(
            "拒绝理由必须点名三类用户数据：$reason",
            reason.contains("用户内容") && reason.contains("标签") && reason.contains("覆盖层"),
        )
    }

    /**
     * The schema's foreign keys cascade, so no DAO can produce an orphan row;
     * for this one connection the constraint is lifted to reproduce exactly the
     * damaged-database state the export guard exists for.
     */
    private fun insertOrphanUserRows() {
        val writable = database.openHelper.writableDatabase
        writable.execSQL("PRAGMA foreign_keys = OFF")
        val tagId = writable.query("SELECT tagId FROM tags ORDER BY tagId ASC LIMIT 1")
            .use { cursor ->
                if (!cursor.moveToFirst()) throw AssertionError("用例需要一个已存在的标签")
                cursor.getLong(0)
            }
        writable.execSQL(
            "INSERT INTO user_lexeme_content (lexemeId, note, familiarity, hidden, updatedAt) " +
                "VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(ORPHAN_LEXEME_ID, "孤儿笔记", Familiarity.UNKNOWN.storageKey, 0, 1_700_000_090_000L),
        )
        writable.execSQL(
            "INSERT INTO lexeme_tags (lexemeId, tagId) VALUES (?, ?)",
            arrayOf<Any>(ORPHAN_LEXEME_ID, tagId),
        )
        writable.execSQL(
            "INSERT INTO user_overrides (lexemeId, field, value, updatedAt) VALUES (?, ?, ?, ?)",
            arrayOf<Any>(
                ORPHAN_LEXEME_ID,
                UserOverrideField.MEANING.storageKey,
                "孤儿释义",
                1_700_000_090_000L,
            ),
        )
    }

    private suspend fun seedLexemes() {
        val lexemeDao = database.lexemeDao()
        lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = ANNOTATED_UUID,
                language = "en",
                normalizedForm = "sake",
                displayForm = "sake",
                partOfSpeech = "noun",
                ipa = "/ˈsɑːkeɪ/",
                reading = null,
                baseMeaning = "日本清酒",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
            ),
        )
        lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = TAGGED_ONLY_UUID,
                language = "ja",
                normalizedForm = "酒",
                displayForm = "酒",
                partOfSpeech = "名詞",
                ipa = null,
                reading = "さけ",
                baseMeaning = "清酒",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_500L,
            ),
        )
        // Never touched by the learner: it must not produce a userContent row.
        lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = UNTOUCHED_UUID,
                language = "en",
                normalizedForm = "sip",
                displayForm = "sip",
                partOfSpeech = "verb",
                ipa = "/sɪp/",
                reading = null,
                baseMeaning = "小口地喝",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_001_000L,
            ),
        )
    }

    private suspend fun seedUserContent() {
        val userContentDao = database.userContentDao()
        val annotatedId = database.lexemeDao().findByExternalUuid(ANNOTATED_UUID)!!.lexemeId
        val taggedOnlyId = database.lexemeDao().findByExternalUuid(TAGGED_ONLY_UUID)!!.lexemeId

        userContentDao.writeContent(annotatedId, 1_700_000_020_000L) { existing ->
            existing.copy(
                note = NOTE,
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = true,
            )
        }
        userContentDao.attachTag(annotatedId, "jlpt-n5", 1_700_000_020_000L)
        userContentDao.attachTag(annotatedId, "grammar", 1_700_000_020_000L)
        userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = annotatedId,
                field = UserOverrideField.MEANING.storageKey,
                value = "自己改的释义",
                updatedAt = 1_700_000_020_000L,
            ),
        )
        // A second lexeme with a tag and nothing else.
        userContentDao.attachTag(taggedOnlyId, "japanese", 1_700_000_025_000L)
    }

    private suspend fun seedHiddenGrammarPoint() {
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = TRACK_UUID,
                lineKey = "en|I took a sip of sake|1",
                pointKey = "present-perfect",
                createdAt = 1_700_000_030_000L,
                versionUuid = TRACK_UUID,
            ),
        )
    }

    private companion object {
        const val ANNOTATED_UUID = "lexeme-en-sake"
        const val TAGGED_ONLY_UUID = "lexeme-ja-sake"
        const val UNTOUCHED_UUID = "lexeme-en-sip"
        const val TRACK_UUID = "track-stable-uuid"
        const val NOTE = "复习时注意清酒"

        /** A lexeme id no row uses: the parent a damaged database points at. */
        const val ORPHAN_LEXEME_ID = 999_999L
    }
}
