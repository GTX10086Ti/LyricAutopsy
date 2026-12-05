package com.lyricautopsy.app.trackbundle

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class TrackBundleModule {
    @Binds
    @Singleton
    abstract fun bindAudioMetadataReader(
        implementation: AndroidAudioMetadataReader,
    ): AudioMetadataReader

    @Binds
    @Singleton
    abstract fun bindTrackImporter(
        implementation: TrackBundleImporter,
    ): TrackImporter
}
