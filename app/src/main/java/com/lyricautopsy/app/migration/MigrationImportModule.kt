package com.lyricautopsy.app.migration

import android.content.Context
import com.lyricautopsy.app.pronunciation.PronunciationPackEnvironment
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlin.annotation.AnnotationRetention
import kotlin.annotation.Retention

/** Private directory for audio copied out of a verified migration package. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MigrationImportAudioDirectory

@Module
@InstallIn(SingletonComponent::class)
object MigrationImportProviders {
    @Provides
    @Singleton
    @MigrationImportAudioDirectory
    fun provideMigrationImportAudioDirectory(@ApplicationContext context: Context): File =
        File(context.filesDir, "migration-import-audio").apply { mkdirs() }

    @Provides
    @Singleton
    fun provideMigrationImportAudioStore(
        @MigrationImportAudioDirectory directory: File,
    ): MigrationImportAudioStore = FileMigrationImportAudioStore(directory)

    /** Ticket 28: stages verified pronunciation media into private managed storage. */
    @Provides
    @Singleton
    fun provideMigrationPronunciationMediaImportStore(
        environment: PronunciationPackEnvironment,
    ): MigrationPronunciationMediaImportStore =
        FileMigrationPronunciationMediaImportStore(environment)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class MigrationImportBindings {
    @Binds
    @Singleton
    abstract fun bindMigrationImportService(
        implementation: DefaultMigrationImportService,
    ): MigrationImportService

    @Binds
    @Singleton
    abstract fun bindMigrationImportController(
        implementation: MigrationImportController,
    ): MigrationImportUiController
}
