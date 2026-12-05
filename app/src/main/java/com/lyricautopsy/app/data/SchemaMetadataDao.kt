package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SchemaMetadataDao {
    @Query("SELECT * FROM schema_metadata ORDER BY `key`")
    fun observeAll(): Flow<List<SchemaMetadataEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SchemaMetadataEntity)
}
