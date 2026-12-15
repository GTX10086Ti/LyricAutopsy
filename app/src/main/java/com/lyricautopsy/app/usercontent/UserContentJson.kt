package com.lyricautopsy.app.usercontent

/**
 * A deliberately tiny JSON model/parser for the user-content export.
 *
 * The project has no JSON dependency and adding one for a single export format
 * would enlarge the app for one file; this codec supports exactly what the
 * versioned document needs (objects, arrays, strings, integers, booleans, null)
 * and rejects everything else loudly. It is pure Kotlin, so the format is unit
 * tested off-device. The same codec is reused for the Grammar Pack request
 * export (same module, so `internal` is enough).
 */
internal sealed interface JsonValue {
    data class Obj(val entries: Map<String, JsonValue>) : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Str(val value: String) : JsonValue
    data class Num(val value: Long) : JsonValue
    /**
     * Decimal literal, kept as written so a reader can accept only exact
     * canonical values. Plain [Json.parse] still rejects decimals; the opt-in
     * [Json.parseAllowingDecimals] is for formats that need them (practice
     * preference speeds such as 0.5×).
     */
    data class Dec(val literal: String) : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data object Null : JsonValue
}

/** Thrown for malformed JSON; callers turn it into a rejected import. */
internal class JsonException(message: String) : Exception(message)

/**
 * Hard ceiling on the size of a document this parser will look at. It matches
 * the import file limit (5 MB), so a file the picker accepts can never blow up
 * memory here, and a pathological file is rejected before any parsing work.
 */
internal const val MAX_JSON_CHARS = 5 * 1024 * 1024

/**
 * Hard ceiling on container nesting. The parser is recursive descent, so without
 * a limit a deeply nested file (`[[[[…`) would exhaust the stack instead of
 * being rejected; 64 is far below what the versioned format needs (3 levels).
 */
internal const val MAX_JSON_DEPTH = 64

internal fun JsonValue.Obj.stringOrNull(key: String): String? =
    (entries[key] as? JsonValue.Str)?.value

internal fun JsonValue.Obj.longOrNull(key: String): Long? = (entries[key] as? JsonValue.Num)?.value

internal fun JsonValue.Obj.boolOrNull(key: String): Boolean? =
    (entries[key] as? JsonValue.Bool)?.value

internal fun JsonValue.Obj.arrayOrNull(key: String): List<JsonValue>? =
    (entries[key] as? JsonValue.Arr)?.items

/**
 * Longest string a rejection message quotes in full before it is truncated.
 */
private const val MAX_DESCRIBED_STRING = 60

/**
 * Human-readable rendering of an unexpected JSON value, for a rejection reason.
 *
 * Shared by every reader that has to say "I expected X, got Y": strings are
 * quoted and truncated, so a runaway model answer cannot bloat an error message,
 * and the ellipsis makes clear the value was cut rather than genuinely ending
 * there. `null` means the field was missing entirely.
 */
internal fun JsonValue?.describeForError(): String {
    val node = this
    return when (node) {
        null -> "缺失"
        is JsonValue.Str -> {
            val text = node.value
            val shown = if (text.length > MAX_DESCRIBED_STRING) {
                text.take(MAX_DESCRIBED_STRING) + "…"
            } else {
                text
            }
            "\"$shown\""
        }
        is JsonValue.Num -> node.value.toString()
        is JsonValue.Dec -> node.literal
        is JsonValue.Bool -> node.value.toString()
        is JsonValue.Arr -> "数组"
        is JsonValue.Obj -> "对象"
        JsonValue.Null -> "null"
    }
}

internal object Json {
    fun parse(text: String): JsonValue = parse(text, allowDecimals = false)

    /** Decimal-aware parser for formats whose schema explicitly needs one. */
    fun parseAllowingDecimals(text: String): JsonValue = parse(text, allowDecimals = true)

    private fun parse(text: String, allowDecimals: Boolean): JsonValue {
        // Size and depth are checked before the recursive walk: a huge or deeply
        // nested file must be a rejection, never a StackOverflowError.
        if (text.length > MAX_JSON_CHARS) throw JsonException("文件过大")
        val parser = Parser(text, allowDecimals)
        val value = parser.parseValue(depth = 0)
        parser.skipWhitespace()
        if (!parser.atEnd()) throw JsonException("JSON 结尾存在多余内容")
        return value
    }

    fun write(value: JsonValue): String {
        val builder = StringBuilder()
        writeValue(builder, value)
        return builder.toString()
    }

    private fun writeValue(builder: StringBuilder, value: JsonValue) {
        when (value) {
            is JsonValue.Obj -> {
                builder.append('{')
                var first = true
                for ((key, child) in value.entries) {
                    if (!first) builder.append(',')
                    first = false
                    writeString(builder, key)
                    builder.append(':')
                    writeValue(builder, child)
                }
                builder.append('}')
            }
            is JsonValue.Arr -> {
                builder.append('[')
                value.items.forEachIndexed { index, child ->
                    if (index > 0) builder.append(',')
                    writeValue(builder, child)
                }
                builder.append(']')
            }
            is JsonValue.Str -> writeString(builder, value.value)
            is JsonValue.Num -> builder.append(value.value)
            is JsonValue.Dec -> builder.append(value.literal)
            is JsonValue.Bool -> builder.append(if (value.value) "true" else "false")
            JsonValue.Null -> builder.append("null")
        }
    }

    private fun writeString(builder: StringBuilder, value: String) {
        builder.append('"')
        for (character in value) {
            when (character) {
                '"' -> builder.append("\\\"")
                '\\' -> builder.append("\\\\")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                else -> if (character < ' ') {
                    builder.append("\\u")
                    builder.append(character.code.toString(16).padStart(4, '0'))
                } else {
                    builder.append(character)
                }
            }
        }
        builder.append('"')
    }

    private class Parser(private val text: String, private val allowDecimals: Boolean) {
        private var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        /** [depth] counts open containers; it is bounded by [MAX_JSON_DEPTH]. */
        fun parseValue(depth: Int): JsonValue {
            skipWhitespace()
            if (atEnd()) throw JsonException("JSON 内容为空")
            return when (val character = text[index]) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> JsonValue.Str(parseString())
                't' -> bool("true", true)
                'f' -> bool("false", false)
                'n' -> {
                    expect("null")
                    JsonValue.Null
                }
                else -> if (character == '-' || character.isDigit()) {
                    parseNumber()
                } else {
                    throw JsonException("非法字符 '$character'（位置 $index）")
                }
            }
        }

        private fun bool(literal: String, value: Boolean): JsonValue {
            expect(literal)
            return JsonValue.Bool(value)
        }

        private fun expect(literal: String) {
            if (!text.startsWith(literal, index)) {
                throw JsonException("期望 '$literal'（位置 $index）")
            }
            index += literal.length
        }

        private fun parseObject(parentDepth: Int): JsonValue.Obj {
            val depth = parentDepth + 1
            if (depth > MAX_JSON_DEPTH) throw JsonException("嵌套过深")
            index++ // '{'
            val entries = linkedMapOf<String, JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[index] == '}') {
                index++
                return JsonValue.Obj(entries)
            }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[index] != '"') throw JsonException("对象键必须是字符串")
                val key = parseString()
                skipWhitespace()
                if (atEnd() || text[index] != ':') throw JsonException("对象键后缺少 ':'")
                index++
                entries[key] = parseValue(depth)
                skipWhitespace()
                if (atEnd()) throw JsonException("对象未闭合")
                when (text[index]) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return JsonValue.Obj(entries)
                    }
                    else -> throw JsonException("对象成员之间缺少 ','（位置 $index）")
                }
            }
        }

        private fun parseArray(parentDepth: Int): JsonValue.Arr {
            val depth = parentDepth + 1
            if (depth > MAX_JSON_DEPTH) throw JsonException("嵌套过深")
            index++ // '['
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[index] == ']') {
                index++
                return JsonValue.Arr(items)
            }
            while (true) {
                items += parseValue(depth)
                skipWhitespace()
                if (atEnd()) throw JsonException("数组未闭合")
                when (text[index]) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return JsonValue.Arr(items)
                    }
                    else -> throw JsonException("数组元素之间缺少 ','（位置 $index）")
                }
            }
        }

        private fun parseString(): String {
            index++ // opening quote
            val builder = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("字符串未闭合")
                when (val character = text[index]) {
                    '"' -> {
                        index++
                        return builder.toString()
                    }
                    '\\' -> {
                        index++
                        if (atEnd()) throw JsonException("转义序列未完成")
                        when (val escaped = text[index]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                if (index + 4 >= text.length) {
                                    throw JsonException("\\u 转义缺少 4 位十六进制")
                                }
                                val hex = text.substring(index + 1, index + 5)
                                val code = hex.toIntOrNull(16)
                                    ?: throw JsonException("非法 \\u 转义 '$hex'")
                                builder.append(code.toChar())
                                index += 4
                            }
                            else -> throw JsonException("非法转义 '\\$escaped'")
                        }
                        index++
                    }
                    else -> {
                        builder.append(character)
                        index++
                    }
                }
            }
        }

        private fun parseNumber(): JsonValue {
            val start = index
            if (!atEnd() && text[index] == '-') index++
            while (!atEnd() && (text[index].isDigit() || text[index] == '.' ||
                    text[index] == 'e' || text[index] == 'E' ||
                    text[index] == '+' || text[index] == '-')
            ) {
                index++
            }
            val literal = text.substring(start, index)
            // Formats that do not declare a decimal field still reject one
            // instead of truncating it with toLong(). The settings codec opts
            // in and then validates the literal against its exact choices.
            if (literal.any { it == '.' || it == 'e' || it == 'E' }) {
                if (!allowDecimals) throw JsonException("不支持小数或指数：$literal")
                if (literal.toDoubleOrNull() == null) throw JsonException("非法数字 '$literal'")
                return JsonValue.Dec(literal)
            }
            val value = literal.toLongOrNull()
                ?: throw JsonException("非法数字 '$literal'")
            return JsonValue.Num(value)
        }
    }
}
