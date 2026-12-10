package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.describeForError
import com.lyricautopsy.app.usercontent.longOrNull
import com.lyricautopsy.app.usercontent.stringOrNull

/**
 * Pure-Kotlin reader/writer for the versioned migration package.
 *
 * The writer refuses to produce an empty or self-inconsistent package; the
 * reader refuses anything it cannot fully understand. Unknown fields in the
 * JSON objects are ignored, but an unknown *section* is not: a section is data,
 * and silently dropping it would lose a learner's backup.
 */
object MigrationManifestCodec {
    /** Serialises a complete package with a fixed key order, or rejects it. */
    fun encode(packageToEncode: MigrationPackage): MigrationPackageEncode {
        val manifest = packageToEncode.manifest
        if (manifest.format != MIGRATION_PACKAGE_FORMAT) {
            return MigrationPackageEncode.Rejected(
                "不是 LyricAutopsy 迁移包：format 为 ${manifest.format}，" +
                    "期望 \"$MIGRATION_PACKAGE_FORMAT\"",
            )
        }
        if (manifest.schemaVersion != MIGRATION_PACKAGE_SCHEMA_VERSION) {
            return MigrationPackageEncode.Rejected(
                "不支持的迁移包 schemaVersion：${manifest.schemaVersion}，" +
                    "仅支持 $MIGRATION_PACKAGE_SCHEMA_VERSION",
            )
        }
        if (manifest.exportedAt <= 0L) {
            return MigrationPackageEncode.Rejected(
                "迁移包的 exportedAt 必须是正数毫秒时间戳，收到 ${manifest.exportedAt}",
            )
        }
        if (manifest.appVersionName.isBlank()) {
            return MigrationPackageEncode.Rejected(
                "迁移包缺少非空字符串 appVersionName，收到 \"${manifest.appVersionName}\"",
            )
        }
        if (manifest.appVersionCode < 0L) {
            return MigrationPackageEncode.Rejected(
                "迁移包的 appVersionCode 不能为负数，收到 ${manifest.appVersionCode}",
            )
        }

        keySetDifference(
            packageToEncode.manifest.checksums.keys,
            packageToEncode.sections.keys,
        )?.let { return MigrationPackageEncode.Rejected(it) }

        packageToEncode.manifest.dataSummary.validateAgainst(packageToEncode.sections)
            ?.let { return MigrationPackageEncode.Rejected(it) }

        if (packageToEncode.isEmpty()) {
            return MigrationPackageEncode.Rejected(
                "迁移包为空，不能导出：请至少包含一条数据后再导出备份",
            )
        }

        val mismatches = MigrationChecksums.verify(
            packageToEncode.sections,
            packageToEncode.manifest.checksums,
        )
        if (mismatches.isNotEmpty()) {
            return MigrationPackageEncode.Rejected(
                "数据段校验和不匹配：${mismatches.joinToString("、")}",
            )
        }

        // Recompute rather than echo caller input, so the written Manifest is
        // always authoritative for the exact section text that follows it.
        val checksums = MigrationChecksums.compute(packageToEncode.sections)
        val text = Json.write(
            JsonValue.Obj(
                linkedMapOf(
                    "manifest" to manifestJson(packageToEncode.manifest, checksums),
                    "sections" to sectionsJson(packageToEncode.sections),
                ),
            ),
        )
        return MigrationPackageEncode.Valid(text)
    }

    /** Parses and validates a package. Malformed input is always a rejection. */
    fun decode(text: String): MigrationPackageDecode = try {
        decodeUnsafe(text)
    } catch (rejection: ManifestRejection) {
        MigrationPackageDecode.Rejected(rejection.reason)
    } catch (exception: Exception) {
        MigrationPackageDecode.Rejected("迁移包格式异常：${exception.message ?: "未知错误"}")
    }

    private fun decodeUnsafe(text: String): MigrationPackageDecode {
        if (text.isBlank()) return MigrationPackageDecode.Rejected("迁移包内容为空，无法导入")

        val root = try {
            Json.parse(text)
        } catch (exception: JsonException) {
            return MigrationPackageDecode.Rejected(
                "无法解析迁移包：${exception.message ?: "JSON 格式错误"}",
            )
        }
        if (root !is JsonValue.Obj) {
            return MigrationPackageDecode.Rejected(
                "迁移包顶层必须是 JSON 对象，收到 ${root.describeForError()}",
            )
        }

        val manifestNode = root.entries["manifest"]
        if (manifestNode !is JsonValue.Obj) {
            return MigrationPackageDecode.Rejected(
                "迁移包缺少 manifest 对象，收到 ${manifestNode.describeForError()}",
            )
        }

        val format = manifestNode.stringOrNull("format")
        if (format != MIGRATION_PACKAGE_FORMAT) {
            return MigrationPackageDecode.Rejected(
                "不是 LyricAutopsy 迁移包：format 为 " +
                    "${manifestNode.entries["format"].describeForError()}，" +
                    "期望 \"$MIGRATION_PACKAGE_FORMAT\"",
            )
        }

        val schemaVersion = manifestNode.longOrNull("schemaVersion")
        if (schemaVersion != MIGRATION_PACKAGE_SCHEMA_VERSION.toLong()) {
            return MigrationPackageDecode.Rejected(
                "不支持的迁移包 schemaVersion：" +
                    "${manifestNode.entries["schemaVersion"].describeForError()}，" +
                    "仅支持 $MIGRATION_PACKAGE_SCHEMA_VERSION",
            )
        }

        val exportedAt = manifestNode.longOrNull("exportedAt")
            ?: return MigrationPackageDecode.Rejected(
                "迁移包缺少 exportedAt（导出时间 epoch 毫秒），收到 " +
                    manifestNode.entries["exportedAt"].describeForError(),
            )
        if (exportedAt <= 0L) {
            return MigrationPackageDecode.Rejected(
                "迁移包的 exportedAt 必须是正数毫秒时间戳，收到 $exportedAt",
            )
        }

        val appVersionName = manifestNode.stringOrNull("appVersionName")?.takeIf { it.isNotBlank() }
            ?: return MigrationPackageDecode.Rejected(
                "迁移包缺少非空字符串 appVersionName，收到 " +
                    manifestNode.entries["appVersionName"].describeForError(),
            )
        val appVersionCode = manifestNode.longOrNull("appVersionCode")
            ?: return MigrationPackageDecode.Rejected(
                "迁移包缺少整数 appVersionCode，收到 " +
                    manifestNode.entries["appVersionCode"].describeForError(),
            )
        if (appVersionCode < 0L) {
            return MigrationPackageDecode.Rejected(
                "迁移包的 appVersionCode 不能为负数，收到 $appVersionCode",
            )
        }

        val checksums = parseChecksums(manifestNode.entries["checksums"])
        val dataSummary = parseSummary(manifestNode.entries["dataSummary"])
        val mediaPolicyKey = manifestNode.stringOrNull("mediaPolicy")
        val mediaPolicy = mediaPolicyKey?.let { MigrationMediaPolicy.fromStorageKey(it) }
            ?: return MigrationPackageDecode.Rejected(
                "迁移包的 mediaPolicy 必须是 METADATA_ONLY 或 WITH_AUDIO，收到 " +
                    manifestNode.entries["mediaPolicy"].describeForError(),
            )

        val sectionsNode = root.entries["sections"]
        if (sectionsNode !is JsonValue.Obj) {
            return MigrationPackageDecode.Rejected(
                "迁移包的 sections 必须是对象，收到 ${sectionsNode.describeForError()}",
            )
        }
        val sections = linkedMapOf<String, String>()
        for ((section, node) in sectionsNode.entries) {
            if (section.isBlank()) {
                return MigrationPackageDecode.Rejected("sections 包含空白数据段名")
            }
            val value = node as? JsonValue.Str
                ?: return MigrationPackageDecode.Rejected(
                    "数据段 '$section' 必须是 JSON 文本字符串，收到 ${node.describeForError()}",
                )
            sections[section] = value.value
        }

        keySetDifference(checksums.keys, sections.keys)
            ?.let { return MigrationPackageDecode.Rejected(it) }

        dataSummary.validateAgainst(sections)
            ?.let { return MigrationPackageDecode.Rejected(it) }

        val mismatches = MigrationChecksums.verify(sections, checksums)
        if (mismatches.isNotEmpty()) {
            return MigrationPackageDecode.Rejected(
                "数据段校验和不匹配：${mismatches.joinToString("、")}",
            )
        }

        val manifest = MigrationManifest(
            exportedAt = exportedAt,
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            checksums = checksums,
            dataSummary = dataSummary,
            mediaPolicy = mediaPolicy,
            format = format,
            schemaVersion = schemaVersion.toInt(),
        )
        val packageValue = MigrationPackage(manifest, sections)
        if (packageValue.isEmpty()) {
            return MigrationPackageDecode.Rejected(
                "迁移包为空，无法导入：请重新导出包含数据的备份",
            )
        }
        return MigrationPackageDecode.Valid(packageValue)
    }

    private fun manifestJson(
        manifest: MigrationManifest,
        checksums: Map<String, String>,
    ): JsonValue.Obj {
        val summary = manifest.dataSummary
        return JsonValue.Obj(
            linkedMapOf(
                "format" to JsonValue.Str(manifest.format),
                "schemaVersion" to JsonValue.Num(manifest.schemaVersion.toLong()),
                "exportedAt" to JsonValue.Num(manifest.exportedAt),
                "appVersionName" to JsonValue.Str(manifest.appVersionName),
                "appVersionCode" to JsonValue.Num(manifest.appVersionCode),
                "checksums" to JsonValue.Obj(
                    linkedMapOf<String, JsonValue>().apply {
                        checksums.toSortedMap().forEach { (section, digest) ->
                            put(section, JsonValue.Str(digest))
                        }
                    },
                ),
                "dataSummary" to JsonValue.Obj(
                    linkedMapOf(
                        MigrationSections.TRACKS to JsonValue.Num(summary.tracks.toLong()),
                        MigrationSections.LYRIC_LINES to JsonValue.Num(summary.lyricLines.toLong()),
                        MigrationSections.LEXEMES to JsonValue.Num(summary.lexemes.toLong()),
                        MigrationSections.OCCURRENCES to JsonValue.Num(summary.occurrences.toLong()),
                        MigrationSections.REVIEW_STATES to JsonValue.Num(summary.reviewStates.toLong()),
                        MigrationSections.REVIEW_EVENTS to JsonValue.Num(summary.reviewEvents.toLong()),
                        MigrationSections.GRAMMAR_PACKS to JsonValue.Num(summary.grammarPacks.toLong()),
                        MigrationSections.AUDIO_FILES to JsonValue.Num(summary.audioFiles.toLong()),
                        MigrationSections.USER_CONTENT to JsonValue.Num(summary.userContent.toLong()),
                        MigrationSections.LANGUAGE_PACKS to JsonValue.Num(summary.languagePacks.toLong()),
                    ),
                ),
                "mediaPolicy" to JsonValue.Str(manifest.mediaPolicy.storageKey),
            ),
        )
    }

    private fun sectionsJson(sections: Map<String, String>): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf<String, JsonValue>().apply {
            sections.toSortedMap().forEach { (section, text) ->
                put(section, JsonValue.Str(text))
            }
        },
    )

    private fun parseChecksums(node: JsonValue?): Map<String, String> {
        if (node !is JsonValue.Obj) {
            throw ManifestRejection(
                "迁移包的 checksums 必须是对象，收到 ${node.describeForError()}",
            )
        }
        val checksums = linkedMapOf<String, String>()
        for ((section, child) in node.entries) {
            if (section.isBlank()) throw ManifestRejection("checksums 包含空白数据段名")
            val digest = child as? JsonValue.Str
                ?: throw ManifestRejection(
                    "checksums 中数据段 '$section' 必须是 SHA-256 十六进制字符串，" +
                        "收到 ${child.describeForError()}",
                )
            if (!MigrationChecksums.isValidHex(digest.value)) {
                throw ManifestRejection(
                    "checksums 中数据段 '$section' 不是合法的 64 位小写十六进制 SHA-256：${digest.value}",
                )
            }
            checksums[section] = digest.value
        }
        return checksums
    }

    private fun parseSummary(node: JsonValue?): MigrationDataSummary {
        if (node !is JsonValue.Obj) {
            throw ManifestRejection(
                "迁移包的 dataSummary 必须是对象，收到 ${node.describeForError()}",
            )
        }
        fun count(key: String): Int {
            val value = node.longOrNull(key)
                ?: throw ManifestRejection(
                    "dataSummary 缺少整数计数 $key，收到 ${node.entries[key].describeForError()}",
                )
            if (value < 0 || value > Int.MAX_VALUE) {
                throw ManifestRejection(
                    "dataSummary 的 $key 必须是 0 到 ${Int.MAX_VALUE} 的整数，收到 $value",
                )
            }
            return value.toInt()
        }
        return MigrationDataSummary(
            tracks = count(MigrationSections.TRACKS),
            lyricLines = count(MigrationSections.LYRIC_LINES),
            lexemes = count(MigrationSections.LEXEMES),
            occurrences = count(MigrationSections.OCCURRENCES),
            reviewStates = count(MigrationSections.REVIEW_STATES),
            reviewEvents = count(MigrationSections.REVIEW_EVENTS),
            grammarPacks = count(MigrationSections.GRAMMAR_PACKS),
            audioFiles = count(MigrationSections.AUDIO_FILES),
            userContent = count(MigrationSections.USER_CONTENT),
            languagePacks = count(MigrationSections.LANGUAGE_PACKS),
        )
    }

    private fun keySetDifference(checksums: Set<String>, sections: Set<String>): String? {
        val checksumsOnly = checksums - sections
        val sectionsOnly = sections - checksums
        if (checksumsOnly.isEmpty() && sectionsOnly.isEmpty()) return null
        val parts = mutableListOf<String>()
        if (checksumsOnly.isNotEmpty()) {
            parts += "checksums 多出 ${checksumsOnly.sorted().joinToString("、")}"
        }
        if (sectionsOnly.isNotEmpty()) {
            parts += "sections 多出 ${sectionsOnly.sorted().joinToString("、")}"
        }
        return "checksums 与 sections 的数据段必须完全一致：${parts.joinToString("；")}"
    }
}

/** Internal signal used by nested readers; never escapes [MigrationManifestCodec]. */
private class ManifestRejection(val reason: String) : Exception(reason)
