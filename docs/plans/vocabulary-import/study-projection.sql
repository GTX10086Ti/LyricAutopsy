-- Reference SELECT for Room. Bind :now to one epoch-millisecond instant.
-- One row per learning record, including suppressed and future cards.
WITH scoped AS (
    SELECT l.id AS lexemeId, l.language, l.normalizedForm,
           COALESCE(p.preference, 'FOLLOW') AS preference,
           COALESCE(u.familiarity, 'UNKNOWN') AS familiarity,
           r.dueAt,
           CASE
               WHEN p.preference = 'IGNORE' THEN 0
               WHEN p.preference = 'FORCE' THEN 1
               WHEN COALESCE(s.scopeMode, 'ALL') = 'ALL' THEN 1
               WHEN EXISTS (
                   SELECT 1 FROM vocabulary_memberships m
                   JOIN vocabulary_groups g
                     ON g.language = m.language AND g.groupKey = m.groupKey
                   WHERE m.language = l.language AND m.normalizedForm = l.normalizedForm
                     AND g.selected = 1
               ) THEN 1
               ELSE 0
           END AS inScope
    FROM lexemes l
    LEFT JOIN vocabulary_language_state s ON s.language = l.language
    LEFT JOIN lexeme_study_preferences p ON p.lexemeId = l.id
    LEFT JOIN user_lexeme_content u ON u.lexemeId = l.id
    LEFT JOIN review_states r ON r.lexemeId = l.id
    WHERE l.language IN ('en', 'ja')
)
SELECT lexemeId, language, normalizedForm, preference, familiarity, dueAt, inScope,
       CASE WHEN inScope = 1 AND familiarity <> 'KNOWN' THEN 1 ELSE 0 END AS marked,
       CASE WHEN inScope = 1 AND familiarity <> 'KNOWN' AND dueAt IS NULL
            THEN 1 ELSE 0 END AS isNew,
       CASE WHEN inScope = 1 AND dueAt <= :now THEN 1 ELSE 0 END AS isDue
FROM scoped
