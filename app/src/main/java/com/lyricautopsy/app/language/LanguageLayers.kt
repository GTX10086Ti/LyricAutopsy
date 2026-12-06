package com.lyricautopsy.app.language

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Structural contract for the three independent language layers of a track.
 *
 * - [trackPrimary] is the song-level language the user confirmed during import
 *   (persisted on [com.lyricautopsy.app.data.TrackEntity.primaryLanguage]).
 * - [lineLanguage] is the language of one lyric line
 *   (persisted on [com.lyricautopsy.app.data.LyricLineEntity.language]).
 * - [occurrenceLanguage] is the language of one occurrence of a lexeme in a
 *   line. It is a third, independent layer that T06/T07 will persist on the
 *   occurrence entity.
 *
 * Rules that must never be broken:
 * - [occurrenceLanguage] comes only from the occurrence itself. It is never
 *   filled in from [lineLanguage] or [trackPrimary].
 * - [lineLanguage] is never derived from [trackPrimary], so a mixed song can
 *   store a Japanese primary language while individual lines are English.
 * - A null value is an explicit "not determined yet" state, not a signal to
 *   fall back to a coarser layer.
 *
 * The occurrence entity and its persistence land in T06/T07; this type only
 * fixes the contract so those tickets cannot collapse the layers by accident.
 */
data class LanguageLayers(
    val trackPrimary: SupportedLanguage?,
    val lineLanguage: SupportedLanguage?,
    val occurrenceLanguage: SupportedLanguage?,
)
