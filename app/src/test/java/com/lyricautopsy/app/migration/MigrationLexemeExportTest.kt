package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackInstallationState
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.MigrationLexemeExportDao
import com.lyricautopsy.app.data.MigrationLexemeRawSnapshot
import com.lyricautopsy.app.data.MigrationOccurrenceRow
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
 * T16.3 — the lexeme, occurrence and language-pack sections of the local
 * migration package.
 *
 * Pure Kotlin: no Android, no Room, no file. Where a database behaviour matters
 * (orphan occurrences, blank line keys) the source is driven through a fake
 * [MigrationLexemeExportDao], so the rejection path is exercised without a
 * device.
 */
class MigrationLexemeExportTest {
    // -----------------------------------------------------------------
    // AC1 — lexeme UUID, language and normalized form are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC1 lexeme UUID language and normalized form survive with every other field`() {
        val text = MigrationLexemeExport.encodeLexemes(listOf(englishLexeme()))
        val decoded = MigrationLexemeExport.decodeLexemes(text).single()

        assertEquals(englishLexeme(), decoded)
        assertEquals(EN_UUID, decoded.externalUuid)
        assertEquals("en", decoded.language)
        assertEquals("sake", decoded.normalizedForm)
        assertEquals("sake", decoded.displayForm)
        assertEquals("noun", decoded.partOfSpeech)
        assertEquals("/ˈsɑːkeɪ/", decoded.ipa)
        assertNull(decoded.reading)
        assertEquals("日本清酒", decoded.baseMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, decoded.meaningSource)
        assertEquals(1_700_000_000_000L, decoded.createdAt)

        // Stable identity only: no local row id may reach the document.
        listOf("\"lexemeId\"", "\"id\"", "\"occurrenceId\"", "\"lyricLineId\"").forEach { forbidden ->
            assertFalse("exported a local row id: $forbidden", text.contains(forbidden))
        }
        assertEquals(
            listOf(
                "externalUuid", "language", "normalizedForm", "displayForm",
                "partOfSpeech", "ipa", "reading", "baseMeaning", "meaningSource", "createdAt",
                "learnerCreated", "recallCue", "recognitionDefault",
            ),
            firstObjectKeys(text),
        )
    }

    @Test
    fun `AC1 optional lexeme fields are written as explicit null and read back as null`() {
        val bare = englishLexeme().copy(
            partOfSpeech = null,
            ipa = null,
            reading = null,
            baseMeaning = null,
            meaningSource = null,
        )
        val text = MigrationLexemeExport.encodeLexemes(listOf(bare))

        listOf("partOfSpeech", "ipa", "reading", "baseMeaning", "meaningSource").forEach { key ->
            assertTrue("缺少显式 null 的字段 '$key'", text.contains("\"$key\":null"))
        }
        assertEquals(bare, MigrationLexemeExport.decodeLexemes(text).single())
    }

    @Test
    fun `a minimal lexeme section has the exact expected text`() {
        // A literal expectation on purpose: key order and serialized form are
        // pinned here instead of being checked by the production reader, which
        // would happily agree with a matching change on both sides.
        val expected = "[{\"externalUuid\":\"lexeme-en-sake\",\"language\":\"en\"," +
            "\"normalizedForm\":\"sake\",\"displayForm\":\"sake\"," +
            "\"partOfSpeech\":\"noun\",\"ipa\":\"/ˈsɑːkeɪ/\",\"reading\":null," +
            "\"baseMeaning\":\"日本清酒\",\"meaningSource\":\"DICTIONARY\"," +
            "\"createdAt\":1700000000000,\"learnerCreated\":false," +
            "\"recallCue\":null,\"recognitionDefault\":1}]"

        // Non-ASCII text is written as-is, and an absent optional value is an
        // explicit `null` rather than a dropped key.
        assertEquals(expected, MigrationLexemeExport.encodeLexemes(listOf(englishLexeme())))
    }

    // -----------------------------------------------------------------
    // AC2 — surface, offsets and contextual meanings are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC2 occurrence surface offsets contextual meaning and provenance survive verbatim`() {
        val text = MigrationLexemeExport.encodeOccurrences(listOf(englishOccurrence()))
        val decoded = MigrationLexemeExport.decodeOccurrences(text).single()

        assertEquals(englishOccurrence(), decoded)
        assertEquals(EN_UUID, decoded.lexemeUuid)
        assertEquals(TRACK_UUID, decoded.trackUuid)
        assertEquals("en|I took a sip of sake|1", decoded.lineKey)
        assertEquals("en", decoded.language)
        assertEquals("sake", decoded.surface)
        assertEquals(15, decoded.utf16Start)
        assertEquals(19, decoded.utf16End)
        assertEquals("日本清酒", decoded.contextualMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, decoded.provenance)
        assertEquals(1_700_000_002_000L, decoded.createdAt)

        // The hit is attached by stable keys, never by a local id or a bare
        // line key that would collide across songs.
        assertTrue(text.contains("\"lexemeUuid\""))
        assertTrue(text.contains("\"trackUuid\""))
        assertTrue(text.contains("\"lineKey\""))
        assertEquals(
            listOf(
                "lexemeUuid", "trackUuid", "lineKey", "language", "surface",
                "utf16Start", "utf16End", "contextualMeaning", "provenance", "createdAt",
                "versionUuid", "manuallyAssigned",
            ),
            firstObjectKeys(text),
        )
    }

    @Test
    fun `AC2 offsets are not recomputed and a phrase span keeps its inner space`() {
        val phrase = englishOccurrence().copy(
            surface = "took a sip",
            utf16Start = 2,
            utf16End = 12,
        )
        val decoded = MigrationLexemeExport.decodeOccurrences(
            MigrationLexemeExport.encodeOccurrences(listOf(phrase)),
        ).single()

        assertEquals(2, decoded.utf16Start)
        assertEquals(12, decoded.utf16End)
        assertEquals("took a sip", decoded.surface)
        assertEquals(decoded.utf16End - decoded.utf16Start, decoded.surface.length)
    }

    @Test
    fun `AC2 an occurrence meaning never overwrites the lexeme base meaning`() {
        val snapshot = sampleSnapshot()
        val roundTripped = MigrationLexemeExport.decodeSnapshot(
            MigrationLexemeExport.sectionsOf(snapshot),
        )

        assertEquals(snapshot, roundTripped)
        val lexeme = roundTripped.lexemes.first { it.language == "en" }
        val occurrence = roundTripped.occurrences.first { it.language == "en" }
        assertEquals("日本清酒", lexeme.baseMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, lexeme.meaningSource)
        assertEquals("日本清酒", occurrence.contextualMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, occurrence.provenance)
    }

    // -----------------------------------------------------------------
    // AC3 — language-pack version and licence information are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC3 language pack version size license and installation state are preserved`() {
        val text = MigrationLexemeExport.encodeLanguagePacks(LANGUAGE_PACKS)
        val decoded = MigrationLexemeExport.decodeLanguagePacks(text)

        assertEquals(LANGUAGE_PACKS, decoded)
        val english = decoded.first { it.language == "en" }
        assertEquals("1.0.0", english.version)
        assertEquals(16_384L, english.sizeBytes)
        assertEquals("CC0-1.0（自建核心包）", english.license)
        assertEquals(LanguagePackInstallationState.INSTALLED.storageKey, english.installationState)
        assertEquals(1_700_000_000_000L, english.updatedAt)

        // A pack that is not installed must stay explicitly MISSING: hiding it
        // would let a reader believe the meanings came from installed assets.
        val japanese = decoded.first { it.language == "ja" }
        assertEquals(LanguagePackInstallationState.MISSING.storageKey, japanese.installationState)
        assertEquals("0.1.0-placeholder", japanese.version)
        assertNotEquals(english.installationState, japanese.installationState)
        assertEquals(
            listOf("language", "version", "sizeBytes", "license", "installationState", "updatedAt"),
            firstObjectKeys(text),
        )
    }

    // -----------------------------------------------------------------
    // AC4 — English and Japanese data remain distinguishable
    // -----------------------------------------------------------------

    @Test
    fun `AC4 the same head form in English and Japanese stays two lexemes`() {
        // The database identifies a head form by (language, normalizedForm), so
        // the very same written form can legitimately exist once per language.
        // An export that keyed on the form alone would merge them and hand a
        // learner one word's history to the other.
        val english = englishLexeme().copy(language = "en", normalizedForm = "sake", ipa = "/ˈsɑːkeɪ/")
        val japanese = japaneseLexeme().copy(
            externalUuid = "lexeme-ja-sake",
            language = "ja",
            normalizedForm = "sake",
            displayForm = "sake",
            ipa = null,
            reading = "さけ",
        )
        val roundTripped = MigrationLexemeExport.decodeSnapshot(
            MigrationLexemeExport.sectionsOf(
                MigrationLexemeExportSnapshot(
                    lexemes = listOf(english, japanese),
                    occurrences = listOf(
                        englishOccurrence(),
                        japaneseOccurrence().copy(lexemeUuid = "lexeme-ja-sake"),
                    ),
                    languagePacks = LANGUAGE_PACKS,
                ),
            ),
        )

        assertEquals(2, roundTripped.lexemes.size)
        assertEquals(listOf("en", "ja"), roundTripped.lexemes.map { it.language })
        assertEquals(
            listOf(EN_UUID, "lexeme-ja-sake"),
            roundTripped.lexemes.map { it.externalUuid },
        )
        assertNotEquals(
            roundTripped.lexemes[0].externalUuid,
            roundTripped.lexemes[1].externalUuid,
        )
        assertEquals(listOf("en", "ja"), roundTripped.occurrences.map { it.language })

        // Pronunciation data must not migrate across the language boundary:
        // English keeps IPA, Japanese keeps its kana reading.
        assertEquals("/ˈsɑːkeɪ/", roundTripped.lexemes[0].ipa)
        assertNull(roundTripped.lexemes[0].reading)
        assertNull(roundTripped.lexemes[1].ipa)
        assertEquals("さけ", roundTripped.lexemes[1].reading)
    }

    @Test
    fun `AC4 an occurrence that crosses its lexeme language is rejected`() {
        val crossed = englishOccurrence().copy(language = "ja")
        val reason = MigrationLexemeExport.rejectionReason(
            MigrationLexemeExportSnapshot(
                lexemes = listOf(englishLexeme()),
                occurrences = listOf(crossed),
                languagePacks = LANGUAGE_PACKS,
            ),
        )
        assertTrue(reason?.contains("不一致") == true)

        val thrown = assertThrows(JsonException::class.java) {
            MigrationLexemeExport.decodeSnapshot(
                MigrationLexemeExport.sectionsOf(
                    MigrationLexemeExportSnapshot(
                        lexemes = listOf(englishLexeme()),
                        occurrences = listOf(crossed),
                        languagePacks = LANGUAGE_PACKS,
                    ),
                ),
            )
        }
        assertTrue(
            "拒绝理由必须说明语言不一致：${thrown.message}",
            (thrown.message ?: "").contains("语言"),
        )
    }

    @Test
    fun `AC4 the same head form twice inside one language is rejected`() {
        val duplicate = japaneseLexeme().copy(externalUuid = "another-uuid", language = "ja")
        val reason = MigrationLexemeExport.rejectionReason(
            MigrationLexemeExportSnapshot(
                lexemes = listOf(japaneseLexeme(), duplicate),
                occurrences = emptyList(),
                languagePacks = LANGUAGE_PACKS,
            ),
        )
        assertTrue(
            "同一语言下的同形词条必须被拒绝：$reason",
            (reason ?: "").contains("normalizedForm"),
        )
    }

    // -----------------------------------------------------------------
    // Package integration — the three sections feed T16.1 unchanged
    // -----------------------------------------------------------------

    @Test
    fun `three sections round trip through the T16 1 manifest checksums and counts`() {
        val snapshot = sampleSnapshot()
        val sections = MigrationLexemeExport.sectionsOf(snapshot)
        assertEquals(
            listOf(
                MigrationSections.LEXEMES,
                MigrationSections.OCCURRENCES,
                MigrationSections.LANGUAGE_PACKS,
            ),
            sections.keys.toList(),
        )
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(2, summary.lexemes)
        assertEquals(2, summary.occurrences)
        assertEquals(2, summary.languagePacks)
        assertEquals(0, summary.tracks)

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

        assertFalse(decoded.isEmpty())
        assertEquals(sections, decoded.sections)
        assertTrue(MigrationChecksums.verify(decoded.sections, decoded.manifest.checksums).isEmpty())
        assertEquals(snapshot, MigrationLexemeExport.decodeSnapshot(decoded.sections))
    }

    @Test
    fun `T16 3 sections merge with the T16 2 sections in canonical order`() {
        val trackSnapshot = MigrationTrackExportSnapshot(
            tracks = listOf(trackExport()),
            lyricLines = emptyList(),
        )
        val sections = MigrationLexemeExport.sectionsOf(trackSnapshot, sampleSnapshot())

        assertEquals(
            listOf(
                MigrationSections.TRACKS,
                MigrationSections.LYRIC_VERSIONS,
                MigrationSections.LYRIC_LINES,
                MigrationSections.LEXEMES,
                MigrationSections.OCCURRENCES,
                MigrationSections.LANGUAGE_PACKS,
            ),
            sections.keys.toList(),
        )
        // T16.2's own section text is untouched by the merge.
        assertEquals(
            MigrationTrackExport.encodeTracks(trackSnapshot.tracks),
            sections.getValue(MigrationSections.TRACKS),
        )
        assertEquals("[]", sections.getValue(MigrationSections.LYRIC_LINES))

        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(1, summary.tracks)
        assertEquals(0, summary.lyricLines)
        assertEquals(2, summary.lexemes)
        assertEquals(2, summary.occurrences)
        assertEquals(2, summary.languagePacks)
    }

    @Test
    fun `a section encodes to identical text twice so the checksum is stable`() {
        val first = MigrationLexemeExport.sectionsOf(sampleSnapshot())
        val second = MigrationLexemeExport.sectionsOf(sampleSnapshot())

        assertEquals(first, second)
        assertEquals(MigrationChecksums.compute(first), MigrationChecksums.compute(second))
    }

    // -----------------------------------------------------------------
    // Malformed input is refused, never defaulted
    // -----------------------------------------------------------------

    @Test
    fun `a lexeme missing normalizedForm is rejected naming the field`() {
        val malformed = """
            [{
              "externalUuid": "$EN_UUID",
              "language": "en",
              "displayForm": "sake",
              "partOfSpeech": null,
              "ipa": null,
              "reading": null,
              "baseMeaning": null,
              "meaningSource": null,
              "createdAt": 1700000000000
            }]
        """.trimIndent()

        val thrown = assertThrows(JsonException::class.java) {
            MigrationLexemeExport.decodeLexemes(malformed)
        }
        assertTrue(
            "拒绝理由必须点名 normalizedForm：${thrown.message}",
            (thrown.message ?: "").contains("normalizedForm"),
        )
    }

    @Test
    fun `a mistyped offset is rejected naming the field`() {
        val malformed = """
            [{
              "lexemeUuid": "$EN_UUID",
              "trackUuid": "$TRACK_UUID",
              "lineKey": "en|line|1",
              "language": "en",
              "surface": "sake",
              "utf16Start": "15",
              "utf16End": 19,
              "contextualMeaning": null,
              "provenance": null,
              "createdAt": 1700000002000
            }]
        """.trimIndent()

        val thrown = assertThrows(JsonException::class.java) {
            MigrationLexemeExport.decodeOccurrences(malformed)
        }
        assertTrue(
            "拒绝理由必须点名 utf16Start：${thrown.message}",
            (thrown.message ?: "").contains("utf16Start"),
        )
    }

    @Test
    fun `an occurrence pointing at an unknown lexeme is rejected`() {
        val orphan =
            englishOccurrence().copy(lexemeUuid = "lexeme-not-in-this-package")
        val thrown = assertThrows(JsonException::class.java) {
            MigrationLexemeExport.decodeSnapshot(
                MigrationLexemeExport.sectionsOf(
                    MigrationLexemeExportSnapshot(
                        lexemes = listOf(englishLexeme()),
                        occurrences = listOf(orphan),
                        languagePacks = LANGUAGE_PACKS,
                    ),
                ),
            )
        }
        assertTrue(
            "拒绝理由必须点名不存在的词条：${thrown.message}",
            (thrown.message ?: "").contains("不存在"),
        )
    }

    @Test
    fun `an unknown installation state is rejected`() {
        val unknownState = LANGUAGE_PACKS.first().copy(installationState = "PROBABLY_INSTALLED")
        val reason = MigrationLexemeExport.rejectionReason(
            MigrationLexemeExportSnapshot(
                lexemes = listOf(englishLexeme()),
                occurrences = emptyList(),
                languagePacks = listOf(unknownState),
            ),
        )
        assertTrue(
            "拒绝理由必须说明安装状态非法：$reason",
            (reason ?: "").contains("installationState"),
        )
    }

    @Test
    fun `a duplicate occurrence identity is rejected`() {
        val duplicate = englishOccurrence()
        val reason = MigrationLexemeExport.rejectionReason(
            MigrationLexemeExportSnapshot(
                lexemes = listOf(englishLexeme()),
                occurrences = listOf(duplicate, duplicate),
                languagePacks = LANGUAGE_PACKS,
            ),
        )
        assertTrue(
            "同一行同一位置的重复出现必须被拒绝：$reason",
            (reason ?: "").contains("重复"),
        )
    }

    @Test
    fun `same range with a different lexeme uuid is reported as a position collision`() {
        val otherLexeme = englishLexeme().copy(
            externalUuid = "uuid-other",
            normalizedForm = "sip",
            displayForm = "sip",
        )
        val first = englishOccurrence()
        val second = first.copy(lexemeUuid = "uuid-other")
        val reason = MigrationLexemeExport.rejectionReason(
            MigrationLexemeExportSnapshot(
                lexemes = listOf(englishLexeme(), otherLexeme),
                occurrences = listOf(first, second),
                languagePacks = LANGUAGE_PACKS,
            ),
        )
        assertTrue(
            "同一位置即使词条 UUID 不同也必须报告重复：$reason",
            (reason ?: "").contains("重复") && (reason ?: "").contains("UTF-16"),
        )

        // A different exclusive end is a different position and stays exportable.
        val differentEnd = first.copy(lexemeUuid = "uuid-other", utf16End = 20)
        assertNull(
            MigrationLexemeExport.rejectionReason(
                MigrationLexemeExportSnapshot(
                    lexemes = listOf(englishLexeme(), otherLexeme),
                    occurrences = listOf(first, differentEnd),
                    languagePacks = LANGUAGE_PACKS,
                ),
            ),
        )
    }

    // -----------------------------------------------------------------
    // The database seam refuses instead of dropping rows
    // -----------------------------------------------------------------

    @Test
    fun `export refuses when an occurrence lost its lyric line`() {
        val snapshot = rawSnapshot(orphanOccurrenceCount = 2)
        val thrown = assertThrows(MigrationLexemeExportRejection::class.java) {
            runBlocking { RoomMigrationLexemeExportSource(FakeDao(snapshot)).snapshot() }
        }
        assertTrue(
            "拒绝理由必须说明哪一类数据丢失：${thrown.message}",
            (thrown.message ?: "").contains("出现位置"),
        )
    }

    @Test
    fun `export refuses an occurrence with a blank line key`() {
        val snapshot = rawSnapshot().let { raw ->
            raw.copy(
                occurrences = raw.occurrences.map { it.copy(lineKey = "") },
            )
        }
        val thrown = assertThrows(MigrationLexemeExportRejection::class.java) {
            runBlocking { RoomMigrationLexemeExportSource(FakeDao(snapshot)).snapshot() }
        }
        assertTrue(
            "拒绝理由必须点名 lineKey：${thrown.message}",
            (thrown.message ?: "").contains("lineKey"),
        )
    }

    @Test
    fun `the database seam exports stable keys for both languages and no local ids`() = runBlocking {
        val snapshot = RoomMigrationLexemeExportSource(FakeDao(rawSnapshot())).snapshot()

        assertEquals(2, snapshot.lexemes.size)
        assertEquals(2, snapshot.occurrences.size)
        assertEquals(2, snapshot.languagePacks.size)
        val sections = MigrationLexemeExport.sectionsOf(snapshot)
        val text = sections.values.joinToString("\n")
        listOf("\"lexemeId\"", "\"lyricLineId\"", "\"occurrenceId\":").forEach { forbidden ->
            assertFalse("exported a local row id: $forbidden", text.contains(forbidden))
        }
        assertEquals(
            listOf(EN_UUID, JA_UUID),
            MigrationLexemeExport.decodeLexemes(sections.getValue(MigrationSections.LEXEMES))
                .map { it.externalUuid },
        )
        assertEquals(
            listOf("en", "ja"),
            MigrationLexemeExport.decodeOccurrences(
                sections.getValue(MigrationSections.OCCURRENCES),
            ).map { it.language },
        )
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private class FakeDao(private val raw: MigrationLexemeRawSnapshot) :
        MigrationLexemeExportDao {
        override suspend fun lexemes(): List<LexemeEntity> = raw.lexemes

        override suspend fun occurrences(): List<MigrationOccurrenceRow> = raw.occurrences

        override suspend fun languagePacks(): List<LanguagePackEntity> = raw.languagePacks

        override suspend fun orphanOccurrenceCount(): Int = raw.orphanOccurrenceCount
    }

    private companion object {
        const val EN_UUID = "lexeme-en-sake"
        const val JA_UUID = "lexeme-ja-sake"
        const val TRACK_UUID = "track-stable-uuid"
        const val JA_LINE_KEY = "ja|酒を飲む|1"

        fun englishLexeme() = ExportedLexeme(
            externalUuid = EN_UUID,
            language = "en",
            normalizedForm = "sake",
            displayForm = "sake",
            partOfSpeech = "noun",
            ipa = "/ˈsɑːkeɪ/",
            reading = null,
            baseMeaning = "日本清酒",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
            createdAt = 1_700_000_000_000L,
        )

        fun japaneseLexeme() = ExportedLexeme(
            externalUuid = JA_UUID,
            language = "ja",
            normalizedForm = "酒",
            displayForm = "酒",
            partOfSpeech = "名詞",
            ipa = null,
            reading = "さけ",
            baseMeaning = "清酒",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
            createdAt = 1_700_000_000_500L,
        )

        fun englishOccurrence() = ExportedOccurrence(
            lexemeUuid = EN_UUID,
            trackUuid = TRACK_UUID,
            lineKey = "en|I took a sip of sake|1",
            language = "en",
            surface = "sake",
            utf16Start = 15,
            utf16End = 19,
            contextualMeaning = "日本清酒",
            provenance = LexemeProvenance.DICTIONARY.storageKey,
            createdAt = 1_700_000_002_000L,
        )

        fun japaneseOccurrence() = ExportedOccurrence(
            lexemeUuid = JA_UUID,
            trackUuid = TRACK_UUID,
            lineKey = JA_LINE_KEY,
            language = "ja",
            surface = "酒",
            utf16Start = 0,
            utf16End = 1,
            contextualMeaning = null,
            provenance = null,
            createdAt = 1_700_000_002_500L,
        )

        val LANGUAGE_PACKS = listOf(
            ExportedLanguagePack(
                language = "en",
                version = "1.0.0",
                sizeBytes = 16_384L,
                license = "CC0-1.0（自建核心包）",
                installationState = LanguagePackInstallationState.INSTALLED.storageKey,
                updatedAt = 1_700_000_000_000L,
            ),
            ExportedLanguagePack(
                language = "ja",
                version = "0.1.0-placeholder",
                sizeBytes = 4_096L,
                license = "CC-BY-SA-4.0（占位，待真实词典发布时确认）",
                installationState = LanguagePackInstallationState.MISSING.storageKey,
                updatedAt = 1_700_000_000_100L,
            ),
        )

        fun sampleSnapshot() = MigrationLexemeExportSnapshot(
            lexemes = listOf(englishLexeme(), japaneseLexeme()),
            occurrences = listOf(englishOccurrence(), japaneseOccurrence()),
            languagePacks = LANGUAGE_PACKS,
        )

        fun trackExport() = ExportedTrack(
            externalUuid = TRACK_UUID,
            title = "Song A",
            artist = null,
            durationMs = null,
            primaryLanguage = "en",
            isMixedLanguage = true,
            sourceFingerprint = "fingerprint-a",
            createdAt = 1_700_000_000_000L,
            mediaSources = emptyList(),
        )

        /** Database-shaped snapshot: entities and pre-joined rows stay in `data`. */
        fun rawSnapshot(orphanOccurrenceCount: Int = 0) = MigrationLexemeRawSnapshot(
            lexemes = listOf(
                LexemeEntity(
                    lexemeId = 7L,
                    externalUuid = EN_UUID,
                    language = "en",
                    normalizedForm = "sake",
                    displayForm = "sake",
                    partOfSpeech = "noun",
                    ipa = "/ˈsɑːkeɪ/",
                    reading = null,
                    baseMeaning = "日本清酒",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1_700_000_000_000L,
                ),
                LexemeEntity(
                    lexemeId = 9L,
                    externalUuid = JA_UUID,
                    language = "ja",
                    normalizedForm = "酒",
                    displayForm = "酒",
                    partOfSpeech = "名詞",
                    ipa = null,
                    reading = "さけ",
                    baseMeaning = "清酒",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1_700_000_000_500L,
                ),
            ),
            occurrences = listOf(
                MigrationOccurrenceRow(
                    occurrenceId = 31L,
                    lexemeUuid = EN_UUID,
                    trackUuid = TRACK_UUID,
                    versionUuid = TRACK_UUID,
                    lineKey = "en|I took a sip of sake|1",
                    language = "en",
                    surface = "sake",
                    utf16Start = 15,
                    utf16End = 19,
                    contextualMeaning = "日本清酒",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1_700_000_002_000L,
                ),
                MigrationOccurrenceRow(
                    occurrenceId = 32L,
                    lexemeUuid = JA_UUID,
                    trackUuid = TRACK_UUID,
                    versionUuid = TRACK_UUID,
                    lineKey = JA_LINE_KEY,
                    language = "ja",
                    surface = "酒",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1_700_000_002_500L,
                ),
            ),
            languagePacks = listOf(
                LanguagePackEntity(
                    language = "en",
                    version = "1.0.0",
                    sizeBytes = 16_384L,
                    license = "CC0-1.0（自建核心包）",
                    installationState = LanguagePackInstallationState.INSTALLED.storageKey,
                    updatedAt = 1_700_000_000_000L,
                ),
                LanguagePackEntity(
                    language = "ja",
                    version = "0.1.0-placeholder",
                    sizeBytes = 4_096L,
                    license = "CC-BY-SA-4.0（占位，待真实词典发布时确认）",
                    installationState = LanguagePackInstallationState.MISSING.storageKey,
                    updatedAt = 1_700_000_000_100L,
                ),
            ),
            orphanOccurrenceCount = orphanOccurrenceCount,
        )

        fun firstObjectKeys(text: String): List<String> =
            ((Json.parse(text) as JsonValue.Arr).items.first() as JsonValue.Obj)
                .entries.keys.toList()
    }
}
