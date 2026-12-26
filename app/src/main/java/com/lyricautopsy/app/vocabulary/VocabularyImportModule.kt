package com.lyricautopsy.app.vocabulary

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class VocabularyImportModule {
    @Binds
    @Singleton
    abstract fun bindVocabularyImportEnvironment(
        implementation: AndroidVocabularyImportEnvironment,
    ): VocabularyImportEnvironment
}
