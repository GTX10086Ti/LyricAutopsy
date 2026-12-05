package com.lyricautopsy.app.testing

import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.baseline.BaselineContentProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

object FakeBaselineContentProvider : BaselineContentProvider {
    const val SONG_SUMMARY = "FAKE fixture for 学歌"
    const val REVIEW_SUMMARY = "FAKE fixture for 背词"

    override fun summary(destination: PrimaryDestination): String = when (destination) {
        PrimaryDestination.SongLearning -> SONG_SUMMARY
        PrimaryDestination.GlobalReview -> REVIEW_SUMMARY
    }
}

@InstallIn(SingletonComponent::class)
@Module
object FakeBaselineContentModule {
    @Provides
    @Singleton
    fun provideBaselineContentProvider(): BaselineContentProvider = FakeBaselineContentProvider
}
