package com.lyricautopsy.app.migration

import com.lyricautopsy.app.BuildConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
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
}
