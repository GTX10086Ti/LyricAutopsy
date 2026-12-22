package com.lyricautopsy.app.vocabulary

import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularyDictionaryHeadInspectTest {
  @Test
  fun headPlanFieldChangeCarriesOldAndProposed() {
    val head = VocabularyDictionaryHeadPlan(
      language = "en",
      normalizedForm = "rain",
      proposedDisplayForm = "rain",
      status = VocabularyDictionaryHeadStatus.UPDATED,
      existedBefore = true,
      priorDisplayForm = "rain",
      priorSenses = listOf(VocabularySenseTuple(meaning = "雨")),
      proposedSenses = listOf(VocabularySenseTuple(meaning = "降雨")),
      fieldChanges = listOf(
        VocabularyDictionaryFieldChange(
          senseIndex = 0,
          field = VocabularyDictionaryField.MEANING,
          from = "雨",
          to = "降雨",
        ),
      ),
      addedSenses = emptyList(),
      retainedValues = emptyList(),
      unresolvedReasons = emptyList(),
      sourceRowNumbers = listOf(2),
      displayFormChanged = false,
    )
    assertTrue(head.fieldChanges.single().from == "雨")
    assertTrue(head.fieldChanges.single().to == "降雨")
  }
}