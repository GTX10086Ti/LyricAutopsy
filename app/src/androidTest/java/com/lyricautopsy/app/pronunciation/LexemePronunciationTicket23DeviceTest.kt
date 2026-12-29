package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 23 on real Room, real managed audio files and the shared resolver:
 * unlabelled peer readings, explicit confirmation isolation, star suspension
 * with fallback order, silent recovery and dictionary-only target scoping.
 */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket23DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private var dbName: String? = null
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var environment: AndroidPronunciationPackEnvironment

    @Before
    fun setUp() {
        val token = System.nanoTime().toString()
        rootDir = File(context.filesDir, "ticket23-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket23-work-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        dbName?.let { context.deleteDatabase(it) }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
    }

    @Test
    fun unlabelledOffPagePeerReadingsConfirmOnlyChosenTargetAndPersistReopen() = runBlocking {
        dbName = "ticket23-peer-${System.nanoTime()}"
        database.close()
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName!!)
            .allowMainThreadQueries()
            .build()
        val aId = insertLexeme("uuid-a", "明日", "あす", defaultFlag = 1)
        val bId = insertLexeme("uuid-b", "明日", "あした", defaultFlag = null)
        insertPack(PACK_ONE, "日语基础包", enabled = true, priority = 0)
        insertRecording(PACK_ONE, "rec-asu", "明日", "あす", "明日 あす 标准", order = 0)
        insertRecording(PACK_ONE, "rec-unlabelled", "明日", null, "明日 女声原样标签", order = 1)
        seedReviewState(aId)
        seedReviewState(bId)

        var source = source()
        var prefs = preferences()
        val ownerA = owner(aId, "あす")
        val ownerB = owner(bId, "あした")
        assertEquals(listOf("rec-asu"), source.candidates(ownerA).map { it.recordingUuid })
        assertTrue(source.candidates(ownerB).isEmpty())
        assertEquals(
            listOf("rec-unlabelled"),
            source.ambiguousPackRecordings(ownerA).map { it.recordingUuid },
        )
        assertEquals("明日 女声原样标签", source.ambiguousPackRecordings(ownerA).single().label)
        assertEquals(
            listOf("rec-unlabelled"),
            source.ambiguousPackRecordings(ownerB).map { it.recordingUuid },
        )
        assertNull(database.pronunciationPackDao().targetIdForLexeme(aId))

        // Star the labelled voice first: confirmation must not steal that star.
        assertTrue(prefs.setPreferred(ownerA, "rec-asu") is PreferenceMutationResult.Updated)
        assertTrue(prefs.confirmPackRecording(ownerA, "rec-unlabelled", "明日") is PreferenceMutationResult.Updated)

        val dao = database.pronunciationPackDao()
        val targetA = requireNotNull(dao.targetIdForLexeme(aId))
        val confirmed = requireNotNull(dao.linkForTarget(targetA, "rec-unlabelled"))
        assertEquals(RoomLexemePronunciationPreferences.KIND_CONFIRMED, confirmed.kind)
        assertNull(confirmed.preferred)
        assertEquals("rec-asu", prefs.preferredRecordingUuid(ownerA))
        assertEquals(0, dao.countOrphanAutoStars(targetA))
        assertNull(dao.targetIdForLexeme(bId))
        assertEquals(
            listOf("rec-asu", "rec-unlabelled"),
            source.candidates(ownerA).map { it.recordingUuid },
        )
        assertTrue(source.candidates(ownerA).none { it.recordingUuid == "rec-unlabelled" && it.preferred })
        assertTrue(source.ambiguousPackRecordings(ownerA).isEmpty())
        assertTrue(source.candidates(ownerB).isEmpty())

        reopenPersistent()
        source = source()
        prefs = preferences()
        assertEquals(
            listOf("rec-asu", "rec-unlabelled"),
            source.candidates(ownerA).map { it.recordingUuid },
        )
        assertEquals(1, source.candidates(ownerA).count { it.recordingUuid == "rec-unlabelled" })
        assertTrue(source.candidates(ownerB).isEmpty())

        // Two readings still compete: B's own candidates remain unconfirmed.
        assertEquals(1, database.reviewStateDao().stateFor(aId)?.reviewCount)
        assertEquals(1, database.reviewStateDao().stateFor(bId)?.reviewCount)
        assertEquals(1, requireNotNull(database.lexemeDao().lexemeById(aId)).recognitionDefault)
        assertNull(requireNotNull(database.lexemeDao().lexemeById(bId)).recognitionDefault)

        // Peer reading changes to あす: now unlabelled is also automatic and deduped for A.
        val bLexeme = requireNotNull(database.lexemeDao().lexemeById(bId))
        database.lexemeDao().refreshLexemeDictionaryFields(
            bId, bLexeme.displayForm, bLexeme.partOfSpeech, bLexeme.ipa, "あす",
            bLexeme.baseMeaning, bLexeme.meaningSource,
        )
        assertEquals(1, source.candidates(ownerA).count { it.recordingUuid == "rec-unlabelled" })
        assertEquals(listOf("rec-asu", "rec-unlabelled"), source.candidates(ownerB).map { it.recordingUuid })
        assertNull(dao.targetIdForLexeme(bId))
    }

    @Test
    fun unlabelledKnownReadingCasesInRealDatabase() = runBlocking {
        // Case 1: one reading; two peers sharing it also automatic.
        val oneA = insertLexeme("uuid-ichi-a", "一", "いち", defaultFlag = 1)
        insertPack(PACK_ONE, "基础", enabled = true, priority = 0)
        insertRecording(PACK_ONE, "rec-ichi", "一", null, "一无标签", order = 0)
        assertEquals(listOf("rec-ichi"), source().candidates(owner(oneA, "いち")).map { it.recordingUuid })
        val oneB = insertLexeme("uuid-ichi-b", "一", " いち ", defaultFlag = null)
        assertEquals(listOf("rec-ichi"), source().candidates(owner(oneB, "いち")).map { it.recordingUuid })
        assertTrue(source().ambiguousPackRecordings(owner(oneA, "いち")).isEmpty())

        // Case 2: competing off-page reading -> pending; peer edit removes conflict -> automatic.
        val twoA = insertLexeme("uuid-ni-a", "二", "に", defaultFlag = 1)
        val twoB = insertLexeme("uuid-ni-b", "二", "じ", defaultFlag = null)
        insertRecording(PACK_ONE, "rec-ni", "二", null, "二无标签", order = 0)
        assertTrue(source().candidates(owner(twoA, "に")).isEmpty())
        assertEquals(listOf("rec-ni"), source().ambiguousPackRecordings(owner(twoA, "に")).map { it.recordingUuid })
        val bRow = requireNotNull(database.lexemeDao().lexemeById(twoB))
        database.lexemeDao().refreshLexemeDictionaryFields(
            twoB, bRow.displayForm, bRow.partOfSpeech, bRow.ipa, "に",
            bRow.baseMeaning, bRow.meaningSource,
        )
        // Same (stale) owner instances are re-evaluated on every call.
        assertEquals(listOf("rec-ni"), source().candidates(owner(twoA, "に")).map { it.recordingUuid })
        assertTrue(source().ambiguousPackRecordings(owner(twoA, "に")).isEmpty())

        // Case 3: no established reading on entry -> pending until reading edit; stale owner ignored.
        val threeA = insertLexeme("uuid-san", "三", null, defaultFlag = 1)
        insertRecording(PACK_ONE, "rec-san", "三", null, "三无标签", order = 0)
        assertTrue(source().candidates(owner(threeA, null)).isEmpty())
        assertEquals(listOf("rec-san"), source().ambiguousPackRecordings(owner(threeA, null)).map { it.recordingUuid })
        val sanRow = requireNotNull(database.lexemeDao().lexemeById(threeA))
        database.lexemeDao().refreshLexemeDictionaryFields(
            threeA, sanRow.displayForm, sanRow.partOfSpeech, sanRow.ipa, "さん",
            sanRow.baseMeaning, sanRow.meaningSource,
        )
        assertEquals(listOf("rec-san"), source().candidates(owner(threeA, null)).map { it.recordingUuid })

        // Case 4 (Check 35): no matching headword entry yet -> retained, no target created;
        // creating a matching entry with a reading makes it automatic later.
        insertRecording(PACK_ONE, "rec-yon", "四", null, "四无标签", order = 0)
        assertTrue(database.lexemeDao().lexemesForHeadword("ja", "四").isEmpty())
        assertNotNull(database.pronunciationPackDao().recordingByUuid("rec-yon"))
        assertEquals(0, database.pronunciationPackDao().targetCount())
        val fourId = insertLexeme("uuid-yon", "四", "よん", defaultFlag = 1)
        assertEquals(listOf("rec-yon"), source().candidates(owner(fourId, "よん")).map { it.recordingUuid })
    }

    @Test
    fun check27CompetingPackReadingStopsHeadwordOnlyMatchAndCheck10PersonalAlternative() = runBlocking {
        val noReadingId = insertLexeme("uuid-noread", "残る", null, defaultFlag = 1)
        insertPack(PACK_ONE, "日语基础包", enabled = true, priority = 0)
        insertPack(PACK_TWO, "日语补充包", enabled = true, priority = 1)
        insertPack(PACK_THREE, "日语竞争包", enabled = false, priority = 2)
        insertRecording(PACK_ONE, "rec-nokoru-1", "残る", "のこる", "女声", order = 0)
        insertRecording(PACK_TWO, "rec-nokoru-2", "残る", "のこる", "慢速示范", order = 0)
        insertRecording(PACK_THREE, "rec-nokoro", "残る", "のころ", "竞争读音", order = 0)
        val owner = owner(noReadingId, null)

        assertEquals(
            listOf("rec-nokoru-1", "rec-nokoru-2"),
            source().candidates(owner).map { it.recordingUuid },
        )
        assertTrue(
            PronunciationPackRepository(database, environment)
                .setPackEnabled(PACK_THREE, true) is PackManagementOutcome.Updated,
        )
        // Check 27: competing enabled pack reading stops automatic headword-only matching.
        assertTrue(source().candidates(owner).isEmpty())

        // Check 10: pack あした excluded for 明日 read あす; explicit personal あした starred plays.
        val asuId = insertLexeme("uuid-asu", "明日", "あす", defaultFlag = 1)
        insertRecording(PACK_ONE, "rec-ashita", "明日", "あした", "あした标准音", order = 1)
        val asuOwner = owner(asuId, "あす")
        assertTrue(source().candidates(asuOwner).isEmpty())
        val targetId = database.pronunciationPackDao().targetIdForOwner(asuOwner)
            ?: database.pronunciationPackDao().ensureTargetForOwner(asuOwner, "明日")
        insertPersonalFile("personal-ashita", "あした", "あした个人录音")
        database.pronunciationPackDao().insertLink(
            PronunciationLinkEntity(
                targetId = targetId,
                recordingUuid = "personal-ashita",
                kind = RoomLexemePronunciationPreferences.KIND_PERSONAL,
                customLabel = null,
                sortOrder = 0,
                preferred = null,
            ),
        )
        assertTrue(preferences().setPreferred(asuOwner, "personal-ashita") is PreferenceMutationResult.Updated)
        val pronunciation = pronunciation()
        val result = pronunciation.play(asuOwner)
        assertTrue(result is PronunciationPlayResult.Played)
        assertEquals("personal-ashita", (result as PronunciationPlayResult.Played).recordingUuid)
        assertEquals("あす", database.lexemeDao().lexemeById(asuId)?.reading)
    }

    @Test
    fun starredPackSuspensionFallbackSilentRecoveryAndNewStarWin() = runBlocking {
        val dbNameLocal = "ticket23-star-${System.nanoTime()}"
        dbName = dbNameLocal
        database.close()
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbNameLocal)
            .allowMainThreadQueries()
            .build()

        val id = insertLexeme("uuid-nokoru", "残る", "のこる", defaultFlag = 1)
        insertPack(PACK_ONE, "日语基础包", enabled = true, priority = 0)
        insertPack(PACK_TWO, "日语补充包", enabled = true, priority = 1)
        insertRecording(PACK_ONE, "rec-star-pack", "残る", "のこる", "基础女声", order = 0)
        insertRecording(PACK_TWO, "rec-second-pack", "残る", "のこる", "补充女声", order = 0)
        insertPersonalFile("rec-p1", "のこる", "个人一")
        insertPersonalFile("rec-p2", "のこる", "个人二")
        val owner = owner(id, "のこる")
        val dao = database.pronunciationPackDao()
        val targetId = dao.ensureTargetForOwner(owner, "残る")
        dao.insertLink(personalLink(targetId, "rec-p1", 0))
        dao.insertLink(personalLink(targetId, "rec-p2", 1))

        var prefs = preferences()
        var source = source()
        assertTrue(prefs.setPreferred(owner, "rec-star-pack") is PreferenceMutationResult.Updated)
        assertEquals(
            listOf("rec-star-pack", "rec-p1", "rec-p2", "rec-second-pack"),
            source.candidates(owner).map { it.recordingUuid },
        )
        val packRepo = PronunciationPackRepository(database, environment)
        assertTrue(packRepo.setPackEnabled(PACK_ONE, false) is PackManagementOutcome.Updated)
        // Fallback: learner-ordered personal files, then next pack. Star not replaced.
        assertEquals(
            listOf("rec-p1", "rec-p2", "rec-second-pack"),
            source.candidates(owner).map { it.recordingUuid },
        )
        assertTrue(source.candidates(owner).none { it.preferred })
        assertTrue(source.choices(owner).none { it.preferred })
        assertEquals("rec-star-pack", prefs.preferredRecordingUuid(owner))
        assertEquals(0, dao.countOrphanAutoStars(targetId))

        // A tap plays the fallback without writing a star or autoplaying on re-enable.
        val player = RecordingPlayer()
        val pronunciation = DefaultLexemePronunciation(source, player)
        val playResult = pronunciation.play(owner)
        assertEquals("rec-p1", (playResult as PronunciationPlayResult.Played).recordingUuid)
        assertEquals("rec-star-pack", prefs.preferredRecordingUuid(owner))
        assertNull(dao.linkForTarget(targetId, "rec-p1")?.preferred)

        // Fallback all the way down to 暂无发音 (personal removed + second pack disabled).
        dao.deleteLink(targetId, "rec-p1")
        dao.deleteLink(targetId, "rec-p2")
        assertTrue(packRepo.setPackEnabled(PACK_TWO, false) is PackManagementOutcome.Updated)
        assertTrue(source.candidates(owner).isEmpty())
        assertTrue(source.choices(owner).isEmpty())
        val noneResult = pronunciation.play(owner)
        assertEquals(PronunciationPlayResult.None, noneResult)
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)

        // Re-enable with NO intervening change: original star restored silently.
        assertTrue(packRepo.setPackEnabled(PACK_ONE, true) is PackManagementOutcome.Updated)
        assertEquals("rec-star-pack", source.candidates(owner).firstOrNull()?.recordingUuid)
        assertTrue(source.candidates(owner).first().preferred)
        assertTrue(player.played.size == 1) // only the earlier explicit tap sounded
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)

        // Disable again and choose a NEW pack star while suspended: new star wins on return.
        assertTrue(packRepo.setPackEnabled(PACK_ONE, false) is PackManagementOutcome.Updated)
        assertTrue(prefs.setPreferred(owner, "rec-second-pack") is PreferenceMutationResult.Updated)
        assertTrue(packRepo.setPackEnabled(PACK_TWO, true) is PackManagementOutcome.Updated)
        assertEquals(listOf("rec-second-pack"), source.candidates(owner).map { it.recordingUuid })
        assertTrue(source.candidates(owner).first().preferred)
        assertTrue(packRepo.setPackEnabled(PACK_ONE, true) is PackManagementOutcome.Updated)
        assertEquals(
            listOf("rec-second-pack", "rec-star-pack"),
            source.candidates(owner).map { it.recordingUuid },
        )
        assertFalse(source.candidates(owner).first { it.recordingUuid == "rec-star-pack" }.preferred)
        assertNull(dao.linkForTarget(targetId, "rec-star-pack"))
        assertEquals(0, dao.countOrphanAutoStars(targetId))

        // Reopen DB: new star persists, then unstar restores normal order and old star not revived.
        reopenPersistent()
        val reopenedDao = database.pronunciationPackDao()
        prefs = preferences()
        source = source()
        assertEquals("rec-second-pack", prefs.preferredRecordingUuid(owner))
        assertEquals("rec-second-pack", source.candidates(owner).first().recordingUuid)
        assertTrue(prefs.clearPreferred(owner, "rec-second-pack") is PreferenceMutationResult.Updated)
        assertNull(prefs.preferredRecordingUuid(owner))
        assertTrue(source.candidates(owner).none { it.preferred })
        assertEquals(0, reopenedDao.countOrphanAutoStars(targetId))
    }

    @Test
    fun newPersonalStarWhilePackSuspendedSurvivesPackReturn() = runBlocking {
        val id = insertLexeme("uuid-personal-star", "残る", "のこる", defaultFlag = 1)
        insertPack(PACK_ONE, "日语基础包", enabled = true, priority = 0)
        insertRecording(PACK_ONE, "rec-pack-star", "残る", "のこる", "包录音", order = 0)
        insertPersonalFile("rec-personal", "のこる", "个人录音")
        val owner = owner(id, "のこる")
        val dao = database.pronunciationPackDao()
        val targetId = dao.ensureTargetForOwner(owner, "残る")
        dao.insertLink(personalLink(targetId, "rec-personal", 0))
        val prefs = preferences()
        assertTrue(prefs.setPreferred(owner, "rec-pack-star") is PreferenceMutationResult.Updated)

        val packRepo = PronunciationPackRepository(database, environment)
        packRepo.setPackEnabled(PACK_ONE, false)
        assertEquals("rec-personal", source().candidates(owner).single().recordingUuid)
        assertTrue(prefs.setPreferred(owner, "rec-personal") is PreferenceMutationResult.Updated)
        packRepo.setPackEnabled(PACK_ONE, true)

        val candidates = source().candidates(owner)
        assertEquals(listOf("rec-personal", "rec-pack-star"), candidates.map { it.recordingUuid })
        assertTrue(candidates[0].preferred)
        assertFalse(candidates[1].preferred)
        assertEquals(0, dao.countOrphanAutoStars(targetId))
    }

    @Test
    fun dictionaryOnlyStarIsScopedToItsOwnTargetAndSurvivesReopen() = runBlocking {
        dbName = "ticket23-dict-${System.nanoTime()}"
        database.close()
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        insertPack(PACK_ONE, "日语基础包", enabled = true, priority = 0)
        insertRecording(PACK_ONE, "rec-dict-a", "beautiful", "/ˈbjuːtɪfəl/", "女声", order = 1)
        insertRecording(PACK_ONE, "rec-dict-b", "beautiful", "/ˈbjuːtɪfəl/", "男声", order = 0)
        val dictOwner = LexemePronunciationOwner(
            lexemeId = 0L,
            language = "en",
            normalizedForm = "BEAUTIFUL",
            reading = "/ˈbjuːtɪfəl/",
        )
        val prefs = preferences()
        assertTrue(prefs.setPreferred(dictOwner, "rec-dict-a") is PreferenceMutationResult.Updated)
        val dao = database.pronunciationPackDao()
        val targetId = dao.targetIdForOwner(dictOwner)
        assertNotNull(targetId)

        reopenPersistent()
        val reopenedPrefs = preferences()
        val candidates = source().candidates(dictOwner)
        assertEquals("rec-dict-a", candidates.first().recordingUuid)
        assertTrue(candidates.first().preferred)
        assertFalse(candidates.last().preferred)
        assertEquals("rec-dict-a", reopenedPrefs.preferredRecordingUuid(dictOwner))
    }


    @Test
    fun restarringSamePackStarTwiceKeepsStarWithoutOrphanOrLoss() = runBlocking {
        val id = insertLexeme("uuid-restar", "残る", "のこる", defaultFlag = 1)
        insertPack(PACK_ONE, "日语基础包", enabled = true, priority = 0)
        insertRecording(PACK_ONE, "rec-restar", "残る", "のこる", "女声", order = 0)
        val owner = owner(id, "のこる")
        val prefs = preferences()
        assertTrue(prefs.setPreferred(owner, "rec-restar") is PreferenceMutationResult.Updated)
        assertTrue(prefs.setPreferred(owner, "rec-restar") is PreferenceMutationResult.Updated)
        val targetId = requireNotNull(database.pronunciationPackDao().targetIdForLexeme(id))
        val link = database.pronunciationPackDao().linkForTarget(targetId, "rec-restar")
        assertNotNull(link)
        assertEquals(1, link?.preferred)
        assertEquals("rec-restar", prefs.preferredRecordingUuid(owner))
        assertEquals(0, database.pronunciationPackDao().countOrphanAutoStars(targetId))
        assertEquals("rec-restar", source().candidates(owner).first().recordingUuid)
        assertTrue(source().candidates(owner).first().preferred)
    }

    private fun source() = RoomLexemePronunciationSource(
        database.pronunciationPackDao(),
        environment,
        database.lexemeDao(),
    )

    private fun preferences() = RoomLexemePronunciationPreferences(
        database = database,
        pronunciationDao = database.pronunciationPackDao(),
        lexemeDao = database.lexemeDao(),
    )

    private fun pronunciation() = DefaultLexemePronunciation(
        source = source(),
        player = RecordingPlayer(),
    )

    private fun owner(id: Long, reading: String?) = LexemePronunciationOwner(
        lexemeId = id,
        language = "ja",
        normalizedForm = if (id > 0) {
            runBlocking { database.lexemeDao().lexemeById(id)?.normalizedForm } ?: reading.orEmpty()
        } else {
            ""
        },
        reading = reading,
    )

    private suspend fun insertLexeme(
        uuid: String,
        form: String,
        reading: String?,
        defaultFlag: Int?,
    ): Long {
        val normalized = if (form.all { it.code < 128 }) form.lowercase() else form
        return database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = uuid,
                language = if (form.all { it.code < 128 }) "en" else "ja",
                normalizedForm = normalized,
                displayForm = form,
                partOfSpeech = "名词",
                ipa = if (form.all { it.code < 128 }) reading else null,
                reading = reading,
                baseMeaning = "meaning $uuid",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
                recognitionDefault = defaultFlag,
            ),
        )
    }

    private suspend fun seedReviewState(lexemeId: Long) {
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "GOOD",
                dueAt = 1_700_000_100_000L,
                lastReviewedAt = 1_700_000_000_000L,
                reviewCount = 1,
                updatedAt = 1_700_000_000_000L,
            ),
        )
    }

    private suspend fun insertPack(uuid: String, name: String, enabled: Boolean, priority: Int) {
        database.pronunciationPackDao().insertPack(
            PronunciationPackEntity(
                packUuid = uuid,
                language = "ja",
                packageId = "pkg-$uuid",
                version = "1.0.0",
                displayName = name,
                enabled = enabled,
                priority = priority,
                generation = "gen-$uuid",
            ),
        )
    }

    private suspend fun insertRecording(
        packUuid: String,
        uuid: String,
        form: String,
        readingKey: String?,
        label: String,
        order: Int,
    ) {
        val relativePath = "packs/ja/gen-$packUuid/$uuid.wav"
        writeAudio(relativePath, (600 + order * 300).toInt())
        val language = if (form.all { it.code < 128 }) "en" else "ja"
        // Packs for English insert language 'en' rows.
        val pack = database.pronunciationPackDao().findPack(packUuid)
        if (pack != null && pack.language != language) {
            database.pronunciationPackDao().updatePack(pack.copy(language = language))
        }
        database.pronunciationPackDao().insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = uuid,
                    packUuid = packUuid,
                    sourceId = uuid,
                    normalizedForm = form.lowercase(),
                    readingKey = readingKey?.let { pronunciationReadingKey(it) },
                    label = label,
                    sourceOrder = order,
                    contentSha256 = "sha-$uuid",
                    byteSize = File(rootDir, relativePath).length(),
                    durationMs = (600 + order * 300).toLong(),
                    relativePath = relativePath,
                ),
            ),
        )
    }

    private fun insertPersonalFile(uuid: String, readingKey: String, label: String) {
        val relativePath = "personal/$uuid.wav"
        writeAudio(relativePath, 700)
        runBlocking {
            database.pronunciationPackDao().insertRecordings(
                listOf(
                    PronunciationRecordingEntity(
                        recordingUuid = uuid,
                        packUuid = null,
                        sourceId = null,
                        normalizedForm = "残る",
                        readingKey = pronunciationReadingKey(readingKey),
                        label = label,
                        sourceOrder = 0,
                        contentSha256 = "sha-$uuid",
                        byteSize = File(rootDir, relativePath).length(),
                        durationMs = 700L,
                        relativePath = relativePath,
                    ),
                ),
            )
        }
    }

    private fun personalLink(targetId: Long, uuid: String, order: Int) = PronunciationLinkEntity(
        targetId = targetId,
        recordingUuid = uuid,
        kind = RoomLexemePronunciationPreferences.KIND_PERSONAL,
        customLabel = null,
        sortOrder = order,
        preferred = null,
    )

    private fun writeAudio(relativePath: String, durationMs: Int) {
        val file = File(rootDir, relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(PronunciationPackFixtures.wavBytes(durationMs = durationMs))
    }

    private fun reopenPersistent() {
        val name = dbName ?: error("persistent db name not set")
        database.close()
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
    }

    private class RecordingPlayer : LexemePronunciationPlayer {
        val played = mutableListOf<File>()
        private var prepared: File? = null

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            prepared = file
            listener.onReady()
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            played += prepared ?: return false
            return true
        }

        override fun stop() {
            prepared = null
        }
    }

    private companion object {
        const val PACK_ONE = "pack-t23-one"
        const val PACK_TWO = "pack-t23-two"
        const val PACK_THREE = "pack-t23-three"
    }
}
