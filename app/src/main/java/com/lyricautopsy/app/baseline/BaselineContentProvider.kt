package com.lyricautopsy.app.baseline

import com.lyricautopsy.app.PrimaryDestination

/**
 * Injection seam for destination content. Tests replace this binding with fake
 * data instead of starting any production service.
 */
interface BaselineContentProvider {
    fun summary(destination: PrimaryDestination): String
}
