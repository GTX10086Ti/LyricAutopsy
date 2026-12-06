package com.lyricautopsy.app.usercontent

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Largest user-content file this release will read. An export is plaintext JSON
 * of notes, tags, hidden flags and corrections — a few kilobytes in practice —
 * so 5 MB is generous. The limit is what keeps a restore from allocating an
 * arbitrary amount of memory just because the learner picked a huge file.
 */
const val MAX_USER_CONTENT_BYTES = 5 * 1024 * 1024

/** Outcome of a size-capped read; [TooLarge] means nothing was handed to the parser. */
sealed interface UserContentFileRead {
    data class Read(val text: String) : UserContentFileRead

    /** [limitBytes] is reported so the message can state the real cap. */
    data class TooLarge(val limitBytes: Int) : UserContentFileRead
}

/**
 * Reads at most [maxBytes] from [stream] as UTF-8.
 *
 * The stream is read in chunks and the total is accumulated, so the size is
 * enforced while reading instead of trusting `available()` (which reports only
 * what is buffered without blocking and is therefore useless as a file size).
 * Passing the cap aborts immediately and allocates nothing further.
 */
internal fun readUserContentText(
    stream: InputStream,
    maxBytes: Int = MAX_USER_CONTENT_BYTES,
): UserContentFileRead {
    val buffer = ByteArray(8 * 1024)
    val collected = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return UserContentFileRead.TooLarge(maxBytes)
        collected.write(buffer, 0, read)
    }
    return UserContentFileRead.Read(collected.toString(Charsets.UTF_8.name()))
}
