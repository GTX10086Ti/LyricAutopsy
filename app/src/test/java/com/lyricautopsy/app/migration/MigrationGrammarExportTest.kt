package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MigrationGrammarExportDao
import com.lyricautopsy.app.data.MigrationGrammarLineExportRow
import com.lyricautopsy.app.data.MigrationGrammarLyricLineExportRow
import com.lyricautopsy.app.data.MigrationGrammarPackExportRow
import com.lyricautopsy.app.data.MigrationGrammarPointExportRow
import com.lyricautopsy.app.data.MigrationGrammarRawSnapshot
import com.lyricautopsy.app.data.MigrationHiddenGrammarPointExportRow
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.lyricsFingerprintOf
import com.lyricautopsy.app.grammar.textHash
import com.lyricautopsy.app.library.LineKey
import com.lyricautopsy.app.usercontent.JsonException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T16.6 — the `grammarPacks` section of the local migration package.
 *
 * Pure Kotlin: no Android, no Room, no file. Where database behaviour matters
 * (a pack with no lines, a marker for a track that owns no pack, an orphaned
 * child row, rows the DAO happens to return unsorted) the source is driven
 * through a fake [MigrationGrammarExportDao], so the aggregation, the state
 * observation and every rejection path are exercised without a device.
 *
 * The state tests build lyric rows as real [LyricLineEntity] values and
 * fingerprint them with the production [lyricsFingerprintOf], not with the
 * source's own projection, so a projection that disagreed with the import's
 * mapping would surface as a STALE pack instead of passing silently.
 */
class MigrationGrammarExportTest {
    // -----------------------------------------------------------------
    // AC1 — ready, partial and stale states are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC1 a READY pack is observed as READY and re-derives as READY after the round trip`() {
        val exported = snapshotOf(rawOf())

        val pack = exported.packs.single()
        assertEquals(GrammarPackState.READY.name, pack.stateAtExport)
        assertEquals(READY_STATE, pack.stateAtExport)

        val restored = roundTrip(exported).packs.single()
        assertEquals(GrammarPackState.READY.name, restored.stateAtExport)
        assertEquals(
            GrammarPackState.READY,
            MigrationGrammarExport.deriveState(restored, CURRENT_FINGERPRINT, CURRENT_KEYS),
        )
    }

    @Test
    fun `AC1 a PARTIAL pack keeps PARTIAL across the round trip`() {
        // Only line 1 is covered, while the lyrics still have both lines.
        val exported = snapshotOf(
            rawOf(
                lines = listOf(lineRow(LINE_1, 0, LINE_1_TEXT)),
                points = listOf(pointRow(LINE_1, "tense", "Hello", 1)),
            ),
        )

        val pack = exported.packs.single()
        assertEquals(GrammarPackState.PARTIAL.name, pack.stateAtExport)

        val restored = roundTrip(exported).packs.single()
        assertEquals(GrammarPackState.PARTIAL.name, restored.stateAtExport)
        assertEquals(
            GrammarPackState.PARTIAL,
            MigrationGrammarExport.deriveState(restored, CURRENT_FINGERPRINT, CURRENT_KEYS),
        )
    }

    @Test
    fun `AC1 a STALE pack keeps STALE across the round trip`() {
        // The pack was produced for another revision of the lyrics: its
        // fingerprint was taken over line 1 only, so it can never match the
        // current two-line fingerprint.
        val exported = snapshotOf(
            rawOf(pack = packRow(lyricsFingerprint = fingerprintOf(lyricLine(0, LINE_1_TEXT)))),
        )

        val pack = exported.packs.single()
        assertEquals(GrammarPackState.STALE.name, pack.stateAtExport)

        val restored = roundTrip(exported).packs.single()
        assertEquals(GrammarPackState.STALE.name, restored.stateAtExport)
        assertEquals(
            GrammarPackState.STALE,
            MigrationGrammarExport.deriveState(restored, CURRENT_FINGERPRINT, CURRENT_KEYS),
        )
    }

    @Test
    fun `AC1 a pack covering only unreadable lines is observed as NONE`() {
        // Line 2 exists but has invalid timings: the screen never renders it, so
        // it can neither be covered nor missed. The fingerprint still covers all
        // lines, exactly as the import computes it.
        val exported = snapshotOf(
            rawOf(
                lines = listOf(lineRow(LINE_2, 1, LINE_2_TEXT)),
                points = listOf(pointRow(LINE_2, "collocation", "Sing it", 1)),
                lyrics = listOf(
                    lyricRow(0, LINE_1_TEXT),
                    lyricRow(1, LINE_2_TEXT, validity = INVALID_TIMING),
                ),
            ),
        )

        assertEquals(GrammarPackState.NONE.name, exported.packs.single().stateAtExport)
        assertEquals(
            GrammarPackState.NONE,
            MigrationGrammarExport.deriveState(
                roundTrip(exported).packs.single(),
                fingerprintOf(
                    lyricLine(0, LINE_1_TEXT),
                    lyricLine(1, LINE_2_TEXT, validity = INVALID_TIMING),
                ),
                setOf(LINE_1),
            ),
        )
    }

    @Test
    fun `AC1 the exported state observation is not restored and never validates the package`() {
        val sections = MigrationGrammarExport.sectionsOf(snapshotOf(rawOf()))
        val original = sections.getValue(MigrationSections.GRAMMAR_PACKS)
        assertTrue(original.contains("\"stateAtExport\":\"READY\""))

        // The observation is deliberately not data: a package whose observation
        // disagrees with its rows is still valid, and the restored state is
        // re-derived from the rows rather than read from the label.
        val tampered = original.replace("\"stateAtExport\":\"READY\"", "\"stateAtExport\":\"STALE\"")
        assertNotEquals(original, tampered)

        val restored = MigrationGrammarExport.decodeSnapshot(
            mapOf(MigrationSections.GRAMMAR_PACKS to tampered),
        ).packs.single()

        assertEquals("STALE", restored.stateAtExport)
        assertEquals(
            GrammarPackState.READY,
            MigrationGrammarExport.deriveState(restored, CURRENT_FINGERPRINT, CURRENT_KEYS),
        )
        // Nothing but the observation changed.
        assertEquals(
            snapshotOf(rawOf()).packs.single().copy(stateAtExport = "STALE"),
            restored,
        )
    }

    @Test
    fun `AC1 the covered line keys are the lines that hold at least one point`() {
        val pack = snapshotOf(rawOf()).packs.single()

        assertEquals(
            setOf(LINE_1, LINE_2),
            MigrationGrammarExport.coveredLineKeys(pack.lines),
        )
        assertEquals(
            emptySet<String>(),
            MigrationGrammarExport.coveredLineKeys(
                listOf(
                    ExportedGrammarLine(
                        lineKey = LINE_1,
                        lineOrder = 0,
                        text = LINE_1_TEXT,
                        textHash = null,
                        language = "en",
                        points = emptyList(),
                    ),
                ),
            ),
        )
    }

    // -----------------------------------------------------------------
    // AC2 — source, prompt version and import time are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC2 the grammarPacks section has the exact expected text and key order`() {
        // A literal expectation on purpose: the fixed key order and the
        // serialized form are pinned here instead of being checked by the
        // production reader, which would happily agree with a matching change on
        // both sides.
        val pack = ExportedGrammarPack(
            metadata = ExportedGrammarPackMetadata(
                trackExternalUuid = TRACK_UUID,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = SOURCE,
                model = null,
                promptVersion = null,
                explanationLanguage = null,
                lyricsFingerprint = "fp",
                trackFingerprint = TRACK_FINGERPRINT,
                primaryLanguage = null,
                batchIndex = null,
                batchTotal = null,
                packGeneratedAt = null,
                importedAt = IMPORTED_AT,
            ),
            lines = listOf(
                ExportedGrammarLine(
                    lineKey = LINE_1,
                    lineOrder = 0,
                    text = LINE_1_TEXT,
                    textHash = null,
                    language = null,
                    points = emptyList(),
                ),
            ),
            hiddenPointKeys = emptyList(),
            stateAtExport = READY_STATE,
        )
        val expected = "[{\"trackExternalUuid\":\"$TRACK_UUID\",\"versionUuid\":\"$TRACK_UUID\"," +
            "\"schemaVersion\":$GRAMMAR_PACK_SCHEMA_VERSION," +
            "\"source\":\"$SOURCE\",\"model\":null,\"promptVersion\":null," +
            "\"explanationLanguage\":null,\"lyricsFingerprint\":\"fp\"," +
            "\"trackFingerprint\":\"$TRACK_FINGERPRINT\",\"primaryLanguage\":null," +
            "\"batchIndex\":null,\"batchTotal\":null,\"packGeneratedAt\":null," +
            "\"importedAt\":$IMPORTED_AT,\"stateAtExport\":\"READY\"," +
            "\"lines\":[{\"lineKey\":\"$LINE_1\",\"lineOrder\":0,\"text\":\"$LINE_1_TEXT\"," +
            "\"textHash\":null,\"language\":null,\"points\":[]}]," +
            "\"hiddenPointKeys\":[]}]"

        assertEquals(expected, MigrationGrammarExport.encodeGrammarPacks(listOf(pack)))
        // And the same bytes read back into the same pack.
        assertEquals(pack, MigrationGrammarExport.decodeGrammarPacks(expected).single())
    }

    @Test
    fun `AC2 every provenance field survives an encode decode round trip`() {
        val pack = snapshotOf(rawOf()).packs.single()

        val restored = roundTrip(pack)

        assertEquals(pack, restored)
        assertEquals(GRAMMAR_PACK_SCHEMA_VERSION, restored.metadata.schemaVersion)
        assertEquals(SOURCE, restored.metadata.source)
        assertEquals("model-x", restored.metadata.model)
        assertEquals("grammar-request-v2", restored.metadata.promptVersion)
        assertEquals("zh", restored.metadata.explanationLanguage)
        assertEquals("en", restored.metadata.primaryLanguage)
        assertEquals(TRACK_FINGERPRINT, restored.metadata.trackFingerprint)
        assertEquals(CURRENT_FINGERPRINT, restored.metadata.lyricsFingerprint)
        assertEquals(1, restored.metadata.batchIndex)
        assertEquals(2, restored.metadata.batchTotal)
        assertEquals(NOW, restored.metadata.packGeneratedAt)
        assertEquals(IMPORTED_AT, restored.metadata.importedAt)
    }

    @Test
    fun `AC2 absent provenance stays absent instead of being defaulted`() {
        val restored = roundTrip(snapshotOf(rawOf(pack = emptyMetadataPackRow())).packs.single())

        assertNull(restored.metadata.model)
        assertNull(restored.metadata.promptVersion)
        assertNull(restored.metadata.explanationLanguage)
        assertNull(restored.metadata.primaryLanguage)
        assertNull(restored.metadata.batchIndex)
        assertNull(restored.metadata.batchTotal)
        assertNull(restored.metadata.packGeneratedAt)
        assertEquals(IMPORTED_AT, restored.metadata.importedAt)
    }

    // -----------------------------------------------------------------
    // AC3 — hidden and corrected points are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC3 hidden point keys are preserved sorted and never fabricated`() {
        val hiddenPointKey = grammarPointKey(LINE_2, "collocation", "Sing it", 1)
        val exported = snapshotOf(
            rawOf(
                hidden = listOf(
                    hiddenRow(LINE_2, hiddenPointKey),
                    hiddenRow(LINE_1, grammarPointKey(LINE_1, "tense", "world", 2)),
                    hiddenRow(LINE_1, grammarPointKey(LINE_1, "tense", "Hello", 1)),
                ),
            ),
        )

        val restored = roundTrip(exported.packs.single())

        // Sorted by line key, then point key, whatever order the DAO returned.
        assertEquals(
            listOf(
                LINE_1 to grammarPointKey(LINE_1, "tense", "Hello", 1),
                LINE_1 to grammarPointKey(LINE_1, "tense", "world", 2),
                LINE_2 to hiddenPointKey,
            ),
            restored.hiddenPointKeys.map { it.lineKey to it.pointKey },
        )
        // Each marker belongs to the pack's own track, which is not repeated per
        // row: the section names a track exactly once.
        val sectionText = MigrationGrammarExport.encodeGrammarPacks(exported.packs)
        assertEquals(1, sectionText.split("\"trackExternalUuid\"").size - 1)
    }

    @Test
    fun `AC3 a pack without hidden points writes an empty array instead of inventing one`() {
        val text = MigrationGrammarExport.encodeGrammarPacks(listOf(minimalPack()))

        assertTrue(text.endsWith("\"hiddenPointKeys\":[]}]"))
        val restored = MigrationGrammarExport.decodeGrammarPacks(text).single()
        assertEquals(emptyList<ExportedHiddenGrammarPoint>(), restored.hiddenPointKeys)
    }

    @Test
    fun `AC3 a marker for a point the pack no longer holds is kept verbatim`() {
        // A re-import may replace a line's points; the learner's marker stays a
        // marker and simply matches nothing, exactly as in the app. Losing it
        // would silently un-hide the hint if the same point ever came back.
        val vanished = grammarPointKey(LINE_1, "modal", "would", 1)
        val exported = snapshotOf(
            rawOf(hidden = listOf(hiddenRow(LINE_1, vanished))),
        )

        assertEquals(
            listOf(ExportedHiddenGrammarPoint(LINE_1, vanished, IMPORTED_AT)),
            roundTrip(exported.packs.single()).hiddenPointKeys,
        )
    }

    // -----------------------------------------------------------------
    // AC4 — exported packs can be revalidated
    // -----------------------------------------------------------------

    @Test
    fun `AC4 every exported pointKey matches grammarPointKey and carries its quote and line`() {
        val pack = snapshotOf(rawOf()).packs.single()

        val points = pack.lines.flatMap { line -> line.points.map { line to it } }
        assertEquals(3, points.size)
        points.forEach { (line, point) ->
            assertEquals(
                grammarPointKey(line.lineKey, point.type, point.quote, point.order),
                point.pointKey,
            )
            // The identity is the exported one, and the payload T14.5 needs to
            // re-check the quote against the restored lyrics is still beside it.
            assertTrue(line.text!!.contains(point.quote))
            assertTrue(ENGLISH_TYPES.contains(point.type))
        }
    }

    @Test
    fun `AC4 a pointKey that disagrees with its own fields is rejected`() {
        val text = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPackWithPoint(
                    point = point("tense", "Hello", 1).copy(pointKey = "stale-key"),
                ),
            ),
        )

        val failure = assertThrows(JsonException::class.java) {
            decodeOnly(text)
        }
        assertTrue(failure.message.orEmpty().contains("pointKey"))
        assertTrue(failure.message.orEmpty().contains("不一致") ||
            failure.message.orEmpty().contains("应为"))
    }

    @Test
    fun `AC4 the quote is not re-checked against the producer's echoed text`() {
        // The stored `text` is the producer's echo, not the validated lyric:
        // T14.3 never compares it and T14.5 judges a quote against the matched
        // lyric line. Treating the echo as proof would refuse legitimately
        // imported packs, so the codec keeps quote + lineKey for the restoring
        // import and leaves the semantic check to T14.5 (T16.10 / T17).
        val text = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPackWithPoint(
                    point = point("tense", "Hello", 1),
                ).copy(
                    lines = listOf(line(points = listOf(point("tense", "Hello", 1))).copy(text = "echo")),
                ),
            ),
        )

        val restored = decodeOnly(text).packs.single().lines.single()
        assertEquals("echo", restored.text)
        assertEquals("Hello", restored.points.single().quote)
        assertEquals(LINE_1, restored.lineKey)
    }

    @Test
    fun `AC4 an omitted line text stays null and its points are still exported`() {
        val text = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPackWithPoint(point = point("tense", "Hello", 1)).copy(
                    lines = listOf(
                        ExportedGrammarLine(
                            lineKey = LINE_1,
                            lineOrder = 0,
                            text = null,
                            textHash = null,
                            language = "en",
                            points = listOf(point("tense", "Hello", 1)),
                        ),
                    ),
                ),
            ),
        )

        val restored = decodeOnly(text).packs.single().lines.single()
        assertNull(restored.text)
        assertNull(restored.textHash)
        assertEquals(1, restored.points.size)
    }

    @Test
    fun `AC4 a type this app knows in either language is accepted and an unknown one rejected`() {
        // The union, not a per-language set: which whitelist applies depends on
        // the stored lyric's language, which the pack does not carry, so a
        // language-specific rule here could refuse a point the import accepted.
        listOf("tense", "particle").forEach { type ->
            val text = MigrationGrammarExport.encodeGrammarPacks(
                listOf(minimalPackWithPoint(point = point(type, "Hello", 1))),
            )
            assertEquals(type, decodeOnly(text).packs.single().lines.single().points.single().type)
        }

        val unknown = MigrationGrammarExport.encodeGrammarPacks(
            listOf(minimalPackWithPoint(point = point("determiner", "Hello", 1))),
        )
        val failure = assertThrows(JsonException::class.java) { decodeOnly(unknown) }
        assertTrue(failure.message.orEmpty().contains("determiner"))
        assertTrue(failure.message.orEmpty().contains("语法类型"))
    }

    @Test
    fun `AC4 a re-derived state needs only the exported data and the current lyrics`() {
        // The exported pack plus the lyric rows are the whole input: nothing in
        // the section is a stored state, and nothing outside it is needed.
        val restored = roundTrip(snapshotOf(rawOf()).packs.single())

        assertEquals(
            GrammarPackState.READY,
            MigrationGrammarExport.deriveState(
                pack = restored,
                currentLyricsFingerprint = CURRENT_FINGERPRINT,
                currentLineKeys = CURRENT_KEYS,
            ),
        )
        assertEquals(
            GrammarPackState.STALE,
            MigrationGrammarExport.deriveState(
                pack = restored,
                currentLyricsFingerprint = fingerprintOf(lyricLine(0, LINE_1_TEXT)),
                currentLineKeys = CURRENT_KEYS,
            ),
        )
    }

    // -----------------------------------------------------------------
    // Structure: ordering, read-only aggregation, rejection paths
    // -----------------------------------------------------------------

    @Test
    fun `packs lines points and markers are aggregated in their stable order`() {
        // The fake DAO returns everything shuffled; the aggregation must restore
        // the canonical order so the section bytes are reproducible.
        val exported = snapshotOf(
            rawOf(
                packs = listOf(
                    packRow(CURRENT_FINGERPRINT, uuid = OTHER_TRACK_UUID),
                    packRow(CURRENT_FINGERPRINT),
                ),
                lines = listOf(
                    lineRow(LINE_2, 1, LINE_2_TEXT),
                    lineRow(LINE_1, 0, LINE_1_TEXT),
                ),
                points = listOf(
                    pointRow(LINE_1, "tense", "world", 2),
                    pointRow(LINE_2, "collocation", "Sing it", 1),
                    pointRow(LINE_1, "tense", "Hello", 1),
                ),
                hidden = listOf(
                    hiddenRow(LINE_2, grammarPointKey(LINE_2, "collocation", "Sing it", 1)),
                    hiddenRow(LINE_1, grammarPointKey(LINE_1, "tense", "world", 2)),
                ),
            ),
        )

        assertEquals(
            listOf(TRACK_UUID, OTHER_TRACK_UUID),
            exported.packs.map { it.metadata.trackExternalUuid },
        )
        val pack = exported.packs.first()
        assertEquals(listOf(LINE_1, LINE_2), pack.lines.map { it.lineKey })
        assertEquals(
            listOf("Hello", "world"),
            pack.lines.first().points.map { it.quote },
        )
        assertEquals(
            listOf(
                grammarPointKey(LINE_1, "tense", "Hello", 1),
                grammarPointKey(LINE_1, "tense", "world", 2),
            ),
            pack.lines.first().points.map { it.pointKey },
        )
        // The second pack has no lines or points at all, so it keeps empty arrays.
        assertEquals(emptyList<ExportedGrammarLine>(), exported.packs.last().lines)
        assertEquals(emptyList<ExportedHiddenGrammarPoint>(), exported.packs.last().hiddenPointKeys)
    }

    @Test
    fun `the same snapshot always encodes to the same bytes`() {
        val first = snapshotOf(rawOf())
        val second = snapshotOf(rawOf())

        assertEquals(
            MigrationGrammarExport.encodeGrammarPacks(first.packs),
            MigrationGrammarExport.encodeGrammarPacks(second.packs),
        )
    }

    @Test
    fun `the sections carry no local row id and only grammar keys`() {
        val sections = MigrationGrammarExport.sectionsOf(snapshotOf(rawOf()))

        assertEquals(
            setOf(MigrationSections.GRAMMAR_PACKS, MigrationSections.UNBOUND_GRAMMAR_MARKERS),
            sections.keys,
        )
        val text = sections.values.joinToString("\n")
        listOf("packId", "lineId", "rowId", "\"id\"").forEach { forbidden ->
            assertFalse("语法段泄漏了本地 row id：$forbidden", text.contains(forbidden))
        }
    }

    @Test
    fun `a marker whose track owns no pack is neither exported nor a reason to refuse`() {
        // It hides a hint that does not exist, so nothing is lost: the row stays
        // in the database untouched and is simply not part of this section.
        val exported = snapshotOf(
            rawOf(
                hidden = listOf(
                    hiddenRow(LINE_1, grammarPointKey(LINE_1, "tense", "Hello", 1)),
                    MigrationHiddenGrammarPointExportRow(
                        trackExternalUuid = OTHER_TRACK_UUID,
                        versionUuid = OTHER_TRACK_UUID,
                        lineKey = LINE_1,
                        pointKey = grammarPointKey(LINE_1, "tense", "Hello", 1),
                        createdAt = IMPORTED_AT,
                    ),
                ),
            ),
        )

        assertEquals(1, exported.packs.single().hiddenPointKeys.size)
        assertEquals(TRACK_UUID, exported.packs.single().metadata.trackExternalUuid)
        // Ticket 16: a marker whose pair owns no pack is exported exactly once
        // as an unbound marker with its timestamp, never dropped or attached to
        // the unrelated pack.
        assertEquals(
            listOf(
                ExportedUnboundGrammarMarker(
                    trackExternalUuid = OTHER_TRACK_UUID,
                    versionUuid = OTHER_TRACK_UUID,
                    lineKey = LINE_1,
                    pointKey = grammarPointKey(LINE_1, "tense", "Hello", 1),
                    createdAt = IMPORTED_AT,
                ),
            ),
            exported.unboundMarkers,
        )
    }

    @Test
    fun `an orphan grammar row refuses the export instead of being dropped silently`() {
        val failure = assertThrows(MigrationGrammarExportRejection::class.java) {
            snapshotOf(rawOf(orphanRowCount = 2))
        }
        assertTrue(
            "拒绝理由必须说明有多少行找不到归属：${failure.message}",
            failure.message.orEmpty().contains("2 条"),
        )
        assertTrue(
            "拒绝理由必须点名语法行、语法点与隐藏标记：${failure.message}",
            listOf("语法行", "语法点", "隐藏标记").all {
                failure.message.orEmpty().contains(it)
            },
        )
    }

    @Test
    fun `a missing grammar section is rejected by name`() {
        val failure = assertThrows(JsonException::class.java) {
            MigrationGrammarExport.decodeSnapshot(emptyMap())
        }
        assertTrue(failure.message.orEmpty().contains(MigrationSections.GRAMMAR_PACKS))
    }

    @Test
    fun `a grammar section that is not an array is rejected`() {
        val failure = assertThrows(JsonException::class.java) {
            MigrationGrammarExport.decodeSnapshot(
                mapOf(MigrationSections.GRAMMAR_PACKS to "{\"packs\":[]}"),
            )
        }
        assertTrue(failure.message.orEmpty().contains(MigrationSections.GRAMMAR_PACKS))
        assertTrue(failure.message.orEmpty().contains("JSON 数组"))
    }

    @Test
    fun `two packs for one track are rejected instead of merged`() {
        val text = MigrationGrammarExport.encodeGrammarPacks(
            listOf(minimalPack(), minimalPack()),
        )

        val failure = assertThrows(JsonException::class.java) { decodeOnly(text) }
        assertTrue(failure.message.orEmpty().contains("重复"))
        assertTrue(failure.message.orEmpty().contains(TRACK_UUID))
    }

    @Test
    fun `an unreadable pack schema version is rejected`() {
        val text = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPack().copy(
                    metadata = minimalPack().metadata.copy(schemaVersion = 99),
                ),
            ),
        )

        val failure = assertThrows(JsonException::class.java) { decodeOnly(text) }
        assertTrue(failure.message.orEmpty().contains("schemaVersion"))
        assertTrue(failure.message.orEmpty().contains("99"))
    }

    @Test
    fun `blank or duplicated identities are rejected`() {
        val blankTrack = MigrationGrammarExport.encodeGrammarPacks(
            listOf(minimalPack().copy(metadata = minimalPack().metadata.copy(trackExternalUuid = " "))),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(blankTrack) }
                .message.orEmpty().contains("trackExternalUuid"),
        )

        val blankLine = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPack().copy(
                    lines = listOf(line(lineKey = " ", points = emptyList())),
                ),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(blankLine) }
                .message.orEmpty().contains("lineKey"),
        )

        val duplicateLine = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPack().copy(
                    lines = listOf(line(points = emptyList()), line(points = emptyList())),
                ),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(duplicateLine) }
                .message.orEmpty().contains("lineKey 重复"),
        )

        val duplicateMarker = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPack().copy(
                    hiddenPointKeys = listOf(
                        ExportedHiddenGrammarPoint(LINE_1, "k"),
                        ExportedHiddenGrammarPoint(LINE_1, "k"),
                    ),
                ),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(duplicateMarker) }
                .message.orEmpty().contains("重复"),
        )
    }

    @Test
    fun `an impossible import time and a zero point order are rejected`() {
        val negativeImportedAt = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPack().copy(metadata = minimalPack().metadata.copy(importedAt = -1L)),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(negativeImportedAt) }
                .message.orEmpty().contains("importedAt"),
        )

        val zeroOrder = MigrationGrammarExport.encodeGrammarPacks(
            listOf(minimalPackWithPoint(point("tense", "Hello", 0))),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(zeroOrder) }
                .message.orEmpty().contains("order"),
        )
    }

    @Test
    fun `producer supplied provenance is preserved as received instead of range checked`() {
        // The parser reads the model's manifest leniently and the import stores
        // what it got, so an export must not invent a stricter rule: a pack the
        // app accepted has to stay exportable.
        val text = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPack().copy(
                    metadata = minimalPack().metadata.copy(
                        batchIndex = 3,
                        batchTotal = 2,
                        packGeneratedAt = 0L,
                    ),
                ),
            ),
        )

        val restored = decodeOnly(text).packs.single().metadata
        assertEquals(3, restored.batchIndex)
        assertEquals(2, restored.batchTotal)
        assertEquals(0L, restored.packGeneratedAt)
    }

    @Test
    fun `a mistyped field is rejected by name instead of defaulted`() {
        val text = MigrationGrammarExport.encodeGrammarPacks(listOf(minimalPack()))
            .replace("\"importedAt\":$IMPORTED_AT", "\"importedAt\":\"yesterday\"")

        val failure = assertThrows(JsonException::class.java) {
            MigrationGrammarExport.decodeGrammarPacks(text)
        }
        assertTrue(failure.message.orEmpty().contains("importedAt"))
        assertTrue(failure.message.orEmpty().contains("整数"))
    }

    @Test
    fun `a lineOrder below zero and a type that is missing are rejected`() {
        val negativeOrder = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                minimalPack().copy(
                    lines = listOf(line(lineOrder = -1, points = emptyList())),
                ),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(negativeOrder) }
                .message.orEmpty().contains("lineOrder"),
        )

        val blankType = MigrationGrammarExport.encodeGrammarPacks(
            listOf(minimalPackWithPoint(point("", "Hello", 1))),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decodeOnly(blankType) }
                .message.orEmpty().contains("type"),
        )
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun snapshotOf(raw: MigrationGrammarRawSnapshot): MigrationGrammarExportSnapshot =
        runBlocking {
            RoomMigrationGrammarExportSource(FakeMigrationGrammarExportDao(raw)).snapshot()
        }

    /** One pack through the section codec and back. */
    private fun roundTrip(pack: ExportedGrammarPack): ExportedGrammarPack =
        roundTrip(MigrationGrammarExportSnapshot(listOf(pack))).packs.single()

    private fun roundTrip(snapshot: MigrationGrammarExportSnapshot): MigrationGrammarExportSnapshot =
        MigrationGrammarExport.decodeSnapshot(MigrationGrammarExport.sectionsOf(snapshot))

    private fun decodeOnly(text: String): MigrationGrammarExportSnapshot =
        MigrationGrammarExport.decodeSnapshot(
            mapOf(MigrationSections.GRAMMAR_PACKS to text),
        )

    private companion object {
        const val TRACK_UUID = "track-midnight-static"
        const val OTHER_TRACK_UUID = "track-never-packed"
        const val LINE_1_TEXT = "Hello world"
        const val LINE_2_TEXT = "Sing it again"
        const val TRACK_FINGERPRINT = "fingerprint-of-midnight-static"
        const val SOURCE = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
        const val READY_STATE = "READY"
        const val NOW = 1_700_000_000_000L
        const val IMPORTED_AT = 1_700_000_100_000L

        val LINE_1: String = LineKey.of("en", LINE_1_TEXT, 1)
        val LINE_2: String = LineKey.of("en", LINE_2_TEXT, 1)
        val CURRENT_KEYS: Set<String> = setOf(LINE_1, LINE_2)
        val ENGLISH_TYPES: Set<String> = com.lyricautopsy.app.grammar.ENGLISH_GRAMMAR_TYPES
        val INVALID_TIMING: String = LyricLineValidityState.INVALID_TIMING.storageKey
        val VALID_TIMING: String = LyricLineValidityState.VALID.storageKey

        /** One persisted lyric line, exactly as the request mapping reads it. */
        fun lyricLine(
            order: Int,
            text: String,
            language: String? = "en",
            validity: String = VALID_TIMING,
        ) = LyricLineEntity(
            trackId = 1L,
            lineOrder = order,
            rawStartTimeMs = order * 1_000L,
            rawEndTimeMs = null,
            rawLineNumber = order,
            rawText = "[00:0${order + 1}.00]$text",
            startTimeMs = order * 1_000L,
            endTimeMs = (order + 1) * 1_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = text,
            language = language,
            inlineTimingMs = null,
            validityState = validity,
            lineKey = LineKey.of(language, text, 1),
        )

        /** The same line as the DAO's four-column projection. */
        fun lyricRow(
            order: Int,
            text: String,
            language: String? = "en",
            trackExternalUuid: String = TRACK_UUID,
            validity: String = VALID_TIMING,
        ) = MigrationGrammarLyricLineExportRow(
            trackExternalUuid = trackExternalUuid,
            versionUuid = trackExternalUuid,
            lineKey = LineKey.of(language, text, 1),
            lineOrder = order,
            normalizedText = text,
            language = language,
            validityState = validity,
        )

        /** The fingerprint the import itself would have computed for these lines. */
        fun fingerprintOf(vararg lines: LyricLineEntity): String =
            lyricsFingerprintOf(lines.toList())

        /** Fingerprint of the two current lyric lines, as the import computed it. */
        val CURRENT_FINGERPRINT: String = lyricsFingerprintOf(
            listOf(lyricLine(0, LINE_1_TEXT), lyricLine(1, LINE_2_TEXT)),
        )

        fun packRow(
            lyricsFingerprint: String,
            uuid: String = TRACK_UUID,
        ) = MigrationGrammarPackExportRow(
            trackExternalUuid = uuid,
            versionUuid = uuid,
            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
            source = SOURCE,
            model = "model-x",
            promptVersion = "grammar-request-v2",
            explanationLanguage = "zh",
            lyricsFingerprint = lyricsFingerprint,
            trackFingerprint = TRACK_FINGERPRINT,
            primaryLanguage = "en",
            batchIndex = 1,
            batchTotal = 2,
            packGeneratedAt = NOW,
            importedAt = IMPORTED_AT,
        )

        fun emptyMetadataPackRow() = MigrationGrammarPackExportRow(
            trackExternalUuid = TRACK_UUID,
            versionUuid = TRACK_UUID,
            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
            source = SOURCE,
            model = null,
            promptVersion = null,
            explanationLanguage = null,
            lyricsFingerprint = CURRENT_FINGERPRINT,
            trackFingerprint = TRACK_FINGERPRINT,
            primaryLanguage = null,
            batchIndex = null,
            batchTotal = null,
            packGeneratedAt = null,
            importedAt = IMPORTED_AT,
        )

        fun lineRow(
            lineKey: String,
            order: Int,
            text: String?,
            language: String? = "en",
            uuid: String = TRACK_UUID,
        ) = MigrationGrammarLineExportRow(
            trackExternalUuid = uuid,
            versionUuid = uuid,
            lineKey = lineKey,
            lineOrder = order,
            text = text,
            textHash = text?.let(::textHash),
            language = language,
        )

        fun pointRow(
            lineKey: String,
            type: String,
            quote: String,
            order: Int,
            uuid: String = TRACK_UUID,
        ) = MigrationGrammarPointExportRow(
            trackExternalUuid = uuid,
            versionUuid = uuid,
            lineKey = lineKey,
            type = type,
            quote = quote,
            explanation = "A point about $quote.",
            order = order,
            pointKey = grammarPointKey(lineKey, type, quote, order),
        )

        fun hiddenRow(lineKey: String, pointKey: String, uuid: String = TRACK_UUID) =
            MigrationHiddenGrammarPointExportRow(
                trackExternalUuid = uuid,
                versionUuid = uuid,
                lineKey = lineKey,
                pointKey = pointKey,
                createdAt = IMPORTED_AT,
            )

        /** The healthy database: one pack covering both lines, one hidden marker. */
        fun rawOf(
            pack: MigrationGrammarPackExportRow = packRow(CURRENT_FINGERPRINT),
            packs: List<MigrationGrammarPackExportRow> = listOf(pack),
            lines: List<MigrationGrammarLineExportRow> = listOf(
                lineRow(LINE_1, 0, LINE_1_TEXT),
                lineRow(LINE_2, 1, LINE_2_TEXT),
            ),
            points: List<MigrationGrammarPointExportRow> = listOf(
                pointRow(LINE_1, "tense", "Hello", 1),
                pointRow(LINE_1, "tense", "world", 2),
                pointRow(LINE_2, "collocation", "Sing it", 1),
            ),
            hidden: List<MigrationHiddenGrammarPointExportRow> = listOf(
                hiddenRow(LINE_2, grammarPointKey(LINE_2, "collocation", "Sing it", 1)),
            ),
            lyrics: List<MigrationGrammarLyricLineExportRow> = listOf(
                lyricRow(0, LINE_1_TEXT),
                lyricRow(1, LINE_2_TEXT),
            ),
            orphanRowCount: Int = 0,
        ) = MigrationGrammarRawSnapshot(
            packs = packs,
            lines = lines,
            points = points,
            hiddenPoints = hidden,
            lyricLines = lyrics,
            orphanRowCount = orphanRowCount,
        )

        fun point(type: String, quote: String, order: Int) = ExportedGrammarPoint(
            type = type,
            quote = quote,
            explanation = "A point about $quote.",
            order = order,
            pointKey = grammarPointKey(LINE_1, type, quote, order),
        )

        fun line(
            lineKey: String = LINE_1,
            lineOrder: Int = 0,
            points: List<ExportedGrammarPoint> = emptyList(),
        ) = ExportedGrammarLine(
            lineKey = lineKey,
            lineOrder = lineOrder,
            text = LINE_1_TEXT,
            textHash = textHash(LINE_1_TEXT),
            language = "en",
            points = points,
        )

        /** The smallest consistent pack the byte-level expectation pins. */
        fun minimalPack() = ExportedGrammarPack(
            metadata = ExportedGrammarPackMetadata(
                trackExternalUuid = TRACK_UUID,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = SOURCE,
                model = null,
                promptVersion = null,
                explanationLanguage = null,
                lyricsFingerprint = "fp",
                trackFingerprint = TRACK_FINGERPRINT,
                primaryLanguage = null,
                batchIndex = null,
                batchTotal = null,
                packGeneratedAt = null,
                importedAt = IMPORTED_AT,
            ),
            lines = listOf(line(points = emptyList())),
            hiddenPointKeys = emptyList(),
            stateAtExport = READY_STATE,
        )

        fun minimalPackWithPoint(
            point: ExportedGrammarPoint,
            stateAtExport: String = READY_STATE,
        ) = minimalPack().copy(
            lines = listOf(line(points = listOf(point))),
            stateAtExport = stateAtExport,
        )
    }

    /** Fake DAO: the aggregation is pure, so a device is not needed to drive it. */
    private class FakeMigrationGrammarExportDao(
        private val raw: MigrationGrammarRawSnapshot,
    ) : MigrationGrammarExportDao {
        override suspend fun packRows(): List<MigrationGrammarPackExportRow> = raw.packs
        override suspend fun lineRows(): List<MigrationGrammarLineExportRow> = raw.lines
        override suspend fun pointRows(): List<MigrationGrammarPointExportRow> = raw.points
        override suspend fun hiddenPointRows(): List<MigrationHiddenGrammarPointExportRow> =
            raw.hiddenPoints
        override suspend fun lyricLineRows(): List<MigrationGrammarLyricLineExportRow> =
            raw.lyricLines
        override suspend fun orphanRowCount(): Int = raw.orphanRowCount
    }
}
