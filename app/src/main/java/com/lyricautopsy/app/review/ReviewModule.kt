package com.lyricautopsy.app.review

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlin.annotation.AnnotationRetention
import kotlin.annotation.Retention

/**
 * Names the review wall clock, i.e. `() -> Long` returning epoch milliseconds.
 *
 * Without a qualifier the binding is keyed by a bare function type, which any
 * unrelated `() -> Long` (an id generator, a retry backoff) would also match:
 * a new consumer could then be handed the wall clock by accident, or a second
 * provider would collide with it. The qualifier makes "the clock" a named type,
 * so `ReviewEventWriterImpl` asks for exactly this one and no other lambda.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ReviewWallClock

/**
 * Hilt wiring for the review scheduling seam (T11.7).
 *
 * [ReviewSchedulePolicy] is an interface so the algorithm can be swapped, which
 * means the placeholder implementation needs an explicit binding instead of
 * being constructed by its consumer. This is the only production policy binding:
 * replacing the algorithm = change this provider + give the new policy a new
 * version string. No screen, DAO, schema or runtime configuration chooses it.
 *
 * The wall clock is injected as a `@ReviewWallClock () -> Long` rather than read
 * from `System.currentTimeMillis()` inside the writer: "was this state written
 * at that instant?" must be replaceable in tests, and a lambda is the smallest
 * seam that allows it. There is exactly one such binding, so no per-consumer
 * clock can disagree with another.
 */
@Module
@InstallIn(SingletonComponent::class)
object ReviewModule {
    // 替换算法 = 换这个 provider + 新版本字符串；这里是唯一生产绑定点。
    @Provides
    @Singleton
    fun provideReviewSchedulePolicy(): ReviewSchedulePolicy = SimpleReviewSchedulePolicy()

    @Provides
    @Singleton
    @ReviewWallClock
    fun provideReviewWallClock(): () -> Long = { System.currentTimeMillis() }
}
