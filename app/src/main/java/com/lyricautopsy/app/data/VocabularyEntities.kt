package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "vocabulary_entries", primaryKeys = ["language", "normalizedForm"], indices = [Index(value = ["language", "searchKey"])])
data class VocabularyEntryEntity(val language: String, val normalizedForm: String, val displayForm: String, val searchKey: String)

@Entity(tableName = "vocabulary_senses", primaryKeys = ["language", "normalizedForm", "senseOrder"], foreignKeys = [ForeignKey(entity = VocabularyEntryEntity::class, parentColumns = ["language", "normalizedForm"], childColumns = ["language", "normalizedForm"], onDelete = ForeignKey.CASCADE)])
data class VocabularySenseEntity(val language: String, val normalizedForm: String, val senseOrder: Int, val partOfSpeech: String?, val meaning: String?, val ipa: String?, val reading: String?)

@Entity(tableName = "vocabulary_groups", primaryKeys = ["language", "groupKey"])
data class VocabularyGroupEntity(
    val language: String,
    val groupKey: String,
    val displayName: String,
    @ColumnInfo(defaultValue = "0") val selected: Boolean = false,
)

@Entity(tableName = "vocabulary_memberships", primaryKeys = ["language", "groupKey", "normalizedForm"], indices = [Index(value = ["language", "normalizedForm", "groupKey"])], foreignKeys = [ForeignKey(entity = VocabularyGroupEntity::class, parentColumns = ["language", "groupKey"], childColumns = ["language", "groupKey"], onDelete = ForeignKey.CASCADE)])
data class VocabularyMembershipEntity(val language: String, val groupKey: String, val normalizedForm: String)

@Entity(tableName = "vocabulary_language_state")
data class VocabularyLanguageStateEntity(
    @PrimaryKey val language: String,
    @ColumnInfo(defaultValue = "'ALL'") val scopeMode: String = "ALL",
    @ColumnInfo(defaultValue = "0") val dictionaryRevision: Long = 0,
)

@Entity(tableName = "lexeme_study_preferences", foreignKeys = [ForeignKey(entity = LexemeEntity::class, parentColumns = ["id"], childColumns = ["lexemeId"], onDelete = ForeignKey.CASCADE)])
data class LexemeStudyPreferenceEntity(@PrimaryKey val lexemeId: Long, val preference: String)

@Entity(tableName = "pending_lexeme_extractions", primaryKeys = ["versionUuid", "language"], foreignKeys = [ForeignKey(entity = LyricVersionEntity::class, parentColumns = ["versionUuid"], childColumns = ["versionUuid"], onDelete = ForeignKey.CASCADE)])
data class PendingLexemeExtractionEntity(val versionUuid: String, val language: String)

/**
 * Ticket 02: languages present among confirmed original lines that still owe a
 * first recognition pass for a newly created Lyric version.
 *
 * Only the line's own original `language` participates; optional paired
 * translations never create work. Distinct supported tags are deterministic so
 * a version schedules one pending row per language.
 */
fun pendingRecognitionLanguages(lines: List<LyricLineEntity>): List<String> =
    lines.asSequence()
        .mapNotNull { line -> SupportedLanguage.fromTag(line.language)?.tag }
        .distinct()
        .sorted()
        .toList()

/**
 * Ticket 06: flat read of one head's ordered imported senses for the lookup
 * fallback overlay. Never written by anything outside the dictionary importer.
 */
data class VocabularyImportedSenseRow(
    @ColumnInfo(name = "partOfSpeech") val partOfSpeech: String?,
    @ColumnInfo(name = "meaning") val meaning: String?,
    @ColumnInfo(name = "ipa") val ipa: String?,
    @ColumnInfo(name = "reading") val reading: String?,
)

data class VocabularyGroupSummary(
    val groupKey: String,
    val displayName: String,
    val selected: Boolean,
    val memberCount: Int,
)

@Dao
interface VocabularyDao {
    @Query(
        """
        SELECT g.groupKey, g.displayName, g.selected, COUNT(m.normalizedForm) AS memberCount
        FROM vocabulary_groups AS g
        LEFT JOIN vocabulary_memberships AS m
            ON m.language = g.language AND m.groupKey = g.groupKey
        WHERE g.language = :language
        GROUP BY g.groupKey
        ORDER BY g.groupKey
        """
    )
    fun observeGroups(language: String): Flow<List<VocabularyGroupSummary>>

    @Query("SELECT COUNT(*) FROM vocabulary_entries WHERE language = :language")
    fun observeEntryCount(language: String): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM vocabulary_language_state WHERE language = :language AND scopeMode = 'SELECTED')")
    fun observeSelectedScope(language: String): Flow<Boolean>

    @Query("SELECT COUNT(*) FROM vocabulary_groups WHERE language = :language")
    fun observeGroupCount(language: String): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGroup(group: VocabularyGroupEntity): Long
}
