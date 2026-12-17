package com.lyricautopsy.app.lyricimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ReviewedLyricsTest {
    @Test
    fun `translation offset is removed before start time is clamped`() {
        val withTranslationOffset = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]Go\t<-2000>走\n[00:03.00]Next",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "TAB",
        )
        val withoutTranslationOffset = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]Go\n[00:03.00]Next",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "TAB",
        )

        assertEquals(1_000L, withTranslationOffset.rows.first().startTimeMs)
        assertEquals(withoutTranslationOffset.rows.first().startTimeMs, withTranslationOffset.rows.first().startTimeMs)
    }

    @Test
    fun `translation offset recovery preserves file and original offsets repeated tags and inline times`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = "[offset:-500]\n" +
                "[00:01.00][00:02.00]<+250><00:02.00>Go\t<-2000>走\n" +
                "[00:03.00]Next",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "TAB",
        )

        assertEquals(listOf(750L, 1_750L, 2_500L), reviewed.rows.map { it.startTimeMs })
        assertEquals(listOf(1, 2, 3), reviewed.rows.map { it.lineOrder })
        assertEquals(listOf(listOf(1_750L), listOf(1_750L), emptyList<Long>()),
            reviewed.rows.map { it.originalInlineTimingMs })
    }

    @Test
    fun `genuinely negative recovered original start clamps to zero`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = "[offset:-5000]\n[00:01.00]Go\t<-2000>走\n[00:03.00]Next",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "TAB",
        )

        assertEquals(listOf(0L, 0L), reviewed.rows.map { it.startTimeMs })
        assertEquals(listOf(1, 2), reviewed.rows.map { it.lineOrder })
    }
    private val source = "\uFEFF[ti:日本語のタイトル]\r\n" +
        "  [00:01.00]Hello  \r\n" +
        "\r\n" +
        "[00:02.00]<00:02.50>World<00:03.00>\r\n" +
        "[00:04.00][00:05.00]Repeat\r\n"

    @Test
    fun `none rule keeps exact source rows offsets markers and whole originals`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Riverbend_Live.wav",
            lyricsFileName = "晚风双语.lrc",
        )

        assertEquals(source, reviewed.sourceText)
        assertEquals("NONE", reviewed.splitRule)
        assertEquals("Riverbend_Live.wav", reviewed.audioFileName)
        assertEquals("晚风双语.lrc", reviewed.lyricsFileName)
        assertEquals(listOf(1, 2, 3, 4), reviewed.rows.map { it.lineOrder })
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 5_000L), reviewed.rows.map { it.startTimeMs })
        assertEquals(listOf("Hello", "World", "Repeat", "Repeat"), reviewed.rows.map { it.normalizedOriginal })
        assertTrue(reviewed.rows.all { it.translationText == null })
        // Ticket 09: only the inline-tagged "World" row has a reliable span;
        // untagged rows keep null inlineRangesJson after mapping.
        assertEquals(
            listOf(LrcReliableSpan(0, 5, 2_500L)),
            reviewed.rows[1].reliableSpans,
        )
        assertTrue(listOf(reviewed.rows[0], reviewed.rows[2], reviewed.rows[3])
            .all { it.reliableSpans.isEmpty() })
        assertTrue(reviewed.rows.all { it.explicitEndTimeMs == null })

        // Metadata and blank source rows are skipped; raw row numbers stay one-based.
        assertEquals(listOf(2, 4, 5, 5), reviewed.rows.map { it.rawLineNumber })
        assertEquals("  [00:01.00]Hello  ", reviewed.rows[0].rawSourceRow)
        assertEquals("[00:02.00]<00:02.50>World<00:03.00>", reviewed.rows[1].rawSourceRow)
        assertEquals("[00:04.00][00:05.00]Repeat", reviewed.rows[2].rawSourceRow)
        assertEquals("[00:04.00][00:05.00]Repeat", reviewed.rows[3].rawSourceRow)

        // Source offsets are UTF-16 offsets into the exact decoded document.
        val helloRowStart = source.indexOf("  [00:01.00]Hello  ")
        assertEquals(helloRowStart, reviewed.rows[0].sourceRowStartOffset)
        assertEquals(helloRowStart + "  [00:01.00]Hello  ".length, reviewed.rows[0].sourceRowEndOffset)
        assertEquals("Hello", source.substring(reviewed.rows[0].sourceBodyStartOffset, reviewed.rows[0].sourceBodyEndOffset))

        val worldRowStart = source.indexOf("[00:02.00]<00:02.50>World<00:03.00>")
        assertEquals(worldRowStart, reviewed.rows[1].sourceRowStartOffset)
        assertEquals(
            "<00:02.50>World<00:03.00>",
            source.substring(reviewed.rows[1].sourceBodyStartOffset, reviewed.rows[1].sourceBodyEndOffset),
        )
        assertEquals(listOf("[00:02.00]", "<00:02.50>", "<00:03.00>"), reviewed.rows[1].sourceMarkers.map { it.tagText })
        assertEquals(
            listOf(
                LrcSourceMarkerKind.TIMESTAMP,
                LrcSourceMarkerKind.INLINE_TIME,
                LrcSourceMarkerKind.INLINE_TIME,
            ),
            reviewed.rows[1].sourceMarkers.map { it.kind },
        )
        assertEquals(listOf(2_000L, 2_500L, 3_000L), reviewed.rows[1].sourceMarkers.map { it.rawTimeMs })
        reviewed.rows[1].sourceMarkers.forEach { marker ->
            assertEquals(marker.tagText, source.substring(marker.sourceStartOffset, marker.sourceEndOffset))
        }
        assertEquals(listOf(2_500L, 3_000L), reviewed.rows[1].originalInlineTimingMs)

        // Multi-timestamp expansion shares one source row and all markers.
        assertEquals(
            listOf("[00:04.00]", "[00:05.00]"),
            reviewed.rows[2].sourceMarkers.map { it.tagText },
        )
        assertEquals(reviewed.rows[2].sourceRowStartOffset, reviewed.rows[3].sourceRowStartOffset)
        assertEquals(reviewed.rows[2].sourceMarkers, reviewed.rows[3].sourceMarkers)

        // Digest equals the documented lyrics-v1 calculation over these rows.
        assertEquals(
            LyricsContentFingerprint.calculate(source, reviewed.rows.map { it.toDigestRow() }),
            reviewed.contentFingerprint,
        )
        assertEquals(64, reviewed.contentFingerprint.length)
    }

    @Test
    fun `language detection uses originals only and per line languages stay independent of primary`() {
        val mixedSource = "[ti:日本語のタイトル]\n" +
            "[00:01.00]Hello there\n" +
            "[00:03.00]こんにちは\n" +
            "[00:05.00]世界\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = mixedSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = true,
        )

        assertEquals(listOf("en", "ja", "ja"), reviewed.lineLanguages)
        assertTrue(reviewed.isMixedLanguage)

        val corrected = reviewed.withLanguageConfirmation("en", false)
        assertEquals("en", corrected.primaryLanguage)
        assertFalse(corrected.isMixedLanguage)
        // Confirming another primary language never rewrites per-line languages.
        assertEquals(listOf("en", "ja", "ja"), corrected.lineLanguages)
        assertEquals(reviewed.rows, corrected.rows)
        assertEquals(reviewed.contentFingerprint, corrected.contentFingerprint)
        assertEquals(reviewed.sourceText, corrected.sourceText)

        val same = reviewed.withLanguageConfirmation("ja", true)
        assertTrue(same === reviewed)

        val englishOnly = ReviewedLyricsBuilder.build(
            sourceText = "[ti:夜]\n[00:01.00]Hello\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        assertEquals(listOf("en"), englishOnly.lineLanguages)
        assertEquals("en", LanguageDetectorForTest.primaryOf(mixedSource))
    }

    @Test
    fun `none keeps a tab separated bilingual line whole and does not split`() {
        val tabSource = "[00:12.00]Go\t走"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = tabSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )

        assertEquals(1, reviewed.rows.size)
        assertEquals("Go\t走", reviewed.rows.single().normalizedOriginal)
        assertNull(reviewed.rows.single().translationText)
        assertNotEquals(LyricsContentFingerprint.PUBLISHED_VECTOR_SHA256, reviewed.contentFingerprint)
        assertEquals(
            LyricsContentFingerprint.calculate(tabSource, listOf(LyricsDigestRow(12_000L, null, "Go\t走"))),
            reviewed.contentFingerprint,
        )
    }

    @Test
    fun `equivalent normalized sources and different filenames produce equal output`() {
        val withBomCrlf = "\uFEFF[00:01.00]Hello\r\n[00:03.00]World\r\n"
        val plainLf = "[00:01.00]Hello\n[00:03.00]World\n"
        val first = ReviewedLyricsBuilder.build(withBomCrlf, "a.flac", "a.lrc")
        val second = ReviewedLyricsBuilder.build(plainLf, "b.mp3", "b.lrc")

        assertEquals(first.rows.map { it.toDigestRow() }, second.rows.map { it.toDigestRow() })
        assertEquals(first.contentFingerprint, second.contentFingerprint)
    }

    @Test
    fun `invalid source cannot build a reviewed result`() {
        try {
            ReviewedLyricsBuilder.build("[00:xy]Bad", "a.flac", "a.lrc")
            fail("Expected invalid LRC to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("第 1 行"))
        }
    }

    @Test
    fun `tab and spaces rules split first valid boundary and keep unmatched originals whole`() {
        val tabSource = "[ti:夜]\n" +
            "[00:02.00]Go\t走\n" +
            "[00:03.00]No tab here\n" +
            "[00:04.00]A\t\tB\n" +
            "[00:05.00]Lead\t\n"
        val tab = ReviewedLyricsBuilder.build(
            sourceText = tabSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "TAB",
        )
        assertEquals("TAB", tab.splitRule)
        assertNull(tab.separator)
        assertEquals(4, tab.rows.size)
        assertEquals("Go", tab.rows[0].normalizedOriginal)
        assertEquals("走", tab.rows[0].translationText)
        assertEquals(2, tab.rows[0].translationRow)
        assertEquals(2, tab.rows[0].rawLineNumber)
        assertNull(tab.rows[1].translationText)
        assertNull(tab.rows[1].translationRow)
        assertEquals("No tab here", tab.rows[1].normalizedOriginal)
        assertEquals("A", tab.rows[2].normalizedOriginal)
        assertEquals("B", tab.rows[2].translationText)
        assertEquals("Lead", tab.rows[3].normalizedOriginal)
        assertNull(tab.rows[3].translationText)
        assertEquals(listOf("en", "en", "en", "en"), tab.lineLanguages)

        val spaceSource = "[00:01.00]Hold me close 抱紧我\n" +
            "[00:02.00]Hold me close  抱紧我\n" +
            "[00:03.00]Go   走\n" +
            "[00:04.00]Tab\t\tstill whole\n"
        val spaces = ReviewedLyricsBuilder.build(
            sourceText = spaceSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACES",
        )
        assertEquals("Hold me close 抱紧我", spaces.rows[0].normalizedOriginal)
        assertNull(spaces.rows[0].translationText)
        assertEquals("Hold me close", spaces.rows[1].normalizedOriginal)
        assertEquals("抱紧我", spaces.rows[1].translationText)
        assertEquals("Go", spaces.rows[2].normalizedOriginal)
        assertEquals("走", spaces.rows[2].translationText)
        assertEquals("Tab\t\tstill whole", spaces.rows[3].normalizedOriginal)
        assertNull(spaces.rows[3].translationText)
    }

    @Test
    fun `custom separator is literal preserves whitespace and treats regex punctuation literally`() {
        val slash = ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]Hold me close / 抱紧我\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = " / ",
        )
        assertEquals("CUSTOM", slash.splitRule)
        assertEquals(" / ", slash.separator)
        assertEquals("Hold me close", slash.rows.single().normalizedOriginal)
        assertEquals("抱紧我", slash.rows.single().translationText)
        assertEquals(1, slash.rows.single().translationRow)

        val spaceSeparator = ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]Go  走\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = "  ",
        )
        assertEquals("  ", spaceSeparator.separator)
        assertEquals("Go", spaceSeparator.rows.single().normalizedOriginal)
        assertEquals("走", spaceSeparator.rows.single().translationText)

        listOf(
            "." to "[00:01.00]a.b.c",
            "*" to "[00:01.00]Star * and ^ and [x]",
            "|" to "[00:01.00]A|B|C",
            "(" to "[00:01.00]Price (USD)",
            "[" to "[00:01.00]A [x]",
            "$" to "[00:01.00]Cost $5",
            "^" to "[00:01.00]x^2",
            "\\" to "[00:01.00]C:\\Music",
        ).forEach { (separator, source) ->
            val reviewed = ReviewedLyricsBuilder.build(
                sourceText = source,
                audioFileName = "song.wav",
                lyricsFileName = "song.lrc",
                splitRule = "CUSTOM",
                separator = separator,
            )
            assertEquals("separator $separator", separator, reviewed.separator)
            assertTrue("separator $separator should split", reviewed.rows.single().translationText != null)
        }

        val firstValid = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]|leading| A|B\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = "|",
        )
        // Leading separator has a blank left side, so the next valid boundary wins.
        assertEquals("|leading", firstValid.rows.single().normalizedOriginal)
        assertEquals("A|B", firstValid.rows.single().translationText)

        val unmatched = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]No separator here\n[00:02.00]trailing|\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = "|",
        )
        assertEquals("No separator here", unmatched.rows[0].normalizedOriginal)
        assertNull(unmatched.rows[0].translationText)
        assertEquals("trailing|", unmatched.rows[1].normalizedOriginal)
        assertNull(unmatched.rows[1].translationText)
    }

    @Test
    fun `empty custom separator is a recoverable error and blocks building`() {
        assertEquals(
            "请输入分隔符。",
            LyricSplitRules.validationError("CUSTOM", ""),
        )
        assertEquals(
            "请输入分隔符。",
            LyricSplitRules.validationError("CUSTOM", null),
        )
        assertNull(LyricSplitRules.validationError("CUSTOM", " / "))
        assertNull(LyricSplitRules.validationError("TAB", null))
        assertEquals(" / ", LyricSplitRules.storedSeparator("CUSTOM", " / "))
        assertNull(LyricSplitRules.storedSeparator("TAB", "/"))
        try {
            ReviewedLyricsBuilder.build(
                sourceText = "[00:01.00]Hello\n",
                audioFileName = "a.wav",
                lyricsFileName = "a.lrc",
                splitRule = "CUSTOM",
                separator = "",
            )
            fail("Expected empty custom separator to be rejected")
        } catch (error: IllegalArgumentException) {
            assertEquals("请输入分隔符。", error.message)
        }
    }

    @Test
    fun `translation-only markers stay out of original timing`() {
        val source = "[00:12.00]<00:12.20>Hold me close<00:12.60> | <00:13.00>抱紧我<00:13.50>\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = " | ",
        )
        val row = reviewed.rows.single()
        assertEquals("Hold me close", row.normalizedOriginal)
        assertEquals("抱紧我", row.translationText)
        assertEquals(listOf(12_200L, 12_600L), row.originalInlineTimingMs)

        val offsetOnlyInTranslation = ReviewedLyricsBuilder.build(
            sourceText = "[00:14.00]Hello | 你好<+500>\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = " | ",
        )
        val offsetRow = offsetOnlyInTranslation.rows.single()
        assertEquals("Hello", offsetRow.normalizedOriginal)
        assertEquals("你好", offsetRow.translationText)
        assertEquals(14_000L, offsetRow.startTimeMs)
        assertTrue(offsetRow.originalInlineTimingMs.isEmpty())
    }

    @Test
    fun `space boundary splits only at unique latin han transitions and ignores kana`() {
        val holdMeClose = ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]Hold me close 抱紧我\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertEquals("SPACE_BOUNDARY", holdMeClose.splitRule)
        assertNull(holdMeClose.separator)
        assertEquals("Hold me close", holdMeClose.rows.single().normalizedOriginal)
        assertEquals("抱紧我", holdMeClose.rows.single().translationText)
        assertEquals(1, holdMeClose.rows.single().translationRow)

        val reverse = ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]抱紧我 Hold me close\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertEquals("抱紧我", reverse.rows.single().normalizedOriginal)
        assertEquals("Hold me close", reverse.rows.single().translationText)

        val punctuation = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]Hello, 你好\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertEquals("Hello,", punctuation.rows.single().normalizedOriginal)
        assertEquals("你好", punctuation.rows.single().translationText)

        val trackNumber = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]Track 2 第二首\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertEquals("Track 2", trackNumber.rows.single().normalizedOriginal)
        assertEquals("第二首", trackNumber.rows.single().translationText)

        val competing = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]Hello 世界 Goodbye\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertEquals("Hello 世界 Goodbye", competing.rows.single().normalizedOriginal)
        assertNull(competing.rows.single().translationText)

        val hanKana = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]歌う うた\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertEquals("歌う うた", hanKana.rows.single().normalizedOriginal)
        assertNull(hanKana.rows.single().translationText)

        listOf(
            "かなGo 走",
            "走 Goかな",
            "A歌 B 走",
            "走 A歌 B",
        ).forEach { lyric ->
            val ambiguous = ReviewedLyricsBuilder.build(
                sourceText = "[00:01.00]$lyric\n",
                audioFileName = "song.wav",
                lyricsFileName = "song.lrc",
                splitRule = "SPACE_BOUNDARY",
            )
            assertEquals(lyric, ambiguous.rows.single().normalizedOriginal)
            assertNull(ambiguous.rows.single().translationText)
        }

        val ordinaryEnglish = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]we go home tonight\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertEquals("we go home tonight", ordinaryEnglish.rows.single().normalizedOriginal)
        assertNull(ordinaryEnglish.rows.single().translationText)

        val englishOnly = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]Hold me close\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertNull(englishOnly.rows.single().translationText)

        val hanOnly = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]抱紧我\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SPACE_BOUNDARY",
        )
        assertNull(hanOnly.rows.single().translationText)

        val noneKeepsWhole = ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]Hold me close 抱紧我\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        assertEquals("Hold me close 抱紧我", noneKeepsWhole.rows.single().normalizedOriginal)
        assertNull(noneKeepsWhole.rows.single().translationText)
    }

    @Test
    fun `published digest vector and different rules with equal output share the digest`() {
        val tab = ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]Go\t走",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "TAB",
        )
        assertEquals("Go", tab.rows.single().normalizedOriginal)
        assertEquals("走", tab.rows.single().translationText)
        assertEquals(
            """["lyrics-v1","[00:12.00]Go\t走",[[12000,null,"Go","走",[],[]]]]""",
            LyricsContentFingerprint.compactJson(
                "[00:12.00]Go\t走",
                tab.rows.map { it.toDigestRow() },
            ),
        )
        assertEquals(LyricsContentFingerprint.PUBLISHED_VECTOR_SHA256, tab.contentFingerprint)

        val source = "[00:12.00]Go  走\n"
        val spaces = ReviewedLyricsBuilder.build(source, "a.wav", "a.lrc", splitRule = "SPACES")
        val custom = ReviewedLyricsBuilder.build(
            source,
            "b.wav",
            "b.lrc",
            splitRule = "CUSTOM",
            separator = "  ",
        )
        assertEquals(spaces.rows.map { it.toDigestRow() }, custom.rows.map { it.toDigestRow() })
        assertEquals(spaces.contentFingerprint, custom.contentFingerprint)
        assertNotEquals(spaces.splitRule, custom.splitRule)
    }

    @Test
    fun `digest includes reliable spans once they exist`() {
        val source = "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home\n"
        val reviewed = ReviewedLyricsBuilder.build(source, "song.wav", "song.lrc")
        val row = reviewed.rows.single()
        assertEquals(3, row.reliableSpans.size)

        val json = LyricsContentFingerprint.compactJson(source, reviewed.rows.map { it.toDigestRow() })
        assertTrue(json.contains("[[0,19,12000],[20,22,12350],[23,27,12800]]"))
        assertEquals(
            LyricsContentFingerprint.calculate(source, reviewed.rows.map { it.toDigestRow() }),
            reviewed.contentFingerprint,
        )

        val bare = ReviewedLyricsBuilder.build("[00:12.00]Go\t走", "song.wav", "song.lrc", splitRule = "TAB")
        assertEquals(
            """["lyrics-v1","[00:12.00]Go\t走",[[12000,null,"Go","走",[],[]]]]""",
            LyricsContentFingerprint.compactJson(
                "[00:12.00]Go\t走", bare.rows.map { it.toDigestRow() },
            ),
        )
        assertEquals(LyricsContentFingerprint.PUBLISHED_VECTOR_SHA256, bare.contentFingerprint)
    }

    private object LanguageDetectorForTest {
        fun primaryOf(source: String): String? =
            com.lyricautopsy.app.language.LanguageDetector
                .detect(LrcParser.parse(source).let { (it as LrcParseOutcome.Success).result.lines.map { line -> line.text } })
                .primaryLanguage?.tag
    }

    @Test
    fun `storyboard same timestamp sample pairs six originals and five translations`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = StoryboardSamples.sameTimestampSource,
            audioFileName = "Riverbend_Live.wav",
            lyricsFileName = "同时间戳.lrc",
            splitRule = "SAME_TIME",
        )
        assertEquals("SAME_TIME", reviewed.splitRule)
        assertEquals(6, reviewed.rows.size)
        assertEquals(
            listOf(
                "The rain has left the avenue",
                "Hold me close",
                "Let the streetlights lead us home",
                "I remember every turn",
                "We follow the river",
                "Until the morning comes",
            ),
            reviewed.rows.map { it.normalizedOriginal },
        )
        assertEquals(
            listOf(
                "雨已离开长街",
                "抱紧我",
                "让街灯带我们回家",
                "每个转弯我都记得",
                null,
                "直到清晨来临",
            ),
            reviewed.rows.map { it.translationText },
        )
        assertEquals(listOf(3, 5, 7, 9, null, 12), reviewed.rows.map { it.translationRow })
        assertEquals("Hold me close", reviewed.rows[1].normalizedOriginal)
        assertEquals("抱紧我", reviewed.rows[1].translationText)
    }

    @Test
    fun `storyboard same timestamp source keeps eleven playable lines under none rule`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = StoryboardSamples.sameTimestampSource,
            audioFileName = "Riverbend_Live.wav",
            lyricsFileName = "同时间戳.lrc",
        )
        assertEquals(11, reviewed.rows.size)
        assertTrue(reviewed.rows.all { it.translationText == null })
    }

    @Test
    fun `storyboard adjacent untimed sample pairs six originals and five translations`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = StoryboardSamples.adjacentUntimedSource,
            audioFileName = "Riverbend_Live.wav",
            lyricsFileName = "相邻译文.lrc",
            splitRule = "UNTIMED_NEXT",
        )
        assertEquals("UNTIMED_NEXT", reviewed.splitRule)
        assertEquals(6, reviewed.rows.size)
        assertEquals(5, reviewed.rows.count { it.translationText != null })
        assertNull(reviewed.rows.single { it.normalizedOriginal == "We follow the river" }.translationText)
        assertEquals("抱紧我", reviewed.rows.single { it.normalizedOriginal == "Hold me close" }.translationText)
        assertEquals(5, reviewed.rows.single { it.normalizedOriginal == "Hold me close" }.translationRow)
    }

    @Test
    fun `untimed next applies one adjacent translation to every start of the original`() {
        val source = "[00:04.00][00:05.00]Repeat\n副歌译文\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "UNTIMED_NEXT",
        )
        assertEquals(2, reviewed.rows.size)
        assertEquals(listOf(4_000L, 5_000L), reviewed.rows.map { it.startTimeMs })
        assertEquals(listOf("Repeat", "Repeat"), reviewed.rows.map { it.normalizedOriginal })
        assertTrue(reviewed.rows.all { it.translationText == "副歌译文" })
        assertEquals(2, reviewed.rows.first().translationRow)
    }

    @Test
    fun `same time refuses a third row at the same effective start`() {
        val source = "[00:12.00]Hold me close\n" +
            "[00:12.00]抱紧我\n" +
            "[00:12.00]Third\n"
        val outcome = ReviewedLyricsBuilder.buildOutcome(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SAME_TIME",
        )
        assertTrue(outcome is ReviewedLyricsBuilder.BuildOutcome.RecoverableError)
        assertEquals(
            "第 3 行：同一时间戳下不支持额外的译文行。",
            (outcome as ReviewedLyricsBuilder.BuildOutcome.RecoverableError).message,
        )
    }

    @Test
    fun `untimed next rejects unpaired untimed text`() {
        val source = "[00:01.00]Hello\n" +
            "第一句译文\n" +
            "孤立的译文\n"
        val outcome = ReviewedLyricsBuilder.buildOutcome(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "UNTIMED_NEXT",
        )
        assertTrue(outcome is ReviewedLyricsBuilder.BuildOutcome.RecoverableError)
        assertTrue(
            (outcome as ReviewedLyricsBuilder.BuildOutcome.RecoverableError).message
                .contains("第 3 行"),
        )
    }

    @Test
    fun `same time pairs at effective milliseconds before clamping and applies offsets once`() {
        val source = "[offset:-12000]\n" +
            "[00:12.00]Zero one\n" +
            "[00:12.00]零一\n" +
            "[00:12.01]Near\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SAME_TIME",
        )

        // Both first rows have unclamped effective 0 and clamp to 0; the +10 ms
        // row is near but not equal, so it stays a separate untranslated original.
        assertEquals(2, reviewed.rows.size)
        assertEquals(listOf(0L, 10L), reviewed.rows.map { it.startTimeMs })
        assertEquals("Zero one", reviewed.rows[0].normalizedOriginal)
        assertEquals("零一", reviewed.rows[0].translationText)
        assertEquals(3, reviewed.rows[0].translationRow)
        assertEquals(2, reviewed.rows[0].rawLineNumber)
        assertEquals("Near", reviewed.rows[1].normalizedOriginal)
        assertNull(reviewed.rows[1].translationText)
        // The parser applied the global offset once; the splitter and mapper do not reapply it.
        assertEquals(0L, reviewed.rows[0].startTimeMs)
    }

    @Test
    fun `same time pairs after multi timestamp expansion ignoring metadata and empty markers`() {
        val source = "[ti:Title]\n[ar:Artist]\n" +
            "\n" +
            "[00:05.00][00:10.00]Chorus\n" +
            "\n" +
            "[00:05.00][00:10.00]副歌\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SAME_TIME",
        )

        assertEquals(2, reviewed.rows.size)
        assertEquals(listOf(5_000L, 10_000L), reviewed.rows.map { it.startTimeMs })
        assertEquals(listOf("Chorus", "Chorus"), reviewed.rows.map { it.normalizedOriginal })
        assertTrue(reviewed.rows.all { it.translationText == "副歌" })
        assertTrue(reviewed.rows.all { it.translationRow == 6 })
        assertEquals(listOf(4, 4), reviewed.rows.map { it.rawLineNumber })
        assertEquals(listOf(1, 2), reviewed.rows.map { it.lineOrder })
        assertEquals("Title", reviewed.parseResult.title)
        assertEquals("Artist", reviewed.parseResult.artist)
    }

    @Test
    fun `untimed next assigns line order after pairing and detection uses originals only`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = StoryboardSamples.adjacentUntimedSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "UNTIMED_NEXT",
        )

        assertEquals((1..6).toList(), reviewed.rows.map { it.lineOrder })
        assertEquals(6, reviewed.rows.size)
        assertEquals(5, reviewed.rows.count { it.translationText != null })
        // Chinese translations never create a zh line language.
        assertTrue(reviewed.lineLanguages.all { it == "en" })
        val unmatched = reviewed.rows.single { it.normalizedOriginal == "We follow the river" }
        assertNull(unmatched.translationText)
        assertNull(unmatched.translationRow)
        assertEquals("直到清晨来临", reviewed.rows.last().translationText)
        assertEquals(12, reviewed.rows.last().translationRow)
    }

    @Test
    fun `untimed next does not consume an empty row and keeps unmatched timed originals`() {
        val source = "[00:01.00]Hello\n" +
            "   \n" +
            "[00:03.00]World\n" +
            "你好\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "UNTIMED_NEXT",
        )

        assertEquals(2, reviewed.rows.size)
        assertEquals(listOf(1, 2), reviewed.rows.map { it.lineOrder })
        assertNull(reviewed.rows[0].translationText)
        assertEquals("World", reviewed.rows[1].normalizedOriginal)
        assertEquals("你好", reviewed.rows[1].translationText)
        assertEquals(4, reviewed.rows[1].translationRow)
    }

    @Test
    fun `near equal starts do not pair outside same time rule`() {
        val source = "[00:12.00]First\n[00:12.01]Second\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SAME_TIME",
        )
        assertEquals(2, reviewed.rows.size)
        assertNull(reviewed.rows[0].translationText)
        assertNull(reviewed.rows[1].translationText)

        val noneRule = ReviewedLyricsBuilder.build(source, "song.wav", "song.lrc")
        assertEquals(2, noneRule.rows.size)
    }

    @Test
    fun `clamped equal starts do not pair when unclamped millis differ`() {
        val source = "[offset:-12000]\n" +
            "[00:11.90]Earlier\n" +
            "[00:12.10]Later\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "SAME_TIME",
        )
        assertEquals(2, reviewed.rows.size)
        assertTrue(reviewed.rows.all { it.translationText == null })
    }

    @Test
    fun `adjacent untimed under none rule is a recoverable error with source row`() {
        val outcome = ReviewedLyricsBuilder.buildOutcome(
            sourceText = "[00:01.00]Hello\n译文行\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        assertTrue(outcome is ReviewedLyricsBuilder.BuildOutcome.RecoverableError)
        assertTrue(
            (outcome as ReviewedLyricsBuilder.BuildOutcome.RecoverableError).message
                .contains("第 2 行"),
        )
        assertTrue(outcome.message.contains("时间戳"))
    }

    private object StoryboardSamples {
        private val orig = listOf(
            "The rain has left the avenue",
            "Hold me close",
            "Let the streetlights lead us home",
            "I remember every turn",
            "We follow the river",
            "Until the morning comes",
        )
        private val cn = listOf(
            "雨已离开长街",
            "抱紧我",
            "让街灯带我们回家",
            "每个转弯我都记得",
            "",
            "直到清晨来临",
        )
        private val times = listOf(6, 12, 17, 22, 28, 34)

        private fun timestamp(seconds: Int): String =
            String.format("00:%02d.00", seconds)

        val sameTimestampSource: String = buildString {
            appendLine("[ti:晚风]")
            orig.indices.forEach { index ->
                val stamp = timestamp(times[index])
                appendLine("[$stamp]${orig[index]}")
                val translation = cn[index]
                if (translation.isNotEmpty()) {
                    appendLine("[$stamp]$translation")
                }
            }
        }

        val adjacentUntimedSource: String = buildString {
            appendLine("[ti:晚风]")
            orig.indices.forEach { index ->
                val stamp = timestamp(times[index])
                appendLine("[$stamp]${orig[index]}")
                val translation = cn[index]
                if (translation.isNotEmpty()) {
                    appendLine(translation)
                }
            }
        }
    }
}
