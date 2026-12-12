-- Reference statements for Room Migration(13, 14). Review database.md first.
-- Run once in the caller's upgrade transaction, with foreign keys enabled.
-- Room manages user_version, room_master_table and the transaction.
-- Keep the statements in order. No destructive fallback or foreign key toggle.

-- 1. A version owns one independent set of lyrics. Legacy version IDs are
-- scoped to the version namespace and deterministically reuse the song UUID.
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
);
CREATE UNIQUE INDEX index_lyric_versions_trackId_versionUuid
    ON lyric_versions(trackId, versionUuid);
CREATE INDEX index_lyric_versions_trackId_createdAt
    ON lyric_versions(trackId, createdAt);
CREATE INDEX index_lyric_versions_trackId_contentFingerprint
    ON lyric_versions(trackId, contentFingerprint);

-- Full, decoded LRC is kept apart from the version list. No reconstructed
-- source is manufactured for old tracks.
CREATE TABLE lyric_version_sources (
    versionUuid TEXT NOT NULL PRIMARY KEY,
    sourceText TEXT NOT NULL,
    FOREIGN KEY (versionUuid) REFERENCES lyric_versions(versionUuid) ON DELETE CASCADE
);

-- At most one active choice per song. The composite FK prevents cross-song
-- choices. NO ACTION rejects deletion of the selected version.
CREATE TABLE track_lyric_state (
    trackId INTEGER NOT NULL PRIMARY KEY,
    activeVersionUuid TEXT NOT NULL,
    showTranslations INTEGER NOT NULL DEFAULT 1,
    FOREIGN KEY (trackId) REFERENCES tracks(id) ON DELETE CASCADE,
    FOREIGN KEY (trackId, activeVersionUuid)
        REFERENCES lyric_versions(trackId, versionUuid) ON DELETE NO ACTION
);
CREATE INDEX index_track_lyric_state_trackId_activeVersionUuid
    ON track_lyric_state(trackId, activeVersionUuid);

INSERT INTO lyric_versions
    (versionUuid, trackId, displayName, fileName, primaryLanguage,
     isMixedLanguage, splitRule, separator, contentFingerprint, createdAt)
SELECT externalUuid, id, '原有歌词', NULL, primaryLanguage,
       isMixedLanguage, 'LEGACY', NULL, NULL, createdAt
FROM tracks;
INSERT INTO track_lyric_state(trackId, activeVersionUuid, showTranslations)
SELECT id, externalUuid, 1 FROM tracks;

-- 2. Preserve local IDs, sequence high-water marks and the dependent rows.
-- v13 occurrences reference lyric_lines ON DELETE CASCADE. v13 clips have
-- no foreign keys. Rebuild the child before dropping its old parent.
CREATE TEMP TABLE v14_sequences AS
    SELECT name, seq FROM sqlite_sequence
    WHERE name IN ('lyric_lines', 'occurrences', 'practice_clips');
CREATE TEMP TABLE v14_occurrences AS SELECT * FROM occurrences;
CREATE TEMP TABLE v14_lines AS SELECT * FROM lyric_lines;
CREATE TEMP TABLE v14_clips AS SELECT * FROM practice_clips;
DROP TABLE practice_clips;
DROP TABLE occurrences;
DROP TABLE lyric_lines;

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
);
CREATE UNIQUE INDEX index_lyric_lines_versionUuid_lineKey
    ON lyric_lines(versionUuid, lineKey);
CREATE INDEX index_lyric_lines_trackId_versionUuid_lineOrder
    ON lyric_lines(trackId, versionUuid, lineOrder);
INSERT INTO lyric_lines
    (id, trackId, versionUuid, lineOrder, rawStartTimeMs, rawEndTimeMs,
     rawLineNumber, rawText, startTimeMs, endTimeMs, timingSource, normalizedText,
     language, inlineTimingMs, validityState, lineKey)
SELECT l.id, l.trackId, t.externalUuid, l.lineOrder, l.rawStartTimeMs, l.rawEndTimeMs,
       l.rawLineNumber, l.rawText, l.startTimeMs, l.endTimeMs, l.timingSource,
       l.normalizedText, l.language, l.inlineTimingMs, l.validityState, l.lineKey
FROM v14_lines AS l LEFT JOIN tracks AS t ON t.id = l.trackId;

-- Same definition and indexes as the exported Room v13 child table.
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
);
CREATE INDEX index_occurrences_lexemeId ON occurrences(lexemeId);
CREATE INDEX index_occurrences_lyricLineId ON occurrences(lyricLineId);
CREATE UNIQUE INDEX index_occurrences_identity
    ON occurrences(lexemeId, lyricLineId, utf16Start);
INSERT INTO occurrences
    (id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End,
     contextualMeaning, provenance, createdAt)
SELECT id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End,
       contextualMeaning, provenance, createdAt
FROM v14_occurrences;

-- 3. Clip snapshots outlive their source line. A detached snapshot has
-- no live line or occurrence and must never be relinked by ordinal.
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
);
CREATE UNIQUE INDEX index_practice_clips_externalUuid ON practice_clips(externalUuid);
CREATE INDEX index_practice_clips_trackId_createdAt ON practice_clips(trackId, createdAt);
CREATE INDEX index_practice_clips_trackId_lyricLineId ON practice_clips(trackId, lyricLineId);
CREATE INDEX index_practice_clips_lyricLineId ON practice_clips(lyricLineId);
CREATE INDEX index_practice_clips_occurrenceId ON practice_clips(occurrenceId);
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
    ON o.id = c.occurrenceId AND o.lyricLineId = l.id;

-- Restore high-water marks even when the previous largest ID was deleted.
INSERT INTO sqlite_sequence(name, seq)
SELECT s.name, s.seq FROM v14_sequences AS s
WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence AS q WHERE q.name = s.name);
UPDATE sqlite_sequence
SET seq = (SELECT s.seq FROM v14_sequences AS s WHERE s.name = sqlite_sequence.name)
WHERE EXISTS (SELECT 1 FROM v14_sequences AS s
              WHERE s.name = sqlite_sequence.name AND s.seq > sqlite_sequence.seq);

-- 4. Preserve pack IDs and children in place. Legacy external markers can
-- exist before a local track. Keep their composite identity without an FK.
ALTER TABLE grammar_packs ADD COLUMN versionUuid TEXT NOT NULL DEFAULT '';
UPDATE grammar_packs SET versionUuid = trackExternalUuid;
DROP INDEX index_grammar_packs_trackExternalUuid;
CREATE UNIQUE INDEX index_grammar_packs_trackExternalUuid_versionUuid
    ON grammar_packs(trackExternalUuid, versionUuid);
ALTER TABLE hidden_grammar_points ADD COLUMN versionUuid TEXT NOT NULL DEFAULT '';
UPDATE hidden_grammar_points SET versionUuid = trackExternalUuid;
DROP INDEX index_hidden_grammar_points_track_line_point;
CREATE UNIQUE INDEX index_hidden_grammar_points_track_version_line_point
    ON hidden_grammar_points(trackExternalUuid, versionUuid, lineKey, pointKey);

-- 5. New media metadata is optional evidence. Never open a provider here.
ALTER TABLE media_sources ADD COLUMN byteSize INTEGER;
ALTER TABLE media_sources ADD COLUMN audioSha256 TEXT;
ALTER TABLE media_sources ADD COLUMN recordingRevision INTEGER NOT NULL DEFAULT 0;
CREATE INDEX index_media_sources_byteSize ON media_sources(byteSize);
CREATE INDEX index_media_sources_audioSha256 ON media_sources(audioSha256);

-- 6. Abort the migration on any copy loss. Also check foreign_key_check
-- using the migration driver's query API before returning.
CREATE TEMP TABLE v14_guard (ok INTEGER NOT NULL CHECK(ok = 1));
INSERT INTO v14_guard(ok)
SELECT (SELECT count(*) FROM tracks) = (SELECT count(*) FROM track_lyric_state)
   AND (SELECT count(*) FROM tracks) = (SELECT count(*) FROM lyric_versions)
   AND (SELECT count(*) FROM v14_lines) = (SELECT count(*) FROM lyric_lines)
   AND (SELECT count(*) FROM v14_occurrences) = (SELECT count(*) FROM occurrences)
   AND (SELECT count(*) FROM v14_clips) = (SELECT count(*) FROM practice_clips);
DROP TABLE v14_guard;
DROP TABLE v14_clips;
DROP TABLE v14_occurrences;
DROP TABLE v14_lines;
DROP TABLE v14_sequences;
