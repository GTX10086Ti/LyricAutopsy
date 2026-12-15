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
}
