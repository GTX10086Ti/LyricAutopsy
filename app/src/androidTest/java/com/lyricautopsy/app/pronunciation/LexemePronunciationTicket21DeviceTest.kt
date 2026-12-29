package com.lyricautopsy.app.pronunciation

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 21: personal import, order, rename, share, replace and unlink on a real
 * Room database with managed files under a temp pronunciation root.
 */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket21DeviceTest {
    private lateinit var context: Context
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var root: File
    private lateinit var externalDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var repository: PersonalPronunciationRepository
    private var lexemeA = 0L
    private var lexemeB = 0L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        root = File(context.cacheDir, "ticket21-pron-${UUID.randomUUID()}").apply { mkdirs() }
        externalDir = File(context.cacheDir, "ticket21-ext-${UUID.randomUUID()}").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, root)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PersonalPronunciationRepository(
            database = database,
            dao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
            environment = environment,
            context = context,
        )
        runBlocking {
            lexemeA = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = UUID.randomUUID().toString(),
                    language = "ja",
                    normalizedForm = "声",
                    displayForm = "声",
                    partOfSpeech = "noun",
                    ipa = null,
                    reading = "こえ",
                    baseMeaning = "voice",
                    meaningSource = "DICTIONARY",
                    createdAt = 1L,
                ),
            )
            lexemeB = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = UUID.randomUUID().toString(),
                    language = "ja",
                    normalizedForm = "残る",
                    displayForm = "残る",
                    partOfSpeech = "verb",
                    ipa = null,
                    reading = "のこる",
                    baseMeaning = "remain",
                    meaningSource = "DICTIONARY",
                    createdAt = 1L,
                ),
            )
        }
    }

    @After
    fun tearDown() {
        database.close()
        root.deleteRecursively()
        externalDir.deleteRecursively()
    }

    private fun owner(id: Long, form: String, reading: String) = LexemePronunciationOwner(
        lexemeId = id,
        language = "ja",
        normalizedForm = form,
        reading = reading,
    )

    private fun fileUri(name: String, bytes: ByteArray): String {
        val file = File(externalDir, name)
        file.writeBytes(bytes)
        return Uri.fromFile(file).toString()
    }

    @Test
    fun importOneAndManyFilesPreservesSourceAndEncoding() = runBlocking {
        val sourceMp3 = File(externalDir, "learner-voice.mp3")
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        sourceMp3.writeBytes(mp3)
        val before = sourceMp3.readBytes()
        val single = repository.importFromUris(
            owner(lexemeA, "声", "こえ"),
            "声",
            listOf(fileUri("batch-a.mp3", mp3)),
        ) { uri -> Uri.parse(uri).lastPathSegment ?: "x" }
        assertEquals(1, single.accepted.size)
        val managed = File(root, database.pronunciationPackDao().recordingByUuid(single.accepted.single())!!.relativePath!!)
        assertTrue(managed.name.endsWith(".mp3"))
        assertTrue(java.util.Arrays.equals(before, sourceMp3.readBytes()))

        val wav = PronunciationPackFixtures.wavBytes()
        val batch = repository.importFromUris(
            owner(lexemeA, "声", "こえ"),
            "声",
            listOf(
                fileUri("batch-b.mp3", mp3),
                fileUri("batch-b.wav", wav),
                fileUri("batch-b.bad", byteArrayOf(1, 2, 3)),
            ),
        ) { uri -> Uri.parse(uri).lastPathSegment ?: "x" }
        assertEquals(2, batch.accepted.size)
        assertEquals(1, batch.rejected.size)
        val rows = repository.loadManagementState(owner(lexemeA, "声", "こえ"), "声", "こえ").attachments
        assertEquals(3, rows.size)
    }

    @Test
    fun emptyImportUriListWritesNothing() = runBlocking {
        val result = repository.importFromUris(owner(lexemeA, "声", "こえ"), "声", emptyList()) { "x" }
        assertTrue(result.accepted.isEmpty())
        assertTrue(result.rejected.isEmpty())
        assertTrue(repository.loadManagementState(owner(lexemeA, "声", "こえ"), "声", "こえ").attachments.isEmpty())
        assertFalse(File(root, "personal").exists())
    }

    @Test
    fun personalAttachmentWithDifferentReadingDoesNotChangeLexemeReading() = runBlocking {
        val uri = fileUri("literal.mp3", PronunciationPackFixtures.mp3Bytes())
        repository.importFromUris(
            owner(lexemeA, "声", "こえ"),
            "声",
            listOf(uri),
        ) { "のこって教学" }
        assertEquals("こえ", database.lexemeDao().lexemeById(lexemeA)?.reading)
        val recording = repository.loadManagementState(owner(lexemeA, "声", "こえ"), "声", "こえ").attachments.single()
        assertEquals("のこって教学", recording.displayLabel)
        assertEquals("こえ", recording.readingKey)
    }

    @Test
    fun shareReplaceAndUnlinkPreserveSharedBytes() = runBlocking {
        val bytes = PronunciationPackFixtures.mp3Bytes()
        val recordingUuid = UUID.randomUUID().toString()
        val relativePath = "personal/$recordingUuid.mp3"
        val managed = File(root, relativePath)
        managed.parentFile?.mkdirs()
        managed.writeBytes(bytes)
        val dao = database.pronunciationPackDao()
        dao.insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = recordingUuid,
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "声",
                    readingKey = "こえ",
                    label = "原始",
                    sourceOrder = 0,
                    contentSha256 = PronunciationPackFixtures.sha256(bytes),
                    byteSize = bytes.size.toLong(),
                    durationMs = 200L,
                    relativePath = relativePath,
                ),
            ),
        )
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            repository.shareExistingRecording(owner(lexemeA, "声", "こえ"), "声", recordingUuid, "A标签"),
        )
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            repository.shareExistingRecording(owner(lexemeB, "残る", "のこる"), "残る", recordingUuid, "B标签"),
        )
        val rowsA = repository.loadManagementState(owner(lexemeA, "声", "こえ"), "声", "こえ").attachments
        assertEquals("A标签", rowsA.single().displayLabel)
        val rowsB = repository.loadManagementState(owner(lexemeB, "残る", "のこる"), "残る", "のこる").attachments
        assertEquals("B标签", rowsB.single().displayLabel)
        assertEquals(2, dao.countLinksForRecording(recordingUuid))

        val replacementUri = fileUri("replace.wav", PronunciationPackFixtures.wavBytes())
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            repository.replaceAttachment(
                owner(lexemeA, "声", "こえ"),
                "声",
                recordingUuid,
                replacementUri,
            ) { "replace.wav" },
        )
        assertTrue(managed.isFile)
        val afterReplaceA = repository.loadManagementState(owner(lexemeA, "声", "こえ"), "声", "こえ").attachments.single()
        assertEquals("A标签", afterReplaceA.displayLabel)
        assertTrue(afterReplaceA.relativePath!!.endsWith(".wav"))
        val stillB = repository.loadManagementState(owner(lexemeB, "残る", "のこる"), "残る", "のこる").attachments.single()
        assertEquals("B标签", stillB.displayLabel)
        assertEquals(recordingUuid, stillB.recordingUuid)
        assertTrue(managed.isFile)

        val newUuid = afterReplaceA.recordingUuid
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            repository.unlink(owner(lexemeA, "声", "こえ"), newUuid),
        )
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            repository.unlink(owner(lexemeB, "残る", "のこる"), recordingUuid),
        )
        assertFalse(repository.loadManagementState(owner(lexemeA, "声", "こえ"), "声", "こえ").attachments.any())
        assertFalse(repository.loadManagementState(owner(lexemeB, "残る", "のこる"), "残る", "のこる").attachments.any())
        assertFalse(managed.exists())
    }

    @Test
    fun renameAndReorderPersist() = runBlocking {
        val uuid1 = seedPersonal(lexemeA, "声", "こえ", "first", 0)
        val uuid2 = seedPersonal(lexemeA, "声", "こえ", "second", 1)
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            repository.renameLabel(owner(lexemeA, "声", "こえ"), uuid2, "教学版"),
        )
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            repository.moveToPosition(owner(lexemeA, "声", "こえ"), uuid2, 0),
        )
        val rows = repository.loadManagementState(owner(lexemeA, "声", "こえ"), "声", "こえ").attachments
        assertEquals(listOf("教学版", "first"), rows.map { it.displayLabel })
        assertEquals(listOf(uuid2, uuid1), rows.map { it.recordingUuid })
        assertEquals(listOf(0, 1), rows.map { it.sortOrder })
    }

    @Test
    fun listShareableRecordingsExcludesAlreadyLinkedFile() = runBlocking {
        val uuid = seedPersonal(lexemeA, "声", "こえ", "shared-src", 0)
        val ownerA = owner(lexemeA, "声", "こえ")
        val ownerB = owner(lexemeB, "残る", "のこる")
        val candidatesForA = repository.listShareableRecordings(ownerA)
        assertTrue(candidatesForA.none { it.recordingUuid == uuid })
        val candidatesForB = repository.listShareableRecordings(ownerB)
        assertTrue(candidatesForB.any { it.recordingUuid == uuid })
        repository.shareExistingRecording(ownerB, "残る", uuid, "B侧")
        assertTrue(repository.listShareableRecordings(ownerB).none { it.recordingUuid == uuid })
    }

    private suspend fun seedPersonal(
        lexemeId: Long,
        form: String,
        reading: String,
        label: String,
        sortOrder: Int,
    ): String {
        val bytes = PronunciationPackFixtures.mp3Bytes()
        val recordingUuid = UUID.randomUUID().toString()
        val relativePath = "personal/$recordingUuid.mp3"
        File(root, relativePath).apply { parentFile?.mkdirs() }.writeBytes(bytes)
        val dao = database.pronunciationPackDao()
        dao.insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = recordingUuid,
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = form,
                    readingKey = reading,
                    label = label,
                    sourceOrder = 0,
                    contentSha256 = PronunciationPackFixtures.sha256(bytes),
                    byteSize = bytes.size.toLong(),
                    durationMs = 200L,
                    relativePath = relativePath,
                ),
            ),
        )
        repository.shareExistingRecording(
            owner(lexemeId, form, reading),
            form,
            recordingUuid,
            customLabel = label,
        )
        dao.updateLinkSortOrder(
            dao.targetIdForLexeme(lexemeId)!!,
            recordingUuid,
            sortOrder,
        )
        return recordingUuid
    }
}