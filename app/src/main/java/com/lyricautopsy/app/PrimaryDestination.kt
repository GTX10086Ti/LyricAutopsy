package com.lyricautopsy.app

/**
 * The two top-level destinations of the application.
 * Language is an internal partition and never occupies a top-level slot.
 */
enum class PrimaryDestination(val label: String) {
    SongLearning("学歌"),
    GlobalReview("背词"),
}
