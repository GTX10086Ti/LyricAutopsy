package com.lyricautopsy.app.audioimport

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AudioImportModule {
    @Binds
    @Singleton
    abstract fun bindAudioImportEnvironment(
        implementation: AndroidAudioImportEnvironment,
    ): AudioImportEnvironment
}
