package com.lyricautopsy.app.playback

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Wires the single playback coordinator. Everything is provided instead of
 * bound because the coordinator takes a factory, not an injectable subclass.
 */
@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {
    @Provides
    @Singleton
    fun providePlaybackEngineFactory(
        @ApplicationContext context: Context,
    ): PlaybackEngineFactory = Media3PlaybackEngineFactory(context)

    @Provides
    @Singleton
    fun providePlaybackController(
        engineFactory: PlaybackEngineFactory,
    ): PlaybackController = DefaultPlaybackCoordinator(
        engineFactory = engineFactory,
        gapScheduler = HandlerPracticeGapScheduler(),
    )
}
