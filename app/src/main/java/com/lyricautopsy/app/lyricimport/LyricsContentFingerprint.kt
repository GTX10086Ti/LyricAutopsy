package com.lyricautopsy.app.lyricimport

import com.lyricautopsy.app.common.Sha256
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue

/** One playback-order row fed into the `lyrics-v1` content digest (database §4). */
data class LyricsDigestRow(
    val startTimeMs: Long,
    val explicitEndTimeMs: Long? = null,
    val normalizedOriginal: String,
    val translationText: String? = null,
    val originalInlineTimingMs: List<Long> = emptyList(),
    val reliableSpans: List<LrcReliableSpan> = emptyList(),
)

/**
 * The version identity digest from database §4, kept distinct from the Song's
 * [com.lyricautopsy.app.trackbundle.TrackBundleFingerprint].
 *
 * The payload is the compact JSON array
 * `["lyrics-v1", normalizedSource, [[startMs, explicitEndOrNull, normalizedOriginal,
 * translationOrNull, inlineTimes, [[startOffset, endOffset, timeMs], ...]], ...]]`
 * written with the repository's compact JSON writer and hashed with lowercase
 * SHA-256 over its UTF-8 bytes. Filenames, URIs, labels, import time, generated
 * IDs, derived ends, audio duration and the rule name are intentionally absent.
 */
object LyricsContentFingerprint {
    const val VERSION: String = "lyrics-v1"

    /** Published reference digest from database §4. */
    const val PUBLISHED_VECTOR_SHA256: String =
        "99dd8f0b7d576c2e105615ada5a79ca5121808b3d0b0539e72bb33a01d8d885d"

    /** One leading BOM removed and CRLF/CR converted to LF, nothing else. */
    fun normalizeSource(sourceText: String): String = sourceText
        .removePrefix("\uFEFF")
        .replace("\r\n", "\n")
        .replace('\r', '\n')

    fun compactJson(sourceText: String, rows: List<LyricsDigestRow>): String {
        val payload = JsonValue.Arr(
            listOf(
                JsonValue.Str(VERSION),
                JsonValue.Str(normalizeSource(sourceText)),
                JsonValue.Arr(
                    rows.map { row ->
                        JsonValue.Arr(
                            listOf(
                                JsonValue.Num(row.startTimeMs),
                                row.explicitEndTimeMs?.let { JsonValue.Num(it) } ?: JsonValue.Null,
                                JsonValue.Str(row.normalizedOriginal),
                                row.translationText?.let { JsonValue.Str(it) } ?: JsonValue.Null,
                                JsonValue.Arr(row.originalInlineTimingMs.map { JsonValue.Num(it) }),
                                JsonValue.Arr(
                                    row.reliableSpans.map { span ->
                                        JsonValue.Arr(
                                            listOf(
                                                JsonValue.Num(span.utf16Start.toLong()),
                                                JsonValue.Num(span.utf16End.toLong()),
                                                JsonValue.Num(span.timeMs),
                                            ),
                                        )
                                    },
                                ),
                            ),
                        )
                    },
                ),
            ),
        )
        return Json.write(payload)
    }

    fun calculate(sourceText: String, rows: List<LyricsDigestRow>): String =
        Sha256.hex(compactJson(sourceText, rows).toByteArray(Charsets.UTF_8))
}
