package com.lyricautopsy.app.library

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.MAX_JSON_CHARS
import com.lyricautopsy.app.usercontent.boolOrNull
import com.lyricautopsy.app.usercontent.describeForError
import com.lyricautopsy.app.usercontent.longOrNull
import com.lyricautopsy.app.usercontent.stringOrNull
import java.io.InputStream
import java.math.BigDecimal

/** SAF `CreateDocument`/`OpenDocument` MIME for the local preferences file. */
internal const val PRACTICE_PREFERENCES_MIME_TYPE = "application/json"
private const val PRACTICE_PREFERENCES_VERSION = 1L
private val SETTINGS_FIELDS = setOf("layout", "drag", "fine", "speed", "count", "gap", "auto")
private val ENVELOPE_FIELDS = setOf("version", "settings")

/** Exact numeric values, so equivalent spellings such as `0.500` or `1.0` match. */
private val SPEED_VALUES: List<Pair<BigDecimal, Float>> = listOf(
    BigDecimal("0.5") to 0.5f,
    BigDecimal("0.75") to 0.75f,
    BigDecimal.ONE to 1f,
)

private fun decodeSpeed(node: JsonValue?): Float? {
    val literal = when (node) {
        is JsonValue.Num -> node.value.toString()
        is JsonValue.Dec -> node.literal
        else -> return null
    }
    val value = literal.toBigDecimalOrNull() ?: return null
    return SPEED_VALUES.firstOrNull { (choice, _) -> value.compareTo(choice) == 0 }?.second
}

/** A fully validated document, or a learner-facing reason to change nothing. */
internal sealed interface PracticePreferencesDecode {
    data class Valid(val preferences: PracticePreferences) : PracticePreferencesDecode
    data class Rejected(val reason: String) : PracticePreferencesDecode
}

/** Bounded UTF-8 read, identical to the other local JSON import paths. */
internal fun readPracticePreferencesText(stream: InputStream): String {
    val buffer = CharArray(8_192)
    val reader = stream.bufferedReader(Charsets.UTF_8)
    val text = StringBuilder()
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        if (text.length + count > MAX_JSON_CHARS) throw IllegalArgumentException("文件过大")
        text.append(buffer, 0, count)
    }
    return text.toString()
}

/** UTF-8 version 1 document containing settings and nothing else. */
internal fun encodePracticePreferences(preferences: PracticePreferences): String {
    val speed: JsonValue = when (preferences.speed) {
        0.5f -> JsonValue.Dec("0.5")
        0.75f -> JsonValue.Dec("0.75")
        else -> JsonValue.Num(1L)
    }
    return Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num(PRACTICE_PREFERENCES_VERSION),
                "settings" to JsonValue.Obj(
                    linkedMapOf(
                        "layout" to JsonValue.Str(encodePracticeLayout(preferences.layout)),
                        "drag" to JsonValue.Num(preferences.dragStepMs),
                        "fine" to JsonValue.Num(preferences.nudgeStepMs),
                        "speed" to speed,
                        "count" to JsonValue.Num(preferences.repeatCount.toLong()),
                        "gap" to JsonValue.Num(preferences.gapMs),
                        "auto" to JsonValue.Bool(preferences.autoAudition),
                    ),
                ),
            ),
        ),
    )
}

/**
 * Ticket 17: validate the entire document before returning anything applicable.
 * A version 1 storyboard export omits `layout`; that one field falls back to
 * [currentLayout]. Every other field is mandatory and must be one of the
 * specification's exact choices. No lyric, clip, recording or review content is
 * ever read from this file.
 */
internal fun decodePracticePreferences(
    text: String,
    currentLayout: PracticeLayout,
): PracticePreferencesDecode {
    val root = try {
        Json.parseAllowingDecimals(text)
    } catch (exception: JsonException) {
        return PracticePreferencesDecode.Rejected(
            "无法解析设置文件：${exception.message ?: "JSON 格式错误"}",
        )
    } catch (exception: IllegalArgumentException) {
        return PracticePreferencesDecode.Rejected(
            "无法解析设置文件：${exception.message ?: "文件内容无效"}",
        )
    }
    if (root !is JsonValue.Obj) {
        return PracticePreferencesDecode.Rejected(
            "设置文件顶层必须是 JSON 对象，收到 ${root.describeForError()}。",
        )
    }
    if (root.entries.containsKey("segments")) {
        return PracticePreferencesDecode.Rejected(
            "这是外部标注文件，不是设置文件；设置文件需要 version: 1 与 settings 对象。",
        )
    }
    val unexpectedEnvelope = root.entries.keys - ENVELOPE_FIELDS
    if (unexpectedEnvelope.isNotEmpty()) {
        return PracticePreferencesDecode.Rejected(
            "设置文件含未知字段 ${unexpectedEnvelope.sorted().joinToString("、")}；偏好文件只保存设置。",
        )
    }
    val version = root.entries["version"]
    if (version !is JsonValue.Num || version.value != PRACTICE_PREFERENCES_VERSION) {
        return PracticePreferencesDecode.Rejected(
            "不支持的设置版本：${version.describeForError()}，仅支持 version: 1。",
        )
    }
    val settings = root.entries["settings"]
    if (settings !is JsonValue.Obj) {
        return PracticePreferencesDecode.Rejected(
            "设置文件缺少 settings 对象，收到 ${settings.describeForError()}。",
        )
    }
    val unexpectedSettings = settings.entries.keys - SETTINGS_FIELDS
    if (unexpectedSettings.isNotEmpty()) {
        return PracticePreferencesDecode.Rejected(
            "settings 含未知字段 ${unexpectedSettings.sorted().joinToString("、")}；偏好文件不保存歌词或学习数据。",
        )
    }

    val issues = mutableListOf<String>()
    fun choiceLong(field: String, allowed: List<Number>): Long? {
        val node = settings.entries[field]
        val value = settings.longOrNull(field)
        return when {
            value == null -> {
                issues += "$field 必须是 ${allowed.joinToString("/")} 的整数，收到 ${node.describeForError()}。"
                null
            }
            value !in allowed.map { it.toLong() } -> {
                issues += "$field 不支持 $value，仅支持 ${allowed.joinToString("/")}。"
                null
            }
            else -> value
        }
    }

    val layout = settings.entries["layout"]?.let { node ->
        val key = settings.stringOrNull("layout")
        if (key == null) {
            issues += "layout 必须是 waveform/compact/words，收到 ${node.describeForError()}。"
            currentLayout
        } else {
            val decoded = decodePracticeLayout(key)
            if (decoded.storageKey != key) {
                issues += "layout 不支持 \"$key\"，仅支持 waveform/compact/words。"
                currentLayout
            } else {
                decoded
            }
        }
    } ?: currentLayout
    val drag = choiceLong("drag", PracticePreferences.DRAG_STEP_CHOICES)
    val fine = choiceLong("fine", PracticePreferences.NUDGE_STEP_CHOICES)
    val count = choiceLong("count", PracticePreferences.REPEAT_COUNT_CHOICES)
    val gap = choiceLong("gap", PracticePreferences.GAP_CHOICES)

    val speedNode = settings.entries["speed"]
    val speed = decodeSpeed(speedNode)
    if (speed == null) {
        issues += "speed 必须是 0.5/0.75/1 的数字，收到 ${speedNode.describeForError()}。"
    }
    val auto = settings.boolOrNull("auto")
    if (auto == null) {
        issues += "auto 必须是布尔值，收到 ${settings.entries["auto"].describeForError()}。"
    }

    if (issues.isNotEmpty()) {
        return PracticePreferencesDecode.Rejected("设置文件无效：" + issues.joinToString("；"))
    }
    return PracticePreferencesDecode.Valid(
        PracticePreferences(
            layout = layout,
            dragStepMs = drag!!,
            nudgeStepMs = fine!!,
            speed = speed!!,
            repeatCount = count!!.toInt(),
            gapMs = gap!!,
            autoAudition = auto!!,
        ),
    )
}

/** Cancellation and failed reads are distinct so the sheet can explain both. */
sealed interface PracticePreferencesFileRead {
    data object Cancelled : PracticePreferencesFileRead
    data class Unreadable(val reason: String) : PracticePreferencesFileRead
    data class Text(val json: String) : PracticePreferencesFileRead
}

/** Local document picker seam; null URI and unreadable stream never apply. */
fun interface PracticePreferencesDocumentSource {
    fun pick(onRead: (PracticePreferencesFileRead) -> Unit)
}

/** A null reason means the export succeeded; any other string explains failure. */
fun interface PracticePreferencesDocumentDestination {
    fun write(json: String, onResult: (String?) -> Unit)
}

data class PracticePreferencesTransfer(
    val source: PracticePreferencesDocumentSource,
    val destination: PracticePreferencesDocumentDestination,
)
