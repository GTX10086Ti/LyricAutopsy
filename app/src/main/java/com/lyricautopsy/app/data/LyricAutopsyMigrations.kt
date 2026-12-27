package com.lyricautopsy.app.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Explicit, tested schema migrations for the local-first database. */
object LyricAutopsyMigrations {
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `tracks` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`externalUuid` TEXT NOT NULL, " +
                    "`title` TEXT, " +
                    "`artist` TEXT, " +
                    "`durationMs` INTEGER, " +
                    "`primaryLanguage` TEXT, " +
                    "`sourceFingerprint` TEXT NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_external_uuid` " +
                    "ON `tracks` (`externalUuid`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_source_fingerprint` " +
                    "ON `tracks` (`sourceFingerprint`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `media_sources` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`trackId` INTEGER NOT NULL, " +
                    "`sourceKind` TEXT NOT NULL, " +
                    "`locator` TEXT NOT NULL, " +
                    "`healthState` TEXT NOT NULL, " +
                    "`permissionState` TEXT NOT NULL, " +
                    "`permissionDetail` TEXT, " +
                    "`createdAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_media_sources_trackId` " +
                    "ON `media_sources` (`trackId`)",
            )
        }
    }

    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `lyric_lines` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`trackId` INTEGER NOT NULL, " +
                    "`lineOrder` INTEGER NOT NULL, " +
                    "`rawStartTimeMs` INTEGER NOT NULL, " +
                    "`rawEndTimeMs` INTEGER, " +
                    "`rawLineNumber` INTEGER NOT NULL, " +
                    "`rawText` TEXT NOT NULL, " +
                    "`startTimeMs` INTEGER NOT NULL, " +
                    "`endTimeMs` INTEGER NOT NULL, " +
                    "`timingSource` TEXT NOT NULL, " +
                    "`normalizedText` TEXT NOT NULL, " +
                    "`language` TEXT, " +
                    "`inlineTimingMs` TEXT, " +
                    "`validityState` TEXT NOT NULL, " +
                    "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_lyric_lines_trackId` " +
                    "ON `lyric_lines` (`trackId`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_lyric_lines_lineOrder` " +
                    "ON `lyric_lines` (`lineOrder`)",
            )
        }
    }

    /**
     * T03: adds the song-level mixed-language flag and the language pack
     * descriptor table. Existing tracks default to a non-mixed song and no
     * language pack rows are inserted here (seeding is repository-level).
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `tracks` ADD COLUMN `isMixedLanguage` " +
                    "INTEGER NOT NULL DEFAULT 0",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `language_packs` (" +
                    "`language` TEXT NOT NULL, " +
                    "`version` TEXT NOT NULL, " +
                    "`sizeBytes` INTEGER NOT NULL, " +
                    "`license` TEXT NOT NULL, " +
                    "`installationState` TEXT NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`language`))",
            )
        }
    }

    /**
     * T06: promotes the built-in English core pack to INSTALLED on existing
     * installs and adds the Lexeme / Occurrence tables with their indexes.
     *
     * The update only touches the `en` row, so a Japanese descriptor keeps
     * whatever (placeholder) state it had. Existing tracks, lyric lines and
     * packages are left untouched; a database without a seeded EN row simply
     * updates nothing and is seeded by the repository afterwards.
     *
     * The version/license/size literals below are **frozen history**: they must
     * describe what this historical migration wrote, so they are deliberately not
     * read from `LanguagePackCatalog`. Referencing a constant that evolves (e.g.
     * `EnglishLanguagePack.CORE_VERSION`) would silently rewrite this step every
     * time the current pack changes. Keep the `sizeBytes` value in step with
     * `ENGLISH_CORE_SIZE_BYTES` only when both describe the same release.
     */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "UPDATE `language_packs` SET " +
                    "`version` = '1.0.0-core', " +
                    "`sizeBytes` = 16384, " +
                    "`license` = 'CC0-1.0（自建核心包）', " +
                    "`installationState` = 'INSTALLED', " +
                    // Same clock as the repository's seeding, so an upgraded row
                    // and a freshly seeded one carry comparable timestamps.
                    "`updatedAt` = strftime('%s','now') * 1000 " +
                    "WHERE `language` = 'en'",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `lexemes` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`externalUuid` TEXT NOT NULL, " +
                    "`language` TEXT NOT NULL, " +
                    "`normalizedForm` TEXT NOT NULL, " +
                    "`displayForm` TEXT NOT NULL, " +
                    "`partOfSpeech` TEXT, " +
                    "`ipa` TEXT, " +
                    "`baseMeaning` TEXT, " +
                    "`meaningSource` TEXT, " +
                    "`createdAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_lexemes_external_uuid` " +
                    "ON `lexemes` (`externalUuid`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_lexemes_language_normalized_form` " +
                    "ON `lexemes` (`language`, `normalizedForm`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `occurrences` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`lexemeId` INTEGER NOT NULL, " +
                    "`lyricLineId` INTEGER NOT NULL, " +
                    "`language` TEXT NOT NULL, " +
                    "`surface` TEXT NOT NULL, " +
                    "`utf16Start` INTEGER NOT NULL, " +
                    "`utf16End` INTEGER NOT NULL, " +
                    "`contextualMeaning` TEXT, " +
                    "`provenance` TEXT, " +
                    "`createdAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE , " +
                    "FOREIGN KEY(`lyricLineId`) REFERENCES `lyric_lines`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_occurrences_lexemeId` " +
                    "ON `occurrences` (`lexemeId`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_occurrences_lyricLineId` " +
                    "ON `occurrences` (`lyricLineId`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_occurrences_identity` " +
                    "ON `occurrences` (`lexemeId`, `lyricLineId`, `utf16Start`)",
            )
        }
    }

    /**
     * T07: adds the kana reading column to lexemes and promotes the built-in
     * Japanese core pack to INSTALLED.
     *
     * Existing learning data is untouched: the new column is nullable, so every
     * English lexeme keeps a null reading (English fills `ipa` instead) and every
     * already-extracted Japanese row simply has no reading until the next
     * extraction run refreshes it.
     *
     * As in [MIGRATION_4_5], the literals below are **frozen history** and are
     * deliberately not read from `LanguagePackCatalog`. The update only touches
     * the `ja` row; a database without a seeded JA row updates nothing and is
     * seeded by the repository afterwards.
     */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `lexemes` ADD COLUMN `reading` TEXT")
            db.execSQL(
                "UPDATE `language_packs` SET " +
                    "`version` = '1.0.0-core', " +
                    "`sizeBytes` = 16384, " +
                    "`license` = 'CC0-1.0（自建核心包）', " +
                    "`installationState` = 'INSTALLED', " +
                    // Same clock as the repository's seeding, so an upgraded row
                    // and a freshly seeded one carry comparable timestamps.
                    "`updatedAt` = strftime('%s','now') * 1000 " +
                    "WHERE `language` = 'ja'",
            )
        }
    }

    /**
     * T09: adds the user-content/override layer as five new tables.
     *
     * Nothing existing is altered: tracks, lyric lines, lexemes, occurrences and
     * language packs keep every row and column, and the new tables start empty
     * because user content only exists once the learner writes it. The DDL below
     * must stay column-for-column identical to what Room generates for the
     * entities in `UserContentEntity.kt` (validated when the database is opened
     * and by `UserContentMigrationTest`).
     */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `user_lexeme_content` (" +
                    "`lexemeId` INTEGER NOT NULL, " +
                    "`note` TEXT, " +
                    "`familiarity` TEXT NOT NULL, " +
                    "`hidden` INTEGER NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`lexemeId`), " +
                    "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `tags` (" +
                    "`tagId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`name` TEXT NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `lexeme_tags` (" +
                    "`lexemeId` INTEGER NOT NULL, " +
                    "`tagId` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`lexemeId`, `tagId`), " +
                    "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE , " +
                    "FOREIGN KEY(`tagId`) REFERENCES `tags`(`tagId`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_lexeme_tags_tagId` ON `lexeme_tags` (`tagId`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `user_overrides` (" +
                    "`overrideId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`lexemeId` INTEGER NOT NULL, " +
                    "`field` TEXT NOT NULL, " +
                    "`value` TEXT NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_user_overrides_lexemeId_field` " +
                    "ON `user_overrides` (`lexemeId`, `field`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `hidden_grammar_points` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`trackExternalUuid` TEXT NOT NULL, " +
                    "`lineKey` TEXT NOT NULL, " +
                    "`pointKey` TEXT NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_hidden_grammar_points_track_line_point` " +
                    "ON `hidden_grammar_points` (`trackExternalUuid`, `lineKey`, `pointKey`)",
            )
        }
    }

    /**
     * T11.6: adds the append-only review-event history as one new table.
     *
     * No existing table is altered, so tracks, lyric lines, lexemes, occurrences,
     * language packs and the whole user-content layer keep every row and column.
     * The table starts empty because no judgement has been recorded yet on an
     * upgraded install. The DDL and the three indexes must stay identical to what
     * Room generates for `ReviewEventEntity` (validated when the database is
     * opened and by `ReviewEventMigrationTest`).
     */
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `review_events` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`externalUuid` TEXT NOT NULL, " +
                    "`lexemeId` INTEGER NOT NULL, " +
                    "`initialRating` TEXT NOT NULL, " +
                    "`finalRating` TEXT NOT NULL, " +
                    "`wasRerated` INTEGER NOT NULL, " +
                    "`detailOpened` INTEGER NOT NULL, " +
                    "`occurredAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_review_events_external_uuid` " +
                    "ON `review_events` (`externalUuid`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_review_events_lexemeId` " +
                    "ON `review_events` (`lexemeId`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_review_events_occurredAt` " +
                    "ON `review_events` (`occurredAt`)",
            )
        }
    }

    /**
     * T11.7: adds the one-row-per-lexeme review state as one new table.
     *
     * No existing table is altered, so tracks, lyric lines, lexemes, occurrences,
     * language packs, the whole user-content layer and the append-only review
     * event history keep every row and column. This migration only **creates the
     * empty** `review_states` table: the review events an upgraded install may
     * already have (added by [MIGRATION_7_8]) are not turned into states here,
     * because the event table stores no `dueAt` to derive one from. The visible
     * consequence is that a lexeme reviewed before the upgrade has no state row
     * and therefore shows up as a "new word" again, with `reviewCount` restarting
     * from 0 — an accepted behaviour difference, since T11.6/T11.7 are not
     * released yet. Backfilling old events into states is a migration ticket's
     * decision, not this one's. The DDL and the `dueAt` index must stay identical
     * to what Room generates for `ReviewStateEntity` (validated when the database
     * is opened and by `ReviewStateMigrationTest`).
     */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `review_states` (" +
                    "`lexemeId` INTEGER NOT NULL, " +
                    "`lastRating` TEXT NOT NULL, " +
                    "`lastReviewedAt` INTEGER NOT NULL, " +
                    "`dueAt` INTEGER NOT NULL, " +
                    "`reviewCount` INTEGER NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`lexemeId`), " +
                    "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_review_states_dueAt` " +
                    "ON `review_states` (`dueAt`)",
            )
        }
    }

    /**
     * T11.8: records how long the recall page was up before the first rating and
     * which scheduler algorithm produced the row's `dueAt`.
     *
     * Both columns are **added to the existing append-only history**, so every
     * judgement already stored keeps its ratings, flags and `occurredAt`. The
     * two values an old row cannot have are stated explicitly instead of being
     * guessed:
     *
     * - `schedulerVersion` is backfilled with `'legacy'` (the column default, so
     *   the `ALTER` fills existing rows in one step). `'legacy'` means "written
     *   before the algorithm recorded itself" — it is not attributed to today's
     *   placeholder policy, because a row's real algorithm cannot be recovered
     *   from a table that never stored it. A reader can therefore tell an
     *   unexplainable row from one scheduled by a known version, and this
     *   migration never rewrites that verdict later.
     * - `responseTimeMs` stays NULL: the display instant was never stored, and
     *   0 would claim an instantaneous judgement.
     *
     * No other table or column is touched. Neither column needs an index: the
     * history is read per lexeme and ordered by `occurredAt`, never filtered by
     * response time or scheduler version. The DDL must match what Room generates
     * for `ReviewEventEntity` (validated on open and by
     * `ReviewEventMigrationTest`).
     */
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `review_events` ADD COLUMN `responseTimeMs` INTEGER")
            db.execSQL(
                "ALTER TABLE `review_events` ADD COLUMN `schedulerVersion` " +
                    "TEXT NOT NULL DEFAULT 'legacy'",
            )
        }
    }

    /**
     * Stable line key: every persisted lyric line gets a
     * `<language>|<normalizedText>|<duplicateOrdinal>` identity that survives a
     * re-parse, a restart and this migration, and can therefore be referenced by
     * later features without leaning on the auto-increment `id`.
     *
     * Existing rows are **backfilled, not dropped**: the column is added with an
     * empty default (the only value SQLite can give rows that already exist),
     * then the correlated `UPDATE` below reproduces exactly what
     * [com.lyricautopsy.app.library.LineKey.assign] would have produced — the
     * ordinal counts the rows of the same track with the same `(language, text)`
     * that appear no later in `(lineOrder, id)` order, so the line itself is
     * included and the numbering starts at 1. `lineOrder` is the primary sort
     * because it is the list order the mapper numbers by; `id` only breaks a tie
     * between rows that share a `lineOrder`.
     *
     * No window function is used (`minSdk` 26 predates them), which is why the
     * count is expressed as a correlated subquery. Only after every row has a
     * key can the unique index on `(trackId, lineKey)` be created: creating it
     * first would reject the duplicate `''` values that old rows share.
     *
     * The migration touches `lyric_lines` only. Timing, text, language and
     * validity columns are read but never rewritten.
     */
    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `lyric_lines` ADD COLUMN `lineKey` TEXT NOT NULL DEFAULT ''",
            )
            db.execSQL(
                "UPDATE `lyric_lines` SET `lineKey` = " +
                    "COALESCE(`language`, '') || '|' || `normalizedText` || '|' || " +
                    "(SELECT COUNT(*) FROM `lyric_lines` b " +
                    "WHERE b.`trackId` = `lyric_lines`.`trackId` " +
                    "AND COALESCE(b.`language`, '') = COALESCE(`lyric_lines`.`language`, '') " +
                    "AND b.`normalizedText` = `lyric_lines`.`normalizedText` " +
                    "AND (b.`lineOrder` < `lyric_lines`.`lineOrder` " +
                    "OR (b.`lineOrder` = `lyric_lines`.`lineOrder` " +
                    "AND b.`id` <= `lyric_lines`.`id`)))",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_lyric_lines_trackId_lineKey` " +
                    "ON `lyric_lines` (`trackId`, `lineKey`)",
            )
        }
    }

    /**
     * v12 stores the optional song-level Grammar Pack source layer. This is a
     * pure table addition: no v11 row can contain a pack, so nothing is backfilled
     * and no existing table is altered. The three tables cascade from pack to
     * line to point, so replacing a pack cannot leave orphaned hints behind; the
     * learner's `hidden_grammar_points` table is untouched.
     */
    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `grammar_packs` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`trackExternalUuid` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, " +
                    "`source` TEXT NOT NULL, `model` TEXT, `promptVersion` TEXT, " +
                    "`explanationLanguage` TEXT, `lyricsFingerprint` TEXT NOT NULL, " +
                    "`trackFingerprint` TEXT NOT NULL, `primaryLanguage` TEXT, " +
                    "`batchIndex` INTEGER, `batchTotal` INTEGER, " +
                    "`packGeneratedAt` INTEGER, `importedAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_grammar_packs_trackExternalUuid` " +
                    "ON `grammar_packs` (`trackExternalUuid`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `grammar_pack_lines` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`packId` INTEGER NOT NULL, `lineKey` TEXT NOT NULL, " +
                    "`lineOrder` INTEGER NOT NULL, `text` TEXT, `textHash` TEXT, " +
                    "`language` TEXT, " +
                    "FOREIGN KEY(`packId`) REFERENCES `grammar_packs`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_grammar_pack_lines_packId` " +
                    "ON `grammar_pack_lines` (`packId`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_grammar_pack_lines_packId_lineKey` " +
                    "ON `grammar_pack_lines` (`packId`, `lineKey`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `grammar_pack_points` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`lineId` INTEGER NOT NULL, `type` TEXT NOT NULL, `quote` TEXT NOT NULL, " +
                    "`explanation` TEXT NOT NULL, `order` INTEGER NOT NULL, " +
                    "`pointKey` TEXT NOT NULL, " +
                    "FOREIGN KEY(`lineId`) REFERENCES `grammar_pack_lines`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_grammar_pack_points_lineId` " +
                    "ON `grammar_pack_points` (`lineId`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_grammar_pack_points_lineId_pointKey` " +
                    "ON `grammar_pack_points` (`lineId`, `pointKey`)",
            )
        }
    }

    /**
     * v13 adds learner-named listening-practice clips as a single new table.
     *
     * This is a pure addition: no existing table or column is altered, so a
     * populated v12 library keeps its songs, lyric lines (including inline
     * timing), occurrences, Grammar Packs and review history exactly as they
     * were, with no re-import. The table starts empty because an upgraded
     * learner has not saved a clip yet. The DDL and both indexes must stay
     * identical to what Room generates for `PracticeClipEntity` (validated on
     * open and by `PracticeClipMigrationTest`).
     */
    val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `practice_clips` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`externalUuid` TEXT NOT NULL, `trackId` INTEGER NOT NULL, " +
                    "`lyricLineId` INTEGER NOT NULL, `lineKey` TEXT NOT NULL, " +
                    "`lineOrder` INTEGER NOT NULL, `contextText` TEXT NOT NULL, " +
                    "`occurrenceId` INTEGER, `utf16Start` INTEGER, `utf16End` INTEGER, " +
                    "`selectedText` TEXT, `name` TEXT NOT NULL, `startMs` INTEGER NOT NULL, " +
                    "`endMs` INTEGER NOT NULL, `source` TEXT NOT NULL, " +
                    "`estimated` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_practice_clips_trackId_createdAt` " +
                    "ON `practice_clips` (`trackId`, `createdAt`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_practice_clips_trackId_lyricLineId` " +
                    "ON `practice_clips` (`trackId`, `lyricLineId`)",
            )
        }
    }
    /**
     * v14: every Song owns one or more lyric versions and exactly one active
     * state row; lyric lines, grammar packs, hidden markers and clips become
     * version scoped and media sources gain optional recording evidence.
     *
     * The statements mirror `migration-13-14.sql` one by one inside Room's
     * upgrade transaction. No provider is probed, no lyric is reparsed, no
     * language is redetected and no extraction runs. Any preflight or copy
     * failure throws and leaves the previous v13 database intact.
     */
    val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            Migration13To14.run(db)
        }
    }

    val MIGRATION_14_15 = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE vocabulary_entries (language TEXT NOT NULL, normalizedForm TEXT NOT NULL, displayForm TEXT NOT NULL, searchKey TEXT NOT NULL, PRIMARY KEY (language, normalizedForm))")
            db.execSQL("CREATE INDEX index_vocabulary_entries_language_searchKey ON vocabulary_entries (language, searchKey)")
            db.execSQL("CREATE TABLE vocabulary_senses (language TEXT NOT NULL, normalizedForm TEXT NOT NULL, senseOrder INTEGER NOT NULL, partOfSpeech TEXT, meaning TEXT, ipa TEXT, reading TEXT, PRIMARY KEY (language, normalizedForm, senseOrder), FOREIGN KEY (language, normalizedForm) REFERENCES vocabulary_entries (language, normalizedForm) ON DELETE CASCADE)")
            db.execSQL("CREATE TABLE vocabulary_groups (language TEXT NOT NULL, groupKey TEXT NOT NULL, displayName TEXT NOT NULL, selected INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (language, groupKey))")
            db.execSQL("CREATE TABLE vocabulary_memberships (language TEXT NOT NULL, groupKey TEXT NOT NULL, normalizedForm TEXT NOT NULL, PRIMARY KEY (language, groupKey, normalizedForm), FOREIGN KEY (language, groupKey) REFERENCES vocabulary_groups (language, groupKey) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX index_vocabulary_memberships_language_normalizedForm_groupKey ON vocabulary_memberships (language, normalizedForm, groupKey)")
            db.execSQL("CREATE TABLE vocabulary_language_state (language TEXT NOT NULL PRIMARY KEY, scopeMode TEXT NOT NULL DEFAULT 'ALL', dictionaryRevision INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE lexeme_study_preferences (lexemeId INTEGER NOT NULL PRIMARY KEY, preference TEXT NOT NULL, FOREIGN KEY (lexemeId) REFERENCES lexemes (id) ON DELETE CASCADE)")
            db.execSQL("CREATE TABLE pending_lexeme_extractions (versionUuid TEXT NOT NULL, language TEXT NOT NULL, PRIMARY KEY (versionUuid, language), FOREIGN KEY (versionUuid) REFERENCES lyric_versions (versionUuid) ON DELETE CASCADE)")
            check(db.query("PRAGMA foreign_key_check").use { !it.moveToFirst() }) { "Foreign key violations after migration 14 to 15" }
        }
    }

    /**
     * v16: several lexemes may share one head form with one designated
     * recognition default; occurrences are identified by line and exact UTF-16
     * range with migration-only legacy slots; six pronunciation tables are
     * installed empty. The statements mirror `migration-15-16.sql` one by one
     * inside Room's upgrade transaction.
     */
    val MIGRATION_15_16 = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (statement in V15_TO_V16_STATEMENTS) {
                db.execSQL(statement)
            }
            check(db.query("PRAGMA foreign_key_check").use { !it.moveToFirst() }) {
                "Foreign key violations after migration 15 to 16"
            }
            val missingDefault = db.query(
                "SELECT COUNT(*) FROM lexemes WHERE recognitionDefault IS NOT 1",
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            check(missingDefault == 0L) {
                "Migration 15 to 16 left $missingDefault lexemes without a recognition default"
            }
        }
    }

    private val V15_TO_V16_STATEMENTS: List<String> = listOf(
        "ALTER TABLE lexemes ADD COLUMN learnerCreated INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE lexemes ADD COLUMN recallCue TEXT",
        "ALTER TABLE lexemes ADD COLUMN recognitionDefault INTEGER",
        "UPDATE lexemes SET recognitionDefault = 1",
        "CREATE UNIQUE INDEX index_lexemes_recognition " +
            "ON lexemes(language, normalizedForm, recognitionDefault)",
        "DROP INDEX index_lexemes_language_normalized_form",
        "ALTER TABLE occurrences ADD COLUMN manuallyAssigned INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE occurrences ADD COLUMN legacySpanSlot INTEGER NOT NULL DEFAULT 0",
        "CREATE INDEX v15_span_scan ON occurrences(lyricLineId, utf16Start, utf16End, id)",
        "UPDATE occurrences SET legacySpanSlot = id WHERE EXISTS (" +
            "SELECT 1 FROM occurrences AS earlier " +
            "WHERE earlier.lyricLineId = occurrences.lyricLineId " +
            "AND earlier.utf16Start = occurrences.utf16Start " +
            "AND earlier.utf16End = occurrences.utf16End " +
            "AND earlier.id < occurrences.id)",
        "CREATE UNIQUE INDEX index_occurrences_span " +
            "ON occurrences(lyricLineId, utf16Start, utf16End, legacySpanSlot)",
        "DROP INDEX v15_span_scan",
        "DROP INDEX index_occurrences_identity",
        "DROP INDEX index_occurrences_lyricLineId",
        "CREATE TABLE dictionary_package_receipts (" +
            "language TEXT NOT NULL, packageId TEXT NOT NULL, version TEXT NOT NULL, " +
            "appliedRevision INTEGER NOT NULL, PRIMARY KEY (language, packageId))",
        "CREATE TABLE pronunciation_packs (" +
            "packUuid TEXT NOT NULL PRIMARY KEY, language TEXT NOT NULL, packageId TEXT, " +
            "version TEXT, displayName TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1, " +
            "priority INTEGER NOT NULL, generation TEXT)",
        "CREATE UNIQUE INDEX index_pronunciation_packs_package " +
            "ON pronunciation_packs(language, packageId)",
        "CREATE TABLE pronunciation_recordings (" +
            "recordingUuid TEXT NOT NULL PRIMARY KEY, packUuid TEXT, sourceId TEXT, " +
            "normalizedForm TEXT, readingKey TEXT, label TEXT NOT NULL, " +
            "sourceOrder INTEGER NOT NULL DEFAULT 0, contentSha256 TEXT NOT NULL, " +
            "byteSize INTEGER NOT NULL, durationMs INTEGER NOT NULL, relativePath TEXT, " +
            "FOREIGN KEY (packUuid) REFERENCES pronunciation_packs(packUuid) ON DELETE CASCADE)",
        "CREATE UNIQUE INDEX index_pronunciation_recordings_source " +
            "ON pronunciation_recordings(packUuid, sourceId)",
        "CREATE INDEX index_pronunciation_recordings_match " +
            "ON pronunciation_recordings(packUuid, normalizedForm, readingKey)",
        "CREATE UNIQUE INDEX index_pronunciation_recordings_path " +
            "ON pronunciation_recordings(relativePath)",
        "CREATE TABLE pronunciation_targets (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, lexemeId INTEGER, " +
            "dictionarySource TEXT, language TEXT NOT NULL, normalizedForm TEXT NOT NULL, " +
            "displayForm TEXT NOT NULL, flagged INTEGER NOT NULL DEFAULT 0, readingNote TEXT, " +
            "FOREIGN KEY (lexemeId) REFERENCES lexemes(id) ON DELETE CASCADE)",
        "CREATE UNIQUE INDEX index_pronunciation_targets_lexeme " +
            "ON pronunciation_targets(lexemeId)",
        "CREATE UNIQUE INDEX index_pronunciation_targets_dictionary " +
            "ON pronunciation_targets(language, normalizedForm, dictionarySource)",
        "CREATE INDEX index_pronunciation_targets_flagged " +
            "ON pronunciation_targets(flagged, language, normalizedForm)",
        "CREATE TABLE pronunciation_links (" +
            "targetId INTEGER NOT NULL, recordingUuid TEXT NOT NULL, kind TEXT NOT NULL, " +
            "customLabel TEXT, sortOrder INTEGER NOT NULL DEFAULT 0, preferred INTEGER, " +
            "PRIMARY KEY (targetId, recordingUuid), " +
            "FOREIGN KEY (targetId) REFERENCES pronunciation_targets(id) ON DELETE CASCADE, " +
            "FOREIGN KEY (recordingUuid) REFERENCES pronunciation_recordings(recordingUuid) " +
            "ON DELETE CASCADE)",
        "CREATE UNIQUE INDEX index_pronunciation_links_preferred " +
            "ON pronunciation_links(targetId, preferred)",
        "CREATE INDEX index_pronunciation_links_recording " +
            "ON pronunciation_links(recordingUuid)",
        "CREATE TABLE pending_pronunciations (" +
            "requestUuid TEXT NOT NULL PRIMARY KEY, language TEXT NOT NULL, " +
            "selectedText TEXT NOT NULL, lexemeId INTEGER, trackExternalUuid TEXT, " +
            "versionUuid TEXT, lineKey TEXT, contextText TEXT, createdAt INTEGER NOT NULL, " +
            "FOREIGN KEY (lexemeId) REFERENCES lexemes(id) ON DELETE SET NULL)",
        "CREATE INDEX index_pending_pronunciations_lexeme " +
            "ON pending_pronunciations(lexemeId)",
    )

}


/**
 * Implementation of the v13 -> v14 upgrade. Kept file-private so the only
 * public migration seam is [LyricAutopsyMigrations.MIGRATION_13_14].
 */
private object Migration13To14 {
    fun run(db: SupportSQLiteDatabase) {
        preflight(db)
        for (statement in STATEMENTS) {
            db.execSQL(statement)
        }
        validate(db)
    }

    private fun preflight(db: SupportSQLiteDatabase) {
        checkForeignKeys(db)
        val requiredCounts = listOf(
            "lyric_lines missing a track" to
                "SELECT COUNT(*) FROM lyric_lines l LEFT JOIN tracks t " +
                "ON t.id = l.trackId WHERE t.id IS NULL",
            "occurrences missing a lyric line" to
                "SELECT COUNT(*) FROM occurrences o LEFT JOIN lyric_lines l " +
                "ON l.id = o.lyricLineId WHERE l.id IS NULL",
            "occurrences missing a lexeme" to
                "SELECT COUNT(*) FROM occurrences o LEFT JOIN lexemes l " +
                "ON l.id = o.lexemeId WHERE l.id IS NULL",
            "grammar_pack_lines missing a pack" to
                "SELECT COUNT(*) FROM grammar_pack_lines gl LEFT JOIN grammar_packs gp " +
                "ON gp.id = gl.packId WHERE gp.id IS NULL",
            "grammar_pack_points missing a line" to
                "SELECT COUNT(*) FROM grammar_pack_points pp LEFT JOIN grammar_pack_lines gl " +
                "ON gl.id = pp.lineId WHERE gl.id IS NULL",
            "practice_clips orphaned from their Song" to
                "SELECT COUNT(*) FROM practice_clips c LEFT JOIN tracks t " +
                "ON t.id = c.trackId WHERE t.id IS NULL",
        )
        for ((label, sql) in requiredCounts) {
            val count = queryLong(db, sql)
            if (count != 0L) {
                throw IllegalStateException(
                    "Cannot migrate 13 -> 14: $label ($count rows); previous database kept intact",
                )
            }
        }
        val duplicateClip = queryString(
            db,
            "SELECT externalUuid FROM practice_clips GROUP BY externalUuid " +
                "HAVING COUNT(*) > 1 ORDER BY externalUuid LIMIT 1",
        )
        if (duplicateClip != null) {
            throw IllegalStateException(
                "Cannot migrate 13 -> 14: duplicate practice clip externalUuid '$duplicateClip'; " +
                    "previous database kept intact",
            )
        }
    }

    /** Verifies the pinned v13 foreign-key shape before rebuilding child tables. */
    private fun checkForeignKeys(db: SupportSQLiteDatabase) {
        val lineFks = foreignKeys(db, "lyric_lines")
        val expectedLine = setOf(Triple("trackId", "tracks", "CASCADE"))
        if (lineFks != expectedLine) {
            throw IllegalStateException(
                "Cannot migrate 13 -> 14: unexpected v13 lyric_lines foreign keys $lineFks",
            )
        }
        val occurrenceFks = foreignKeys(db, "occurrences")
        val expectedOccurrences = setOf(
            Triple("lexemeId", "lexemes", "CASCADE"),
            Triple("lyricLineId", "lyric_lines", "CASCADE"),
        )
        if (occurrenceFks != expectedOccurrences) {
            throw IllegalStateException(
                "Cannot migrate 13 -> 14: unexpected v13 occurrences foreign keys $occurrenceFks",
            )
        }
        val clipFks = foreignKeys(db, "practice_clips")
        if (clipFks.isNotEmpty()) {
            throw IllegalStateException(
                "Cannot migrate 13 -> 14: unexpected v13 practice_clips foreign keys $clipFks",
            )
        }
    }

    private fun foreignKeys(db: SupportSQLiteDatabase, table: String): Set<Triple<String, String, String>> {
        val result = LinkedHashSet<Triple<String, String, String>>()
        db.query("PRAGMA foreign_key_list(`$table`)", emptyArray()).use { cursor ->
            val tableIdx = cursor.getColumnIndex("table")
            val fromIdx = cursor.getColumnIndex("from")
            val deleteIdx = cursor.getColumnIndex("on_delete")
            while (cursor.moveToNext()) {
                result += Triple(
                    cursor.getString(fromIdx),
                    cursor.getString(tableIdx),
                    cursor.getString(deleteIdx).uppercase(),
                )
            }
        }
        return result
    }

    private fun validate(db: SupportSQLiteDatabase) {
        val fkViolations = mutableListOf<String>()
        db.query("PRAGMA foreign_key_check", emptyArray()).use { cursor ->
            val tableIdx = cursor.getColumnIndex("table")
            val rowIdx = cursor.getColumnIndex("rowid")
            val parentIdx = cursor.getColumnIndex("parent")
            while (cursor.moveToNext()) {
                if (fkViolations.size < 5) {
                    fkViolations += "${cursor.getString(tableIdx)}#${cursor.getLong(rowIdx)}" +
                        " -> ${cursor.getString(parentIdx)}"
                }
            }
        }
        if (fkViolations.isNotEmpty()) {
            throw IllegalStateException(
                "Migration 13 -> 14 failed foreign_key_check: ${fkViolations.joinToString()}",
            )
        }
        requireZero(
            db,
            "Song without track_lyric_state",
            "SELECT COUNT(*) FROM tracks t LEFT JOIN track_lyric_state s " +
                "ON s.trackId = t.id WHERE s.trackId IS NULL",
        )
        requireZero(
            db,
            "duplicate track_lyric_state rows",
            "SELECT COUNT(*) FROM (SELECT trackId FROM track_lyric_state " +
                "GROUP BY trackId HAVING COUNT(*) > 1)",
        )
        requireZero(
            db,
            "blank lyric version UUID",
            "SELECT COUNT(*) FROM lyric_versions WHERE TRIM(versionUuid) = ''",
        )
        requireZero(
            db,
            "blank active version UUID",
            "SELECT COUNT(*) FROM track_lyric_state WHERE TRIM(activeVersionUuid) = ''",
        )
        requireZero(
            db,
            "active version language projection mismatch",
            "SELECT COUNT(*) FROM tracks t " +
                "JOIN track_lyric_state s ON s.trackId = t.id " +
                "JOIN lyric_versions v ON v.trackId = t.id AND v.versionUuid = s.activeVersionUuid " +
                "WHERE t.primaryLanguage IS NOT v.primaryLanguage " +
                "OR t.isMixedLanguage <> v.isMixedLanguage",
        )
        requireZero(
            db,
            "fabricated media evidence",
            "SELECT COUNT(*) FROM media_sources " +
                "WHERE recordingRevision <> 0 OR byteSize IS NOT NULL OR audioSha256 IS NOT NULL",
        )
    }

    private fun requireZero(db: SupportSQLiteDatabase, label: String, sql: String) {
        val count = queryLong(db, sql)
        if (count != 0L) {
            throw IllegalStateException("Migration 13 -> 14 failed $label ($count rows)")
        }
    }

    private fun queryLong(db: SupportSQLiteDatabase, sql: String): Long =
        db.query(sql, emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }

    private fun queryString(db: SupportSQLiteDatabase, sql: String): String? =
        db.query(sql, emptyArray()).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    private val STATEMENTS: List<String> = listOf(
        // 1. Versions, sources and the one active choice per Song.
        """
        CREATE TABLE lyric_versions (
            versionUuid TEXT NOT NULL PRIMARY KEY,
            trackId INTEGER NOT NULL,
            displayName TEXT NOT NULL,
            fileName TEXT,
            primaryLanguage TEXT,
            isMixedLanguage INTEGER NOT NULL DEFAULT 0,
            splitRule TEXT NOT NULL,
            separator TEXT,
            contentFingerprint TEXT,
            createdAt INTEGER NOT NULL,
            FOREIGN KEY (trackId) REFERENCES tracks(id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX index_lyric_versions_trackId_versionUuid ON lyric_versions(trackId, versionUuid)",
        "CREATE INDEX index_lyric_versions_trackId_createdAt ON lyric_versions(trackId, createdAt)",
        "CREATE INDEX index_lyric_versions_trackId_contentFingerprint ON lyric_versions(trackId, contentFingerprint)",
        """
        CREATE TABLE lyric_version_sources (
            versionUuid TEXT NOT NULL PRIMARY KEY,
            sourceText TEXT NOT NULL,
            FOREIGN KEY (versionUuid) REFERENCES lyric_versions(versionUuid) ON DELETE CASCADE
        )
        """.trimIndent(),
        """
        CREATE TABLE track_lyric_state (
            trackId INTEGER NOT NULL PRIMARY KEY,
            activeVersionUuid TEXT NOT NULL,
            showTranslations INTEGER NOT NULL DEFAULT 1,
            FOREIGN KEY (trackId) REFERENCES tracks(id) ON DELETE CASCADE,
            FOREIGN KEY (trackId, activeVersionUuid)
                REFERENCES lyric_versions(trackId, versionUuid) ON DELETE NO ACTION
        )
        """.trimIndent(),
        "CREATE INDEX index_track_lyric_state_trackId_activeVersionUuid ON track_lyric_state(trackId, activeVersionUuid)",
        """
        INSERT INTO lyric_versions
            (versionUuid, trackId, displayName, fileName, primaryLanguage,
             isMixedLanguage, splitRule, separator, contentFingerprint, createdAt)
        SELECT externalUuid, id, '原有歌词', NULL, primaryLanguage,
               isMixedLanguage, 'LEGACY', NULL, NULL, createdAt
        FROM tracks
        """.trimIndent(),
        "INSERT INTO track_lyric_state(trackId, activeVersionUuid, showTranslations) SELECT id, externalUuid, 1 FROM tracks",

        // 2. Preserve IDs, sequence high-water marks and child rows.
        """
        CREATE TEMP TABLE v14_sequences AS
            SELECT name, seq FROM sqlite_sequence
            WHERE name IN ('lyric_lines', 'occurrences', 'practice_clips')
        """.trimIndent(),
        "CREATE TEMP TABLE v14_occurrences AS SELECT * FROM occurrences",
        "CREATE TEMP TABLE v14_lines AS SELECT * FROM lyric_lines",
        "CREATE TEMP TABLE v14_clips AS SELECT * FROM practice_clips",
        "DROP TABLE practice_clips",
        "DROP TABLE occurrences",
        "DROP TABLE lyric_lines",
        """
        CREATE TABLE lyric_lines (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            trackId INTEGER NOT NULL,
            versionUuid TEXT NOT NULL,
            lineOrder INTEGER NOT NULL,
            rawStartTimeMs INTEGER NOT NULL,
            rawEndTimeMs INTEGER,
            rawLineNumber INTEGER NOT NULL,
            rawText TEXT NOT NULL,
            startTimeMs INTEGER NOT NULL,
            endTimeMs INTEGER NOT NULL,
            timingSource TEXT NOT NULL,
            normalizedText TEXT NOT NULL,
            language TEXT,
            inlineTimingMs TEXT,
            validityState TEXT NOT NULL,
            lineKey TEXT NOT NULL DEFAULT '',
            translationText TEXT,
            translationRow INTEGER,
            inlineRangesJson TEXT,
            FOREIGN KEY (trackId, versionUuid)
                REFERENCES lyric_versions(trackId, versionUuid) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX index_lyric_lines_versionUuid_lineKey ON lyric_lines(versionUuid, lineKey)",
        "CREATE INDEX index_lyric_lines_trackId_versionUuid_lineOrder ON lyric_lines(trackId, versionUuid, lineOrder)",
        """
        INSERT INTO lyric_lines
            (id, trackId, versionUuid, lineOrder, rawStartTimeMs, rawEndTimeMs,
             rawLineNumber, rawText, startTimeMs, endTimeMs, timingSource, normalizedText,
             language, inlineTimingMs, validityState, lineKey)
        SELECT l.id, l.trackId, t.externalUuid, l.lineOrder, l.rawStartTimeMs, l.rawEndTimeMs,
               l.rawLineNumber, l.rawText, l.startTimeMs, l.endTimeMs, l.timingSource,
               l.normalizedText, l.language, l.inlineTimingMs, l.validityState, l.lineKey
        FROM v14_lines AS l LEFT JOIN tracks AS t ON t.id = l.trackId
        """.trimIndent(),
        """
        CREATE TABLE occurrences (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            lexemeId INTEGER NOT NULL,
            lyricLineId INTEGER NOT NULL,
            language TEXT NOT NULL,
            surface TEXT NOT NULL,
            utf16Start INTEGER NOT NULL,
            utf16End INTEGER NOT NULL,
            contextualMeaning TEXT,
            provenance TEXT,
            createdAt INTEGER NOT NULL,
            FOREIGN KEY (lexemeId) REFERENCES lexemes(id) ON DELETE CASCADE,
            FOREIGN KEY (lyricLineId) REFERENCES lyric_lines(id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX index_occurrences_lexemeId ON occurrences(lexemeId)",
        "CREATE INDEX index_occurrences_lyricLineId ON occurrences(lyricLineId)",
        "CREATE UNIQUE INDEX index_occurrences_identity ON occurrences(lexemeId, lyricLineId, utf16Start)",
        """
        INSERT INTO occurrences
            (id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End,
             contextualMeaning, provenance, createdAt)
        SELECT id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End,
               contextualMeaning, provenance, createdAt
        FROM v14_occurrences
        """.trimIndent(),

        // 3. Clip snapshots survive, with only verified live links retained.
        """
        CREATE TABLE practice_clips (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            externalUuid TEXT NOT NULL,
            trackId INTEGER NOT NULL,
            sourceVersionUuid TEXT,
            lyricLineId INTEGER,
            lineKey TEXT NOT NULL,
            lineOrder INTEGER NOT NULL,
            contextText TEXT NOT NULL,
            occurrenceId INTEGER,
            utf16Start INTEGER,
            utf16End INTEGER,
            selectedText TEXT,
            name TEXT NOT NULL,
            startMs INTEGER NOT NULL,
            endMs INTEGER NOT NULL,
            source TEXT NOT NULL,
            estimated INTEGER NOT NULL,
            createdAt INTEGER NOT NULL,
            FOREIGN KEY (trackId) REFERENCES tracks(id) ON DELETE CASCADE,
            FOREIGN KEY (lyricLineId) REFERENCES lyric_lines(id) ON DELETE SET NULL,
            FOREIGN KEY (occurrenceId) REFERENCES occurrences(id) ON DELETE SET NULL
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX index_practice_clips_externalUuid ON practice_clips(externalUuid)",
        "CREATE INDEX index_practice_clips_trackId_createdAt ON practice_clips(trackId, createdAt)",
        "CREATE INDEX index_practice_clips_trackId_lyricLineId ON practice_clips(trackId, lyricLineId)",
        "CREATE INDEX index_practice_clips_lyricLineId ON practice_clips(lyricLineId)",
        "CREATE INDEX index_practice_clips_occurrenceId ON practice_clips(occurrenceId)",
        """
        INSERT INTO practice_clips
            (id, externalUuid, trackId, sourceVersionUuid, lyricLineId, lineKey, lineOrder,
             contextText, occurrenceId, utf16Start, utf16End, selectedText, name,
             startMs, endMs, source, estimated, createdAt)
        SELECT c.id, c.externalUuid, c.trackId, l.versionUuid, l.id, c.lineKey, c.lineOrder,
               c.contextText, o.id, c.utf16Start, c.utf16End, c.selectedText, c.name,
               c.startMs, c.endMs, c.source, c.estimated, c.createdAt
        FROM v14_clips AS c
        LEFT JOIN lyric_lines AS l
            ON l.id = c.lyricLineId AND l.trackId = c.trackId
            AND l.lineKey = c.lineKey AND l.normalizedText = c.contextText
        LEFT JOIN occurrences AS o
            ON o.id = c.occurrenceId AND o.lyricLineId = l.id
        """.trimIndent(),
        """
        INSERT INTO sqlite_sequence(name, seq)
        SELECT s.name, s.seq FROM v14_sequences AS s
        WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence AS q WHERE q.name = s.name)
        """.trimIndent(),
        """
        UPDATE sqlite_sequence
        SET seq = (SELECT s.seq FROM v14_sequences AS s WHERE s.name = sqlite_sequence.name)
        WHERE EXISTS (SELECT 1 FROM v14_sequences AS s
                      WHERE s.name = sqlite_sequence.name AND s.seq > sqlite_sequence.seq)
        """.trimIndent(),

        // 4. Scope grammar packs and hidden markers to the deterministic legacy version.
        "ALTER TABLE grammar_packs ADD COLUMN versionUuid TEXT NOT NULL DEFAULT ''",
        "UPDATE grammar_packs SET versionUuid = trackExternalUuid",
        "DROP INDEX index_grammar_packs_trackExternalUuid",
        "CREATE UNIQUE INDEX index_grammar_packs_trackExternalUuid_versionUuid ON grammar_packs(trackExternalUuid, versionUuid)",
        "ALTER TABLE hidden_grammar_points ADD COLUMN versionUuid TEXT NOT NULL DEFAULT ''",
        "UPDATE hidden_grammar_points SET versionUuid = trackExternalUuid",
        "DROP INDEX index_hidden_grammar_points_track_line_point",
        "CREATE UNIQUE INDEX index_hidden_grammar_points_track_version_line_point ON hidden_grammar_points(trackExternalUuid, versionUuid, lineKey, pointKey)",

        // 5. Optional media evidence; no provider probing.
        "ALTER TABLE media_sources ADD COLUMN byteSize INTEGER",
        "ALTER TABLE media_sources ADD COLUMN audioSha256 TEXT",
        "ALTER TABLE media_sources ADD COLUMN recordingRevision INTEGER NOT NULL DEFAULT 0",
        "CREATE INDEX index_media_sources_byteSize ON media_sources(byteSize)",
        "CREATE INDEX index_media_sources_audioSha256 ON media_sources(audioSha256)",

        // 6. Count guard; foreign_key_check is consumed after the statements.
        "CREATE TEMP TABLE v14_guard (ok INTEGER NOT NULL CHECK(ok = 1))",
        """
        INSERT INTO v14_guard(ok)
        SELECT (SELECT count(*) FROM tracks) = (SELECT count(*) FROM track_lyric_state)
           AND (SELECT count(*) FROM tracks) = (SELECT count(*) FROM lyric_versions)
           AND (SELECT count(*) FROM v14_lines) = (SELECT count(*) FROM lyric_lines)
           AND (SELECT count(*) FROM v14_occurrences) = (SELECT count(*) FROM occurrences)
           AND (SELECT count(*) FROM v14_clips) = (SELECT count(*) FROM practice_clips)
        """.trimIndent(),
        "DROP TABLE v14_guard",
        "DROP TABLE v14_clips",
        "DROP TABLE v14_occurrences",
        "DROP TABLE v14_lines",
        "DROP TABLE v14_sequences",
    )
}
