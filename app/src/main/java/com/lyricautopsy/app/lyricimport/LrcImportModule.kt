package com.lyricautopsy.app.lyricimport

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class LrcImportModule {
    @Binds
    @Singleton
    abstract fun bindLrcImportEnvironment(
        implementation: AndroidLrcImportEnvironment,
    ): LrcImportEnvironment
}
