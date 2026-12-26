package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.lexicon.EnglishLanguagePack
import com.lyricautopsy.app.lexicon.JapaneseLanguagePack
import com.lyricautopsy.app.model.SupportedLanguage
import java.util.Locale

/**
 * Ticket 06 · 07 · Database guide §3
 *
 * Pure, read-only dictionary import planning. Given the valid rows of a Ticket
 * 05 preview plus a snapshot of the existing imported dictionary (entries,
 * ordered senses, kana-folded binding candidates and `dictionaryRevision`s),
 * classify every head as an addition, update, retained match, unresolved
 * binding or skipped row and compute the exact sense list that would be
 * committed. Nothing in this file reads or writes Room.
 *
 * Rules implemented here (shared with Ticket 07's resolution UI and Ticket 08's
 * membership writer):
 * - Identity is `(language, normalizedForm)` from [VocabularyHeadwordNormalizer];
 *   the same spelling in another language is a separate head, and *saw* never
 *   becomes *see*.
 * - Japanese width variants resolve to the existing pack's canonical head
 *   spelling. Kana folding is used only to look up candidate existing heads;
 *   a kana reading/spelling never becomes a kanji identity. A folded match whose
 *   head spelling is not the same identity is an uncertain binding: it is shown
 *   with its candidates and stays unapplied until explicitly resolved (bind to
 *   a candidate, import separately, or leave unapplied).
 * - Blank cells are absent: a head-only row preserves all existing senses, a
 *   blank pronunciation never clears a prior value and omitted fields stay.
 * - Exact duplicate incoming sense tuples collapse in input order; distinct
 *   tuples stay separate.
 * - One existing sense is patched with the supplied nonblank fields. A head
 *   with several senses matches exact tuples first, then only a unique
 *   compatible sense (part of speech, kana reading and meaning tie-breaks); an
 *   ambiguous or conflicting match is reported with its candidate old senses,
 *   left unapplied and can be explicitly patched to one index, added as a new
 *   sense, or skipped. It is never assigned to a different reading because row
 *   order changed.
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

/** Where a folded-kana binding candidate comes from. */
enum class VocabularyBindingCandidateSource(val label: String) {
    IMPORTED("导入词典"),
    BUILT_IN("内置词典"),
}

/**
 * One existing head whose folded kana matches an incoming Japanese head while
 * the actual head spelling differs. Candidates are informational until the
 * learner explicitly binds to one; a reading is never an identity by itself.
 */
data class VocabularyBindingCandidate(
    val identity: VocabularyHeadIdentity,
    val displayForm: String,
    val source: VocabularyBindingCandidateSource,
    val priorSenses: List<VocabularySenseTuple> = emptyList(),
)

/** Key for the folded candidate lookup map (language + folded head spelling). */
data class VocabularyFoldKey(
    val language: String,
    val foldedForm: String,
)

/** Explicit decision for one uncertain Japanese binding. */
sealed interface VocabularyBindingResolution {
    /** No decision yet: the head stays unapplied and is reported. */
    data object Unresolved : VocabularyBindingResolution

    /** Import under the row's own spelling, never merging with a candidate. */
    data object KeepSeparate : VocabularyBindingResolution

    /** Explicitly skip this head without changing the library. */
    data object LeaveUnapplied : VocabularyBindingResolution

    /** Apply the row's senses to the chosen existing/canonical candidate K. */
    data class BindTo(val identity: VocabularyHeadIdentity) : VocabularyBindingResolution
}

/** Key for an explicit decision on one ambiguous incoming sense tuple. */
data class VocabularySenseResolutionKey(
    val identity: VocabularyHeadIdentity,
    val incoming: VocabularySenseTuple,
)

/** Explicit decision for an ambiguous sense replacement. */
sealed interface VocabularySenseResolution {
    /** Patch the supplied existing sense index, preserving its omitted fields. */
    data class PatchExisting(val senseIndex: Int) : VocabularySenseResolution

    /** Keep the incoming tuple as its own new ordered sense. */
    data object AddNew : VocabularySenseResolution

    /** Leave the existing senses untouched and do not add this tuple. */
    data object LeaveUnapplied : VocabularySenseResolution
}

/** Decisions gathered from the inspection UI before building a plan. */
data class VocabularyImportResolutions(
    val bindings: Map<VocabularyHeadIdentity, VocabularyBindingResolution> = emptyMap(),
    val senses: Map<VocabularySenseResolutionKey, VocabularySenseResolution> = emptyMap(),
) {
    companion object {
        val EMPTY = VocabularyImportResolutions()
    }
}

/** One incoming sense tuple that could not be matched unambiguously. */
data class VocabularyAmbiguousSense(
    val incoming: VocabularySenseTuple,
    val candidateSenseIndexes: List<Int>,
    val reason: String,
)

/**
 * Prior dictionary state the plan was computed from: the entries for every
 * planned head (absent heads simply have no map entry), folded-kana candidate
 * entries for Japanese bindings, and the dictionary revision of every language
 * represented in the accepted rows. The write transaction rechecks both before
 * applying anything.
 */
data class VocabularyDictionarySnapshot(
    val entries: Map<VocabularyHeadIdentity, VocabularyStoredEntry> = emptyMap(),
    val revisions: Map<String, Long> = emptyMap(),
    val bindingCandidates: Map<VocabularyFoldKey, List<VocabularyBindingCandidate>> = emptyMap(),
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

enum class VocabularyDictionaryHeadStatus {
    ADDITION,
    UPDATED,
    RETAINED,

    /** A new Japanese head whose folded-kana binding is still unresolved. */
    UNRESOLVED,

    /** A head explicitly left unapplied by the learner. */
    SKIPPED,
}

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
    val ambiguousSenses: List<VocabularyAmbiguousSense> = emptyList(),
    val bindingCandidates: List<VocabularyBindingCandidate> = emptyList(),
    val bindingResolution: VocabularyBindingResolution? = null,
    val bindingUnresolved: Boolean = false,
    /** Row identity before an explicit [VocabularyBindingResolution.BindTo]. */
    val sourceIdentity: VocabularyHeadIdentity =
        VocabularyHeadIdentity(language, normalizedForm),
) {
    val identity: VocabularyHeadIdentity get() = VocabularyHeadIdentity(language, normalizedForm)

    /** True when committing this head would touch any dictionary row. */
    val hasChanges: Boolean
        get() = status != VocabularyDictionaryHeadStatus.UNRESOLVED &&
            status != VocabularyDictionaryHeadStatus.SKIPPED &&
            !bindingUnresolved &&
            (status == VocabularyDictionaryHeadStatus.ADDITION ||
                fieldChanges.isNotEmpty() ||
                addedSenses.isNotEmpty() ||
                proposedSenses != priorSenses ||
                displayFormChanged)

    val hasUnresolved: Boolean
        get() = unresolvedReasons.isNotEmpty() || bindingUnresolved
}

/** Every planned head of one language with its prior revision. */
data class VocabularyLanguageDictionaryPlan(
    val language: String,
    val priorRevision: Long,
    val heads: List<VocabularyDictionaryHeadPlan>,
) {
    val additions: List<VocabularyDictionaryHeadPlan>
        get() = heads.filter { it.status == VocabularyDictionaryHeadStatus.ADDITION }
    val matches: List<VocabularyDictionaryHeadPlan> get() = heads.filter { it.existedBefore }
    val updated: List<VocabularyDictionaryHeadPlan>
        get() = heads.filter { it.existedBefore && it.hasChanges }
    val retained: List<VocabularyDictionaryHeadPlan>
        get() = heads.filter { it.existedBefore && !it.hasChanges }
    val unresolved: List<VocabularyDictionaryHeadPlan> get() = heads.filter { it.hasUnresolved }
    val unresolvedBindings: List<VocabularyDictionaryHeadPlan>
        get() = heads.filter { it.bindingUnresolved }
    val ambiguousSenseHeads: List<VocabularyDictionaryHeadPlan>
        get() = heads.filter { it.ambiguousSenses.isNotEmpty() }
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
    val unresolvedBindings: Int get() = languages.sumOf { it.unresolvedBindings.size }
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

/** Result of removing one language's imported dictionary (Ticket 11). */
sealed interface VocabularyDictionaryRemoveOutcome {
    data class Removed(
        val language: String,
        val removedEntries: Int,
        val dictionaryRevision: Long,
    ) : VocabularyDictionaryRemoveOutcome

    data class Failed(val reason: String) : VocabularyDictionaryRemoveOutcome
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
    resolutions: VocabularyImportResolutions = VocabularyImportResolutions(),
): VocabularyDictionaryPlan {
    val grouped = LinkedHashMap<VocabularyHeadIdentity, MutableList<VocabularyValidRow>>()
    for (row in validRows) {
        val identity = VocabularyHeadIdentity(row.language.tag, row.normalizedForm)
        grouped.getOrPut(identity) { mutableListOf() } += row
    }

    val candidateCache = HashMap<VocabularyFoldKey, List<VocabularyBindingCandidate>>()
    fun candidatesFor(ownIdentity: VocabularyHeadIdentity, foldKey: String): List<VocabularyBindingCandidate> {
        val key = VocabularyFoldKey(ownIdentity.language, foldKey)
        return candidateCache.getOrPut(key) {
            val result = LinkedHashMap<VocabularyHeadIdentity, VocabularyBindingCandidate>()
            snapshot.bindingCandidates[key]?.forEach { candidate ->
                if (candidate.identity != ownIdentity) {
                    val stored = snapshot.entries[candidate.identity]
                    result[candidate.identity] = if (stored != null && candidate.source ==
                        VocabularyBindingCandidateSource.IMPORTED
                    ) {
                        candidate.copy(displayForm = stored.displayForm, priorSenses = stored.senses)
                    } else {
                        candidate
                    }
                }
            }
            for (entry in snapshot.entries.values) {
                if (entry.language != ownIdentity.language) continue
                if (entry.identity == ownIdentity) continue
                val language = SupportedLanguage.fromTag(entry.language) ?: continue
                val entryFold = VocabularyHeadwordNormalizer.foldedCandidateForm(
                    language,
                    entry.normalizedForm,
                ) ?: continue
                if (entryFold == foldKey) {
                    result.putIfAbsent(
                        entry.identity,
                        VocabularyBindingCandidate(
                            identity = entry.identity,
                            displayForm = entry.displayForm,
                            source = VocabularyBindingCandidateSource.IMPORTED,
                            priorSenses = entry.senses,
                        ),
                    )
                }
            }
            if (ownIdentity.language == SupportedLanguage.JAPANESE.tag) {
                for (surface in JapaneseLanguagePack.INSTANCE.headCandidatesForFoldedKana(foldKey)) {
                    val builtInIdentity = VocabularyHeadIdentity(
                        ownIdentity.language,
                        JapaneseLanguagePack.INSTANCE.canonicalHeadForm(surface),
                    )
                    if (builtInIdentity == ownIdentity) continue
                    val stored = snapshot.entries[builtInIdentity]
                    if (stored != null) {
                        result[builtInIdentity] = VocabularyBindingCandidate(
                            identity = builtInIdentity,
                            displayForm = stored.displayForm,
                            source = VocabularyBindingCandidateSource.IMPORTED,
                            priorSenses = stored.senses,
                        )
                    } else {
                        result.putIfAbsent(
                            builtInIdentity,
                            VocabularyBindingCandidate(
                                identity = builtInIdentity,
                                displayForm = surface,
                                source = VocabularyBindingCandidateSource.BUILT_IN,
                            ),
                        )
                    }
                }
            }
            result.values.toList()
        }
    }

    // First pass: decide each grouped row's target identity / binding state.
    data class GroupDecision(
        val sourceIdentity: VocabularyHeadIdentity,
        val rows: List<VocabularyValidRow>,
        val plannedIdentity: VocabularyHeadIdentity,
        val existing: VocabularyStoredEntry?,
        val displayOverride: String?,
        val candidates: List<VocabularyBindingCandidate>,
        val resolution: VocabularyBindingResolution?,
        val bindingUnresolved: Boolean,
        val skipped: Boolean,
        val unresolvedReason: String?,
    )

    val decisions = grouped.map { (identity, rows) ->
        val existing = snapshot.entries[identity]?.let { stored ->
            VocabularyStoredEntry.of(
                language = stored.language,
                normalizedForm = stored.normalizedForm,
                displayForm = stored.displayForm,
                senses = stored.senses,
            )
        }
        if (identity.language == SupportedLanguage.JAPANESE.tag && existing == null) {
            val foldKey = VocabularyHeadwordNormalizer.foldedCandidateForm(
                SupportedLanguage.JAPANESE,
                identity.normalizedForm,
            )
            if (foldKey != null) {
                val candidates = candidatesFor(identity, foldKey)
                if (candidates.isNotEmpty()) {
                    val resolution = resolutions.bindings[identity]
                        ?: VocabularyBindingResolution.Unresolved
                    val display = rows.first().displayForm.trim()
                    when (resolution) {
                        VocabularyBindingResolution.Unresolved -> {
                            val reason = bindingCandidateReason(display, candidates)
                            return@map GroupDecision(
                                sourceIdentity = identity,
                                rows = rows,
                                plannedIdentity = identity,
                                existing = null,
                                displayOverride = null,
                                candidates = candidates,
                                resolution = resolution,
                                bindingUnresolved = true,
                                skipped = false,
                                unresolvedReason = reason,
                            )
                        }
                        VocabularyBindingResolution.LeaveUnapplied -> {
                            return@map GroupDecision(
                                sourceIdentity = identity,
                                rows = rows,
                                plannedIdentity = identity,
                                existing = null,
                                displayOverride = null,
                                candidates = candidates,
                                resolution = resolution,
                                bindingUnresolved = false,
                                skipped = true,
                                unresolvedReason = null,
                            )
                        }
                        VocabularyBindingResolution.KeepSeparate -> {
                            return@map GroupDecision(
                                sourceIdentity = identity,
                                rows = rows,
                                plannedIdentity = identity,
                                existing = null,
                                displayOverride = null,
                                candidates = candidates,
                                resolution = resolution,
                                bindingUnresolved = false,
                                skipped = false,
                                unresolvedReason = null,
                            )
                        }
                        is VocabularyBindingResolution.BindTo -> {
                            val target = candidates.firstOrNull { it.identity == resolution.identity }
                            if (target == null) {
                                return@map GroupDecision(
                                    sourceIdentity = identity,
                                    rows = rows,
                                    plannedIdentity = identity,
                                    existing = null,
                                    displayOverride = null,
                                    candidates = candidates,
                                    resolution = resolution,
                                    bindingUnresolved = true,
                                    skipped = false,
                                    unresolvedReason =
                                        "“$display”选择的绑定目标已不可用，已保留原词库待确认",
                                )
                            }
                            val targetExisting = snapshot.entries[target.identity]?.let { stored ->
                                VocabularyStoredEntry.of(
                                    language = stored.language,
                                    normalizedForm = stored.normalizedForm,
                                    displayForm = stored.displayForm,
                                    senses = stored.senses,
                                )
                            } ?: if (target.source == VocabularyBindingCandidateSource.IMPORTED) {
                                VocabularyStoredEntry.of(
                                    language = target.identity.language,
                                    normalizedForm = target.identity.normalizedForm,
                                    displayForm = target.displayForm,
                                    senses = target.priorSenses,
                                )
                            } else {
                                null
                            }
                            return@map GroupDecision(
                                sourceIdentity = identity,
                                rows = rows,
                                plannedIdentity = target.identity,
                                existing = targetExisting,
                                displayOverride = targetExisting?.displayForm ?: target.displayForm,
                                candidates = candidates,
                                resolution = resolution,
                                bindingUnresolved = false,
                                skipped = false,
                                unresolvedReason = null,
                            )
                        }
                    }
                }
            }
        }
        GroupDecision(
            sourceIdentity = identity,
            rows = rows,
            plannedIdentity = identity,
            existing = existing,
            displayOverride = null,
            candidates = emptyList(),
            resolution = null,
            bindingUnresolved = false,
            skipped = false,
            unresolvedReason = null,
        )
    }

    // Second pass: merge bound rows that share a planned target identity, in
    // first-appearance order, while leaving unresolved/skipped rows separate.
    val merged = LinkedHashMap<VocabularyHeadIdentity, GroupDecision>()
    for (decision in decisions) {
        if (decision.bindingUnresolved || decision.skipped) {
            merged[decision.plannedIdentity] = decision
            continue
        }
        val previous = merged[decision.plannedIdentity]
        if (previous == null) {
            merged[decision.plannedIdentity] = decision
        } else {
            val combinedCandidates = (previous.candidates + decision.candidates)
                .distinctBy { it.identity }
            val bindingSource = when {
                previous.sourceIdentity != previous.plannedIdentity -> previous.sourceIdentity
                decision.sourceIdentity != decision.plannedIdentity -> decision.sourceIdentity
                else -> previous.sourceIdentity
            }
            merged[decision.plannedIdentity] = previous.copy(
                sourceIdentity = bindingSource,
                rows = previous.rows + decision.rows,
                existing = previous.existing ?: decision.existing,
                displayOverride = previous.displayOverride ?: decision.displayOverride,
                candidates = combinedCandidates,
                resolution = previous.resolution ?: decision.resolution,
            )
        }
    }

    val heads = merged.values.map { decision ->
        if (decision.bindingUnresolved) {
            val display = decision.rows.first().displayForm.trim()
            return@map VocabularyDictionaryHeadPlan(
                language = decision.plannedIdentity.language,
                normalizedForm = decision.plannedIdentity.normalizedForm,
                proposedDisplayForm = display,
                status = VocabularyDictionaryHeadStatus.UNRESOLVED,
                existedBefore = false,
                priorDisplayForm = null,
                priorSenses = emptyList(),
                proposedSenses = emptyList(),
                fieldChanges = emptyList(),
                addedSenses = emptyList(),
                retainedValues = emptyList(),
                unresolvedReasons = listOfNotNull(decision.unresolvedReason),
                sourceRowNumbers = decision.rows.map { it.sourceRowNumber },
                displayFormChanged = false,
                bindingCandidates = decision.candidates,
                bindingResolution = decision.resolution,
                bindingUnresolved = true,
                sourceIdentity = decision.sourceIdentity,
            )
        }
        if (decision.skipped) {
            val display = decision.rows.first().displayForm.trim()
            return@map VocabularyDictionaryHeadPlan(
                language = decision.plannedIdentity.language,
                normalizedForm = decision.plannedIdentity.normalizedForm,
                proposedDisplayForm = display,
                status = VocabularyDictionaryHeadStatus.SKIPPED,
                existedBefore = false,
                priorDisplayForm = null,
                priorSenses = emptyList(),
                proposedSenses = emptyList(),
                fieldChanges = emptyList(),
                addedSenses = emptyList(),
                retainedValues = emptyList(),
                unresolvedReasons = emptyList(),
                sourceRowNumbers = decision.rows.map { it.sourceRowNumber },
                displayFormChanged = false,
                bindingCandidates = decision.candidates,
                bindingResolution = decision.resolution,
                bindingUnresolved = false,
                sourceIdentity = decision.sourceIdentity,
            )
        }
        planHead(
            identity = decision.plannedIdentity,
            rows = decision.rows,
            existing = decision.existing,
            displayFormOverride = decision.displayOverride,
            resolutions = resolutions,
            sourceIdentity = decision.sourceIdentity,
        ).copy(
            bindingCandidates = decision.candidates,
            bindingResolution = decision.resolution,
            bindingUnresolved = false,
        )
    }

    val languageOrder = validRows.map { it.language.tag }.distinct()
    val languagePlans = languageOrder.map { language ->
        VocabularyLanguageDictionaryPlan(
            language = language,
            priorRevision = snapshot.revisions[language] ?: 0L,
            heads = heads.filter { it.language == language },
        )
    }
    val priorEntries = LinkedHashMap<VocabularyHeadIdentity, VocabularyStoredEntry>()
    snapshot.entries.forEach { (identity, entry) ->
        priorEntries[identity] = VocabularyStoredEntry.of(
            entry.language,
            entry.normalizedForm,
            entry.displayForm,
            entry.senses,
        )
    }
    for (head in heads) {
        if (head.existedBefore) {
            val key = head.identity
            if (!priorEntries.containsKey(key)) {
                priorEntries[key] = VocabularyStoredEntry.of(
                    head.language,
                    head.normalizedForm,
                    head.priorDisplayForm ?: head.proposedDisplayForm,
                    head.priorSenses,
                )
            }
        }
    }
    return VocabularyDictionaryPlan(
        languages = languagePlans,
        priorSnapshot = VocabularyDictionarySnapshot(
            entries = priorEntries,
            revisions = snapshot.revisions,
            bindingCandidates = snapshot.bindingCandidates,
        ),
    )
}

private fun bindingCandidateReason(
    display: String,
    candidates: List<VocabularyBindingCandidate>,
): String {
    val names = candidates.joinToString("、") { "${it.displayForm}（${it.source.label}）" }
    return if (candidates.size > 1) {
        "“$display”的假名写法可匹配多个现有词头：$names，需确认绑定目标"
    } else {
        "“$display”的假名写法与现有词头 $names 相同，需确认绑定目标"
    }
}

private fun planHead(
    identity: VocabularyHeadIdentity,
    rows: List<VocabularyValidRow>,
    existing: VocabularyStoredEntry?,
    displayFormOverride: String? = null,
    resolutions: VocabularyImportResolutions = VocabularyImportResolutions(),
    sourceIdentity: VocabularyHeadIdentity = identity,
): VocabularyDictionaryHeadPlan {
    val displayForm = (displayFormOverride ?: rows.first().displayForm).trim()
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
            sourceIdentity = sourceIdentity,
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
            sourceIdentity = sourceIdentity,
        )
    }

    val merge = mergeSenses(prior, incoming, identity, resolutions.senses)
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
        ambiguousSenses = merge.ambiguousSenses,
        sourceIdentity = sourceIdentity,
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
    val ambiguousSenses: List<VocabularyAmbiguousSense>,
)

private fun mergeSenses(
    existing: List<VocabularySenseTuple>,
    incoming: List<VocabularySenseTuple>,
    identity: VocabularyHeadIdentity,
    senseResolutions: Map<VocabularySenseResolutionKey, VocabularySenseResolution>,
): SenseMergeResult {
    // `working` only holds the original senses, in place; appended senses stay
    // in `added` so existing indices remain the stable display order.
    val working = existing.toMutableList()
    val used = BooleanArray(existing.size)
    val changes = mutableListOf<VocabularyDictionaryFieldChange>()
    val added = mutableListOf<VocabularySenseTuple>()
    val unresolved = mutableListOf<String>()
    val ambiguous = mutableListOf<VocabularyAmbiguousSense>()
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

    fun recordAmbiguous(
        tuple: VocabularySenseTuple,
        candidateIndexes: List<Int>,
        reason: String,
    ) {
        ambiguous += VocabularyAmbiguousSense(
            incoming = tuple,
            candidateSenseIndexes = candidateIndexes.distinct().sorted(),
            reason = reason,
        )
        unresolved += reason
    }

    for (tuple in remaining) {
        val explicit = senseResolutions[VocabularySenseResolutionKey(identity, tuple)]
        if (explicit != null) {
            when (explicit) {
                is VocabularySenseResolution.PatchExisting -> {
                    val index = explicit.senseIndex
                    if (index in existing.indices && !used[index]) {
                        patchExisting(index, tuple)
                    } else {
                        recordAmbiguous(
                            tuple = tuple,
                            candidateIndexes = existing.indices.toList(),
                            reason = "“${tuple.label()}”指定的现有释义不可用，已保留原释义待确认",
                        )
                    }
                }
                VocabularySenseResolution.AddNew -> appendNew(tuple)
                VocabularySenseResolution.LeaveUnapplied -> Unit
            }
            continue
        }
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
                val reason = if (unused.isEmpty()) {
                    "“${tuple.label()}”无法匹配现有释义，已保留原释义待确认"
                } else {
                    "“${tuple.label()}”无法唯一匹配现有释义，已保留原释义待确认"
                }
                recordAmbiguous(tuple, unused, reason)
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
            strict.size > 1 -> recordAmbiguous(
                tuple,
                strict,
                "“${tuple.label()}”匹配多个现有释义，已保留原释义待确认",
            )
            else -> {
                val loose = unusedIndices.filter { !conflictsOnDiscriminator(existing[it], tuple) }
                when {
                    loose.size == 1 -> patchExisting(loose.single(), tuple)
                    loose.isEmpty() -> appendNew(tuple)
                    else -> recordAmbiguous(
                        tuple,
                        loose,
                        "“${tuple.label()}”匹配多个现有释义，已保留原释义待确认",
                    )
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
        ambiguousSenses = ambiguous,
    )
}

private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
