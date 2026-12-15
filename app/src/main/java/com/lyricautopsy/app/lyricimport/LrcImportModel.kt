package com.lyricautopsy.app.lyricimport

/** Android-independent boundary for resolving and reading a selected LRC document. */
interface LrcImportEnvironment {
    fun resolveDisplayName(uriString: String): String
    fun readText(uriString: String): String
}

class LrcReadException(message: String) : RuntimeException(message)

sealed interface LrcLoadOutcome {
    data class Success(
        val fileName: String,
        val result: LrcParseResult,
        /** Exact decoded source retained by the review draft for retry and recreation. */
        val rawText: String = "",
    ) : LrcLoadOutcome

    data class Failure(
        val fileName: String?,
        val reason: String,
    ) : LrcLoadOutcome
}
