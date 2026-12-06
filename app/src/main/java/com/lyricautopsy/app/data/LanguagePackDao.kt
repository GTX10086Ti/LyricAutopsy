package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Read/seed boundary for language pack descriptors. */
@Dao
interface LanguagePackDao {
    @Query("SELECT * FROM language_packs ORDER BY language ASC")
    fun observePacks(): Flow<List<LanguagePackEntity>>

    @Query("SELECT * FROM language_packs ORDER BY language ASC")
    suspend fun packs(): List<LanguagePackEntity>

    @Query("SELECT * FROM language_packs WHERE language = :language LIMIT 1")
    suspend fun find(language: String): LanguagePackEntity?

    /**
     * Seeds the descriptor rows once. INSERT OR IGNORE keeps an existing row
     * (and any later real installation state) untouched.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(packs: List<LanguagePackEntity>): List<Long>
}
