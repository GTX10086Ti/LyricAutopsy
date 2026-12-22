package com.lyricautopsy.app.lexicon

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class LexemeExtractionDefaultTest {
  @Test
  fun `interface default finishInitialPass does not extract`() = runBlocking {
    val extraction = object : LexemeExtraction {
      override suspend fun extractTrack(
        trackId: Long,
        versionUuid: String,
      ): LexemeExtractionResult = error("explicit extraction must not run")
    }

    val result = extraction.finishInitialPass(1L, "version")
    assertTrue(result is LexemeExtractionResult.NoPendingWork)
  }
}