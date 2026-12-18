package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.lexicon.EnglishLanguagePack
import com.lyricautopsy.app.lexicon.JapaneseLanguagePack
import com.lyricautopsy.app.model.SupportedLanguage
import java.util.Locale

/**
 * Ticket 06 · Database guide §3
 *
 * Pure, read-only dictionary import planning. Given the valid rows of a Ticket
 * 05 preview plus a snapshot of the existing imported dictionary (entries,
 * ordered senses and `dictionaryRevision`s), classify every unambiguous head as
 * an addition, update or retained match and compute the exact sense list that
 * would be committed. Nothing in this file reads or writes Room.
 *
 * Rules implemented here (shared with Ticket 07's resolution UI and Ticket 08's
 * membership writer):
 * - Identity is `(language, normalizedForm)` from [VocabularyHeadwordNormalizer];
 *   the same spelling in another language is a separate head, and *saw* never
 *   becomes *see*.
 * - Blank cells are absent: a head-only row preserves all existing senses, a
 *   blank pronunciation never clears a prior value and omitted fields stay.
 * - Exact duplicate incoming sense tuples collapse in input order; distinct
 *   tuples stay separate.
 * - One existing sense is patched with the supplied nonblank fields. A head
 *   with several senses matches exact tuples first, then only a unique
 *   compatible sense (part of speech, kana reading and meaning tie-breaks); an
 *   ambiguous or conflicting match is left unapplied and reported, never
 *   assigned to a different reading because row order changed.
 */

/** One ordered imported sense tuple; blank cells are normalized to `null`. */
data class VocabularySenseTuple(
    val partOfSpeech: String? = null,
    val meaning: String? = null,
    val ipa: String? = null,
    val reading: String? = null,
) {
    val isBlank: Boolean
        get() = partOfSpeech == null && meaning == null && ipa == null && reading == null

    /** Every stored nonblank field with its value, in a stable display order. */
    fun values(): List<Pair<VocabularyDictionaryField, String>> =
        buildList {
            partOfSpeech?.let { add(VocabularyDictionaryField.PART_OF_SPEECH to it) }
            meaning?.let { add(VocabularyDictionaryField.MEANING to it) }
            ipa?.let { add(VocabularyDictionaryField.IPA to it) }
            reading?.let { add(VocabularyDictionaryField.READING to it) }
        }

    fun valueOf(field: VocabularyDictionaryField): String? = when (field) {
        VocabularyDictionaryField.PART_OF_SPEECH -> partOfSpeech
        VocabularyDictionaryField.MEANING -> meaning
        VocabularyDictionaryField.IPA -> ipa
        VocabularyDictionaryField.READING -> reading
    }

    fun withField(field: VocabularyDictionaryField, value: String?): VocabularySenseTuple =
        when (field) {
            VocabularyDictionaryField.PART_OF_SPEECH -> copy(partOfSpeech = value)
            VocabularyDictionaryField.MEANING -> copy(meaning = value)
            VocabularyDictionaryField.IPA -> copy(ipa = value)
            VocabularyDictionaryField.READING -> copy(reading = value)
        }

    /** Compact human label for previews: `词性 · 释义 · IPA · 读音`. */
    fun label(): String =
        values().joinToString(" · ") { it.second }.ifEmpty { "（无释义）" }

    companion object {
        /** Trims every cell; blank becomes absent. */
        fun normalized(
            partOfSpeech: String?,
            meaning: String?,
            ipa: String?,
            reading: String?,
        ): VocabularySenseTuple = VocabularySenseTuple(
            partOfSpeech = partOfSpeech.clean(),
            meaning = meaning.clean(),
            ipa = ipa.clean(),
            reading = reading.clean(),
        )
    }
}

/** Imported dictionary fields that a preview compares, changes or retains. */
enum class VocabularyDictionaryField(val label: String) {
    PART_OF_SPEECH("词性"),
    MEANING("释义"),
    IPA("IPA"),
    READING("读音"),
}

/** One existing dictionary entry with its senses in `senseOrder`. */
data class VocabularyStoredEntry(
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val senses: List<VocabularySenseTuple>,
) {
    val identity: VocabularyHeadIdentity get() = VocabularyHeadIdentity(language, normalizedForm)

    companion object {
        fun of(
            language: String,
            normalizedForm: String,
            displayForm: String,
            senses: List<VocabularySenseTuple>,
        ): VocabularyStoredEntry = VocabularyStoredEntry(
            language = language,
            normalizedForm = normalizedForm,
            displayForm = displayForm,
            senses = senses.map { it.normalizedCopy() },
        )
    }
}

private fun VocabularySenseTuple.normalizedCopy(): VocabularySenseTuple =
    VocabularySenseTuple.normalized(partOfSpeech, meaning, ipa, reading)

/**
 * Prior dictionary state the plan was computed from: the entries for every
 * planned head (absent heads simply have no map entry) and the dictionary
 * revision of every language represented in the accepted rows. The write
 * transaction rechecks both before applying anything.
 */
data class VocabularyDictionarySnapshot(
    val entries: Map<VocabularyHeadIdentity, VocabularyStoredEntry> = emptyMap(),
    val revisions: Map<String, Long> = emptyMap(),
) {
    companion object {
        val EMPTY = VocabularyDictionarySnapshot()
    }
}

/** One per-field change of an existing sense, old → new. */
data class VocabularyDictionaryFieldChange(
    val senseIndex: Int,
    val field: VocabularyDictionaryField,
    val from: String?,
    val to: String,
)

/** One existing field value that stays as stored after the import. */
data class VocabularyRetainedValue(
    val senseIndex: Int,
    val field: VocabularyDictionaryField,
    val value: String,
)

enum class VocabularyDictionaryHeadStatus { ADDITION, UPDATED, RETAINED }

/** Planned outcome for one `(language, normalizedForm)` head. */
data class VocabularyDictionaryHeadPlan(
    val language: String,
    val normalizedForm: String,
    val proposedDisplayForm: String,
    val status: VocabularyDictionaryHeadStatus,
    val existedBefore: Boolean,
    val priorDisplayForm: String?,
    val priorSenses: List<VocabularySenseTuple>,
    val proposedSenses: List<VocabularySenseTuple>,
    val fieldChanges: List<VocabularyDictionaryFieldChange>,
    val addedSenses: List<VocabularySenseTuple>,
    val retainedValues: List<VocabularyRetainedValue>,
    val unresolvedReasons: List<String>,
    val sourceRowNumbers: List<Int>,
    val displayFormChanged: Boolean,
) {
    val identity: VocabularyHeadIdentity get() = VocabularyHeadIdentity(language, normalizedForm)

    /** True when committing this head would touch any dictionary row. */
    val hasChanges: Boolean
        get() = status == VocabularyDictionaryHeadStatus.ADDITION ||
            fieldChanges.isNotEmpty() ||
            addedSenses.isNotEmpty() ||
            proposedSenses != priorSenses ||
            displayFormChanged

    val hasUnresolved: Boolean get() = unresolvedReasons.isNotEmpty()
}

/** Every planned head of one language with its prior revision. */
data class VocabularyLanguageDictionaryPlan(
    val language: String,
    val priorRevision: Long,
    val heads: List<VocabularyDictionaryHeadPlan>,
) {
    val additions: List<VocabularyDictionaryHeadPlan> get() = heads.filter { !it.existedBefore }
    val matches: List<VocabularyDictionaryHeadPlan> get() = heads.filter { it.existedBefore }
    val updated: List<VocabularyDictionaryHeadPlan>
        get() = heads.filter { it.existedBefore && it.hasChanges }
    val retained: List<VocabularyDictionaryHeadPlan>
        get() = heads.filter { it.existedBefore && !it.hasChanges }
    val unresolved: List<VocabularyDictionaryHeadPlan> get() = heads.filter { it.hasUnresolved }
    val addedSenses: Int get() = heads.sumOf { it.addedSenses.size }
    val changedFields: Int get() = heads.sumOf { it.fieldChanges.size }
    val retainedValues: Int get() = heads.sumOf { it.retainedValues.size }
    val unresolvedTuples: Int get() = heads.sumOf { it.unresolvedReasons.size }

    /** True when applying this language plan changes at least one row. */
    val hasChanges: Boolean get() = heads.any { it.hasChanges }
}

/** Complete accepted snapshot for one dictionary-only import. */
data class VocabularyDictionaryPlan(
    val languages: List<VocabularyLanguageDictionaryPlan>,
    val priorSnapshot: VocabularyDictionarySnapshot,
) {
    val headIdentities: List<VocabularyHeadIdentity>
        get() = languages.flatMap { language ->
            language.heads.map { VocabularyHeadIdentity(it.language, it.normalizedForm) }
        }

    val additions: Int get() = languages.sumOf { it.additions.size }
    val matches: Int get() = languages.sumOf { it.matches.size }
    val updated: Int get() = languages.sumOf { it.updated.size }
    val retained: Int get() = languages.sumOf { it.retained.size }
    val addedSenses: Int get() = languages.sumOf { it.addedSenses }
    val changedFields: Int get() = languages.sumOf { it.changedFields }
    val retainedValues: Int get() = languages.sumOf { it.retainedValues }
    val unresolved: Int get() = languages.sumOf { it.unresolvedTuples }
    val affectedLanguages: List<String> get() = languages.filter { it.hasChanges }.map { it.language }
    val hasChanges: Boolean get() = languages.any { it.hasChanges }

    fun summary(): VocabularyDictionaryAppliedSummary = VocabularyDictionaryAppliedSummary(
        languages = languages.map { language ->
            VocabularyLanguageAppliedSummary(
                language = language.language,
                additions = language.additions.size,
                matches = language.matches.size,
                updated = language.updated.size,
                retained = language.retained.size,
                addedSenses = language.addedSenses,
                changedFields = language.changedFields,
                retainedValues = language.retainedValues,
                unresolved = language.unresolvedTuples,
            )
        },
    )
}

/** Per-language applied counts shown after a committed import. */
data class VocabularyLanguageAppliedSummary(
    val language: String,
    val additions: Int,
    val matches: Int,
    val updated: Int,
    val retained: Int,
    val addedSenses: Int,
    val changedFields: Int,
    val retainedValues: Int,
    val unresolved: Int,
)

data class VocabularyDictionaryAppliedSummary(
    val languages: List<VocabularyLanguageAppliedSummary>,
) {
    val additions: Int get() = languages.sumOf { it.additions }
    val matches: Int get() = languages.sumOf { it.matches }
    val updated: Int get() = languages.sumOf { it.updated }
    val retained: Int get() = languages.sumOf { it.retained }
    val addedSenses: Int get() = languages.sumOf { it.addedSenses }
    val changedFields: Int get() = languages.sumOf { it.changedFields }
    val retainedValues: Int get() = languages.sumOf { it.retainedValues }
    val unresolved: Int get() = languages.sumOf { it.unresolved }
}

/** Result of confirming an accepted plan against the live database. */
sealed interface VocabularyDictionaryApplyOutcome {
    data class Applied(val summary: VocabularyDictionaryAppliedSummary) :
        VocabularyDictionaryApplyOutcome

    data class Stale(val reason: String) : VocabularyDictionaryApplyOutcome

    data class Failed(val reason: String) : VocabularyDictionaryApplyOutcome
}

/**
 * Search key stored beside a head for indexed prefix lookup: English folds
 * case/apostrophes, Japanese folds width and kana for candidates only. Identity
 * stays `normalizedForm`; this column is never a join key.
 */
fun vocabularySearchKey(language: SupportedLanguage, normalizedForm: String): String =
    when (language) {
        SupportedLanguage.ENGLISH -> EnglishLanguagePack.INSTANCE.normalize(normalizedForm)
        SupportedLanguage.JAPANESE -> JapaneseLanguagePack.INSTANCE.normalize(normalizedForm)
    }

fun vocabularySearchKey(languageTag: String, normalizedForm: String): String =
    SupportedLanguage.fromTag(languageTag)
        ?.let { vocabularySearchKey(it, normalizedForm) }
        ?: normalizedForm.lowercase(Locale.ROOT).trim()

/**
 * True when the live snapshot no longer matches the state the plan was built
 * from: any affected language revision moved (or an absent state row now has a
 * different revision) or any planned head's stored entry/senses changed.
 */
fun vocabularyDictionaryPlanIsStale(
    plan: VocabularyDictionaryPlan,
    liveRevisions: Map<String, Long>,
    liveEntries: Map<VocabularyHeadIdentity, VocabularyStoredEntry>,
): Boolean {
    for ((language, revision) in plan.priorSnapshot.revisions) {
        if ((liveRevisions[language] ?: 0L) != revision) return true
    }
    for (identity in plan.headIdentities) {
        if (liveEntries[identity] != plan.priorSnapshot.entries[identity]) return true
    }
    return false
}

/** Groups accepted rows by K, then builds one deterministic plan per language. */
fun buildVocabularyDictionaryPlan(
    validRows: List<VocabularyValidRow>,
    snapshot: VocabularyDictionarySnapshot,
): VocabularyDictionaryPlan {
    val grouped = LinkedHashMap<VocabularyHeadIdentity, MutableList<VocabularyValidRow>>()
    for (row in validRows) {
        val identity = VocabularyHeadIdentity(row.language.tag, row.normalizedForm)
        grouped.getOrPut(identity) { mutableListOf() } += row
    }
    val heads = grouped.map { (identity, rows) ->
        val existing = snapshot.entries[identity]?.let {
            VocabularyStoredEntry.of(
                language = it.language,
                normalizedForm = it.normalizedForm,
                displayForm = it.displayForm,
                senses = it.senses,
            )
        }
        planHead(identity, rows, existing)
    }
    val languageOrder = validRows.map { it.language.tag }.distinct()
    val languagePlans = languageOrder.map { language ->
        VocabularyLanguageDictionaryPlan(
            language = language,
            priorRevision = snapshot.revisions[language] ?: 0L,
            heads = heads.filter { it.language == language },
        )
    }
    return VocabularyDictionaryPlan(
        languages = languagePlans,
        priorSnapshot = VocabularyDictionarySnapshot(
            entries = snapshot.entries.mapValues { (_, entry) ->
                VocabularyStoredEntry.of(
                    entry.language,
                    entry.normalizedForm,
                    entry.displayForm,
                    entry.senses,
                )
            },
            revisions = snapshot.revisions,
        ),
    )
}

private fun planHead(
    identity: VocabularyHeadIdentity,
    rows: List<VocabularyValidRow>,
    existing: VocabularyStoredEntry?,
): VocabularyDictionaryHeadPlan {
    val displayForm = rows.first().displayForm.trim()
    val rowNumbers = rows.map { it.sourceRowNumber }
    val incoming = rows
        .map {
            VocabularySenseTuple.normalized(
                partOfSpeech = it.partOfSpeech,
                meaning = it.meaning,
                ipa = it.ipa,
                reading = it.reading,
            )
        }
        .filter { !it.isBlank }
        .distinct()

    if (existing == null) {
        return VocabularyDictionaryHeadPlan(
            language = identity.language,
            normalizedForm = identity.normalizedForm,
            proposedDisplayForm = displayForm,
            status = VocabularyDictionaryHeadStatus.ADDITION,
            existedBefore = false,
            priorDisplayForm = null,
            priorSenses = emptyList(),
            proposedSenses = incoming,
            fieldChanges = emptyList(),
            addedSenses = incoming,
            retainedValues = emptyList(),
            unresolvedReasons = emptyList(),
            sourceRowNumbers = rowNumbers,
            displayFormChanged = false,
        )
    }

    val prior = existing.senses.map { it.normalizedCopy() }
    val displayChanged = displayForm != existing.displayForm.trim()
    if (incoming.isEmpty()) {
        val changed = displayChanged
        return VocabularyDictionaryHeadPlan(
            language = identity.language,
            normalizedForm = identity.normalizedForm,
            proposedDisplayForm = displayForm,
            status = if (changed) {
                VocabularyDictionaryHeadStatus.UPDATED
            } else {
                VocabularyDictionaryHeadStatus.RETAINED
            },
            existedBefore = true,
            priorDisplayForm = existing.displayForm,
            priorSenses = prior,
            proposedSenses = prior,
            fieldChanges = emptyList(),
            addedSenses = emptyList(),
            retainedValues = retainedValuesOf(prior, prior),
            unresolvedReasons = emptyList(),
            sourceRowNumbers = rowNumbers,
            displayFormChanged = displayChanged,
        )
    }

    val merge = mergeSenses(prior, incoming)
    val changed = merge.senses != prior || displayChanged
    return VocabularyDictionaryHeadPlan(
        language = identity.language,
        normalizedForm = identity.normalizedForm,
        proposedDisplayForm = displayForm,
        status = if (changed) {
            VocabularyDictionaryHeadStatus.UPDATED
        } else {
            VocabularyDictionaryHeadStatus.RETAINED
        },
        existedBefore = true,
        priorDisplayForm = existing.displayForm,
        priorSenses = prior,
        proposedSenses = merge.senses,
        fieldChanges = merge.fieldChanges,
        addedSenses = merge.addedSenses,
        retainedValues = merge.retainedValues,
        unresolvedReasons = merge.unresolvedReasons,
        sourceRowNumbers = rowNumbers,
        displayFormChanged = displayChanged,
    )
}

private fun retainedValuesOf(
    prior: List<VocabularySenseTuple>,
    proposed: List<VocabularySenseTuple>,
): List<VocabularyRetainedValue> = buildList {
    for (index in prior.indices) {
        val next = proposed.getOrNull(index) ?: continue
        for ((field, value) in prior[index].values()) {
            if (next.valueOf(field) == value) {
                add(VocabularyRetainedValue(index, field, value))
            }
        }
    }
}

private class SenseMergeResult(
    val senses: List<VocabularySenseTuple>,
    val fieldChanges: List<VocabularyDictionaryFieldChange>,
    val addedSenses: List<VocabularySenseTuple>,
    val retainedValues: List<VocabularyRetainedValue>,
    val unresolvedReasons: List<String>,
)

private fun mergeSenses(
    existing: List<VocabularySenseTuple>,
    incoming: List<VocabularySenseTuple>,
): SenseMergeResult {
    // `working` only holds the original senses, in place; appended senses stay
    // in `added` so existing indices remain the stable display order.
    val working = existing.toMutableList()
    val used = BooleanArray(existing.size)
    val changes = mutableListOf<VocabularyDictionaryFieldChange>()
    val added = mutableListOf<VocabularySenseTuple>()
    val unresolved = mutableListOf<String>()
    val singleExisting = existing.size == 1

    // Exact tuples first, regardless of input order: a reordered file changes
    // nothing and never pairs a meaning with another reading.
    val remaining = mutableListOf<VocabularySenseTuple>()
    for (tuple in incoming) {
        val exactIndex = existing.indices.firstOrNull { !used[it] && existing[it] == tuple }
        if (exactIndex != null) {
            used[exactIndex] = true
        } else {
            remaining += tuple
        }
    }

    fun appendNew(tuple: VocabularySenseTuple) {
        if (working.none { it == tuple } && added.none { it == tuple }) added += tuple
    }

    fun patchExisting(index: Int, tuple: VocabularySenseTuple) {
        used[index] = true
        val before = working[index]
        var after = before
        for (field in VocabularyDictionaryField.entries) {
            val supplied = tuple.valueOf(field) ?: continue
            val old = before.valueOf(field)
            if (old != supplied) {
                after = after.withField(field, supplied)
                changes += VocabularyDictionaryFieldChange(index, field, old, supplied)
            }
        }
        working[index] = after
    }

    fun conflictsOnDiscriminator(stored: VocabularySenseTuple, tuple: VocabularySenseTuple): Boolean {
        val posConflict = tuple.partOfSpeech != null &&
            stored.partOfSpeech != null &&
            tuple.partOfSpeech != stored.partOfSpeech
        val readingConflict = tuple.reading != null &&
            stored.reading != null &&
            tuple.reading != stored.reading
        return posConflict || readingConflict
    }

    fun strictMatch(stored: VocabularySenseTuple, tuple: VocabularySenseTuple): Boolean {
        val posOk = tuple.partOfSpeech == null || tuple.partOfSpeech == stored.partOfSpeech
        val readingOk = tuple.reading == null || tuple.reading == stored.reading
        return posOk && readingOk
    }

    for (tuple in remaining) {
        if (singleExisting) {
            if (!used[0]) {
                patchExisting(0, tuple)
            } else {
                appendNew(tuple)
            }
            continue
        }
        val discriminated = tuple.partOfSpeech != null || tuple.reading != null
        if (!discriminated) {
            val unused = existing.indices.filter { !used[it] }
            if (unused.size == 1) {
                // Only one old sense is still available: an unambiguous target.
                patchExisting(unused.single(), tuple)
            } else {
                unresolved += "“${tuple.label()}”无法唯一匹配现有释义，已保留原释义待确认"
            }
            continue
        }
        val unusedIndices = existing.indices.filter { !used[it] }
        val strict = unusedIndices.filter { strictMatch(existing[it], tuple) }
        val strictWithMeaning = if (tuple.meaning != null) {
            strict.filter { existing[it].meaning == tuple.meaning }
        } else {
            strict
        }
        when {
            strictWithMeaning.size == 1 -> patchExisting(strictWithMeaning.single(), tuple)
            strict.size == 1 -> patchExisting(strict.single(), tuple)
            strict.size > 1 -> unresolved +=
                "“${tuple.label()}”匹配多个现有释义，已保留原释义待确认"
            else -> {
                val loose = unusedIndices.filter { !conflictsOnDiscriminator(existing[it], tuple) }
                when {
                    loose.size == 1 -> patchExisting(loose.single(), tuple)
                    loose.isEmpty() -> appendNew(tuple)
                    else -> unresolved +=
                        "“${tuple.label()}”匹配多个现有释义，已保留原释义待确认"
                }
            }
        }
    }

    val proposed = working + added
    return SenseMergeResult(
        senses = proposed,
        fieldChanges = changes,
        addedSenses = added.toList(),
        retainedValues = retainedValuesOf(existing, proposed),
        unresolvedReasons = unresolved,
    )
}

private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
