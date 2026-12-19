package com.lyricautopsy.app.vocabulary

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.CancellationException

/**
 * Ticket 06: dictionary-only import seam shared with the preview UI.
 *
 * [plan] reads the relevant prior dictionary state and produces a pure
 * [VocabularyDictionaryPlan]. [apply] commits exactly that accepted plan in one
 * Room transaction: it rechecks the snapshot/revisions first (stale → zero
 * writes), writes only changed heads/senses, bumps `dictionaryRevision` once
 * per affected language and rolls the whole transaction back on any failure.
 */
interface VocabularyDictionaryImportRepository {
    suspend fun plan(
        validRows: List<VocabularyValidRow>,
        resolutions: VocabularyImportResolutions = VocabularyImportResolutions(),
    ): VocabularyDictionaryPlan

    suspend fun apply(plan: VocabularyDictionaryPlan): VocabularyDictionaryApplyOutcome

    /**
     * Ticket 11: removes only [language]'s imported dictionary (entries cascade
     * to senses), bumps that language's `dictionaryRevision` once and keeps the
     * language's scope state, other languages and every learner record intact.
     */
    suspend fun remove(language: String): VocabularyDictionaryRemoveOutcome
}

/**
 * Room-backed implementation. [failureHook] runs inside the write transaction
 * after all row writes and before revision bumps; tests throw from it to prove
 * the whole batch rolls back. Production leaves it as a no-op.
 */
class RoomVocabularyDictionaryImportRepository(
    private val database: LyricAutopsyDatabase,
    private val failureHook: () -> Unit = {},
) : VocabularyDictionaryImportRepository {
    private val dao get() = database.vocabularyDictionaryDao()

    override suspend fun plan(
        validRows: List<VocabularyValidRow>,
        resolutions: VocabularyImportResolutions,
    ): VocabularyDictionaryPlan {
        val identities = validRows
            .map { VocabularyHeadIdentity(it.language.tag, it.normalizedForm) }
            .distinct()
        val revisions = validRows.map { it.language.tag }.distinct().associateWith { language ->
            dao.dictionaryRevision(language) ?: 0L
        }
        val entries = LinkedHashMap<VocabularyHeadIdentity, VocabularyStoredEntry>()
        for (identity in identities) {
            val stored = readEntry(identity)
            if (stored != null) entries[identity] = stored
        }
        val bindingCandidates =
            LinkedHashMap<VocabularyFoldKey, MutableList<VocabularyBindingCandidate>>()
        val japaneseFoldKeys = validRows.asSequence()
            .filter { it.language == SupportedLanguage.JAPANESE }
            .mapNotNull { row ->
                VocabularyHeadwordNormalizer.foldedCandidateForm(
                    SupportedLanguage.JAPANESE,
                    row.normalizedForm,
                )
            }
            .distinct()
            .toList()
        for (chunk in japaneseFoldKeys.chunked(CANDIDATE_QUERY_CHUNK)) {
            val candidatesByKey = HashMap<String, MutableList<VocabularyBindingCandidate>>()
            for (entry in dao.entriesBySearchKeys("ja", chunk)) {
                val key = entry.searchKey.ifBlank {
                    vocabularySearchKey(SupportedLanguage.JAPANESE, entry.normalizedForm)
                }
                if (key !in chunk) continue
                val identity = VocabularyHeadIdentity(entry.language, entry.normalizedForm)
                val senses = dao.senses(entry.language, entry.normalizedForm).map { sense ->
                    VocabularySenseTuple.normalized(
                        partOfSpeech = sense.partOfSpeech,
                        meaning = sense.meaning,
                        ipa = sense.ipa,
                        reading = sense.reading,
                    )
                }
                candidatesByKey.getOrPut(key) { mutableListOf() } += VocabularyBindingCandidate(
                    identity = identity,
                    displayForm = entry.displayForm,
                    source = VocabularyBindingCandidateSource.IMPORTED,
                    priorSenses = senses,
                )
            }
            for ((key, candidates) in candidatesByKey) {
                bindingCandidates.getOrPut(VocabularyFoldKey("ja", key)) { mutableListOf() } +=
                    candidates
            }
        }
        return buildVocabularyDictionaryPlan(
            validRows = validRows,
            snapshot = VocabularyDictionarySnapshot(
                entries = entries,
                revisions = revisions,
                bindingCandidates = bindingCandidates.mapValues { it.value.toList() },
            ),
            resolutions = resolutions,
        )
    }

    override suspend fun apply(plan: VocabularyDictionaryPlan): VocabularyDictionaryApplyOutcome {
        if (plan.headIdentities.isEmpty()) {
            return VocabularyDictionaryApplyOutcome.Applied(plan.summary())
        }
        return try {
            database.withTransaction {
                if (isStale(plan)) {
                    return@withTransaction VocabularyDictionaryApplyOutcome.Stale(STALE_REASON)
                }
                writeChanges(plan)
                // Failure injection point: entries/senses are written, revisions
                // are not bumped yet. Throwing rolls back every prior write.
                failureHook()
                bumpRevisions(plan)
                VocabularyDictionaryApplyOutcome.Applied(plan.summary())
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            VocabularyDictionaryApplyOutcome.Failed(
                "保存词库失败，未写入任何更改：${exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"}",
            )
        }
    }

    override suspend fun remove(language: String): VocabularyDictionaryRemoveOutcome {
        return try {
            database.withTransaction {
                val removed = dao.deleteEntriesForLanguage(language)
                if (removed == 0) {
                    return@withTransaction VocabularyDictionaryRemoveOutcome.Removed(
                        language = language,
                        removedEntries = 0,
                        dictionaryRevision = dao.dictionaryRevision(language) ?: 0L,
                    )
                }
                // Failure injection point: entries/senses are deleted, the
                // revision is not bumped yet. Throwing rolls back the deletion.
                failureHook()
                // Never rewrite an existing scope row; only create the default
                // ALL state when the language has none yet.
                dao.ensureLanguageState(language)
                dao.bumpDictionaryRevision(language)
                VocabularyDictionaryRemoveOutcome.Removed(
                    language = language,
                    removedEntries = removed,
                    dictionaryRevision = dao.dictionaryRevision(language) ?: 0L,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            VocabularyDictionaryRemoveOutcome.Failed(
                "移除词典失败，未修改任何内容：${exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"}",
            )
        }
    }

    /**
     * Ticket 09 shared primitive: true when the live revisions/entries no
     * longer match the snapshot the plan was built from. Call inside the write
     * transaction before writing anything.
     */
    internal suspend fun isStale(plan: VocabularyDictionaryPlan): Boolean {
        if (plan.headIdentities.isEmpty() && plan.priorSnapshot.revisions.isEmpty()) return false
        val liveRevisions = plan.priorSnapshot.revisions.keys.associateWith { language ->
            dao.dictionaryRevision(language) ?: 0L
        }
        val liveEntries = LinkedHashMap<VocabularyHeadIdentity, VocabularyStoredEntry>()
        for (identity in plan.headIdentities) {
            readEntry(identity)?.let { liveEntries[identity] = it }
        }
        return vocabularyDictionaryPlanIsStale(plan, liveRevisions, liveEntries)
    }

    /**
     * Ticket 09 shared primitive: writes only changed heads/senses and
     * replaces only that head's ordered child list. Call inside the caller's
     * transaction; does not bump revisions.
     */
    internal suspend fun writeChanges(plan: VocabularyDictionaryPlan) {
        for (languagePlan in plan.languages) {
            for (head in languagePlan.heads) {
                if (!head.hasChanges) continue
                writeHead(head)
            }
        }
    }

    /** Bumps each affected language once; call only for a committed change. */
    internal suspend fun bumpRevisions(plan: VocabularyDictionaryPlan) {
        for (language in plan.affectedLanguages) {
            // Never rewrite an existing SELECTED scope row: this inserts
            // the default ALL row only when the language has no state.
            dao.ensureLanguageState(language)
            dao.bumpDictionaryRevision(language)
        }
    }

    private suspend fun readEntry(identity: VocabularyHeadIdentity): VocabularyStoredEntry? {
        val entry = dao.entry(identity.language, identity.normalizedForm) ?: return null
        val senses = dao.senses(identity.language, identity.normalizedForm).map { sense ->
            VocabularySenseTuple.normalized(
                partOfSpeech = sense.partOfSpeech,
                meaning = sense.meaning,
                ipa = sense.ipa,
                reading = sense.reading,
            )
        }
        return VocabularyStoredEntry.of(
            language = identity.language,
            normalizedForm = identity.normalizedForm,
            displayForm = entry.displayForm,
            senses = senses,
        )
    }

    private suspend fun writeHead(head: VocabularyDictionaryHeadPlan) {
        val language = head.language
        val normalized = head.normalizedForm
        val searchKey = vocabularySearchKey(language, head.proposedDisplayForm)
        val existing = dao.entry(language, normalized)
        if (existing == null) {
            dao.insertEntry(
                VocabularyEntryEntity(
                    language = language,
                    normalizedForm = normalized,
                    displayForm = head.proposedDisplayForm,
                    searchKey = searchKey,
                ),
            )
        } else if (existing.displayForm != head.proposedDisplayForm || existing.searchKey != searchKey) {
            dao.updateEntry(language, normalized, head.proposedDisplayForm, searchKey)
        }
        if (head.proposedSenses != head.priorSenses) {
            // Ticket 06: replace only this head's ordered child list (never the
            // parent entry via REPLACE, which would cascade-delete its senses).
            dao.deleteSenses(language, normalized)
            if (head.proposedSenses.isNotEmpty()) {
                dao.insertSenses(
                    head.proposedSenses.mapIndexed { index, sense ->
                        VocabularySenseEntity(
                            language = language,
                            normalizedForm = normalized,
                            senseOrder = index,
                            partOfSpeech = sense.partOfSpeech,
                            meaning = sense.meaning,
                            ipa = sense.ipa,
                            reading = sense.reading,
                        )
                    },
                )
            }
        }
    }

    private companion object {
        const val STALE_REASON = "词库内容在预览后已发生变化，请刷新预览后重试。"
        const val CANDIDATE_QUERY_CHUNK = 400
    }
}
