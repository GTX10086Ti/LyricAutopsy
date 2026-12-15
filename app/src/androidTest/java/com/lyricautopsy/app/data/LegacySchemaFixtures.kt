package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteDatabase

/**
 * Exact exported v12 and v13 schemas generated from
 * `app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase/{12,13}.json`.
 * Only used to build populated legacy databases for the v14 upgrade tests.
 */
internal object LegacySchemaFixtures {
    const val V12_IDENTITY_HASH = "1ab2116ac778acf8c56772abb5ea543e"
    const val V13_IDENTITY_HASH = "274c26ffa13ceeb8b3a282d787b00497"

    val V12_DDL: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `schema_metadata` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `externalUuid` TEXT NOT NULL, `title` TEXT, `artist` TEXT, `durationMs` INTEGER, `primaryLanguage` TEXT, `isMixedLanguage` INTEGER NOT NULL DEFAULT 0, `sourceFingerprint` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_external_uuid` ON `tracks` (`externalUuid`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_source_fingerprint` ON `tracks` (`sourceFingerprint`)",
        "CREATE TABLE IF NOT EXISTS `media_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, `locator` TEXT NOT NULL, `healthState` TEXT NOT NULL, `permissionState` TEXT NOT NULL, `permissionDetail` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_media_sources_trackId` ON `media_sources` (`trackId`)",
        "CREATE TABLE IF NOT EXISTS `lyric_lines` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` INTEGER NOT NULL, `lineOrder` INTEGER NOT NULL, `rawStartTimeMs` INTEGER NOT NULL, `rawEndTimeMs` INTEGER, `rawLineNumber` INTEGER NOT NULL, `rawText` TEXT NOT NULL, `startTimeMs` INTEGER NOT NULL, `endTimeMs` INTEGER NOT NULL, `timingSource` TEXT NOT NULL, `normalizedText` TEXT NOT NULL, `language` TEXT, `inlineTimingMs` TEXT, `validityState` TEXT NOT NULL, `lineKey` TEXT NOT NULL DEFAULT '', FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_lyric_lines_trackId` ON `lyric_lines` (`trackId`)",
        "CREATE INDEX IF NOT EXISTS `index_lyric_lines_lineOrder` ON `lyric_lines` (`lineOrder`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_lyric_lines_trackId_lineKey` ON `lyric_lines` (`trackId`, `lineKey`)",
        "CREATE TABLE IF NOT EXISTS `language_packs` (`language` TEXT NOT NULL, `version` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `license` TEXT NOT NULL, `installationState` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`language`))",
        "CREATE TABLE IF NOT EXISTS `lexemes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `externalUuid` TEXT NOT NULL, `language` TEXT NOT NULL, `normalizedForm` TEXT NOT NULL, `displayForm` TEXT NOT NULL, `partOfSpeech` TEXT, `ipa` TEXT, `reading` TEXT, `baseMeaning` TEXT, `meaningSource` TEXT, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_lexemes_external_uuid` ON `lexemes` (`externalUuid`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_lexemes_language_normalized_form` ON `lexemes` (`language`, `normalizedForm`)",
        "CREATE TABLE IF NOT EXISTS `occurrences` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lexemeId` INTEGER NOT NULL, `lyricLineId` INTEGER NOT NULL, `language` TEXT NOT NULL, `surface` TEXT NOT NULL, `utf16Start` INTEGER NOT NULL, `utf16End` INTEGER NOT NULL, `contextualMeaning` TEXT, `provenance` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`lyricLineId`) REFERENCES `lyric_lines`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_occurrences_lexemeId` ON `occurrences` (`lexemeId`)",
        "CREATE INDEX IF NOT EXISTS `index_occurrences_lyricLineId` ON `occurrences` (`lyricLineId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_occurrences_identity` ON `occurrences` (`lexemeId`, `lyricLineId`, `utf16Start`)",
        "CREATE TABLE IF NOT EXISTS `user_lexeme_content` (`lexemeId` INTEGER NOT NULL, `note` TEXT, `familiarity` TEXT NOT NULL, `hidden` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`), FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE TABLE IF NOT EXISTS `tags` (`tagId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)",
        "CREATE TABLE IF NOT EXISTS `lexeme_tags` (`lexemeId` INTEGER NOT NULL, `tagId` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`, `tagId`), FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`tagId`) REFERENCES `tags`(`tagId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_lexeme_tags_tagId` ON `lexeme_tags` (`tagId`)",
        "CREATE TABLE IF NOT EXISTS `user_overrides` (`overrideId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lexemeId` INTEGER NOT NULL, `field` TEXT NOT NULL, `value` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_user_overrides_lexemeId_field` ON `user_overrides` (`lexemeId`, `field`)",
        "CREATE TABLE IF NOT EXISTS `hidden_grammar_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackExternalUuid` TEXT NOT NULL, `lineKey` TEXT NOT NULL, `pointKey` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_hidden_grammar_points_track_line_point` ON `hidden_grammar_points` (`trackExternalUuid`, `lineKey`, `pointKey`)",
        "CREATE TABLE IF NOT EXISTS `review_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `externalUuid` TEXT NOT NULL, `lexemeId` INTEGER NOT NULL, `initialRating` TEXT NOT NULL, `finalRating` TEXT NOT NULL, `wasRerated` INTEGER NOT NULL, `detailOpened` INTEGER NOT NULL, `occurredAt` INTEGER NOT NULL, `responseTimeMs` INTEGER, `schedulerVersion` TEXT NOT NULL DEFAULT 'legacy', FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_review_events_external_uuid` ON `review_events` (`externalUuid`)",
        "CREATE INDEX IF NOT EXISTS `index_review_events_lexemeId` ON `review_events` (`lexemeId`)",
        "CREATE INDEX IF NOT EXISTS `index_review_events_occurredAt` ON `review_events` (`occurredAt`)",
        "CREATE TABLE IF NOT EXISTS `review_states` (`lexemeId` INTEGER NOT NULL, `lastRating` TEXT NOT NULL, `lastReviewedAt` INTEGER NOT NULL, `dueAt` INTEGER NOT NULL, `reviewCount` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`), FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_review_states_dueAt` ON `review_states` (`dueAt`)",
        "CREATE TABLE IF NOT EXISTS `grammar_packs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackExternalUuid` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, `source` TEXT NOT NULL, `model` TEXT, `promptVersion` TEXT, `explanationLanguage` TEXT, `lyricsFingerprint` TEXT NOT NULL, `trackFingerprint` TEXT NOT NULL, `primaryLanguage` TEXT, `batchIndex` INTEGER, `batchTotal` INTEGER, `packGeneratedAt` INTEGER, `importedAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_grammar_packs_trackExternalUuid` ON `grammar_packs` (`trackExternalUuid`)",
        "CREATE TABLE IF NOT EXISTS `grammar_pack_lines` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `packId` INTEGER NOT NULL, `lineKey` TEXT NOT NULL, `lineOrder` INTEGER NOT NULL, `text` TEXT, `textHash` TEXT, `language` TEXT, FOREIGN KEY(`packId`) REFERENCES `grammar_packs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_grammar_pack_lines_packId` ON `grammar_pack_lines` (`packId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_grammar_pack_lines_packId_lineKey` ON `grammar_pack_lines` (`packId`, `lineKey`)",
        "CREATE TABLE IF NOT EXISTS `grammar_pack_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lineId` INTEGER NOT NULL, `type` TEXT NOT NULL, `quote` TEXT NOT NULL, `explanation` TEXT NOT NULL, `order` INTEGER NOT NULL, `pointKey` TEXT NOT NULL, FOREIGN KEY(`lineId`) REFERENCES `grammar_pack_lines`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_grammar_pack_points_lineId` ON `grammar_pack_points` (`lineId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_grammar_pack_points_lineId_pointKey` ON `grammar_pack_points` (`lineId`, `pointKey`)",
    )

    val V13_DDL: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `schema_metadata` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `externalUuid` TEXT NOT NULL, `title` TEXT, `artist` TEXT, `durationMs` INTEGER, `primaryLanguage` TEXT, `isMixedLanguage` INTEGER NOT NULL DEFAULT 0, `sourceFingerprint` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_external_uuid` ON `tracks` (`externalUuid`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_source_fingerprint` ON `tracks` (`sourceFingerprint`)",
        "CREATE TABLE IF NOT EXISTS `media_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, `locator` TEXT NOT NULL, `healthState` TEXT NOT NULL, `permissionState` TEXT NOT NULL, `permissionDetail` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_media_sources_trackId` ON `media_sources` (`trackId`)",
        "CREATE TABLE IF NOT EXISTS `lyric_lines` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` INTEGER NOT NULL, `lineOrder` INTEGER NOT NULL, `rawStartTimeMs` INTEGER NOT NULL, `rawEndTimeMs` INTEGER, `rawLineNumber` INTEGER NOT NULL, `rawText` TEXT NOT NULL, `startTimeMs` INTEGER NOT NULL, `endTimeMs` INTEGER NOT NULL, `timingSource` TEXT NOT NULL, `normalizedText` TEXT NOT NULL, `language` TEXT, `inlineTimingMs` TEXT, `validityState` TEXT NOT NULL, `lineKey` TEXT NOT NULL DEFAULT '', FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_lyric_lines_trackId` ON `lyric_lines` (`trackId`)",
        "CREATE INDEX IF NOT EXISTS `index_lyric_lines_lineOrder` ON `lyric_lines` (`lineOrder`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_lyric_lines_trackId_lineKey` ON `lyric_lines` (`trackId`, `lineKey`)",
        "CREATE TABLE IF NOT EXISTS `language_packs` (`language` TEXT NOT NULL, `version` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `license` TEXT NOT NULL, `installationState` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`language`))",
        "CREATE TABLE IF NOT EXISTS `lexemes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `externalUuid` TEXT NOT NULL, `language` TEXT NOT NULL, `normalizedForm` TEXT NOT NULL, `displayForm` TEXT NOT NULL, `partOfSpeech` TEXT, `ipa` TEXT, `reading` TEXT, `baseMeaning` TEXT, `meaningSource` TEXT, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_lexemes_external_uuid` ON `lexemes` (`externalUuid`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_lexemes_language_normalized_form` ON `lexemes` (`language`, `normalizedForm`)",
        "CREATE TABLE IF NOT EXISTS `occurrences` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lexemeId` INTEGER NOT NULL, `lyricLineId` INTEGER NOT NULL, `language` TEXT NOT NULL, `surface` TEXT NOT NULL, `utf16Start` INTEGER NOT NULL, `utf16End` INTEGER NOT NULL, `contextualMeaning` TEXT, `provenance` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`lyricLineId`) REFERENCES `lyric_lines`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_occurrences_lexemeId` ON `occurrences` (`lexemeId`)",
        "CREATE INDEX IF NOT EXISTS `index_occurrences_lyricLineId` ON `occurrences` (`lyricLineId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_occurrences_identity` ON `occurrences` (`lexemeId`, `lyricLineId`, `utf16Start`)",
        "CREATE TABLE IF NOT EXISTS `user_lexeme_content` (`lexemeId` INTEGER NOT NULL, `note` TEXT, `familiarity` TEXT NOT NULL, `hidden` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`), FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE TABLE IF NOT EXISTS `tags` (`tagId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)",
        "CREATE TABLE IF NOT EXISTS `lexeme_tags` (`lexemeId` INTEGER NOT NULL, `tagId` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`, `tagId`), FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`tagId`) REFERENCES `tags`(`tagId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_lexeme_tags_tagId` ON `lexeme_tags` (`tagId`)",
        "CREATE TABLE IF NOT EXISTS `user_overrides` (`overrideId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lexemeId` INTEGER NOT NULL, `field` TEXT NOT NULL, `value` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_user_overrides_lexemeId_field` ON `user_overrides` (`lexemeId`, `field`)",
        "CREATE TABLE IF NOT EXISTS `hidden_grammar_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackExternalUuid` TEXT NOT NULL, `lineKey` TEXT NOT NULL, `pointKey` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_hidden_grammar_points_track_line_point` ON `hidden_grammar_points` (`trackExternalUuid`, `lineKey`, `pointKey`)",
        "CREATE TABLE IF NOT EXISTS `review_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `externalUuid` TEXT NOT NULL, `lexemeId` INTEGER NOT NULL, `initialRating` TEXT NOT NULL, `finalRating` TEXT NOT NULL, `wasRerated` INTEGER NOT NULL, `detailOpened` INTEGER NOT NULL, `occurredAt` INTEGER NOT NULL, `responseTimeMs` INTEGER, `schedulerVersion` TEXT NOT NULL DEFAULT 'legacy', FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_review_events_external_uuid` ON `review_events` (`externalUuid`)",
        "CREATE INDEX IF NOT EXISTS `index_review_events_lexemeId` ON `review_events` (`lexemeId`)",
        "CREATE INDEX IF NOT EXISTS `index_review_events_occurredAt` ON `review_events` (`occurredAt`)",
        "CREATE TABLE IF NOT EXISTS `review_states` (`lexemeId` INTEGER NOT NULL, `lastRating` TEXT NOT NULL, `lastReviewedAt` INTEGER NOT NULL, `dueAt` INTEGER NOT NULL, `reviewCount` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`), FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_review_states_dueAt` ON `review_states` (`dueAt`)",
        "CREATE TABLE IF NOT EXISTS `grammar_packs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackExternalUuid` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, `source` TEXT NOT NULL, `model` TEXT, `promptVersion` TEXT, `explanationLanguage` TEXT, `lyricsFingerprint` TEXT NOT NULL, `trackFingerprint` TEXT NOT NULL, `primaryLanguage` TEXT, `batchIndex` INTEGER, `batchTotal` INTEGER, `packGeneratedAt` INTEGER, `importedAt` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_grammar_packs_trackExternalUuid` ON `grammar_packs` (`trackExternalUuid`)",
        "CREATE TABLE IF NOT EXISTS `grammar_pack_lines` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `packId` INTEGER NOT NULL, `lineKey` TEXT NOT NULL, `lineOrder` INTEGER NOT NULL, `text` TEXT, `textHash` TEXT, `language` TEXT, FOREIGN KEY(`packId`) REFERENCES `grammar_packs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_grammar_pack_lines_packId` ON `grammar_pack_lines` (`packId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_grammar_pack_lines_packId_lineKey` ON `grammar_pack_lines` (`packId`, `lineKey`)",
        "CREATE TABLE IF NOT EXISTS `grammar_pack_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lineId` INTEGER NOT NULL, `type` TEXT NOT NULL, `quote` TEXT NOT NULL, `explanation` TEXT NOT NULL, `order` INTEGER NOT NULL, `pointKey` TEXT NOT NULL, FOREIGN KEY(`lineId`) REFERENCES `grammar_pack_lines`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_grammar_pack_points_lineId` ON `grammar_pack_points` (`lineId`)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_grammar_pack_points_lineId_pointKey` ON `grammar_pack_points` (`lineId`, `pointKey`)",
        "CREATE TABLE IF NOT EXISTS `practice_clips` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `externalUuid` TEXT NOT NULL, `trackId` INTEGER NOT NULL, `lyricLineId` INTEGER NOT NULL, `lineKey` TEXT NOT NULL, `lineOrder` INTEGER NOT NULL, `contextText` TEXT NOT NULL, `occurrenceId` INTEGER, `utf16Start` INTEGER, `utf16End` INTEGER, `selectedText` TEXT, `name` TEXT NOT NULL, `startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, `source` TEXT NOT NULL, `estimated` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS `index_practice_clips_trackId_createdAt` ON `practice_clips` (`trackId`, `createdAt`)",
        "CREATE INDEX IF NOT EXISTS `index_practice_clips_trackId_lyricLineId` ON `practice_clips` (`trackId`, `lyricLineId`)",
    )

    fun createV12(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        V12_DDL.forEach(db::execSQL)
        db.execSQL("INSERT OR REPLACE INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '12')")
    }

    fun createV13(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        V13_DDL.forEach(db::execSQL)
        db.execSQL("INSERT OR REPLACE INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '13')")
    }
}
