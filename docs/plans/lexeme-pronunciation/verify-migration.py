"""Check the proposed V1.4 SQL against the checked-in Room 15 schema in memory."""
import json
from pathlib import Path
import re
import sqlite3

HERE = Path(__file__).resolve().parent
SCHEMA = HERE.parents[2] / "app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase/15.json"
OLD = json.loads(SCHEMA.read_text(encoding="utf-8"))["database"]
DELTA = (HERE / "migration-15-16.sql").read_text(encoding="utf-8")


def reference_queries():
    """Run the actual example statements from the implementation notes."""
    notes = (HERE / "database.md").read_text(encoding="utf-8")
    for block in re.findall(r"```sql\n(.*?)```", notes, re.S):
        for statement in block.split(";"):
            if statement.strip():
                yield statement


def legacy():
    db = sqlite3.connect(":memory:", isolation_level=None)
    db.execute("PRAGMA foreign_keys=ON")
    for table in OLD["entities"]:
        for item in [table, *table["indices"]]:
            db.execute(item["createSql"].replace("${TABLE_NAME}", table["tableName"]))
    return db


def snapshot(db):
    result = {}
    for table in OLD["entities"]:
        columns = ", ".join('"' + field["columnName"] + '"' for field in table["fields"])
        name = table["tableName"]
        result[name] = db.execute(f'SELECT {columns} FROM "{name}" ORDER BY rowid').fetchall()
    return result


def check(db):
    assert not db.execute("PRAGMA foreign_key_check").fetchall()
    assert db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]


def rejected(db, sql):
    try:
        db.execute(sql)
    except sqlite3.IntegrityError as exc:
        assert "UNIQUE constraint failed" in str(exc), exc
    else:
        raise AssertionError(sql)


def upgrade(db):
    original = snapshot(db)
    db.executescript("BEGIN;\n" + DELTA)
    assert original == snapshot(db)
    check(db)
    db.execute("ROLLBACK")
    assert original == snapshot(db)
    assert not db.execute("SELECT 1 FROM sqlite_master WHERE name='pronunciation_links'").fetchall()
    db.executescript("BEGIN;\n" + DELTA + "\nCOMMIT;")
    assert original == snapshot(db)
    check(db)


SEED = """
INSERT INTO tracks(id,externalUuid,sourceFingerprint,createdAt) VALUES(1,'song','fp',1);
INSERT INTO lyric_versions(versionUuid,trackId,displayName,splitRule,createdAt)
    VALUES('v',1,'original','NONE',1);
INSERT INTO lyric_lines(id,trackId,versionUuid,lineOrder,rawStartTimeMs,rawLineNumber,
    rawText,startTimeMs,endTimeMs,timingSource,normalizedText,validityState,lineKey)
    VALUES(5,1,'v',0,100,1,'生と生',100,900,'LINE','生と生','VALID','line');
INSERT INTO lexemes(id,externalUuid,language,normalizedForm,displayForm,reading,createdAt)
    VALUES(1,'old','ja','生','生','なま',1),(2,'other','ja','生きる','生きる','いきる',1);
INSERT INTO occurrences(id,lexemeId,lyricLineId,language,surface,utf16Start,utf16End,createdAt)
    VALUES(10,1,5,'ja','生',0,1,1),(11,1,5,'ja','生',2,3,1);
INSERT INTO practice_clips(externalUuid,trackId,sourceVersionUuid,lyricLineId,lineKey,lineOrder,
    contextText,occurrenceId,name,startMs,endMs,source,estimated,createdAt)
    VALUES('clip',1,'v',5,'line',0,'生と生',11,'clip',120,800,'MANUAL',0,1);
INSERT INTO review_states VALUES(1,'GOOD',10,100,1,10);
INSERT INTO review_events(externalUuid,lexemeId,initialRating,finalRating,wasRerated,detailOpened,occurredAt)
    VALUES('event',1,'GOOD','GOOD',0,0,10);
INSERT INTO lexeme_study_preferences VALUES(1,'FORCE');
INSERT INTO user_overrides(lexemeId,field,value,updatedAt) VALUES(1,'READING','なま',1);
INSERT INTO vocabulary_entries VALUES('ja','明日','明日','明日');
INSERT INTO vocabulary_senses VALUES('ja','明日',0,NULL,'明天',NULL,'あした');
"""


def exercise(db):
    run = db.execute
    default, invalid, reassign, pack_query, links_query = reference_queries()
    assert run("SELECT count(*) FROM lexemes WHERE recognitionDefault=1").fetchone() == (2,)
    run("""INSERT INTO lexemes(id,externalUuid,language,normalizedForm,displayForm,reading,
           createdAt,learnerCreated) VALUES(3,'new','ja','生','生','せい',2,1),
           (4,'twin','ja','生','生','なま',2,1)""")
    rejected(db, "UPDATE lexemes SET recognitionDefault=1 WHERE id=3")
    rejected(db, """INSERT INTO occurrences(lexemeId,lyricLineId,language,surface,utf16Start,utf16End,createdAt)
                    VALUES(3,5,'ja','生',2,3,1)""")
    head = {"language": "ja", "head": "生"}
    assert run(default, head).fetchall() == [(1, "old", 0)]
    db.executescript("""
        BEGIN;
        UPDATE lexemes SET recognitionDefault=NULL WHERE id=1;
        UPDATE lexemes SET recognitionDefault=1 WHERE id=4;
        COMMIT;
    """)
    assert run(default, head).fetchall() == [(4, "twin", 1)]
    assert not run(invalid).fetchall()
    change = dict(toId=3, fromId=1, lineId=5, occurrenceId=11, start=2, end=3,
                  surface="生", expectedManual=0)
    assert run(reassign, change).rowcount == 1
    assert run(reassign, change).rowcount == 0  # stale preview
    assert run(default, head).fetchall() == [(4, "twin", 1)]
    assert run("SELECT id,lexemeId FROM occurrences ORDER BY id").fetchall() == [(10,1),(11,3)]
    assert run("SELECT occurrenceId,startMs,endMs FROM practice_clips").fetchone() == (11,120,800)
    assert run("SELECT lexemeId,dueAt FROM review_states").fetchall() == [(1,100)]
    db.executescript("""
        INSERT INTO pronunciation_targets(id,lexemeId,language,normalizedForm,displayForm)
            VALUES(1,1,'ja','生','生'),(2,3,'ja','生','生');
        INSERT INTO pronunciation_targets(id,dictionarySource,language,normalizedForm,displayForm,flagged)
            VALUES(3,'IMPORTED','ja','明日','明日',1);
        DELETE FROM vocabulary_entries;
        INSERT INTO pronunciation_packs(packUuid,language,packageId,version,displayName,priority,generation)
            VALUES('p','ja','pack','1','Example',0,'g1');
        INSERT INTO pronunciation_recordings(recordingUuid,label,contentSha256,byteSize,durationMs,relativePath)
            VALUES('a','A','hashA',9,100,'personal/a'),('b','B','hashB',9,100,'personal/b');
        INSERT INTO pronunciation_links(targetId,recordingUuid,kind,preferred)
            VALUES(1,'a','PERSONAL',1),(1,'b','PERSONAL',NULL),(2,'a','PERSONAL',1);
        INSERT INTO pending_pronunciations(requestUuid,language,selectedText,trackExternalUuid,createdAt)
            VALUES('req','ja','生と生','song',1);
    """)
    rejected(db, "UPDATE pronunciation_links SET preferred=1 WHERE recordingUuid='b'")
    db.executemany("""INSERT INTO pronunciation_recordings(recordingUuid,packUuid,sourceId,
        normalizedForm,readingKey,label,contentSha256,byteSize,durationMs,relativePath)
        VALUES(?,'p',?,?,'なま','voice','hash',10,200,?)""",
        ((str(i),str(i),'生' if i == 0 else f'head{i}',f'g1/{i}') for i in range(8000)))
    assert run("SELECT count(*) FROM lexemes").fetchone() == (4,)
    assert run("SELECT flagged FROM pronunciation_targets WHERE id=3").fetchone() == (1,)
    visible = {"language": "ja", "heads": "生"}
    assert len(run(pack_query, visible).fetchall()) == 1
    db.executescript("""
        BEGIN;
        UPDATE pronunciation_links SET preferred=NULL WHERE targetId=1;
        INSERT INTO pronunciation_links VALUES(1,'0','AUTO_STAR',NULL,0,1);
        COMMIT;
    """)
    assert len(run(links_query, {"targetIds": 1}).fetchall()) == 3
    run("UPDATE pronunciation_packs SET enabled=0")
    assert run("SELECT preferred FROM pronunciation_links WHERE recordingUuid='0'").fetchone() == (1,)
    assert not run(pack_query, visible).fetchall()
    run("UPDATE pronunciation_packs SET enabled=1")
    assert len(run(pack_query, visible).fetchall()) == 1
    run("DELETE FROM pronunciation_packs")
    assert run("SELECT count(*) FROM pronunciation_recordings").fetchone() == (2,)
    assert len(run(links_query, {"targetIds": 1}).fetchall()) == 2
    run("DELETE FROM occurrences WHERE id=11")
    run("DELETE FROM lexemes WHERE id=3")
    assert run("SELECT occurrenceId,startMs,endMs FROM practice_clips").fetchone() == (None,120,800)
    assert run("SELECT targetId FROM pronunciation_links WHERE recordingUuid='a'").fetchall() == [(1,)]
    run("DELETE FROM tracks")
    assert not run(invalid).fetchall()
    assert run("SELECT selectedText FROM pending_pronunciations").fetchall() == [('生と生',)]
    check(db)


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run without -O to enable assertions")
    upgrade(legacy())
    populated = legacy()
    populated.executescript(SEED)
    upgrade(populated)
    exercise(populated)
    conflict = legacy()
    conflict.executescript(SEED + """
        INSERT INTO occurrences(id,lexemeId,lyricLineId,language,surface,utf16Start,utf16End,createdAt)
            VALUES(12,2,5,'ja','生',0,1,1);
    """)
    upgrade(conflict)
    assert conflict.execute("SELECT id,legacySpanSlot FROM occurrences ORDER BY id").fetchall() == [
        (10,0),(11,0),(12,12)]
    print("PASS: Room 15 DDL, empty/populated/conflicting data, rollback, identities, clips, "
          "shared files, 8,000 pack rows and integrity checks")
