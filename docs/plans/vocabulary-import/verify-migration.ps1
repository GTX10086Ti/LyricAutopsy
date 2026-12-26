# PowerShell 7 + sqlite3. Every case runs in a fresh in-memory database.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$schemaPath = Join-Path $PSScriptRoot '../../../app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase/14.json'
$db = (Get-Content -LiteralPath $schemaPath -Raw -Encoding utf8 | ConvertFrom-Json).database
if ($db.version -ne 14 -or $db.identityHash -ne '957be0ce1a552f0566be0ccf0953a6e2') {
    throw 'Review the Room v14 baseline before running the migration checks.'
}
$ddl = foreach ($entity in $db.entities) {
    $entity.createSql.Replace('${TABLE_NAME}', $entity.tableName) + ';'
    foreach ($index in $entity.indices) {
        $index.createSql.Replace('${TABLE_NAME}', $entity.tableName) + ';'
    }
}
$delta = Get-Content -Raw -Encoding utf8 -LiteralPath (Join-Path $PSScriptRoot 'migration-14-15.sql')
$projection = Get-Content -Raw -Encoding utf8 -LiteralPath (Join-Path $PSScriptRoot 'study-projection.sql')
$initial = @'
PRAGMA user_version = 14;
CREATE TEMP TABLE assertion (ok INTEGER NOT NULL CHECK (ok = 1));
INSERT INTO tracks VALUES (1,'song','Test',NULL,25000,'en',0,'fp',1);
INSERT INTO lyric_versions VALUES
 ('A',1,'A',NULL,'en',0,'LEGACY',NULL,NULL,1),
 ('B',1,'B',NULL,'en',0,'LEGACY',NULL,NULL,2);
INSERT INTO track_lyric_state VALUES (1,'A',1);
INSERT INTO lyric_lines VALUES
 (1,1,'A',1,1000,NULL,1,'happy happy',1000,3000,'DERIVED','happy happy','en',NULL,'VALID','line',NULL,NULL,NULL);
INSERT INTO lexemes VALUES
 (1,'word1','en','happy','Happy',NULL,NULL,NULL,'glad','DICTIONARY',1),
 (2,'word2','en','future','future',NULL,NULL,NULL,NULL,NULL,1),
 (3,'word3','en','known','known',NULL,NULL,NULL,NULL,NULL,1),
 (4,'word4','ja','happy','happy',NULL,NULL,NULL,NULL,NULL,1),
 (5,'word5','en','due','due',NULL,NULL,NULL,NULL,NULL,1);
INSERT INTO occurrences VALUES
 (1,1,1,'en','happy',0,5,'glad','DICTIONARY',1),
 (2,1,1,'en','happy',6,11,'glad','DICTIONARY',1);
INSERT INTO practice_clips VALUES
 (1,'clip',1,'A',1,'line',1,'happy happy',2,6,11,'happy','second',2000,3000,'歌曲精听',0,1);
INSERT INTO user_lexeme_content VALUES
 (1,'keep','LEARNING',1,1),(3,NULL,'KNOWN',0,1),(5,NULL,'KNOWN',0,1);
INSERT INTO user_overrides VALUES (1,1,'MEANING','my meaning',1);
INSERT INTO tags VALUES (1,'ielts',1);
INSERT INTO lexeme_tags VALUES (1,1);
INSERT INTO review_states VALUES (2,'KNOW',1,101,1,1),(5,'KNOW',1,100,1,1);
INSERT INTO review_events VALUES (1,'event',5,'KNOW','KNOW',0,1,1,100,'legacy');
'@
$setup = ($ddl -join "`n") + "`n" + $initial + "`n"
$upgrade = "BEGIN;`n$delta`nPRAGMA user_version=15;`nCOMMIT;`n"
$read = "CREATE TEMP VIEW study AS `n" + $projection.Replace(':now','100') + "`n;`n"
function Test-VocabularySql([string]$Name, [string]$Sql, [string]$ExpectedError = '') {
    $inputSql = "PRAGMA foreign_keys=ON;`n$setup`n$Sql`nPRAGMA foreign_key_check;`nPRAGMA integrity_check;"
    $result = @($inputSql | sqlite3 -batch -bail ':memory:' 2>&1)
    $code = $LASTEXITCODE
    if ($ExpectedError) {
        if ($code -eq 0 -or ($result -join "`n") -notmatch $ExpectedError) {
            throw "$Name expected $ExpectedError, got $result"
        }
    } elseif ($code -ne 0 -or $result.Count -ne 1 -or $result[0].ToString() -ne 'ok') {
        throw "$Name failed ($code) $result"
    }
    Write-Output "PASS $Name"
}
$ready = $upgrade + $read
Test-VocabularySql 'rollback leaves v14 intact' ("BEGIN;`n$delta`nPRAGMA user_version=15;`nROLLBACK;`n" + @'
INSERT INTO assertion SELECT
 (SELECT user_version FROM pragma_user_version)=14 AND
 NOT EXISTS(SELECT 1 FROM sqlite_master WHERE name LIKE 'vocabulary_%'
   OR name IN ('pending_lexeme_extractions','lexeme_study_preferences')) AND
 (SELECT COUNT(*) FROM occurrences)=2;
'@)
Test-VocabularySql 'populated upgrade, no work scheduled, due boundary and hidden' ($ready + @'
INSERT INTO assertion SELECT
 (SELECT user_version FROM pragma_user_version)=15 AND
 (SELECT COUNT(*) FROM pending_lexeme_extractions)=0 AND
 (SELECT COUNT(*) FROM study)=5 AND (SELECT SUM(inScope) FROM study)=5 AND
 (SELECT SUM(isNew) FROM study)=2 AND (SELECT SUM(isDue) FROM study)=1 AND
 EXISTS(SELECT 1 FROM study WHERE lexemeId=1 AND isNew=1 AND marked=1) AND
 EXISTS(SELECT 1 FROM study WHERE lexemeId=3 AND isNew=0 AND marked=0) AND
 EXISTS(SELECT 1 FROM study WHERE lexemeId=5 AND isDue=1 AND marked=0) AND
 EXISTS(SELECT 1 FROM practice_clips WHERE occurrenceId=2 AND startMs=2000) AND
 EXISTS(SELECT 1 FROM review_events WHERE externalUuid='event') AND
 EXISTS(SELECT 1 FROM user_lexeme_content WHERE note='keep' AND hidden=1);
'@)
$dictionary = @'
INSERT INTO vocabulary_entries VALUES ('en','happy','happy','happy'),('en','habit','habit','habit');
INSERT INTO vocabulary_senses VALUES
 ('en','happy',0,'adj','cheerful','old',NULL),('en','habit',0,'n','routine',NULL,NULL),
 ('en','habit',1,'n','clothing',NULL,NULL);
INSERT INTO vocabulary_groups VALUES ('en','ielts','IELTS',1),('en','cet-6','CET-6',1);
INSERT INTO vocabulary_memberships VALUES
 ('en','ielts','happy'),('en','cet-6','happy'),('en','ielts','habit'),('en','ielts','absent');
INSERT INTO vocabulary_language_state VALUES ('en','SELECTED',1),('ja','SELECTED',0);
'@
Test-VocabularySql 'overlap, unmatched membership, independent languages, force, ignore and reset' ($ready + $dictionary + @'
INSERT INTO assertion SELECT
 (SELECT COUNT(*) FROM study)=5 AND (SELECT SUM(inScope) FROM study)=1 AND
 (SELECT SUM(isNew) FROM study)=1 AND (SELECT SUM(isDue) FROM study)=0 AND
 EXISTS(SELECT 1 FROM study WHERE lexemeId=4 AND inScope=0);
INSERT INTO lexeme_study_preferences VALUES (1,'IGNORE'),(2,'FORCE'),(3,'FORCE'),(5,'FORCE');
UPDATE vocabulary_groups SET selected=0 WHERE language='en';
INSERT INTO assertion SELECT
 (SELECT SUM(inScope) FROM study)=3 AND (SELECT SUM(isNew) FROM study)=0 AND
 (SELECT SUM(isDue) FROM study)=1 AND (SELECT SUM(marked) FROM study)=1 AND
 EXISTS(SELECT 1 FROM study WHERE lexemeId=2 AND dueAt=101 AND isDue=0);
DELETE FROM lexeme_study_preferences;
INSERT INTO assertion SELECT SUM(inScope)=0 FROM study;
UPDATE vocabulary_language_state SET scopeMode='ALL' WHERE language='ja';
INSERT INTO assertion SELECT SUM(inScope)=1 AND SUM(isNew)=1 FROM study;
'@)
Test-VocabularySql 'partial update, correction reset, rollback and independent removals' ($ready + $dictionary + @'
UPDATE vocabulary_senses SET meaning='joyful',ipa=COALESCE(NULLIF(trim(' '),''),ipa)
 WHERE language='en' AND normalizedForm='happy' AND senseOrder=0;
INSERT INTO user_overrides VALUES (2,1,'IPA','mine',2);
CREATE TEMP VIEW pronunciation AS
 SELECT COALESCE(o.value,l.ipa,s.ipa) AS ipa FROM lexemes l
 LEFT JOIN user_overrides o ON o.lexemeId=l.id AND o.field='IPA'
 LEFT JOIN vocabulary_senses s ON s.language=l.language AND s.normalizedForm=l.normalizedForm AND s.senseOrder=0
 WHERE l.id=1;
INSERT INTO assertion SELECT ipa='mine' FROM pronunciation;
DELETE FROM user_overrides WHERE lexemeId=1 AND field='IPA';
INSERT INTO assertion SELECT ipa='old' FROM pronunciation;
BEGIN;
DELETE FROM vocabulary_entries;
DELETE FROM vocabulary_groups;
ROLLBACK;
INSERT INTO assertion SELECT
 (SELECT COUNT(*) FROM vocabulary_senses)=3 AND
 EXISTS(SELECT 1 FROM vocabulary_senses WHERE meaning='joyful' AND ipa='old');
DELETE FROM vocabulary_entries WHERE language='en';
DELETE FROM vocabulary_groups WHERE language='en' AND groupKey='ielts';
INSERT INTO assertion SELECT
 (SELECT COUNT(*) FROM vocabulary_senses)=0 AND (SELECT COUNT(*) FROM vocabulary_memberships)=1 AND
 (SELECT COUNT(*) FROM lexeme_tags)=1 AND (SELECT COUNT(*) FROM lexemes)=5 AND
 EXISTS(SELECT 1 FROM user_overrides WHERE value='my meaning') AND
 EXISTS(SELECT 1 FROM pronunciation WHERE ipa IS NULL) AND
 EXISTS(SELECT 1 FROM study WHERE lexemeId=1 AND inScope=1);
'@)
Test-VocabularySql 'version ownership, repeated positions and clip snapshot' ($ready + @'
CREATE TEMP VIEW hits AS SELECT o.* FROM occurrences o
 JOIN lyric_lines ll ON ll.id=o.lyricLineId
 JOIN track_lyric_state a ON a.trackId=ll.trackId AND a.activeVersionUuid=ll.versionUuid;
INSERT INTO assertion SELECT COUNT(*)=2 AND COUNT(DISTINCT lexemeId)=1 FROM hits;
UPDATE track_lyric_state SET activeVersionUuid='B';
INSERT INTO assertion SELECT COUNT(*)=0 FROM hits;
INSERT INTO pending_lexeme_extractions VALUES ('A','en');
DELETE FROM lyric_versions WHERE versionUuid='A';
INSERT INTO assertion SELECT NOT EXISTS(SELECT 1 FROM pending_lexeme_extractions)
 AND EXISTS(SELECT 1 FROM practice_clips WHERE occurrenceId IS NULL AND lyricLineId IS NULL
   AND sourceVersionUuid='A' AND selectedText='happy' AND startMs=2000 AND endMs=3000)
 AND (SELECT COUNT(*) FROM study)=5;
'@)
Test-VocabularySql 'replacement at the same start keeps the line and detaches only the obsolete hit' ($ready + @'
BEGIN;
DELETE FROM occurrences WHERE id=2;
INSERT INTO occurrences VALUES (3,1,1,'en','happ',6,10,NULL,NULL,2);
COMMIT;
INSERT INTO assertion SELECT
 EXISTS(SELECT 1 FROM occurrences WHERE id=1 AND utf16Start=0 AND utf16End=5)
 AND EXISTS(SELECT 1 FROM occurrences WHERE id=3 AND utf16Start=6 AND utf16End=10)
 AND EXISTS(SELECT 1 FROM practice_clips WHERE occurrenceId IS NULL AND lyricLineId=1
    AND selectedText='happy' AND utf16Start=6 AND utf16End=11 AND startMs=2000 AND endMs=3000)
 AND EXISTS(SELECT 1 FROM user_lexeme_content WHERE lexemeId=1 AND note='keep');
'@)
Test-VocabularySql 'incremental group import with 5000 prior and 100 new members' ($ready + @'
INSERT INTO vocabulary_groups VALUES ('en','ielts','IELTS',0);
WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<5000)
 INSERT INTO vocabulary_memberships SELECT 'en','ielts','word-'||i FROM n;
CREATE TEMP TABLE incoming AS
 WITH RECURSIVE n(i) AS (VALUES(4801) UNION ALL SELECT i+1 FROM n WHERE i<5100)
 SELECT 'en' AS language,'ielts' AS groupKey,'word-'||i AS normalizedForm FROM n;
BEGIN;
INSERT OR IGNORE INTO vocabulary_memberships SELECT * FROM incoming;
ROLLBACK;
INSERT INTO assertion SELECT COUNT(*)=5000 FROM vocabulary_memberships;
INSERT OR IGNORE INTO vocabulary_memberships SELECT * FROM incoming;
INSERT OR IGNORE INTO vocabulary_memberships SELECT * FROM incoming;
INSERT INTO assertion SELECT COUNT(*)=5100 FROM vocabulary_memberships;
DELETE FROM vocabulary_memberships WHERE language='en' AND groupKey='ielts';
INSERT INTO vocabulary_memberships SELECT * FROM incoming;
INSERT INTO assertion SELECT COUNT(*)=300 AND (SELECT COUNT(*) FROM study)=5 FROM vocabulary_memberships;
'@)
Test-VocabularySql 'zero-hit pass consumes only its pending language on successful commit' ($ready + @'
INSERT INTO pending_lexeme_extractions VALUES ('A','en'),('A','ja');
BEGIN;
DELETE FROM pending_lexeme_extractions WHERE versionUuid='A' AND language='ja';
ROLLBACK;
INSERT INTO assertion SELECT COUNT(*)=2 FROM pending_lexeme_extractions;
BEGIN;
DELETE FROM pending_lexeme_extractions WHERE versionUuid='A' AND language='ja';
COMMIT;
INSERT INTO assertion SELECT COUNT(*)=1 AND MIN(language)='en' FROM pending_lexeme_extractions;
INSERT INTO assertion SELECT COUNT(*)=0 FROM occurrences WHERE language='ja';
'@)
Test-VocabularySql 'membership cannot cross languages' ($ready + $dictionary +
    "INSERT INTO vocabulary_memberships VALUES ('ja','ielts','happy');") 'FOREIGN KEY'
Test-VocabularySql 'duplicate membership rejected' ($ready + $dictionary +
    "INSERT INTO vocabulary_memberships VALUES ('en','ielts','happy');") 'UNIQUE'
Test-VocabularySql 'preference requires learning record' ($ready +
    "INSERT INTO lexeme_study_preferences VALUES (999,'FORCE');") 'FOREIGN KEY'
