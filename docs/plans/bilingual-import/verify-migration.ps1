# Run with PowerShell 7 and sqlite3 on PATH. Only in-memory databases are opened.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false  # Negative checks inspect the sqlite3 exit code.
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$history = 'app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase'
$baseline = '200493d274a6c012ff1fa08d1def8bb2a7a2ad3b'
$schema12 = (Get-Content -Raw -Encoding utf8 (Join-Path $root "$history/12.json") | ConvertFrom-Json).database
if (Test-Path (Join-Path $root "$history/13.json")) {
    $schema13 = (Get-Content -Raw -Encoding utf8 (Join-Path $root "$history/13.json") | ConvertFrom-Json).database
} else {
    $json = git -C $root show "${baseline}:$history/13.json"
    if ($LASTEXITCODE) { throw "Need the listening-practice schema in the checkout or Git object $baseline" }
    $schema13 = ($json | Out-String | ConvertFrom-Json).database
}
$upgrade = Get-Content -Raw -Encoding utf8 (Join-Path $PSScriptRoot 'migration-13-14.sql')
function Get-EntitySql($entities) {
    foreach ($entity in $entities) {
        $entity.createSql.Replace('${TABLE_NAME}', $entity.tableName) + ';'
        foreach ($index in $entity.indices) {
            $index.createSql.Replace('${TABLE_NAME}', $entity.tableName) + ';'
        }
    }
}
$ddl12 = (Get-EntitySql $schema12.entities) -join "`n"
$ddl13 = (Get-EntitySql $schema13.entities) -join "`n"
$clips = (Get-EntitySql ($schema13.entities | Where-Object tableName -EQ 'practice_clips')) -join "`n"
if (!$clips -or ($schema13.entities.Count -ne ($schema12.entities.Count + 1))) { throw 'Unexpected baseline schema' }

function Test-LyricMigration([string]$name, [string]$sql, [string]$expectedError = '') {
    $result = @(".bail on`nPRAGMA foreign_keys=ON;`n$sql`nPRAGMA foreign_key_check;`nPRAGMA integrity_check;" |
        sqlite3 -batch -bail ':memory:' 2>&1)
    if ($expectedError) {
        if (!$LASTEXITCODE -or (($result -join "`n") -notmatch $expectedError)) { throw "$name failed: $result" }
    } elseif ($LASTEXITCODE -or ($result.Count -ne 1) -or ($result[0].ToString() -ne 'ok')) {
        throw "$name failed: $result"
    }
    Write-Output "PASS $name"
}

$rows = @'
INSERT INTO tracks VALUES
 (7,'songA','A',NULL,20000,'en',0,'fpA',10),(8,'songB','B',NULL,10000,NULL,1,'fpB',11);
INSERT INTO media_sources VALUES (4,7,'LOCAL_FILE','content://a','HEALTHY','PERSISTED',NULL,12);
INSERT INTO lyric_lines VALUES
 (11,7,1,12000,NULL,2,'[00:12]Go',12000,15000,'DERIVED','Go','en','12000','VALID','en|Go|1'),
 (12,7,2,15000,NULL,3,'[00:15]Go',15000,20000,'DERIVED','Go','en',NULL,'VALID','en|Go|2');
UPDATE sqlite_sequence SET seq=90 WHERE name='lyric_lines';
INSERT INTO lexemes VALUES (13,'lex','en','go','Go',NULL,NULL,NULL,NULL,NULL,12);
INSERT INTO occurrences VALUES (14,13,11,'en','Go',0,2,NULL,'DICTIONARY',12);
INSERT INTO user_lexeme_content VALUES (13,'note','KNOWN',0,12);
INSERT INTO review_states VALUES (13,'GOOD',12,100,1,12);
INSERT INTO review_events VALUES (1,'evt',13,'GOOD','GOOD',0,1,12,300,'legacy');
INSERT INTO grammar_packs VALUES (31,'songA',1,'external',NULL,NULL,NULL,'lf','fpA','en',NULL,NULL,12,13);
INSERT INTO grammar_pack_lines VALUES (32,31,'en|Go|1',1,'Go',NULL,'en');
INSERT INTO grammar_pack_points VALUES (33,32,'type','Go','hint',0,'point');
INSERT INTO hidden_grammar_points VALUES (34,'songA','en|Go|1','point',13),(35,'offline','other','external',14);
'@
$clipRows = @'
INSERT INTO practice_clips VALUES
 (41,'clip',7,11,'en|Go|1',1,'Go',14,0,2,'Go','loop',12000,13000,'manual',0,13),
 (42,'stale',7,99,'unknown',3,'Past',14,NULL,NULL,NULL,'past',14000,15000,'manual',0,14);
'@
$guard = @'
CREATE TEMP TABLE assertions(ok INTEGER NOT NULL CHECK(ok=1));
INSERT INTO assertions SELECT
 (SELECT count(*) FROM lyric_versions)=2 AND
 (SELECT count(*) FROM lyric_version_sources)=0 AND
 (SELECT count(*) FROM track_lyric_state WHERE showTranslations=1)=2 AND
 EXISTS(SELECT 1 FROM lyric_versions WHERE versionUuid='songB' AND primaryLanguage IS NULL AND isMixedLanguage=1) AND
 EXISTS(SELECT 1 FROM lyric_lines WHERE id=11 AND rawLineNumber=2 AND inlineTimingMs='12000' AND translationText IS NULL) AND
 EXISTS(SELECT 1 FROM lyric_lines WHERE id=12 AND lineKey='en|Go|2') AND
 EXISTS(SELECT 1 FROM occurrences WHERE id=14 AND lyricLineId=11 AND lexemeId=13) AND
 EXISTS(SELECT 1 FROM media_sources WHERE id=4 AND recordingRevision=0 AND audioSha256 IS NULL) AND
 EXISTS(SELECT 1 FROM grammar_packs WHERE id=31 AND versionUuid='songA') AND
 EXISTS(SELECT 1 FROM grammar_pack_points WHERE id=33 AND lineId=32) AND
 EXISTS(SELECT 1 FROM hidden_grammar_points WHERE id=35 AND versionUuid='offline');
'@
$second = @'
INSERT INTO lyric_versions(versionUuid,trackId,displayName,primaryLanguage,splitRule,separator,contentFingerprint,createdAt)
 VALUES ('new',7,'New','ja','CUSTOM',' / ','hash',20);
INSERT INTO lyric_version_sources VALUES ('new','[00:12]Go / 走');
INSERT INTO lyric_lines(trackId,versionUuid,lineOrder,rawStartTimeMs,rawLineNumber,rawText,
 startTimeMs,endTimeMs,timingSource,normalizedText,language,validityState,lineKey,translationText,translationRow)
 VALUES (7,'new',1,12000,1,'[00:12]Go / 走',12000,20000,'DERIVED','Go','en','VALID','en|Go|1','走',1);
INSERT INTO occurrences(lexemeId,lyricLineId,language,surface,utf16Start,utf16End,createdAt)
 SELECT 13,id,'en','Go',0,2,20 FROM lyric_lines WHERE versionUuid='new';
INSERT INTO grammar_packs(trackExternalUuid,versionUuid,schemaVersion,source,lyricsFingerprint,trackFingerprint,importedAt)
 VALUES ('songA','new',1,'external','lf','fpA',20);
INSERT INTO hidden_grammar_points(trackExternalUuid,versionUuid,lineKey,pointKey,createdAt)
 VALUES ('songA','new','en|Go|1','point',20);
UPDATE track_lyric_state SET activeVersionUuid='new' WHERE trackId=7;
UPDATE tracks SET primaryLanguage='ja' WHERE id=7;
INSERT INTO assertions SELECT count(*)=1 AND min(l.id)>90 AND min(l.translationText)='走'
 FROM lyric_lines l JOIN track_lyric_state s ON s.trackId=l.trackId AND s.activeVersionUuid=l.versionUuid
 WHERE s.trackId=7;
'@
$remove = @'
DELETE FROM hidden_grammar_points WHERE trackExternalUuid='songA' AND versionUuid='songA';
DELETE FROM grammar_packs WHERE trackExternalUuid='songA' AND versionUuid='songA';
DELETE FROM lyric_versions WHERE trackId=7 AND versionUuid='songA';
INSERT INTO assertions SELECT
 NOT EXISTS(SELECT 1 FROM occurrences WHERE id=14) AND
 EXISTS(SELECT 1 FROM occurrences WHERE lexemeId=13 AND lyricLineId>90) AND
 NOT EXISTS(SELECT 1 FROM grammar_pack_points WHERE id=33) AND
 EXISTS(SELECT 1 FROM grammar_packs WHERE versionUuid='new') AND
 EXISTS(SELECT 1 FROM hidden_grammar_points WHERE versionUuid='new') AND
 EXISTS(SELECT 1 FROM user_lexeme_content WHERE lexemeId=13 AND note='note') AND
 EXISTS(SELECT 1 FROM review_states WHERE lexemeId=13 AND dueAt=100) AND
 EXISTS(SELECT 1 FROM review_events WHERE externalUuid='evt') AND
 EXISTS(SELECT 1 FROM practice_clips WHERE id=41 AND lyricLineId IS NULL AND occurrenceId IS NULL
  AND sourceVersionUuid='songA' AND contextText='Go' AND startMs=12000 AND endMs=13000);
'@
$switchBack = @'
UPDATE track_lyric_state SET activeVersionUuid='songA',showTranslations=0 WHERE trackId=7 AND activeVersionUuid='new';
UPDATE tracks SET primaryLanguage='en' WHERE id=7;
INSERT INTO assertions SELECT count(*)=1 AND min(o.id)=14
 FROM occurrences o JOIN lyric_lines l ON l.id=o.lyricLineId
 JOIN track_lyric_state s ON s.trackId=l.trackId AND s.activeVersionUuid=l.versionUuid
 WHERE o.lexemeId=13;
DELETE FROM hidden_grammar_points WHERE trackExternalUuid='songA' AND versionUuid='new';
DELETE FROM grammar_packs WHERE trackExternalUuid='songA' AND versionUuid='new';
DELETE FROM lyric_versions WHERE versionUuid='new' AND trackId=7;
INSERT INTO assertions SELECT
 NOT EXISTS(SELECT 1 FROM lyric_version_sources WHERE versionUuid='new') AND
 NOT EXISTS(SELECT 1 FROM lyric_lines WHERE versionUuid='new') AND
 EXISTS(SELECT 1 FROM grammar_packs WHERE id=31 AND versionUuid='songA') AND
 EXISTS(SELECT 1 FROM hidden_grammar_points WHERE id=34 AND versionUuid='songA') AND
 EXISTS(SELECT 1 FROM practice_clips WHERE id=41 AND lyricLineId=11 AND occurrenceId=14) AND
 EXISTS(SELECT 1 FROM track_lyric_state WHERE trackId=7 AND showTranslations=0);
'@
$from13 = "$ddl13`n$rows`n$clipRows`nBEGIN;`n$upgrade`nCOMMIT;`n$guard"
Test-LyricMigration 'empty v13' "$ddl13`nBEGIN;`n$upgrade`nCOMMIT;"
Test-LyricMigration 'populated v12 through v13' "$ddl12`n$rows`nBEGIN;`n$clips`n$upgrade`nCOMMIT;`n$guard"
Test-LyricMigration 'populated v13 and detached legacy clip' "$from13`nINSERT INTO assertions SELECT EXISTS(SELECT 1 FROM practice_clips WHERE id=41 AND lyricLineId=11 AND occurrenceId=14 AND sourceVersionUuid='songA') AND EXISTS(SELECT 1 FROM practice_clips WHERE id=42 AND lyricLineId IS NULL AND occurrenceId IS NULL AND contextText='Past');"
Test-LyricMigration 'version isolation, activation and deletion' "$from13`nBEGIN;`n$second`n$remove`nCOMMIT;"
Test-LyricMigration 'switch back and delete only the new source' "$from13`nBEGIN;`n$second`n$switchBack`nCOMMIT;"
Test-LyricMigration 'stale activation cannot change the current version' "$from13`n$second`nUPDATE track_lyric_state SET activeVersionUuid='songA' WHERE trackId=7 AND activeVersionUuid='songA'; INSERT INTO assertions SELECT changes()=0 AND EXISTS(SELECT 1 FROM track_lyric_state WHERE trackId=7 AND activeVersionUuid='new');"
Test-LyricMigration 'cross-song line rejected' "$from13`nUPDATE lyric_lines SET versionUuid='songB' WHERE id=11;" 'FOREIGN KEY'
Test-LyricMigration 'foreign song activation rejected' "$from13`nUPDATE track_lyric_state SET activeVersionUuid='songB' WHERE trackId=7;" 'FOREIGN KEY'
Test-LyricMigration 'active deletion rejected' "$from13`nDELETE FROM lyric_versions WHERE versionUuid='songA';" 'FOREIGN KEY'
Test-LyricMigration 'duplicate line within version rejected' "$from13`nUPDATE lyric_lines SET lineKey='en|Go|1' WHERE id=12;" 'UNIQUE'
Test-LyricMigration 'roll back version add and switch' "$from13`nBEGIN;`n$second`nROLLBACK;`nINSERT INTO assertions SELECT activeVersionUuid='songA' FROM track_lyric_state WHERE trackId=7;"
Test-LyricMigration 'roll back schema upgrade' "$ddl13`n$rows`n$clipRows`nBEGIN;`n$upgrade`nROLLBACK;`nCREATE TEMP TABLE assertions(ok INTEGER CHECK(ok=1)); INSERT INTO assertions SELECT (SELECT count(*) FROM practice_clips)=2 AND (SELECT count(*) FROM occurrences)=1 AND NOT EXISTS(SELECT 1 FROM sqlite_master WHERE name='lyric_versions');"
