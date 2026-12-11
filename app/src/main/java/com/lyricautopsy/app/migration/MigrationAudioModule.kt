package com.lyricautopsy.app.migration

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * T16.7: the only binding added for audio packing.
 *
 * The packager depends on [MigrationAudioReader] so it can be unit tested with a
 * fake, while production resolves the Android implementation. No database
 * binding is added here — the DAO and its source live with the other migration
 * seams in `DatabaseModule`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MigrationAudioModule {
    @Binds
    @Singleton
    abstract fun bindMigrationAudioReader(
        implementation: AndroidMigrationAudioReader,
    ): MigrationAudioReader
}
