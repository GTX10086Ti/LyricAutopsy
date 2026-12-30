package com.lyricautopsy.app.data

import android.content.Context
import androidx.room.Room
import com.lyricautopsy.app.interop.AnkiCsvExportSource
import com.lyricautopsy.app.interop.RoomAnkiCsvExportSource
import com.lyricautopsy.app.lexicon.DefaultLibraryLexemeBackfill
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.LexemeExtractionService
import com.lyricautopsy.app.lexicon.LibraryLexemeBackfill
import com.lyricautopsy.app.library.LyricVersionManagementSource
import com.lyricautopsy.app.library.RoomLyricVersionManagementSource
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportRepositoryImpl
import com.lyricautopsy.app.migration.MigrationAudioExportSource
import com.lyricautopsy.app.migration.MigrationGrammarExportSource
import com.lyricautopsy.app.migration.MigrationLexemeExportSource
import com.lyricautopsy.app.migration.MigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.MigrationPendingPronunciationExportSource
import com.lyricautopsy.app.migration.MigrationPronunciationMediaExportSource
import com.lyricautopsy.app.migration.MigrationPronunciationTargetExportSource
import com.lyricautopsy.app.migration.MigrationReviewExportSource
import com.lyricautopsy.app.migration.MigrationTrackExportSource
import com.lyricautopsy.app.migration.MigrationUserContentExportSource
import com.lyricautopsy.app.migration.MigrationVocabularyExportSource
import com.lyricautopsy.app.migration.RoomMigrationAudioExportSource
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationPendingPronunciationExportSource
import com.lyricautopsy.app.migration.RoomMigrationPronunciationMediaExportSource
import com.lyricautopsy.app.migration.RoomMigrationPronunciationTargetExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.migration.RoomMigrationVocabularyExportSource
import com.lyricautopsy.app.review.ReviewEventWriter
import com.lyricautopsy.app.review.ReviewEventWriterImpl
import com.lyricautopsy.app.review.ReviewLexemeDataSource
import com.lyricautopsy.app.review.ReviewRepository
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.search.SearchDao
import com.lyricautopsy.app.search.SearchRepository
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Module
@InstallIn(SingletonComponent::class)
abstract class DatabaseModule {
    @Binds
    @Singleton
    abstract fun bindTrackLibraryDataSource(implementation: TrackDao): TrackLibraryDataSource

    @Binds
    @Singleton
    abstract fun bindLyricLineDataSource(implementation: TrackDao): LyricLineDataSource

    @Binds
    @Singleton
    abstract fun bindTrackMediaSourceDataSource(
        implementation: TrackDao,
    ): TrackMediaSourceDataSource

    @Binds
    @Singleton
    abstract fun bindTrackImportRepository(
        implementation: TrackImportRepositoryImpl,
    ): TrackImportRepository

    @Binds
    @Singleton
    abstract fun bindLanguagePackRepository(
        implementation: LanguagePackRepositoryImpl,
    ): LanguagePackRepository

    @Binds
    @Singleton
    abstract fun bindLexemeDataSource(implementation: LexemeDao): LexemeDataSource

    @Binds
    @Singleton
    abstract fun bindLexemeExtraction(
        implementation: LexemeExtractionService,
    ): LexemeExtraction

    @Binds
    @Singleton
    abstract fun bindLibraryLexemeBackfill(
        implementation: DefaultLibraryLexemeBackfill,
    ): LibraryLexemeBackfill

    @Binds
    @Singleton
    abstract fun bindReviewLexemeDataSource(
        implementation: LexemeDao,
    ): ReviewLexemeDataSource

    @Binds
    @Singleton
    abstract fun bindReviewRepository(
        implementation: ReviewRepositoryImpl,
    ): ReviewRepository

    @Binds
    @Singleton
    abstract fun bindUserContentRepository(
        implementation: UserContentRepositoryImpl,
    ): UserContentRepository

    @Binds
    @Singleton
    abstract fun bindReviewEventWriter(
        implementation: ReviewEventWriterImpl,
    ): ReviewEventWriter

    /** T18: read-only interop export; no new navigation or write path. */
    @Binds
    @Singleton
    abstract fun bindAnkiCsvExportSource(
        implementation: RoomAnkiCsvExportSource,
    ): AnkiCsvExportSource

    /** T16.2: read-only migration snapshot; the interface is what callers see. */
    @Binds
    @Singleton
    abstract fun bindMigrationTrackExportSource(
        implementation: RoomMigrationTrackExportSource,
    ): MigrationTrackExportSource

    /** T16.3: read-only lexeme/occurrence/pack snapshot, bound the same way. */
    @Binds
    @Singleton
    abstract fun bindMigrationLexemeExportSource(
        implementation: RoomMigrationLexemeExportSource,
    ): MigrationLexemeExportSource

    /** T16.4: read-only user-content/override snapshot; bound exactly like T16.2/T16.3. */
    @Binds
    @Singleton
    abstract fun bindMigrationUserContentExportSource(
        implementation: RoomMigrationUserContentExportSource,
    ): MigrationUserContentExportSource

    /** T16.5: read-only review state/history snapshot; bound exactly like T16.2–T16.4. */
    @Binds
    @Singleton
    abstract fun bindMigrationReviewExportSource(
        implementation: RoomMigrationReviewExportSource,
    ): MigrationReviewExportSource

    /** T16.6: read-only Grammar Pack snapshot; bound exactly like T16.2–T16.5. */
    @Binds
    @Singleton
    abstract fun bindMigrationGrammarExportSource(
        implementation: RoomMigrationGrammarExportSource,
    ): MigrationGrammarExportSource

    /** Ticket 16: read-only practice-clip snapshot for the v2 backup section. */
    @Binds
    @Singleton
    abstract fun bindMigrationPracticeClipExportSource(
        implementation: RoomMigrationPracticeClipExportSource,
    ): MigrationPracticeClipExportSource

    /** T16.7: read-only media-source list; the packager only sees this interface. */
    @Binds
    @Singleton
    abstract fun bindMigrationAudioExportSource(
        implementation: RoomMigrationAudioExportSource,
    ): MigrationAudioExportSource

    /** Ticket 21: read-only vocabulary snapshot for the v3 package sections. */
    @Binds
    @Singleton
    abstract fun bindMigrationVocabularyExportSource(
        implementation: RoomMigrationVocabularyExportSource,
    ): MigrationVocabularyExportSource

    /** Ticket 24: read-only flag/note snapshot for the v4 pronunciationTargets section. */
    @Binds
    @Singleton
    abstract fun bindMigrationPronunciationTargetExportSource(
        implementation: RoomMigrationPronunciationTargetExportSource,
    ): MigrationPronunciationTargetExportSource

    /** Ticket 26: read-only snapshot for the v4 pendingPronunciations section. */
    @Binds
    @Singleton
    abstract fun bindMigrationPendingPronunciationExportSource(
        implementation: RoomMigrationPendingPronunciationExportSource,
    ): MigrationPendingPronunciationExportSource

    /** Ticket 28: read-only snapshot for the v4 portable pronunciation media sections. */
    @Binds
    @Singleton
    abstract fun bindMigrationPronunciationMediaExportSource(
        implementation: RoomMigrationPronunciationMediaExportSource,
    ): MigrationPronunciationMediaExportSource

    @Binds
    @Singleton
    abstract fun bindSearchRepository(
        implementation: SearchRepositoryImpl,
    ): SearchRepository

    /** Ticket 18: read + rename source for 歌词管理 over the same Room database. */
    @Binds
    @Singleton
    abstract fun bindLyricVersionManagementSource(
        implementation: RoomLyricVersionManagementSource,
    ): LyricVersionManagementSource

    companion object {
        /**
         * Application-level scope for fire-and-forget work such as appending a
         * Review Event. A composition-scoped `rememberCoroutineScope` is
         * cancelled when the Activity is recreated (rotation), which would drop
         * a write after the session already advanced; this scope outlives the
         * composition so the judgement is still persisted.
         */
        @Provides
        @Singleton
        fun provideApplicationScope(): CoroutineScope =
            CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Provides
        @Singleton
        fun provideDatabase(
            @ApplicationContext context: Context,
        ): LyricAutopsyDatabase = Room.databaseBuilder(
            context,
            LyricAutopsyDatabase::class.java,
            "lyric-autopsy.db",
        ).addMigrations(
            LyricAutopsyMigrations.MIGRATION_1_2,
            LyricAutopsyMigrations.MIGRATION_2_3,
            LyricAutopsyMigrations.MIGRATION_3_4,
            LyricAutopsyMigrations.MIGRATION_4_5,
            LyricAutopsyMigrations.MIGRATION_5_6,
            LyricAutopsyMigrations.MIGRATION_6_7,
            LyricAutopsyMigrations.MIGRATION_7_8,
            LyricAutopsyMigrations.MIGRATION_8_9,
            LyricAutopsyMigrations.MIGRATION_9_10,
            LyricAutopsyMigrations.MIGRATION_10_11,
            LyricAutopsyMigrations.MIGRATION_11_12,
            LyricAutopsyMigrations.MIGRATION_12_13,
            LyricAutopsyMigrations.MIGRATION_13_14,
            LyricAutopsyMigrations.MIGRATION_14_15,
            LyricAutopsyMigrations.MIGRATION_15_16,
        ).build()

        @Provides
        @Singleton
        fun provideTrackDao(database: LyricAutopsyDatabase): TrackDao = database.trackDao()

        @Provides
        @Singleton
        fun provideLanguagePackDao(database: LyricAutopsyDatabase): LanguagePackDao =
            database.languagePackDao()

        @Provides
        @Singleton
        fun provideLexemeDao(database: LyricAutopsyDatabase): LexemeDao =
            database.lexemeDao()

        @Provides
        @Singleton
        fun providePronunciationPackDao(database: LyricAutopsyDatabase): PronunciationPackDao =
            database.pronunciationPackDao()

        @Provides
        @Singleton
        fun provideUserContentDao(database: LyricAutopsyDatabase): UserContentDao =
            database.userContentDao()

        @Provides
        @Singleton
        fun provideReviewEventDao(database: LyricAutopsyDatabase): ReviewEventDao =
            database.reviewEventDao()

        @Provides
        @Singleton
        fun provideReviewStateDao(database: LyricAutopsyDatabase): ReviewStateDao =
            database.reviewStateDao()

        @Provides
        @Singleton
        fun provideReviewRecordingDao(database: LyricAutopsyDatabase): ReviewRecordingDao =
            database.reviewRecordingDao()

        @Provides
        @Singleton
        fun provideSearchDao(database: LyricAutopsyDatabase): SearchDao = database.searchDao()

        @Provides
        @Singleton
        fun provideGrammarPackDao(database: LyricAutopsyDatabase): GrammarPackDao =
            database.grammarPackDao()

        @Provides
        @Singleton
        fun providePracticeClipDao(database: LyricAutopsyDatabase): PracticeClipDao =
            database.practiceClipDao()

        @Provides
        @Singleton
        fun provideLyricVersionDao(database: LyricAutopsyDatabase): LyricVersionDao =
            database.lyricVersionDao()

        @Provides
        @Singleton
        fun provideLyricVersionSourceDao(
            database: LyricAutopsyDatabase,
        ): LyricVersionSourceDao = database.lyricVersionSourceDao()

        @Provides
        @Singleton
        fun provideTrackLyricStateDao(
            database: LyricAutopsyDatabase,
        ): TrackLyricStateDao = database.trackLyricStateDao()

        @Provides
        @Singleton
        fun provideInteropExportDao(database: LyricAutopsyDatabase): InteropExportDao =
            database.interopExportDao()

        @Provides
        @Singleton
        fun provideMigrationTrackExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationTrackExportDao = database.migrationTrackExportDao()

        @Provides
        @Singleton
        fun provideMigrationLexemeExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationLexemeExportDao = database.migrationLexemeExportDao()

        @Provides
        @Singleton
        fun provideMigrationUserContentExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationUserContentExportDao = database.migrationUserContentExportDao()

        @Provides
        @Singleton
        fun provideMigrationReviewExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationReviewExportDao = database.migrationReviewExportDao()

        @Provides
        @Singleton
        fun provideMigrationGrammarExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationGrammarExportDao = database.migrationGrammarExportDao()

        @Provides
        @Singleton
        fun provideMigrationPracticeClipExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationPracticeClipExportDao = database.migrationPracticeClipExportDao()

        @Provides
        @Singleton
        fun provideMigrationAudioExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationAudioExportDao = database.migrationAudioExportDao()

        @Provides
        @Singleton
        fun provideMigrationVocabularyExportDao(
            database: LyricAutopsyDatabase,
        ): MigrationVocabularyExportDao = database.migrationVocabularyExportDao()

        /** T17: import gateway; writes only after an explicit confirmation. */
        @Provides
        @Singleton
        fun provideMigrationImportDao(
            database: LyricAutopsyDatabase,
        ): MigrationImportDao = database.migrationImportDao()
    }
}
