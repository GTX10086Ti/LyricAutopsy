package com.lyricautopsy.app.library

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Ticket 22: the app's single [WaveformRevisionStore].
 *
 * `TrackImportRepositoryImpl.relinkMedia` is the only writer that means "this
 * recording is different audio now"; the waveform repository reads the same
 * preferences file, so opening a relinked song after returning from the library
 * prepares the new bytes instead of reusing the old envelope. The file is the
 * app's private preferences — never a database table and never an export.
 *
 * Ticket 23: the peak cache lives in `cacheDir/practice-waveform`, outside
 * preferences, Room and every export, and is disposable by construction.
 */
@Module
@InstallIn(SingletonComponent::class)
object PracticeWaveformModule {

    @Provides
    @Singleton
    fun provideWaveformRevisionStore(
        @ApplicationContext context: Context,
    ): WaveformRevisionStore = sharedPreferencesWaveformRevisionStore(context)

    @Provides
    @Singleton
    fun provideWaveformEnvelopeStore(
        @ApplicationContext context: Context,
    ): WaveformEnvelopeStore = fileWaveformEnvelopeStore(context)
}
