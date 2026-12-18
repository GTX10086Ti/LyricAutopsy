package com.lyricautopsy.app.vocabulary

/**
 * RFC 4180-style parser for the CSV/TSV vocabulary preview.
 *
 * Supports UTF-8 optional BOM (stripped before the first cell), quoted fields
 * containing the delimiter, doubled quotes (`""` -> `"`) and embedded line
 * breaks, LF/CRLF and trailing newlines. Each record keeps the 1-based
 * physical source line on which it started, so multiline fields and an optional
 * header never shift the row numbers a learner compares with the file.
 *
 * Blank physical lines are ignored; a line containing only delimiters is a
 * record with empty cells and is reported as a rejected row later. Pure
 * Kotlin: parsing never touches the database.
 */
object VocabularyFileParser {
    fun parse(
        text: String,
        delimiter: VocabularyImportDelimiter,
        hasHeaders: Boolean,
    ): VocabularyParseOutcome {
        val source = text.removePrefix("\uFEFF")
        val rawRecords = ArrayList<VocabularySourceRecord>()
        val separator = delimiter.delimiterChar
        var index = 0
        var line = 1
        val length = source.length
        while (index < length) {
            val startLine = line
            val cells = ArrayList<String>()
            var hasContent = false
            while (true) {
                val cell = StringBuilder()
                if (index < length && source[index] == '"') {
                    hasContent = true
                    index += 1
                    var closed = false
                    while (index < length) {
                        val character = source[index]
                        when {
                            character == '"' && index + 1 < length && source[index + 1] == '"' -> {
                                cell.append('"')
                                index += 2
                            }
                            character == '"' -> {
                                index += 1
                                closed = true
                            }
                            character == '\r' -> {
                                index += if (index + 1 < length && source[index + 1] == '\n') 2 else 1
                                cell.append('\n')
                                line += 1
                            }
                            character == '\n' -> {
                                index += 1
                                cell.append('\n')
                                line += 1
                            }
                            else -> {
                                cell.append(character)
                                index += 1
                            }
                        }
                        if (closed) break
                    }
                    if (!closed) {
                        return VocabularyParseOutcome.Failure("第 $startLine 行：引号未闭合")
                    }
                    if (index < length) {
                        val next = source[index]
                        if (next != separator && next != '\r' && next != '\n') {
                            return VocabularyParseOutcome.Failure(
                                "第 $startLine 行：引号字段闭合后存在多余字符",
                            )
                        }
                    }
                } else {
                    while (index < length) {
                        val character = source[index]
                        if (character == separator || character == '\r' || character == '\n') break
                        cell.append(character)
                        hasContent = true
                        index += 1
                    }
                }
                cells += cell.toString()
                if (index >= length) break
                val next = source[index]
                if (next == separator) {
                    hasContent = true
                    index += 1
                    if (index >= length) {
                        // A trailing delimiter still owns its final empty cell.
                        cells += ""
                        break
                    }
                    continue
                }
                // Newline ends the logical record; CRLF is one line break.
                if (next == '\r') {
                    index += if (index + 1 < length && source[index + 1] == '\n') 2 else 1
                } else {
                    index += 1
                }
                line += 1
                break
            }
            if (hasContent) {
                rawRecords += VocabularySourceRecord(
                    sourceRowNumber = startLine,
                    cells = cells,
                )
            }
        }

        if (rawRecords.isEmpty()) {
            return VocabularyParseOutcome.Success(
                VocabularyParsedFile(
                    delimiter = delimiter,
                    hasHeaders = hasHeaders,
                    header = null,
                    dataRecords = emptyList(),
                    columnCount = 0,
                ),
            )
        }
        val header = if (hasHeaders) rawRecords.first().cells.map { it.trim() } else null
        val dataRecords = if (hasHeaders) rawRecords.drop(1) else rawRecords
        val columnCount = maxOf(
            header?.size ?: 0,
            dataRecords.maxOfOrNull { it.cells.size } ?: 0,
        )
        return VocabularyParseOutcome.Success(
            VocabularyParsedFile(
                delimiter = delimiter,
                hasHeaders = hasHeaders,
                header = header,
                dataRecords = dataRecords,
                columnCount = columnCount,
            ),
        )
    }
}
