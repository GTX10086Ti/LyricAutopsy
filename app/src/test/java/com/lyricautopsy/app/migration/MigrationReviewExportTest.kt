package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationReviewEventExportRow
import com.lyricautopsy.app.data.MigrationReviewExportDao
import com.lyricautopsy.app.data.MigrationReviewRawSnapshot
import com.lyricautopsy.app.data.MigrationReviewStateExportRow
import com.lyricautopsy.app.review.ReviewRating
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
 * T16.5 — the `reviewStates` and `reviewEvents` sections of the local migration
 * package.
 *
 * Pure Kotlin: no Android, no Room, no file. Where database behaviour matters
 * (a lexeme with events but no state, an orphaned review row, events that share
 * an instant) the source is driven through a fake [MigrationReviewExportDao], so
 * the aggregation and the rejection paths are exercised without a device.
 */
class MigrationReviewExportTest {
    // -----------------------------------------------------------------
    // AC1 — each Lexeme Review State is preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC1 the reviewStates section has the exact expected text and key order`() {
        // A literal expectation on purpose: the fixed key order and the
        // serialized form are pinned here instead of being checked by the
        // production reader, which would happily agree with a matching change
        // on both sides.
        val expected = "[{\"lexemeUuid\":\"$ANNOTATED_UUID\",\"lastRating\":\"KNOW\"," +
            "\"lastReviewedAt\":1700000400000,\"dueAt\":1700000700000," +
            "\"reviewCount\":2,\"updatedAt\":1700000400000}]"

        assertEquals(
            expected,
            MigrationReviewExport.encodeReviewStates(listOf(annotatedState())),
        )
    }

    @Test
    fun `AC1 a state keeps every scheduling field and its stable lexeme identity`() {
        val state = snapshotOf(rawSnapshotOf()).states.single()

        assertEquals(ANNOTATED_UUID, state.lexemeUuid)
        assertEquals(ReviewRating.KNOW.storageKey, state.lastRating)
        assertEquals(ANNOTATED_LAST_REVIEWED_AT, state.lastReviewedAt)
        assertEquals(ANNOTATED_DUE_AT, state.dueAt)
        assertEquals(2, state.reviewCount)
        assertEquals(ANNOTATED_LAST_REVIEWED_AT, state.updatedAt)
    }

    @Test
    fun `AC1 a lexeme without a state produces no row instead of a fabricated one`() {
        // `review_states` has one row per *reviewed* lexeme, so the untouched
        // lexeme and the events-only lexeme must both stay out of the section:
        // inventing a `dueAt` would claim a review that never happened.
        val snapshot = snapshotOf(rawSnapshotOf())

        assertEquals(listOf(ANNOTATED_UUID), snapshot.states.map { it.lexemeUuid })
        assertFalse(snapshot.states.any { it.lexemeUuid == SIP_UUID })
        assertFalse(snapshot.states.any { it.lexemeUuid == UNTOUCHED_UUID })
        // The events-only lexeme still contributes its history.
        assertTrue(snapshot.events.any { it.lexemeUuid == SIP_UUID })
    }

    @Test
    fun `AC1 two states for one stable lexeme are rejected instead of merged`() {
        val text = MigrationReviewExport.encodeReviewStates(
            listOf(annotatedState(), annotatedState().copy(dueAt = ANNOTATED_DUE_AT + 1)),
        )

        val failure = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeSnapshot(
                mapOf(
                    MigrationSections.REVIEW_STATES to text,
                    MigrationSections.REVIEW_EVENTS to sampleEventsText(),
                ),
            )
        }
        assertTrue(failure.message.orEmpty().contains("重复"))
        assertTrue(failure.message.orEmpty().contains(ANNOTATED_UUID))
    }

    @Test
    fun `AC1 the sections expose no local row id and only the two review sections`() {
        val sections = MigrationReviewExport.sectionsOf(sampleSnapshot())

        assertEquals(
            setOf(MigrationSections.REVIEW_STATES, MigrationSections.REVIEW_EVENTS),
            sections.keys,
        )
        val text = sections.values.joinToString("\n")
        listOf("lexemeId", "eventId", "rowId", "\"id\"").forEach { forbidden ->
            assertFalse("复习段泄漏了本地 row id：$forbidden", text.contains(forbidden))
        }
        assertEquals(
            MigrationReviewExport.encodeReviewEvents(sampleSnapshot().events),
            sections.getValue(MigrationSections.REVIEW_EVENTS),
        )
    }

    // -----------------------------------------------------------------
    // AC2 — event order, ratings and algorithm versions are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC2 events are exported in occurrence order`() {
        // The fake DAO returns them out of order on purpose: the aggregation must
        // restore the sequence, not trust the read order.
        val events = snapshotOf(
            rawSnapshotOf(
                events = listOf(
                    eventRow("event-late", ANNOTATED_UUID, occurredAt = 1_700_000_400_000L),
                    eventRow("event-early", ANNOTATED_UUID, occurredAt = 1_700_000_300_000L),
                    eventRow("event-middle", SIP_UUID, occurredAt = 1_700_000_350_000L),
                ),
            ),
        ).events

        assertEquals(
            listOf("event-early", "event-middle", "event-late"),
            events.map { it.externalUuid },
        )
        assertEquals(
            listOf(1_700_000_300_000L, 1_700_000_350_000L, 1_700_000_400_000L),
            events.map { it.occurredAt },
        )
    }

    @Test
    fun `AC2 events sharing an instant keep their history order`() {
        // Two judgements confirmed in the same millisecond: `occurredAt` alone
        // cannot order them, so the database's row order is the sequence and the
        // export must keep it byte for byte.
        val sameInstant = 1_700_000_320_000L
        val events = snapshotOf(
            rawSnapshotOf(
                events = listOf(
                    eventRow("event-first", ANNOTATED_UUID, occurredAt = sameInstant),
                    eventRow("event-second", ANNOTATED_UUID, occurredAt = sameInstant),
                ),
            ),
        ).events

        assertEquals(listOf("event-first", "event-second"), events.map { it.externalUuid })
        // And the order survives a codec round trip as array order.
        assertEquals(
            listOf("event-first", "event-second"),
            MigrationReviewExport.decodeReviewEvents(
                MigrationReviewExport.encodeReviewEvents(events),
            ).map { it.externalUuid },
        )
    }

    @Test
    fun `AC2 the reviewEvents section has the exact expected text and key order`() {
        // Same reason as the reviewStates golden: the serialized form and the
        // fixed key order are pinned literally, so reordering the map or
        // escaping a non-ASCII value fails here instead of passing silently.
        val event = ExportedReviewEvent(
            lexemeUuid = "lexeme-词条",
            externalUuid = "event-1",
            initialRating = ReviewRating.FUZZY.storageKey,
            finalRating = ReviewRating.KNOW.storageKey,
            wasRerated = true,
            detailOpened = false,
            occurredAt = 1_700_000_300_000L,
            responseTimeMs = null,
            schedulerVersion = "fsrs-v1",
        )
        val expected = "[{\"lexemeUuid\":\"lexeme-词条\",\"externalUuid\":\"event-1\"," +
            "\"occurredAt\":1700000300000,\"initialRating\":\"FUZZY\"," +
            "\"finalRating\":\"KNOW\",\"wasRerated\":true,\"detailOpened\":false," +
            "\"responseTimeMs\":null,\"schedulerVersion\":\"fsrs-v1\"}]"

        assertEquals(expected, MigrationReviewExport.encodeReviewEvents(listOf(event)))
    }

    @Test
    fun `AC2 ratings stay review storage keys and a rerating keeps both values`() {
        val event = snapshotOf(rawSnapshotOf())
            .events
            .single { it.externalUuid == "event-rerated" }

        assertEquals(ReviewRating.FUZZY.storageKey, event.initialRating)
        assertEquals(ReviewRating.KNOW.storageKey, event.finalRating)
        assertTrue(event.wasRerated)
        // The storage key is the database value, not the UI slug.
        assertNotEquals(ReviewRating.KNOW.slug, event.finalRating)
        assertEquals(
            ReviewRating.KNOW,
            ReviewRating.fromStorageKey(event.finalRating),
        )
    }

    @Test
    fun `AC2 every scheduler version survives verbatim including legacy`() {
        val events = snapshotOf(rawSnapshotOf()).events

        assertEquals(
            listOf("legacy", "fsrs-v1", "fsrs-v1"),
            events.map { it.schedulerVersion },
        )
        // A legacy row is frozen history, not a value the export may upgrade.
        val text = MigrationReviewExport.encodeReviewEvents(events)
        assertTrue(text.contains("\"schedulerVersion\":\"legacy\""))
        assertEquals(
            events.map { it.schedulerVersion },
            MigrationReviewExport.decodeReviewEvents(text).map { it.schedulerVersion },
        )
    }

    @Test
    fun `AC2 an event is identified by its own externalUuid`() {
        val text = MigrationReviewExport.encodeReviewEvents(sampleSnapshot().events)

        assertTrue(text.contains("\"externalUuid\":\"event-rerated\""))
        assertFalse(text.contains("eventId"))
        assertEquals(
            listOf("event-rerated", "event-forget", "event-plain"),
            MigrationReviewExport.decodeReviewEvents(text).map { it.externalUuid },
        )
    }

    // -----------------------------------------------------------------
    // AC3 — response time and rerating data are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC3 an unmeasured response time stays null and is never turned into zero`() {
        val snapshot = sampleSnapshot()
        val text = MigrationReviewExport.encodeReviewEvents(snapshot.events)

        assertTrue(text.contains("\"responseTimeMs\":null"))
        assertTrue(text.contains("\"responseTimeMs\":0"))
        assertTrue(text.contains("\"responseTimeMs\":2400"))

        val decoded = MigrationReviewExport.decodeReviewEvents(text)
        assertNull(decoded.single { it.externalUuid == "event-rerated" }.responseTimeMs)
        assertEquals(0L, decoded.single { it.externalUuid == "event-forget" }.responseTimeMs)
        assertEquals(2_400L, decoded.single { it.externalUuid == "event-plain" }.responseTimeMs)
        assertEquals(snapshot.events, decoded)
    }

    @Test
    fun `AC3 a negative response time is rejected but zero is a measurement`() {
        val reason = MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(
                states = emptyList(),
                events = listOf(event(ANNOTATED_UUID, "event-negative", responseTimeMs = -5L)),
            ),
        )
        assertTrue(reason.orEmpty().contains("responseTimeMs"))
        assertTrue(reason.orEmpty().contains("-5"))

        assertNull(
            MigrationReviewExport.rejectionReason(
                MigrationReviewExportSnapshot(
                    states = emptyList(),
                    events = listOf(event(ANNOTATED_UUID, "event-zero", responseTimeMs = 0L)),
                ),
            ),
        )
    }

    @Test
    fun `AC3 wasRerated and detailOpened survive every boolean combination`() {
        val know = ReviewRating.KNOW.storageKey
        val fuzzy = ReviewRating.FUZZY.storageKey
        val events = listOf(
            event(ANNOTATED_UUID, "e-ff", initial = know, final = know)
                .copy(wasRerated = false, detailOpened = false),
            event(ANNOTATED_UUID, "e-ft", initial = know, final = know)
                .copy(wasRerated = false, detailOpened = true),
            event(ANNOTATED_UUID, "e-tf", initial = know, final = fuzzy)
                .copy(wasRerated = true, detailOpened = false),
            event(ANNOTATED_UUID, "e-tt", initial = know, final = fuzzy)
                .copy(wasRerated = true, detailOpened = true),
        )

        val decoded = MigrationReviewExport.decodeReviewEvents(
            MigrationReviewExport.encodeReviewEvents(events),
        )

        assertEquals(listOf(false, false, true, true), decoded.map { it.wasRerated })
        assertEquals(listOf(false, true, false, true), decoded.map { it.detailOpened })
        assertEquals(events, decoded)
    }

    @Test
    fun `AC3 a detail that was never opened is not confused with an unmeasured response`() {
        // The two facts are independent: detailOpened = false says nothing about
        // the recall-shown → first-rating measurement.
        val neverOpened = event(ANNOTATED_UUID, "e-never-opened", responseTimeMs = 1_800L)
            .copy(detailOpened = false)

        val decoded = MigrationReviewExport.decodeReviewEvents(
            MigrationReviewExport.encodeReviewEvents(listOf(neverOpened)),
        ).single()

        assertFalse(decoded.detailOpened)
        assertEquals(1_800L, decoded.responseTimeMs)
    }

    // -----------------------------------------------------------------
    // AC4 — imported data can continue scheduling
    // -----------------------------------------------------------------

    @Test
    fun `AC4 encode then decode returns an equal snapshot`() {
        val snapshot = sampleSnapshot()
        val decoded = MigrationReviewExport.decodeSnapshot(
            MigrationReviewExport.sectionsOf(snapshot),
        )

        assertEquals(snapshot, decoded)
        // A second pass is byte-identical: the encoding is canonical.
        assertEquals(
            MigrationReviewExport.encodeReviewStates(snapshot.states),
            MigrationReviewExport.encodeReviewStates(decoded.states),
        )
        assertEquals(
            MigrationReviewExport.encodeReviewEvents(snapshot.events),
            MigrationReviewExport.encodeReviewEvents(decoded.events),
        )
    }

    @Test
    fun `AC4 the restore shapes keep scheduling data addressable by lexeme UUID`() {
        val restored = MigrationReviewExport.decodeSnapshot(
            MigrationReviewExport.sectionsOf(sampleSnapshot()),
        )

        val states = MigrationReviewExport.stateByLexemeUuid(restored.states)
        assertEquals(setOf(ANNOTATED_UUID), states.keys)
        assertEquals(ANNOTATED_DUE_AT, states.getValue(ANNOTATED_UUID).dueAt)
        assertEquals(ReviewRating.KNOW.storageKey, states.getValue(ANNOTATED_UUID).lastRating)
        assertEquals(2, states.getValue(ANNOTATED_UUID).reviewCount)

        val events = MigrationReviewExport.eventsByLexemeUuid(restored.events)
        assertEquals(setOf(ANNOTATED_UUID, SIP_UUID), events.keys)
        assertEquals(
            listOf("event-rerated", "event-plain"),
            events.getValue(ANNOTATED_UUID).map { it.externalUuid },
        )
        assertEquals(
            listOf("fsrs-v1"),
            events.getValue(SIP_UUID).map { it.schedulerVersion },
        )
        // A lexeme with no history is absent, not mapped to an empty list.
        assertFalse(events.containsKey(UNTOUCHED_UUID))
    }

    @Test
    fun `AC4 both sections survive a Manifest round trip with matching counts and checksums`() {
        val sections = MigrationReviewExport.sectionsOf(sampleSnapshot())
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(1, summary.reviewStates)
        assertEquals(3, summary.reviewEvents)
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

        assertEquals(
            setOf(MigrationSections.REVIEW_STATES, MigrationSections.REVIEW_EVENTS),
            decoded.sections.keys,
        )
        assertTrue(
            MigrationChecksums.verify(decoded.sections, decoded.manifest.checksums).isEmpty(),
        )
        assertEquals(1, decoded.manifest.dataSummary.reviewStates)
        assertEquals(3, decoded.manifest.dataSummary.reviewEvents)
        assertEquals(sampleSnapshot(), MigrationReviewExport.decodeSnapshot(decoded.sections))
    }

    @Test
    fun `AC4 the scheduling fields needed to continue are all present`() {
        // `dueAt` answers "when is it next due", `lastRating` answers "how was it
        // last judged", `reviewCount` drives the interval and `schedulerVersion`
        // says whose interval it is. Dropping any of them would make the restored
        // library schedule differently.
        val text = MigrationReviewExport.encodeReviewStates(sampleSnapshot().states)

        listOf("dueAt", "lastRating", "reviewCount", "lastReviewedAt", "updatedAt")
            .forEach { required ->
                assertTrue("reviewStates 段缺少调度字段：$required", text.contains(required))
            }
        val eventsText = MigrationReviewExport.encodeReviewEvents(sampleSnapshot().events)
        listOf("occurredAt", "initialRating", "finalRating", "schedulerVersion", "responseTimeMs")
            .forEach { required ->
                assertTrue("reviewEvents 段缺少调度字段：$required", eventsText.contains(required))
            }
    }

    // -----------------------------------------------------------------
    // Malformed input
    // -----------------------------------------------------------------

    @Test
    fun `a state without a stable lexemeUuid is rejected and a missing field is named`() {
        val blank = MigrationReviewExport.encodeReviewStates(
            listOf(annotatedState().copy(lexemeUuid = " ")),
        )
        val blankFailure = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeSnapshot(
                mapOf(
                    MigrationSections.REVIEW_STATES to blank,
                    MigrationSections.REVIEW_EVENTS to "[]",
                ),
            )
        }
        assertTrue(blankFailure.message.orEmpty().contains("lexemeUuid"))

        val missing = "[{\"lastRating\":\"KNOW\",\"lastReviewedAt\":1700000400000," +
            "\"dueAt\":1700000700000,\"reviewCount\":1,\"updatedAt\":1700000400000}]"
        val missingFailure = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeReviewStates(missing)
        }
        assertTrue(missingFailure.message.orEmpty().contains("lexemeUuid"))
    }

    @Test
    fun `an illegal rating storage key is rejected and names the field`() {
        val stateReason = MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(
                states = listOf(annotatedState().copy(lastRating = "MASTERED")),
                events = emptyList(),
            ),
        )
        assertTrue(stateReason.orEmpty().contains("lastRating"))
        assertTrue(stateReason.orEmpty().contains("MASTERED"))

        val initialReason = MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(
                states = emptyList(),
                events = listOf(event(ANNOTATED_UUID, "e-bad", initial = "REMEMBER")),
            ),
        )
        assertTrue(initialReason.orEmpty().contains("initialRating"))

        val finalReason = MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(
                states = emptyList(),
                events = listOf(event(ANNOTATED_UUID, "e-bad").copy(finalRating = "FORGOT")),
            ),
        )
        assertTrue(finalReason.orEmpty().contains("finalRating"))

        // The key is matched exactly, not trimmed: a padded value would be
        // exported and re-imported verbatim while the message claims only the
        // three bare keys are allowed.
        listOf(" KNOW", "KNOW ", " know ", "KNOW\t").forEach { padded ->
            listOf(
                MigrationReviewExportSnapshot(
                    states = listOf(annotatedState().copy(lastRating = padded)),
                    events = emptyList(),
                ) to "lastRating",
                MigrationReviewExportSnapshot(
                    states = emptyList(),
                    events = listOf(event(ANNOTATED_UUID, "e-padded", initial = padded)),
                ) to "initialRating",
                MigrationReviewExportSnapshot(
                    states = emptyList(),
                    events = listOf(
                        event(ANNOTATED_UUID, "e-padded").copy(finalRating = padded),
                    ),
                ) to "finalRating",
            ).forEach { (snapshot, field) ->
                val reason = MigrationReviewExport.rejectionReason(snapshot)
                assertTrue(
                    "$field=\"$padded\" 必须被拒绝：$reason",
                    reason.orEmpty().contains(field),
                )
            }
        }
    }

    @Test
    fun `a negative reviewCount and a non-positive timestamp are rejected by field`() {
        val countReason = MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(
                states = listOf(annotatedState().copy(reviewCount = -1)),
                events = emptyList(),
            ),
        )
        assertTrue(countReason.orEmpty().contains("reviewCount"))

        listOf(0L, -1L).forEach { invalid ->
            listOf(
                "dueAt" to annotatedState().copy(dueAt = invalid),
                "lastReviewedAt" to annotatedState().copy(lastReviewedAt = invalid),
                "updatedAt" to annotatedState().copy(updatedAt = invalid),
            ).forEach { (field, state) ->
                val reason = MigrationReviewExport.rejectionReason(
                    MigrationReviewExportSnapshot(states = listOf(state), events = emptyList()),
                )
                assertTrue(
                    "$field=$invalid 必须被拒绝并点名字段：$reason",
                    reason.orEmpty().contains(field) &&
                        reason.orEmpty().contains(invalid.toString()),
                )
            }

            val eventReason = MigrationReviewExport.rejectionReason(
                MigrationReviewExportSnapshot(
                    states = emptyList(),
                    events = listOf(event(ANNOTATED_UUID, "e-time", occurredAt = invalid)),
                ),
            )
            assertTrue(
                "occurredAt=$invalid 必须被拒绝并点名字段：$eventReason",
                eventReason.orEmpty().contains("occurredAt"),
            )
        }
    }

    @Test
    fun `a blank or duplicated event externalUuid is rejected`() {
        val blank = MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(
                states = emptyList(),
                events = listOf(event(ANNOTATED_UUID, " ")),
            ),
        )
        assertTrue(blank.orEmpty().contains("externalUuid"))

        val duplicateText = MigrationReviewExport.encodeReviewEvents(
            listOf(
                event(ANNOTATED_UUID, "event-same"),
                event(SIP_UUID, "event-same"),
            ),
        )
        val failure = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeSnapshot(
                mapOf(
                    MigrationSections.REVIEW_STATES to "[]",
                    MigrationSections.REVIEW_EVENTS to duplicateText,
                ),
            )
        }
        assertTrue(failure.message.orEmpty().contains("重复"))
        assertTrue(failure.message.orEmpty().contains("event-same"))
    }

    @Test
    fun `an event without a lexemeUuid is rejected`() {
        val reason = MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(
                states = emptyList(),
                events = listOf(event("", "event-orphan")),
            ),
        )
        assertTrue(reason.orEmpty().contains("lexemeUuid"))
    }

    @Test
    fun `a section that is not a JSON array and a mistyped field are rejected`() {
        assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeReviewStates("{\"states\":[]}")
        }

        val mistyped = "[{\"lexemeUuid\":\"$ANNOTATED_UUID\",\"lastRating\":\"KNOW\"," +
            "\"lastReviewedAt\":1700000400000,\"dueAt\":1700000700000," +
            "\"reviewCount\":\"2\",\"updatedAt\":1700000400000}]"
        val failure = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeReviewStates(mistyped)
        }
        assertTrue(failure.message.orEmpty().contains("reviewCount"))
    }

    @Test
    fun `a missing review section is rejected by name`() {
        val statesOnly = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeSnapshot(
                mapOf(MigrationSections.REVIEW_STATES to "[]"),
            )
        }
        assertTrue(statesOnly.message.orEmpty().contains(MigrationSections.REVIEW_EVENTS))

        val eventsOnly = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeSnapshot(
                mapOf(MigrationSections.REVIEW_EVENTS to "[]"),
            )
        }
        assertTrue(eventsOnly.message.orEmpty().contains(MigrationSections.REVIEW_STATES))
    }

    @Test
    fun `a reviewCount beyond Int range is rejected instead of wrapping`() {
        val text = "[{\"lexemeUuid\":\"$ANNOTATED_UUID\",\"lastRating\":\"KNOW\"," +
            "\"lastReviewedAt\":1700000400000,\"dueAt\":1700000700000," +
            "\"reviewCount\":5000000000,\"updatedAt\":1700000400000}]"

        val failure = assertThrows(JsonException::class.java) {
            MigrationReviewExport.decodeReviewStates(text)
        }
        assertTrue(failure.message.orEmpty().contains("reviewCount"))
    }

    @Test
    fun `an orphan review row refuses the export instead of being dropped silently`() {
        val failure = assertThrows(MigrationReviewExportRejection::class.java) {
            runBlocking {
                RoomMigrationReviewExportSource(
                    FakeMigrationReviewExportDao(rawSnapshotOf(orphanRowCount = 2)),
                ).snapshot()
            }
        }
        assertTrue(
            "拒绝理由必须说明有多少行找不到词条：${failure.message}",
            failure.message.orEmpty().contains("2 条"),
        )
        assertTrue(
            "拒绝理由必须点名复习状态与复习事件：${failure.message}",
            failure.message.orEmpty().contains("复习状态") &&
                failure.message.orEmpty().contains("复习事件"),
        )
    }

    @Test
    fun `a healthy snapshot is aggregated through the source unchanged`() {
        val snapshot = snapshotOf(rawSnapshotOf())

        assertEquals(sampleSnapshot(), snapshot)
        assertEquals(
            sampleSnapshot(),
            MigrationReviewExport.decodeSnapshot(MigrationReviewExport.sectionsOf(snapshot)),
        )
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun snapshotOf(raw: MigrationReviewRawSnapshot): MigrationReviewExportSnapshot =
        runBlocking {
            RoomMigrationReviewExportSource(FakeMigrationReviewExportDao(raw)).snapshot()
        }

    private fun sampleEventsText(): String =
        MigrationReviewExport.encodeReviewEvents(sampleSnapshot().events)

    private companion object {
        const val ANNOTATED_UUID = "lexeme-en-sake"
        const val SIP_UUID = "lexeme-en-sip"
        const val UNTOUCHED_UUID = "lexeme-en-linger"
        const val ANNOTATED_LAST_REVIEWED_AT = 1_700_000_400_000L
        const val ANNOTATED_DUE_AT = 1_700_000_700_000L

        fun annotatedState() = ExportedReviewState(
            lexemeUuid = ANNOTATED_UUID,
            lastRating = ReviewRating.KNOW.storageKey,
            lastReviewedAt = ANNOTATED_LAST_REVIEWED_AT,
            dueAt = ANNOTATED_DUE_AT,
            reviewCount = 2,
            updatedAt = ANNOTATED_LAST_REVIEWED_AT,
        )

        /** A rerated judgement with no measured response time. */
        fun reratedEvent() = ExportedReviewEvent(
            lexemeUuid = ANNOTATED_UUID,
            externalUuid = "event-rerated",
            initialRating = ReviewRating.FUZZY.storageKey,
            finalRating = ReviewRating.KNOW.storageKey,
            wasRerated = true,
            detailOpened = true,
            occurredAt = 1_700_000_300_000L,
            responseTimeMs = null,
            schedulerVersion = "legacy",
        )

        fun plainEvent() = ExportedReviewEvent(
            lexemeUuid = ANNOTATED_UUID,
            externalUuid = "event-plain",
            initialRating = ReviewRating.KNOW.storageKey,
            finalRating = ReviewRating.KNOW.storageKey,
            wasRerated = false,
            detailOpened = true,
            occurredAt = 1_700_000_400_000L,
            responseTimeMs = 2_400L,
            schedulerVersion = "fsrs-v1",
        )

        /** A lexeme with events but no state, and a measured 0 ms response. */
        fun forgetEvent() = ExportedReviewEvent(
            lexemeUuid = SIP_UUID,
            externalUuid = "event-forget",
            initialRating = ReviewRating.FORGET.storageKey,
            finalRating = ReviewRating.FORGET.storageKey,
            wasRerated = false,
            detailOpened = false,
            occurredAt = 1_700_000_350_000L,
            responseTimeMs = 0L,
            schedulerVersion = "fsrs-v1",
        )

        fun sampleSnapshot() = MigrationReviewExportSnapshot(
            states = listOf(annotatedState()),
            // Already in occurrence order (300s, 350s, 400s), as the export
            // produces it.
            events = listOf(reratedEvent(), forgetEvent(), plainEvent()),
        )

        fun event(
            lexemeUuid: String,
            externalUuid: String,
            initial: String = ReviewRating.KNOW.storageKey,
            final: String = ReviewRating.KNOW.storageKey,
            occurredAt: Long = 1_700_000_300_000L,
            responseTimeMs: Long? = 1_200L,
        ) = ExportedReviewEvent(
            lexemeUuid = lexemeUuid,
            externalUuid = externalUuid,
            initialRating = initial,
            finalRating = final,
            wasRerated = initial != final,
            detailOpened = true,
            occurredAt = occurredAt,
            responseTimeMs = responseTimeMs,
            schedulerVersion = "fsrs-v1",
        )

        fun eventRow(
            externalUuid: String,
            lexemeUuid: String,
            occurredAt: Long,
            responseTimeMs: Long? = 1_200L,
            schedulerVersion: String = "fsrs-v1",
            initialRating: String = ReviewRating.KNOW.storageKey,
            finalRating: String = ReviewRating.KNOW.storageKey,
            wasRerated: Boolean = false,
            detailOpened: Boolean = true,
        ) = MigrationReviewEventExportRow(
            lexemeUuid = lexemeUuid,
            externalUuid = externalUuid,
            initialRating = initialRating,
            finalRating = finalRating,
            wasRerated = wasRerated,
            detailOpened = detailOpened,
            occurredAt = occurredAt,
            responseTimeMs = responseTimeMs,
            schedulerVersion = schedulerVersion,
        )

        /** The healthy database, as the read-only DAO would return it. */
        fun rawSnapshotOf(
            events: List<MigrationReviewEventExportRow> = listOf(
                eventRow(
                    externalUuid = "event-rerated",
                    lexemeUuid = ANNOTATED_UUID,
                    occurredAt = 1_700_000_300_000L,
                    responseTimeMs = null,
                    schedulerVersion = "legacy",
                    initialRating = ReviewRating.FUZZY.storageKey,
                    finalRating = ReviewRating.KNOW.storageKey,
                    wasRerated = true,
                ),
                eventRow(
                    externalUuid = "event-plain",
                    lexemeUuid = ANNOTATED_UUID,
                    occurredAt = 1_700_000_400_000L,
                    responseTimeMs = 2_400L,
                ),
                eventRow(
                    externalUuid = "event-forget",
                    lexemeUuid = SIP_UUID,
                    occurredAt = 1_700_000_350_000L,
                    responseTimeMs = 0L,
                    initialRating = ReviewRating.FORGET.storageKey,
                    finalRating = ReviewRating.FORGET.storageKey,
                    detailOpened = false,
                ),
            ),
            orphanRowCount: Int = 0,
        ) = MigrationReviewRawSnapshot(
            states = listOf(
                MigrationReviewStateExportRow(
                    lexemeUuid = ANNOTATED_UUID,
                    lastRating = ReviewRating.KNOW.storageKey,
                    lastReviewedAt = ANNOTATED_LAST_REVIEWED_AT,
                    dueAt = ANNOTATED_DUE_AT,
                    reviewCount = 2,
                    updatedAt = ANNOTATED_LAST_REVIEWED_AT,
                ),
            ),
            events = events,
            orphanRowCount = orphanRowCount,
        )
    }

    /** Fake DAO: the aggregation is pure, so a device is not needed to drive it. */
    private class FakeMigrationReviewExportDao(
        private val raw: MigrationReviewRawSnapshot,
    ) : MigrationReviewExportDao {
        override suspend fun stateRows(): List<MigrationReviewStateExportRow> = raw.states
        override suspend fun eventRows(): List<MigrationReviewEventExportRow> = raw.events
        override suspend fun orphanRowCount(): Int = raw.orphanRowCount
    }
}
