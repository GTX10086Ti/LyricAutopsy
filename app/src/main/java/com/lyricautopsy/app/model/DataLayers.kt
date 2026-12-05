package com.lyricautopsy.app.model

/** Structural placeholders for the source/generated/user-override data split. */
enum class DataLayer {
    SOURCE,
    GENERATED,
    USER_OVERRIDE,
}

/** Structural placeholders for independently persisted lyric timing layers. */
enum class TimingLayer {
    RAW_LYRICS,
    NORMALIZED_TIMING,
    WORD_TIMING,
    MANUAL_CORRECTION,
}
