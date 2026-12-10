package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.MigrationContentExportRow
import com.lyricautopsy.app.data.MigrationOverrideExportRow
import com.lyricautopsy.app.data.MigrationTagExportRow
import com.lyricautopsy.app.data.MigrationUserContentExportDao
import com.lyricautopsy.app.data.MigrationUserContentRawSnapshot
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T16.4 — the `userContent` section of the local migration package.
 *
 * Pure Kotlin: no Android, no Room, no file. Where database behaviour matters
 * (a lexeme that only carries a tag, a duplicated stable identity) the source is
 * driven through a fake [MigrationUserContentExportDao], so the aggregation and
 * the rejection paths are exercised without a device.
 */
class MigrationUserContentExportTest {
    // -----------------------------------------------------------------
    // AC1 — user content remains separate from source data
    // -----------------------------------------------------------------

    @Test
    fun `AC1 the userContent section has the exact expected text and key order`() {
        // A literal expectation on purpose: the fixed key order and the
        // serialized form are pinned here instead of being checked by the
        // production reader, which would happily agree with a matching change
        // on both sides.
        val expected = "[{\"externalUuid\":\"$ANNOTATED_UUID\",\"note\":\"复习时注意清酒\"," +
            "\"familiarity\":\"LEARNING\",\"hidden\":true," +
            "\"tags\":[\"grammar\",\"jlpt-n5\"]," +
            "\"overrides\":[{\"field\":\"MEANING\",\"value\":\"日本清酒（酒）\"," +
            "\"updatedAt\":1700000030000}],\"updatedAt\":1700000020000}]"

        assertEquals(expected, MigrationUserContentExport.encodeUserContent(listOf(annotated())))
    }

    @Test
    fun `AC1 the section holds only user content and never a source field or local id`() {
        val text = MigrationUserContentExport.encodeUserContent(
            listOf(annotated(), taggedOnly(), defaultsOnly()),
        )
        // The dictionary layer, the lyric layer and every auto-increment id the
        // user tables use internally must stay out of the user-content section.
        listOf(
            "baseMeaning", "partOfSpeech", "phonetic", "reading", "contextualMeaning",
            "lexemeId", "tagId", "overrideId", "occurrenceId", "lyricLineId", "trackId",
            "hiddenGrammarPoints", "pointKey", "lineKey",
        ).forEach { forbidden ->
            assertFalse("userContent 段泄漏了源数据字段或本地 id：$forbidden", text.contains(forbidden))
        }
    }

    @Test
    fun `AC1 the sections map exposes exactly the userContent section`() {
        val sections = MigrationUserContentExport.sectionsOf(sampleSnapshot())

        assertEquals(setOf(MigrationSections.USER_CONTENT), sections.keys)
        assertEquals(
            MigrationUserContentExport.encodeUserContent(sampleSnapshot().entries),
            sections.getValue(MigrationSections.USER_CONTENT),
        )
        // The section is a JSON array of aggregated rows: one row per lexeme.
        val node = Json.parse(sections.getValue(MigrationSections.USER_CONTENT))
        assertTrue(node is JsonValue.Arr)
        assertEquals(3, (node as JsonValue.Arr).items.size)
    }

    @Test
    fun `AC1 a section can be read without any lexeme or lyric section present`() {
        // The user layer is addressed by stable UUIDs only, so it decodes on its
        // own: nothing in it needs the source tables to resolve a reference.
        val snapshot = MigrationUserContentExport.decodeSnapshot(
            mapOf(MigrationSections.USER_CONTENT to sampleSectionText()),
        )

        assertEquals(sampleSnapshot(), snapshot)
    }

    // -----------------------------------------------------------------
    // AC2 — overrides retain their source association
    // -----------------------------------------------------------------

    @Test
    fun `AC2 a meaning override keeps its field and its lexeme association`() {
        val entry = MigrationUserContentExport.decodeUserContent(
            MigrationUserContentExport.encodeUserContent(listOf(annotated())),
        ).single()

        val override = entry.overrides.single()
        assertEquals(UserOverrideField.MEANING.storageKey, override.field)
        assertEquals("日本清酒（酒）", override.value)
        assertEquals(1_700_000_030_000L, override.updatedAt)
        assertEquals(ANNOTATED_UUID, entry.externalUuid)

        // The dictionary meaning is not in the section at all, so the override
        // can never be confused with (or overwrite) the source layer.
        val text = MigrationUserContentExport.encodeUserContent(listOf(annotated()))
        assertTrue(text.contains("\"field\":\"MEANING\""))
        assertFalse(text.contains("\"baseMeaning\""))

        // AC4's restore shape: lexeme UUID + field -> value.
        assertEquals(
            mapOf(ANNOTATED_UUID to mapOf(UserOverrideField.MEANING.storageKey to "日本清酒（酒）")),
            MigrationUserContentExport.overridesByLexeme(listOf(annotated(), taggedOnly())),
        )
    }

    @Test
    fun `AC2 an override without its field is rejected instead of being guessed`() {
        val text = "[{\"externalUuid\":\"$ANNOTATED_UUID\",\"note\":null," +
            "\"familiarity\":\"UNKNOWN\",\"hidden\":false,\"tags\":[]," +
            "\"overrides\":[{\"value\":\"日本清酒（酒）\",\"updatedAt\":1700000030000}]," +
            "\"updatedAt\":null}]"

        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("field"))
    }

    // -----------------------------------------------------------------
    // AC3 — hidden and familiar states survive export
    // -----------------------------------------------------------------

    @Test
    fun `AC3 hidden and every familiarity key survive a round trip verbatim`() {
        val entries = listOf(
            annotated().copy(familiarity = Familiarity.LEARNING.storageKey, hidden = true),
            annotated().copy(externalUuid = "lexeme-2", familiarity = Familiarity.KNOWN.storageKey, hidden = false),
            annotated().copy(externalUuid = "lexeme-3", familiarity = Familiarity.UNKNOWN.storageKey, hidden = true),
        )

        val decoded = MigrationUserContentExport.decodeUserContent(
            MigrationUserContentExport.encodeUserContent(entries),
        )

        assertEquals(entries, decoded)
        assertEquals(
            listOf(
                Familiarity.LEARNING.storageKey,
                Familiarity.KNOWN.storageKey,
                Familiarity.UNKNOWN.storageKey,
            ),
            decoded.map { it.familiarity },
        )
        assertEquals(listOf(true, false, true), decoded.map { it.hidden })
        assertTrue(
            MigrationUserContentExport.encodeUserContent(entries)
                .contains("\"hidden\":false"),
        )
    }

    @Test
    fun `AC3 a lexeme with no user content produces no row`() {
        // Only the three user tables feed the section, so a lexeme the learner
        // never touched cannot appear: the row count equals the number of
        // distinct UUIDs that actually have content, tags or an override.
        val snapshot = snapshotOf(
            MigrationUserContentRawSnapshot(
                contents = listOf(contentRow(ANNOTATED_UUID)),
                tags = listOf(MigrationTagExportRow(TAGGED_ONLY_UUID, "japanese")),
                overrides = emptyList(),
                orphanRowCount = 0,
            ),
        )

        assertEquals(listOf(ANNOTATED_UUID, TAGGED_ONLY_UUID), snapshot.entries.map { it.externalUuid })
        assertFalse(snapshot.entries.any { it.externalUuid == UNTOUCHED_UUID })
    }

    @Test
    fun `AC3 an empty row is rejected instead of being restored as invented content`() {
        val fabricated = annotated().copy(
            note = null,
            familiarity = Familiarity.UNKNOWN.storageKey,
            hidden = false,
            tags = emptyList(),
            overrides = emptyList(),
            updatedAt = null,
        )

        val reason = MigrationUserContentExport.rejectionReason(
            MigrationUserContentExportSnapshot(listOf(fabricated)),
        )
        assertTrue(reason.orEmpty().contains("没有任何内容"))

        val text = MigrationUserContentExport.encodeUserContent(listOf(fabricated))
        assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
    }

    @Test
    fun `AC3 content fields without a timestamp are rejected`() {
        val reason = MigrationUserContentExport.rejectionReason(
            MigrationUserContentExportSnapshot(listOf(annotated().copy(updatedAt = null))),
        )

        assertTrue(reason.orEmpty().contains("updatedAt"))
    }

    @Test
    fun `AC3 familiarity alone without note or hidden still requires updatedAt`() {
        // The familiarity branch of the "has content fields" test must stand on
        // its own: a row carrying only a familiarity label still says the learner
        // made a decision, so it cannot claim to have no content row at all.
        val reason = MigrationUserContentExport.rejectionReason(
            MigrationUserContentExportSnapshot(
                listOf(
                    ExportedUserContent(
                        externalUuid = ANNOTATED_UUID,
                        note = null,
                        familiarity = Familiarity.KNOWN.storageKey,
                        hidden = false,
                        tags = emptyList(),
                        overrides = emptyList(),
                        updatedAt = null,
                    ),
                ),
            ),
        )

        assertTrue("只有 familiarity 也必须带 updatedAt：$reason", reason.orEmpty().contains("updatedAt"))
        assertFalse(reason.orEmpty().contains("没有任何内容"))
    }

    @Test
    fun `an updatedAt at or below zero is rejected`() {
        // A real edit time is a positive epoch-millisecond value; 0 and negative
        // values are the shape a hand-edited or corrupted package takes.
        listOf(0L, -1L).forEach { invalid ->
            val reason = MigrationUserContentExport.rejectionReason(
                MigrationUserContentExportSnapshot(
                    listOf(annotated().copy(updatedAt = invalid)),
                ),
            )
            assertTrue(
                "updatedAt=$invalid 必须被拒绝并点名字段：$reason",
                reason.orEmpty().contains("updatedAt") && reason.orEmpty().contains(invalid.toString()),
            )
        }

        // The override timestamp is ranged the same way, and the reason names the
        // field so a reader knows which row of the override broke.
        val overrideReason = MigrationUserContentExport.rejectionReason(
            MigrationUserContentExportSnapshot(
                listOf(
                    annotated().copy(
                        overrides = listOf(
                            ExportedUserOverride(
                                field = UserOverrideField.MEANING.storageKey,
                                value = "时间戳非法",
                                updatedAt = 0L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            "override.updatedAt=0 必须被拒绝并点名字段：$overrideReason",
            overrideReason.orEmpty().contains("updatedAt") &&
                overrideReason.orEmpty().contains(UserOverrideField.MEANING.storageKey),
        )

        // And it survives a decoded package: a zero timestamp cannot sneak in
        // through the section text either.
        val text = MigrationUserContentExport.encodeUserContent(
            listOf(annotated().copy(updatedAt = 0L)),
        )
        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("updatedAt"))
    }

    // -----------------------------------------------------------------
    // A lexeme that only has a tag, or only an override, still gets a row
    // -----------------------------------------------------------------

    @Test
    fun `a lexeme with only a tag becomes a row without a fabricated content row`() {
        val entry = snapshotOf(
            MigrationUserContentRawSnapshot(
                contents = emptyList(),
                tags = listOf(MigrationTagExportRow(TAGGED_ONLY_UUID, "japanese")),
                overrides = emptyList(),
                orphanRowCount = 0,
            ),
        ).entries.single()

        assertEquals(TAGGED_ONLY_UUID, entry.externalUuid)
        assertEquals(listOf("japanese"), entry.tags)
        assertNull(entry.note)
        assertEquals(Familiarity.UNKNOWN.storageKey, entry.familiarity)
        assertFalse(entry.hidden)
        assertTrue(entry.overrides.isEmpty())
        // No content row exists, so nothing may claim one was written.
        assertNull(entry.updatedAt)
        assertEquals(
            entry,
            MigrationUserContentExport.decodeUserContent(
                MigrationUserContentExport.encodeUserContent(listOf(entry)),
            ).single(),
        )
    }

    @Test
    fun `a lexeme with only an override becomes a row without a fabricated content row`() {
        val entry = snapshotOf(
            MigrationUserContentRawSnapshot(
                contents = emptyList(),
                tags = emptyList(),
                overrides = listOf(
                    MigrationOverrideExportRow(
                        externalUuid = ANNOTATED_UUID,
                        field = UserOverrideField.MEANING.storageKey,
                        value = "只改了释义",
                        updatedAt = 1_700_000_040_000L,
                    ),
                ),
                orphanRowCount = 0,
            ),
        ).entries.single()

        assertEquals(listOf(ExportedUserOverride("MEANING", "只改了释义", 1_700_000_040_000L)), entry.overrides)
        assertTrue(entry.tags.isEmpty())
        assertNull(entry.note)
        assertNull(entry.updatedAt)
    }

    @Test
    fun `tags are de-duplicated and ordered stably regardless of read order`() {
        val entry = snapshotOf(
            MigrationUserContentRawSnapshot(
                contents = emptyList(),
                tags = listOf(
                    MigrationTagExportRow(TAGGED_ONLY_UUID, "japanese"),
                    MigrationTagExportRow(TAGGED_ONLY_UUID, "grammar"),
                    MigrationTagExportRow(TAGGED_ONLY_UUID, "japanese"),
                ),
                overrides = emptyList(),
                orphanRowCount = 0,
            ),
        ).entries.single()

        assertEquals(listOf("grammar", "japanese"), entry.tags)
    }

    @Test
    fun `rows are aggregated per stable lexeme UUID in ascending order`() {
        val snapshot = snapshotOf(
            MigrationUserContentRawSnapshot(
                contents = listOf(contentRow(TAGGED_ONLY_UUID), contentRow(ANNOTATED_UUID)),
                tags = listOf(
                    MigrationTagExportRow(TAGGED_ONLY_UUID, "japanese"),
                    MigrationTagExportRow(ANNOTATED_UUID, "grammar"),
                ),
                overrides = emptyList(),
                orphanRowCount = 0,
            ),
        )

        assertEquals(listOf(ANNOTATED_UUID, TAGGED_ONLY_UUID), snapshot.entries.map { it.externalUuid })
    }

    // -----------------------------------------------------------------
    // AC4 — user corrections can be restored
    // -----------------------------------------------------------------

    @Test
    fun `AC4 encode then decode returns an equal snapshot`() {
        val snapshot = sampleSnapshot()
        val decoded = MigrationUserContentExport.decodeSnapshot(
            MigrationUserContentExport.sectionsOf(snapshot),
        )

        assertEquals(snapshot, decoded)
        // And a second pass is byte-identical: the encoding is canonical.
        assertEquals(
            MigrationUserContentExport.encodeUserContent(snapshot.entries),
            MigrationUserContentExport.encodeUserContent(decoded.entries),
        )
    }

    @Test
    fun `AC4 the override layer is rebuilt by lexeme UUID and field`() {
        val restored = MigrationUserContentExport.decodeSnapshot(
            MigrationUserContentExport.sectionsOf(sampleSnapshot()),
        )

        val overrides = MigrationUserContentExport.overridesByLexeme(restored.entries)
        assertEquals(
            mapOf(ANNOTATED_UUID to mapOf(UserOverrideField.MEANING.storageKey to "日本清酒（酒）")),
            overrides,
        )
        // A lexeme with no override is simply absent from the map.
        assertFalse(overrides.containsKey(TAGGED_ONLY_UUID))
    }

    @Test
    fun `AC4 the section survives a Manifest round trip with matching count and checksum`() {
        val sections = MigrationUserContentExport.sectionsOf(sampleSnapshot())
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(3, summary.userContent)
        assertEquals(0, summary.lexemes)

        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_000_000_000L,
                appVersionName = "1.0",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = sections,
        )
        val text = when (val result = MigrationManifestCodec.encode(packageValue)) {
            is MigrationPackageEncode.Valid -> result.text
            is MigrationPackageEncode.Rejected -> throw AssertionError(result.reason)
        }
        val decoded = when (val result = MigrationManifestCodec.decode(text)) {
            is MigrationPackageDecode.Valid -> result.migrationPackage
            is MigrationPackageDecode.Rejected -> throw AssertionError(result.reason)
        }

        assertEquals(setOf(MigrationSections.USER_CONTENT), decoded.sections.keys)
        assertTrue(
            MigrationChecksums.verify(decoded.sections, decoded.manifest.checksums).isEmpty(),
        )
        assertEquals(3, decoded.manifest.dataSummary.userContent)
        assertEquals(sampleSnapshot(), MigrationUserContentExport.decodeSnapshot(decoded.sections))
    }

    @Test
    fun `AC4 a null note and an empty note stay distinguishable`() {
        val empty = annotated().copy(externalUuid = "lexeme-empty-note", note = "")
        val absent = annotated().copy(externalUuid = "lexeme-null-note", note = null)

        val text = MigrationUserContentExport.encodeUserContent(listOf(empty, absent))
        assertTrue(text.contains("\"note\":\"\""))
        assertTrue(text.contains("\"note\":null"))

        val decoded = MigrationUserContentExport.decodeUserContent(text)
        assertEquals("", decoded[0].note)
        assertNull(decoded[1].note)
        assertNotEquals(decoded[0].note, decoded[1].note)
    }

    // -----------------------------------------------------------------
    // Malformed input
    // -----------------------------------------------------------------

    @Test
    fun `a row without a stable externalUuid is rejected`() {
        val text = "[{\"externalUuid\":\"\",\"note\":\"x\"," +
            "\"familiarity\":\"UNKNOWN\",\"hidden\":false,\"tags\":[]," +
            "\"overrides\":[],\"updatedAt\":1700000020000}]"

        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("externalUuid"))
    }

    @Test
    fun `a missing externalUuid field is rejected by name`() {
        val text = "[{\"note\":\"x\",\"familiarity\":\"UNKNOWN\",\"hidden\":false," +
            "\"tags\":[],\"overrides\":[],\"updatedAt\":1700000020000}]"

        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("externalUuid"))
    }

    @Test
    fun `an unknown familiarity key is rejected instead of silently becoming UNKNOWN`() {
        val text = MigrationUserContentExport.encodeUserContent(
            listOf(annotated().copy(familiarity = "MASTERED")),
        )

        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("familiarity"))
    }

    @Test
    fun `an unknown override field is rejected instead of being guessed`() {
        val text = MigrationUserContentExport.encodeUserContent(
            listOf(
                annotated().copy(
                    overrides = listOf(ExportedUserOverride("TIMING", "12.5s", 1_700_000_030_000L)),
                ),
            ),
        )

        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("TIMING"))
    }

    @Test
    fun `a duplicated stable UUID is rejected`() {
        val text = MigrationUserContentExport.encodeUserContent(
            listOf(annotated(), annotated().copy(note = "另一份")),
        )

        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("重复"))
    }

    @Test
    fun `a duplicated override field within one lexeme is rejected`() {
        val text = MigrationUserContentExport.encodeUserContent(
            listOf(
                annotated().copy(
                    overrides = listOf(
                        ExportedUserOverride("MEANING", "第一版", 1_700_000_030_000L),
                        ExportedUserOverride("MEANING", "第二版", 1_700_000_031_000L),
                    ),
                ),
            ),
        )

        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.USER_CONTENT to text))
        }
        assertTrue(failure.message.orEmpty().contains("覆盖层字段重复"))
    }

    @Test
    fun `a duplicated tag within one lexeme and a blank tag are rejected`() {
        val duplicated = MigrationUserContentExport.encodeUserContent(
            listOf(taggedOnly().copy(tags = listOf("japanese", "japanese"))),
        )
        assertTrue(
            assertThrows(JsonException::class.java) {
                MigrationUserContentExport.decodeSnapshot(
                    mapOf(MigrationSections.USER_CONTENT to duplicated),
                )
            }.message.orEmpty().contains("标签重复"),
        )

        val blank = MigrationUserContentExport.encodeUserContent(
            listOf(taggedOnly().copy(tags = listOf(" "))),
        )
        assertTrue(
            assertThrows(JsonException::class.java) {
                MigrationUserContentExport.decodeSnapshot(
                    mapOf(MigrationSections.USER_CONTENT to blank),
                )
            }.message.orEmpty().contains("空白标签"),
        )
    }

    @Test
    fun `a section that is not a JSON array and a mistyped field are rejected`() {
        assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeUserContent("{\"entries\":[]}")
        }

        val mistyped = "[{\"externalUuid\":\"$ANNOTATED_UUID\",\"note\":5," +
            "\"familiarity\":\"UNKNOWN\",\"hidden\":false,\"tags\":[]," +
            "\"overrides\":[],\"updatedAt\":1700000020000}]"
        assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeUserContent(mistyped)
        }
    }

    @Test
    fun `a missing userContent section is rejected by name`() {
        val failure = assertThrows(JsonException::class.java) {
            MigrationUserContentExport.decodeSnapshot(mapOf(MigrationSections.LEXEMES to "[]"))
        }
        assertTrue(failure.message.orEmpty().contains(MigrationSections.USER_CONTENT))
    }

    @Test
    fun `an orphan user row refuses the export instead of being dropped silently`() {
        // The export joins `lexemes` to resolve a stable UUID, so a user row
        // pointing at a missing lexeme would vanish from the backup without a
        // trace. It must refuse instead — the learner's note, tag or correction
        // is not something a backup may lose quietly.
        val failure = assertThrows(MigrationUserContentExportRejection::class.java) {
            runBlocking {
                RoomMigrationUserContentExportSource(
                    FakeMigrationUserContentExportDao(
                        MigrationUserContentRawSnapshot(
                            contents = listOf(contentRow(ANNOTATED_UUID)),
                            tags = emptyList(),
                            overrides = emptyList(),
                            orphanRowCount = 2,
                        ),
                    ),
                ).snapshot()
            }
        }
        assertTrue(
            "拒绝理由必须说明有多少行找不到词条：${failure.message}",
            failure.message.orEmpty().contains("2 条"),
        )
        assertTrue(
            "拒绝理由必须说明是用户内容 / 标签 / 覆盖层：${failure.message}",
            failure.message.orEmpty().contains("用户内容") &&
                failure.message.orEmpty().contains("标签") &&
                failure.message.orEmpty().contains("覆盖层"),
        )
    }

    @Test
    fun `two content rows for one stable UUID are refused by the source`() {
        val failure = assertThrows(MigrationUserContentExportRejection::class.java) {
            runBlocking {
                RoomMigrationUserContentExportSource(
                    FakeMigrationUserContentExportDao(
                        MigrationUserContentRawSnapshot(
                            contents = listOf(
                                contentRow(ANNOTATED_UUID),
                                contentRow(ANNOTATED_UUID).copy(note = "另一份笔记"),
                            ),
                            tags = emptyList(),
                            overrides = emptyList(),
                            orphanRowCount = 0,
                        ),
                    ),
                ).snapshot()
            }
        }
        assertTrue(failure.message.orEmpty().contains("externalUuid"))
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun snapshotOf(raw: MigrationUserContentRawSnapshot): MigrationUserContentExportSnapshot =
        runBlocking { RoomMigrationUserContentExportSource(FakeMigrationUserContentExportDao(raw)).snapshot() }

    private fun sampleSectionText(): String =
        MigrationUserContentExport.encodeUserContent(sampleSnapshot().entries)

    private companion object {
        const val ANNOTATED_UUID = "lexeme-en-sake"
        const val TAGGED_ONLY_UUID = "lexeme-ja-sake"
        const val UNTOUCHED_UUID = "lexeme-untouched"
        const val NOTE_CREATED_AT = 1_700_000_020_000L

        fun annotated() = ExportedUserContent(
            externalUuid = ANNOTATED_UUID,
            note = "复习时注意清酒",
            familiarity = Familiarity.LEARNING.storageKey,
            hidden = true,
            tags = listOf("grammar", "jlpt-n5"),
            overrides = listOf(
                ExportedUserOverride(
                    field = UserOverrideField.MEANING.storageKey,
                    value = "日本清酒（酒）",
                    updatedAt = 1_700_000_030_000L,
                ),
            ),
            updatedAt = NOTE_CREATED_AT,
        )

        fun taggedOnly() = ExportedUserContent(
            externalUuid = TAGGED_ONLY_UUID,
            note = null,
            familiarity = Familiarity.UNKNOWN.storageKey,
            hidden = false,
            tags = listOf("japanese"),
            overrides = emptyList(),
            updatedAt = null,
        )

        /** A content row the learner touched and then cleared: real, not empty. */
        fun defaultsOnly() = ExportedUserContent(
            externalUuid = "lexeme-en-defaults",
            note = null,
            familiarity = Familiarity.UNKNOWN.storageKey,
            hidden = false,
            tags = emptyList(),
            overrides = emptyList(),
            updatedAt = 1_700_000_050_000L,
        )

        fun sampleSnapshot() = MigrationUserContentExportSnapshot(
            entries = listOf(annotated(), taggedOnly(), defaultsOnly()),
        )

        fun contentRow(externalUuid: String) = MigrationContentExportRow(
            externalUuid = externalUuid,
            note = "复习时注意清酒",
            familiarity = Familiarity.LEARNING.storageKey,
            hidden = true,
            updatedAt = NOTE_CREATED_AT,
        )
    }

    /** Fake DAO: the aggregation is pure, so a device is not needed to drive it. */
    private class FakeMigrationUserContentExportDao(
        private val raw: MigrationUserContentRawSnapshot,
    ) : MigrationUserContentExportDao {
        override suspend fun contentRows(): List<MigrationContentExportRow> = raw.contents
        override suspend fun tagRows(): List<MigrationTagExportRow> = raw.tags
        override suspend fun overrideRows(): List<MigrationOverrideExportRow> = raw.overrides
        override suspend fun orphanRowCount(): Int = raw.orphanRowCount
    }
}
