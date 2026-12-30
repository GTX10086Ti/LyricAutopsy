package com.lyricautopsy.app.migration

import android.content.Context
import com.lyricautopsy.app.BuildConfig
import com.lyricautopsy.app.pronunciation.AndroidPronunciationPackEnvironment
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

/**
 * Names the export wall clock, i.e. `() -> Long` returning epoch milliseconds.
 *
 * Without a qualifier the binding would be keyed by a bare function type, which
 * any unrelated `() -> Long` could match. The qualifier makes "the instant the
 * package was exported" a named dependency, so a unit test can pin
 * `exportedAt` exactly.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MigrationExportClock

/**
 * T16.8 production wiring: the two pieces of provenance the package cannot
 * invent — the exporting build's version and the export instant.
 *
 * `BuildConfig` is generated from the `app` module's `versionName` /
 * `versionCode`, so the Manifest and the installed APK can never disagree. The
 * clock is a lambda for the same reason as the review wall clock: "when was
 * this backup written?" must be replaceable in tests.
 */
@Module
@InstallIn(SingletonComponent::class)
object MigrationExportModule {
    @Provides
    @Singleton
    fun provideMigrationAppIdentity(): MigrationAppIdentity = MigrationAppIdentity(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE.toLong(),
    )

    @Provides
    @Singleton
    @MigrationExportClock
    fun provideMigrationExportClock(): () -> Long = { System.currentTimeMillis() }

    /** Ticket 28: shared private pronunciation storage for export and restore. */
    @Provides
    @Singleton
    fun providePronunciationPackEnvironment(
        @ApplicationContext context: Context,
    ): PronunciationPackEnvironment = AndroidPronunciationPackEnvironment(context)

    /**
     * A private staging area for incomplete exports. The SAF document is only
     * opened after the whole package exists here and has been verified, so an
     * abandoned export never publishes a corrupt file.
     */
    @Provides
    @Singleton
    @MigrationExportTempDirectory
    fun provideMigrationExportTempDirectory(
        @ApplicationContext context: Context,
    ): File = File(context.cacheDir, "migration-export").apply { mkdirs() }
}

/**
 * The Compose layer sees only [MigrationExportUiController]; the concrete
 * controller owns the coroutine job and the file staging lifecycle.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MigrationExportBindings {
    @Binds
    @Singleton
    abstract fun bindMigrationExportController(
        implementation: MigrationExportController,
    ): MigrationExportUiController
}
