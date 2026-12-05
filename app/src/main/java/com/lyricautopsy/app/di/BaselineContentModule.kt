package com.lyricautopsy.app.di

import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.baseline.LocalBaselineContentProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class BaselineContentModule {
    @Binds
    @Singleton
    abstract fun bindBaselineContentProvider(
        implementation: LocalBaselineContentProvider,
    ): BaselineContentProvider
}
