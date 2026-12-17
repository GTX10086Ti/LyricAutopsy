package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.lyricautopsy.app.migration.ExportedGrammarPack
import com.lyricautopsy.app.migration.ExportedLanguagePack
import com.lyricautopsy.app.migration.ExportedUserContent
import com.lyricautopsy.app.migration.MigrationImportLibrarySnapshot
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportResult
import com.lyricautopsy.app.migration.MigrationImportSnapshot

/** Flat track identity projection; local row ids are never exported or imported. */
data class LocalTrackIdentity(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "sourceFingerprint") val sourceFingerprint: String,
)

/** Flat lexeme identity projection: UUID plus the (language, head form) pair. */
data class LocalLexemeIdentity(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
)

/**
 * T17's local data gateway.
 *
 * Every read here is a plain projection used to build the preview; every write
 * lives behind one [applyImport] transaction. A cancelled preview calls only
 * the read half, so the database is byte-for-byte unchanged until the learner
 * explicitly confirms MERGE or REPLACE. Re-running the same apply after a
 * failure is idempotent: identities are resolved by external UUID / stable key,
 * and duplicate review events, occurrences, tags and markers are ignored.
 *
 * Identity columns (`externalUuid`, `sourceFingerprint`, `(language,
 * normalizedForm)`) are never rewritten: a REPLACE updates content in place on
 * the same local row, so user content and review history stay attached to the
 * same lexeme and a conflicting fingerprint can never be silently reassigned.
 */
@Dao
interface MigrationImportDao {
    @Query("SELECT externalUuid, sourceFingerprint FROM tracks")
    suspend fun trackIdentities(): List<LocalTrackIdentity>

    @Query("SELECT externalUuid, language, normalizedForm FROM lexemes")
    suspend fun lexemeIdentities(): List<LocalLexemeIdentity>

    @Query(
        "SELECT l.externalUuid AS externalUuid FROM review_states s " +
            "JOIN lexemes l ON l.id = s.lexemeId",
    )
    suspend fun reviewStateLexemeUuids(): List<String>

    @Query("SELECT externalUuid FROM review_events")
    suspend fun reviewEventUuids(): List<String>

    @Query("SELECT trackExternalUuid FROM grammar_packs")
    suspend fun grammarPackTrackUuids(): List<String>

    @Query(
        "SELECT l.externalUuid AS externalUuid FROM user_lexeme_content u " +
            "JOIN lexemes l ON l.id = u.lexemeId",
    )
    suspend fun userContentLexemeUuids(): List<String>

    /** All local identity reads used by the preview, in one call. */
    suspend fun librarySnapshot(): MigrationImportLibrarySnapshot {
        val tracks = trackIdentities()
        val lexemes = lexemeIdentities()
        return MigrationImportLibrarySnapshot(
            trackUuids = tracks.map { it.externalUuid }.toSet(),
            trackFingerprints = tracks.associate { it.sourceFingerprint to it.externalUuid },
            lexemeUuids = lexemes.map { it.externalUuid }.toSet(),
            lexemeHeadForms = lexemes.map { it.language to it.normalizedForm }.toSet(),
            reviewStateLexemeUuids = reviewStateLexemeUuids().toSet(),
            reviewEventUuids = reviewEventUuids().toSet(),
            grammarPackTrackUuids = grammarPackTrackUuids().toSet(),
            userContentLexemeUuids = userContentLexemeUuids().toSet(),
        )
    }

    @Query("SELECT id FROM tracks WHERE externalUuid = :uuid LIMIT 1")
    suspend fun trackIdFor(uuid: String): Long?

    @Query("SELECT * FROM tracks WHERE externalUuid = :uuid LIMIT 1")
    suspend fun trackFor(uuid: String): TrackEntity?

    @Query("SELECT id FROM lexemes WHERE externalUuid = :uuid LIMIT 1")
    suspend fun lexemeIdFor(uuid: String): Long?

    @Query(
        "SELECT id FROM lyric_lines " +
            "WHERE trackId = :trackId AND versionUuid = :versionUuid AND lineKey = :lineKey LIMIT 1",
    )
    suspend fun lineIdForVersion(trackId: Long, versionUuid: String, lineKey: String): Long?

    @Query("SELECT COUNT(*) FROM lyric_lines WHERE trackId = :trackId AND versionUuid = :versionUuid")
    suspend fun lyricLineCountForVersion(trackId: Long, versionUuid: String): Int

    @Query("SELECT * FROM lyric_versions WHERE trackId = :trackId AND versionUuid = :versionUuid LIMIT 1")
    suspend fun lyricVersionFor(trackId: Long, versionUuid: String): LyricVersionEntity?

    @Query("SELECT * FROM track_lyric_state WHERE trackId = :trackId LIMIT 1")
    suspend fun lyricStateFor(trackId: Long): TrackLyricStateEntity?

    @Query("SELECT * FROM language_packs WHERE language = :language LIMIT 1")
    suspend fun languagePackFor(language: String): LanguagePackEntity?

    @Query(
        "SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "JOIN tracks t ON t.id = s.trackId " +
            "WHERE t.externalUuid = :trackExternalUuid LIMIT 1",
    )
    suspend fun activeVersionUuidForTrackExternal(trackExternalUuid: String): String?

    @Query("SELECT tagId FROM tags WHERE name = :name LIMIT 1")
    suspend fun tagIdFor(name: String): Long?

    @Query(
        "SELECT gp.id FROM grammar_packs gp " +
            "JOIN tracks t ON t.externalUuid = gp.trackExternalUuid " +
            "JOIN track_lyric_state s ON s.trackId = t.id AND s.activeVersionUuid = gp.versionUuid " +
            "WHERE gp.trackExternalUuid = :uuid LIMIT 1",
    )
    suspend fun packIdFor(uuid: String): Long?

    @Query(
        "SELECT id FROM grammar_packs " +
            "WHERE trackExternalUuid = :uuid AND versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun packIdForVersion(uuid: String, versionUuid: String): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM review_states WHERE lexemeId = :lexemeId)")
    suspend fun hasReviewState(lexemeId: Long): Boolean

    @Query("SELECT overrideId FROM user_overrides WHERE lexemeId = :lexemeId AND field = :field LIMIT 1")
    suspend fun overrideIdFor(lexemeId: Long, field: String): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM user_lexeme_content WHERE lexemeId = :lexemeId)")
    suspend fun hasUserContent(lexemeId: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrackRow(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLyricVersion(version: LyricVersionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrackLyricState(state: TrackLyricStateEntity)

    /**
     * Restores/creates one local Song together with its deterministic LEGACY
     * version and active state row. Old v1 backups have no version field, so
     * this is the exact convention the in-place upgrade uses.
     */
    @Transaction
    suspend fun insertTrack(track: TrackEntity): Long {
        val trackId = insertTrackRow(track)
        val legacyVersion = legacyLyricVersion(track, trackId)
        insertLyricVersion(legacyVersion)
        insertTrackLyricState(
            TrackLyricStateEntity(
                trackId = trackId,
                activeVersionUuid = legacyVersion.versionUuid,
                showTranslations = true,
            ),
        )
        return trackId
    }

    @Query(
        "UPDATE lyric_versions SET primaryLanguage = :primaryLanguage, " +
            "isMixedLanguage = :isMixedLanguage " +
            "WHERE trackId = (SELECT id FROM tracks WHERE externalUuid = :uuid) " +
            "AND versionUuid = (SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "WHERE s.trackId = (SELECT id FROM tracks WHERE externalUuid = :uuid))",
    )
    suspend fun updateActiveVersionLanguage(
        uuid: String,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
    )

    @Query(
        "UPDATE tracks SET title = :title, artist = :artist, durationMs = :durationMs, " +
            "primaryLanguage = :primaryLanguage, isMixedLanguage = :isMixedLanguage " +
            "WHERE externalUuid = :uuid",
    )
    suspend fun updateTrackContent(
        uuid: String,
        title: String?,
        artist: String?,
        durationMs: Long?,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
    )

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMediaSources(sources: List<MediaSourceEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLyricLines(lines: List<LyricLineEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLexeme(lexeme: LexemeEntity): Long

    @Query(
        "UPDATE lexemes SET displayForm = :displayForm, partOfSpeech = :partOfSpeech, " +
            "ipa = :ipa, reading = :reading, baseMeaning = :baseMeaning, " +
            "meaningSource = :meaningSource WHERE externalUuid = :uuid",
    )
    suspend fun updateLexemeContent(
        uuid: String,
        displayForm: String,
        partOfSpeech: String?,
        ipa: String?,
        reading: String?,
        baseMeaning: String?,
        meaningSource: String?,
    )

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOccurrences(occurrences: List<OccurrenceEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertReviewState(state: ReviewStateEntity)

    @Query(
        "UPDATE review_states SET lastRating = :lastRating, lastReviewedAt = :lastReviewedAt, " +
            "dueAt = :dueAt, reviewCount = :reviewCount, updatedAt = :updatedAt " +
            "WHERE lexemeId = :lexemeId",
    )
    suspend fun updateReviewState(
        lexemeId: Long,
        lastRating: String,
        lastReviewedAt: Long,
        dueAt: Long,
        reviewCount: Int,
        updatedAt: Long,
    )

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReviewEvents(events: List<ReviewEventEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGrammarPack(pack: GrammarPackEntity): Long

    @Query(
        "UPDATE grammar_packs SET schemaVersion = :schemaVersion, source = :source, " +
            "model = :model, promptVersion = :promptVersion, " +
            "explanationLanguage = :explanationLanguage, " +
            "lyricsFingerprint = :lyricsFingerprint, trackFingerprint = :trackFingerprint, " +
            "primaryLanguage = :primaryLanguage, batchIndex = :batchIndex, " +
            "batchTotal = :batchTotal, packGeneratedAt = :packGeneratedAt, " +
            "importedAt = :importedAt WHERE trackExternalUuid = :uuid AND versionUuid = :versionUuid",
    )
    suspend fun updateGrammarPack(
        uuid: String,
        versionUuid: String,
        schemaVersion: Int,
        source: String,
        model: String?,
        promptVersion: String?,
        explanationLanguage: String?,
        lyricsFingerprint: String,
        trackFingerprint: String,
        primaryLanguage: String?,
        batchIndex: Int?,
        batchTotal: Int?,
        packGeneratedAt: Long?,
        importedAt: Long,
    )

    @Query("DELETE FROM grammar_pack_lines WHERE packId = :packId")
    suspend fun deleteGrammarPackLines(packId: Long)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGrammarLine(line: GrammarPackLineEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGrammarPoint(point: GrammarPackPointEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertHiddenGrammarPoints(points: List<HiddenGrammarPointEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUserContent(content: UserLexemeContentEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLanguagePack(pack: LanguagePackEntity)

    @Query(
        "UPDATE language_packs SET version = :version, sizeBytes = :sizeBytes, " +
            "license = :license, installationState = :installationState, updatedAt = :updatedAt " +
            "WHERE language = :language",
    )
    suspend fun updateLanguagePack(
        language: String,
        version: String,
        sizeBytes: Long,
        license: String,
        installationState: String,
        updatedAt: Long,
    ): Int

    @Query(
        "UPDATE user_lexeme_content SET note = :note, familiarity = :familiarity, " +
            "hidden = :hidden, updatedAt = :updatedAt WHERE lexemeId = :lexemeId",
    )
    suspend fun updateUserContent(
        lexemeId: Long,
        note: String?,
        familiarity: String,
        hidden: Boolean,
        updatedAt: Long,
    )

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTag(tag: TagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLexemeTags(links: List<LexemeTagEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOverride(override: UserOverrideEntity)

    @Query("UPDATE user_overrides SET value = :value, updatedAt = :updatedAt WHERE overrideId = :id")
    suspend fun updateOverride(id: Long, value: String, updatedAt: Long)

    /**
     * The single transaction that applies a confirmed preview.
     *
     * [audioLocators] maps a track UUID to the app-private locator of the
     * verified archive entry after it was copied out; a track without one keeps
     * its original (non-portable) locator and gets an explicit relink state.
     * [relinkReasons] supplies the learner-facing reason for that state.
     */
    @Transaction
    suspend fun applyImport(
        snapshot: MigrationImportSnapshot,
        mode: MigrationImportMode,
        audioLocators: Map<String, String>,
        relinkReasons: Map<String, String>,
    ): MigrationImportResult {
        var insertedTracks = 0
        var keptTracks = 0
        for (track in snapshot.tracks) {
            val existingTrack = trackFor(track.externalUuid)
            val trackId: Long
            if (existingTrack != null) {
                keptTracks++
                if (mode == MigrationImportMode.REPLACE) {
                    updateTrackContent(
                        uuid = track.externalUuid,
                        title = track.title,
                        artist = track.artist,
                        durationMs = track.durationMs,
                        primaryLanguage = track.primaryLanguage,
                        isMixedLanguage = track.isMixedLanguage,
                    )
                    updateActiveVersionLanguage(
                        uuid = track.externalUuid,
                        primaryLanguage = track.primaryLanguage,
                        isMixedLanguage = track.isMixedLanguage,
                    )
                }
                trackId = existingTrack.trackId
                // A v1 backup has no version rows; its lyrics belong to the
                // deterministic LEGACY version whose UUID is the Song UUID.
                if (lyricVersionFor(trackId, track.externalUuid) == null) {
                    val songForVersion = if (mode == MigrationImportMode.REPLACE) {
                        existingTrack.copy(
                            title = track.title,
                            artist = track.artist,
                            durationMs = track.durationMs,
                            primaryLanguage = track.primaryLanguage,
                            isMixedLanguage = track.isMixedLanguage,
                        )
                    } else {
                        existingTrack
                    }
                    insertLyricVersion(legacyLyricVersion(songForVersion, trackId))
                }
                if (lyricStateFor(trackId) == null) {
                    insertTrackLyricState(
                        TrackLyricStateEntity(
                            trackId = trackId,
                            activeVersionUuid = track.externalUuid,
                            showTranslations = true,
                        ),
                    )
                }
            } else {
                trackId = insertTrack(
                    TrackEntity(
                        externalUuid = track.externalUuid,
                        title = track.title,
                        artist = track.artist,
                        durationMs = track.durationMs,
                        primaryLanguage = track.primaryLanguage,
                        isMixedLanguage = track.isMixedLanguage,
                        sourceFingerprint = track.sourceFingerprint,
                        createdAt = track.createdAt,
                    ),
                )
                insertedTracks++
            }

            val versionUuid = track.externalUuid
            val packageLines = snapshot.lyricLines.filter { it.trackUuid == track.externalUuid }
            if (packageLines.isNotEmpty() && lyricLineCountForVersion(trackId, versionUuid) == 0) {
                insertLyricLines(
                    packageLines.map { line ->
                        LyricLineEntity(
                            trackId = trackId,
                            versionUuid = versionUuid,
                            lineOrder = line.lineOrder,
                            rawStartTimeMs = line.rawStartTimeMs,
                            rawEndTimeMs = line.rawEndTimeMs,
                            rawLineNumber = line.rawLineNumber,
                            rawText = line.rawText,
                            startTimeMs = line.startTimeMs,
                            endTimeMs = line.endTimeMs,
                            timingSource = line.timingSource,
                            normalizedText = line.normalizedText,
                            language = line.language,
                            inlineTimingMs = line.inlineTimingMs,
                            validityState = line.validityState,
                            // The exporter's stable key is copied, never re-derived:
                            // occurrences and Grammar Packs already address it.
                            lineKey = line.lineKey,
                            // v1 backups carry no translation or reliable-range layer.
                            translationText = null,
                            translationRow = null,
                            inlineRangesJson = null,
                        )
                    },
                )
            }

            if (existingTrack == null) {
                val locator = audioLocators[track.externalUuid]
                insertMediaSources(
                    track.mediaSources.map { source ->
                        MediaSourceEntity(
                            trackId = trackId,
                            sourceKind = if (locator != null) MediaSourceKind.LOCAL_FILE.storageKey else source.sourceKind,
                            locator = locator ?: source.locator.value,
                            healthState = if (locator != null) {
                                MediaHealthState.HEALTHY.storageKey
                            } else {
                                MediaHealthState.STALE_PERMISSION.storageKey
                            },
                            permissionState = if (locator != null) {
                                com.lyricautopsy.app.library.APP_PRIVATE_PERMISSION
                            } else {
                                "RELINK_REQUIRED"
                            },
                            permissionDetail = if (locator != null) {
                                null
                            } else {
                                relinkReasons[track.externalUuid] ?: "迁移后需要重新关联音频"
                            },
                            createdAt = source.createdAt,
                        )
                    },
                )
            }
        }

        var insertedLexemes = 0
        var keptLexemes = 0
        for (lexeme in snapshot.lexemes) {
            val existing = lexemeIdFor(lexeme.externalUuid)
            if (existing != null) {
                keptLexemes++
                if (mode == MigrationImportMode.REPLACE) {
                    updateLexemeContent(
                        uuid = lexeme.externalUuid,
                        displayForm = lexeme.displayForm,
                        partOfSpeech = lexeme.partOfSpeech,
                        ipa = lexeme.ipa,
                        reading = lexeme.reading,
                        baseMeaning = lexeme.baseMeaning,
                        meaningSource = lexeme.meaningSource,
                    )
                }
                continue
            }
            insertLexeme(
                LexemeEntity(
                    externalUuid = lexeme.externalUuid,
                    language = lexeme.language,
                    normalizedForm = lexeme.normalizedForm,
                    displayForm = lexeme.displayForm,
                    partOfSpeech = lexeme.partOfSpeech,
                    ipa = lexeme.ipa,
                    reading = lexeme.reading,
                    baseMeaning = lexeme.baseMeaning,
                    meaningSource = lexeme.meaningSource,
                    createdAt = lexeme.createdAt,
                ),
            )
            insertedLexemes++
        }

        val occurrenceEntities = snapshot.occurrences.map { occurrence ->
            val lexemeId = lexemeIdFor(occurrence.lexemeUuid)
                ?: error("出现位置引用的词条 ${occurrence.lexemeUuid} 无法解析，导入已取消")
            val trackId = trackIdFor(occurrence.trackUuid)
                ?: error("出现位置引用的歌曲 ${occurrence.trackUuid} 无法解析，导入已取消")
            val lineId = lineIdForVersion(
                trackId = trackId,
                versionUuid = occurrence.trackUuid,
                lineKey = occurrence.lineKey,
            ) ?: error(
                "出现位置引用的歌词行 ${occurrence.trackUuid}/${occurrence.lineKey} 无法解析，导入已取消",
            )
            OccurrenceEntity(
                lexemeId = lexemeId,
                lyricLineId = lineId,
                language = occurrence.language,
                surface = occurrence.surface,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
                contextualMeaning = occurrence.contextualMeaning,
                provenance = occurrence.provenance,
                createdAt = occurrence.createdAt,
            )
        }
        insertOccurrences(occurrenceEntities)

        for (state in snapshot.reviewStates) {
            val lexemeId = lexemeIdFor(state.lexemeUuid)
                ?: error("复习状态引用的词条 ${state.lexemeUuid} 无法解析，导入已取消")
            val hasState = hasReviewState(lexemeId)
            if (mode == MigrationImportMode.REPLACE && hasState) {
                updateReviewState(
                    lexemeId = lexemeId,
                    lastRating = state.lastRating,
                    lastReviewedAt = state.lastReviewedAt,
                    dueAt = state.dueAt,
                    reviewCount = state.reviewCount,
                    updatedAt = state.updatedAt,
                )
            } else if (!hasState) {
                // A retry after a rollback (or an already-imported lexeme) must
                // not fail on the one-row-per-lexeme primary key.
                insertReviewState(
                    ReviewStateEntity(
                        lexemeId = lexemeId,
                        lastRating = state.lastRating,
                        lastReviewedAt = state.lastReviewedAt,
                        dueAt = state.dueAt,
                        reviewCount = state.reviewCount,
                        updatedAt = state.updatedAt,
                    ),
                )
            }
        }
        val eventEntities = snapshot.reviewEvents.map { event ->
            val lexemeId = lexemeIdFor(event.lexemeUuid)
                ?: error("复习事件引用的词条 ${event.lexemeUuid} 无法解析，导入已取消")
            ReviewEventEntity(
                externalUuid = event.externalUuid,
                lexemeId = lexemeId,
                initialRating = event.initialRating,
                finalRating = event.finalRating,
                wasRerated = event.wasRerated,
                detailOpened = event.detailOpened,
                occurredAt = event.occurredAt,
                responseTimeMs = event.responseTimeMs,
                schedulerVersion = event.schedulerVersion,
            )
        }
        insertReviewEvents(eventEntities)

        for (pack in snapshot.grammarPacks) {
            applyGrammarPack(pack, mode)
        }
        for (entry in snapshot.userContent) {
            applyUserContent(entry, mode)
        }
        for (pack in snapshot.languagePacks) {
            applyLanguagePack(pack, mode)
        }

        return MigrationImportResult(
            mode = mode,
            insertedTracks = insertedTracks,
            keptTracks = keptTracks,
            insertedLexemes = insertedLexemes,
            keptLexemes = keptLexemes,
            insertedOccurrences = occurrenceEntities.size,
            insertedEvents = eventEntities.size,
            relinkTracks = snapshot.tracks.count {
                audioLocators[it.externalUuid] == null && it.mediaSources.isNotEmpty()
            },
        )
    }

    /** One pack per track version; REPLACE swaps its lines and points in the same transaction. */
    private suspend fun applyGrammarPack(pack: ExportedGrammarPack, mode: MigrationImportMode) {
        val uuid = pack.metadata.trackExternalUuid
        val trackId = trackIdFor(uuid)
            ?: error("Grammar Pack 引用的歌曲 $uuid 无法解析，导入已取消")
        // v1 backups carry no version UUID. Their pack and hidden markers belong
        // to the deterministic LEGACY version, exactly as the v13 -> v14 upgrade
        // scopes them; never attach them to whatever version is locally active.
        val versionUuid = uuid
        lyricVersionFor(trackId, versionUuid)
            ?: error("Grammar Pack 引用的歌曲 $uuid 缺少 LEGACY 版本 $versionUuid，导入已取消")
        val existing = packIdForVersion(uuid, versionUuid)
        if (existing != null && mode == MigrationImportMode.MERGE) return
        val metadata = pack.metadata
        val packId = if (existing != null) {
            updateGrammarPack(
                uuid = uuid,
                versionUuid = versionUuid,
                schemaVersion = metadata.schemaVersion,
                source = metadata.source,
                model = metadata.model,
                promptVersion = metadata.promptVersion,
                explanationLanguage = metadata.explanationLanguage,
                lyricsFingerprint = metadata.lyricsFingerprint,
                trackFingerprint = metadata.trackFingerprint,
                primaryLanguage = metadata.primaryLanguage,
                batchIndex = metadata.batchIndex,
                batchTotal = metadata.batchTotal,
                packGeneratedAt = metadata.packGeneratedAt,
                importedAt = metadata.importedAt,
            )
            deleteGrammarPackLines(existing)
            existing
        } else {
            insertGrammarPack(
                GrammarPackEntity(
                    trackExternalUuid = uuid,
                    schemaVersion = metadata.schemaVersion,
                    source = metadata.source,
                    model = metadata.model,
                    promptVersion = metadata.promptVersion,
                    explanationLanguage = metadata.explanationLanguage,
                    lyricsFingerprint = metadata.lyricsFingerprint,
                    trackFingerprint = metadata.trackFingerprint,
                    primaryLanguage = metadata.primaryLanguage,
                    batchIndex = metadata.batchIndex,
                    batchTotal = metadata.batchTotal,
                    packGeneratedAt = metadata.packGeneratedAt,
                    importedAt = metadata.importedAt,
                    versionUuid = versionUuid,
                ),
            )
        }
        for (line in pack.lines) {
            val lineId = insertGrammarLine(
                GrammarPackLineEntity(
                    packId = packId,
                    lineKey = line.lineKey,
                    lineOrder = line.lineOrder,
                    text = line.text,
                    textHash = line.textHash,
                    language = line.language,
                ),
            )
            for (point in line.points) {
                insertGrammarPoint(
                    GrammarPackPointEntity(
                        lineId = lineId,
                        type = point.type,
                        quote = point.quote,
                        explanation = point.explanation,
                        order = point.order,
                        pointKey = point.pointKey,
                    ),
                )
            }
        }
        insertHiddenGrammarPoints(
            pack.hiddenPointKeys.map { hidden ->
                HiddenGrammarPointEntity(
                    trackExternalUuid = uuid,
                    lineKey = hidden.lineKey,
                    pointKey = hidden.pointKey,
                    createdAt = metadata.importedAt,
                    versionUuid = versionUuid,
                )
            },
        )
    }

    /** Dictionary descriptors are portable metadata; asset bytes never travel. */
    private suspend fun applyLanguagePack(pack: ExportedLanguagePack, mode: MigrationImportMode) {
        val existing = languagePackFor(pack.language)
        if (existing == null) {
            insertLanguagePack(
                LanguagePackEntity(
                    language = pack.language,
                    version = pack.version,
                    sizeBytes = pack.sizeBytes,
                    license = pack.license,
                    installationState = pack.installationState,
                    updatedAt = pack.updatedAt,
                ),
            )
        } else if (mode == MigrationImportMode.REPLACE) {
            val updated = updateLanguagePack(
                language = pack.language,
                version = pack.version,
                sizeBytes = pack.sizeBytes,
                license = pack.license,
                installationState = pack.installationState,
                updatedAt = pack.updatedAt,
            )
            check(updated == 1) { "语言包 ${pack.language} 更新失败，导入已取消" }
        }
    }

    /** Learner content never mutates source rows; it is restored into its own tables. */
    private suspend fun applyUserContent(entry: ExportedUserContent, mode: MigrationImportMode) {
        val lexemeId = lexemeIdFor(entry.externalUuid)
            ?: error("用户内容引用的词条 ${entry.externalUuid} 无法解析，导入已取消")
        val hasContent = entry.note != null ||
            entry.familiarity != Familiarity.UNKNOWN.storageKey ||
            entry.hidden || entry.updatedAt != null
        if (hasContent && entry.updatedAt != null) {
            if (!hasUserContent(lexemeId)) {
                insertUserContent(
                    UserLexemeContentEntity(
                        lexemeId = lexemeId,
                        note = entry.note,
                        familiarity = entry.familiarity,
                        hidden = entry.hidden,
                        updatedAt = entry.updatedAt,
                    ),
                )
            } else if (mode == MigrationImportMode.REPLACE) {
                updateUserContent(
                    lexemeId = lexemeId,
                    note = entry.note,
                    familiarity = entry.familiarity,
                    hidden = entry.hidden,
                    updatedAt = entry.updatedAt,
                )
            }
        }

        val links = entry.tags.mapNotNull { name ->
            val tagId = tagIdFor(name) ?: insertTag(
                TagEntity(name = name, createdAt = entry.updatedAt ?: 0L),
            )
            LexemeTagEntity(lexemeId = lexemeId, tagId = tagId)
        }
        insertLexemeTags(links)

        for (override in entry.overrides) {
            val existingId = overrideIdFor(lexemeId, override.field)
            if (existingId == null) {
                insertOverride(
                    UserOverrideEntity(
                        lexemeId = lexemeId,
                        field = override.field,
                        value = override.value,
                        updatedAt = override.updatedAt,
                    ),
                )
            } else if (mode == MigrationImportMode.REPLACE) {
                updateOverride(existingId, override.value, override.updatedAt)
            }
        }
    }
}
