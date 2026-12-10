package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Readers shared by every migration section codec.
 *
 * Each section is written with fixed key order and read field by field, so a
 * missing or mistyped field must fail loudly and name itself instead of
 * silently defaulting: a wrong value in a backup is worse than a rejection.
 * These helpers live here (not in the T09 user-content codec) so the two
 * contracts stay independent, while a later section codec can reuse the same
 * strictness instead of copy-pasting it again.
 *
 * The `nullable*` readers keep the existing semantics: a **present** `null` and
 * an **absent** key both read as `null`, because older documents may omit an
 * optional field entirely, while a wrong type is still an error.
 */

/** A required top-level array field, e.g. the whole `tracks` section. */
internal fun JsonValue.asArray(field: String): List<JsonValue> =
    (this as? JsonValue.Arr)?.items ?: throw JsonException("$field 段必须是 JSON 数组")

/** A required object element; [what] names it in the rejection reason. */
internal fun JsonValue.asObject(what: String): JsonValue.Obj =
    this as? JsonValue.Obj ?: throw JsonException("$what 必须是 JSON 对象")

internal fun JsonValue.Obj.string(key: String): String =
    (entries[key] as? JsonValue.Str)?.value
        ?: throw JsonException("字段 '$key' 必须是字符串")

internal fun JsonValue.Obj.long(key: String): Long =
    (entries[key] as? JsonValue.Num)?.value
        ?: throw JsonException("字段 '$key' 必须是整数")

/**
 * A required integer field that must also fit in an `Int`.
 *
 * A silent `toInt()` would wrap a value such as 5000000000 into a negative
 * number, turning a corrupted edit into plausible-looking data; the range is
 * therefore checked and reported with the offending field name.
 */
internal fun JsonValue.Obj.int(key: String): Int {
    val value = long(key)
    if (value < Int.MIN_VALUE.toLong() || value > Int.MAX_VALUE.toLong()) {
        throw JsonException("字段 '$key' 超出 Int 范围，收到 $value")
    }
    return value.toInt()
}

internal fun JsonValue.Obj.bool(key: String): Boolean =
    (entries[key] as? JsonValue.Bool)?.value
        ?: throw JsonException("字段 '$key' 必须是布尔值")

internal fun JsonValue.Obj.obj(key: String): JsonValue.Obj = (entries[key] as? JsonValue.Obj)
    ?: throw JsonException("字段 '$key' 必须是 JSON 对象")

internal fun JsonValue.Obj.array(key: String): List<JsonValue> = (entries[key] as? JsonValue.Arr)?.items
    ?: throw JsonException("字段 '$key' 必须是 JSON 数组")

internal fun JsonValue.Obj.nullableString(key: String): String? = when (val value = entries[key]) {
    null, JsonValue.Null -> null
    is JsonValue.Str -> value.value
    else -> throw JsonException("字段 '$key' 必须是字符串或 null")
}

internal fun JsonValue.Obj.nullableLong(key: String): Long? = when (val value = entries[key]) {
    null, JsonValue.Null -> null
    is JsonValue.Num -> value.value
    else -> throw JsonException("字段 '$key' 必须是整数或 null")
}

/**
 * Writers shared by every migration section codec.
 *
 * An optional field is written as an **explicit** `null` instead of being
 * omitted, so a reader never has to guess whether a key was dropped by a bug or
 * empty by design. Both helpers are `internal` to the migration package and
 * live here so no section codec carries its own copy of the same one-liner.
 */
internal fun String?.asJson(): JsonValue = this?.let { JsonValue.Str(it) } ?: JsonValue.Null

internal fun Long?.asJson(): JsonValue = this?.let { JsonValue.Num(it) } ?: JsonValue.Null
