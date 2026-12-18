-- V1.3 reference delta for Room v14. Execute one statement per execSQL
-- inside Room's upgrade transaction. No implicit enrollment or re-extraction.

CREATE TABLE vocabulary_entries (
    language TEXT NOT NULL,
    normalizedForm TEXT NOT NULL,
    displayForm TEXT NOT NULL,
    searchKey TEXT NOT NULL,
    PRIMARY KEY (language, normalizedForm)
);

CREATE INDEX index_vocabulary_entries_language_searchKey
    ON vocabulary_entries (language, searchKey);

CREATE TABLE vocabulary_senses (
    language TEXT NOT NULL,
    normalizedForm TEXT NOT NULL,
    senseOrder INTEGER NOT NULL,
    partOfSpeech TEXT,
    meaning TEXT,
    ipa TEXT,
    reading TEXT,
    PRIMARY KEY (language, normalizedForm, senseOrder),
    FOREIGN KEY (language, normalizedForm)
        REFERENCES vocabulary_entries (language, normalizedForm) ON DELETE CASCADE
);

CREATE TABLE vocabulary_groups (
    language TEXT NOT NULL,
    groupKey TEXT NOT NULL,
    displayName TEXT NOT NULL,
    selected INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (language, groupKey)
);

CREATE TABLE vocabulary_memberships (
    language TEXT NOT NULL,
    groupKey TEXT NOT NULL,
    normalizedForm TEXT NOT NULL,
    PRIMARY KEY (language, groupKey, normalizedForm),
    FOREIGN KEY (language, groupKey)
        REFERENCES vocabulary_groups (language, groupKey) ON DELETE CASCADE
);

CREATE INDEX index_vocabulary_memberships_language_normalizedForm_groupKey
    ON vocabulary_memberships (language, normalizedForm, groupKey);

CREATE TABLE vocabulary_language_state (
    language TEXT NOT NULL PRIMARY KEY,
    scopeMode TEXT NOT NULL DEFAULT 'ALL',
    dictionaryRevision INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE lexeme_study_preferences (
    lexemeId INTEGER NOT NULL PRIMARY KEY,
    preference TEXT NOT NULL,
    FOREIGN KEY (lexemeId) REFERENCES lexemes (id) ON DELETE CASCADE
);

-- Only new song/version writers schedule initial recognition. Existing versions
-- and restored snapshots have no pending work, even if they have zero hits.
CREATE TABLE pending_lexeme_extractions (
    versionUuid TEXT NOT NULL,
    language TEXT NOT NULL,
    PRIMARY KEY (versionUuid, language),
    FOREIGN KEY (versionUuid) REFERENCES lyric_versions (versionUuid) ON DELETE CASCADE
);
