-- Receipt search (Phase 10 step 10-20, docs/plans/phase-10.md §26; ACC-03). The lines of a receipt's text, one row
-- each, so that a search can say which line matched, and the one function that decides whether a receipt matches
-- some words. Word matching is PostgreSQL's own full-text search in the 'simple' configuration (no stemming, no
-- stop words: a receipt is item codes and abbreviations); close spellings are pg_trgm's word similarity.
--
-- Local only, like the text: a line is never sent to a model or a server and is in no tool result. Outside the
-- receipt package the app's SQL names neither this table nor txn_receipt_text: it calls receipt_matches(), which
-- answers true or false and returns nothing of a receipt.

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE txn_receipt_line (
    receipt_id BIGINT  NOT NULL,
    line_no    INTEGER NOT NULL,
    line       TEXT    NOT NULL,
    CONSTRAINT pk_txn_receipt_line PRIMARY KEY (receipt_id, line_no),
    CONSTRAINT fk_txn_receipt_line_text FOREIGN KEY (receipt_id) REFERENCES txn_receipt_text (receipt_id)
        ON DELETE CASCADE,
    CONSTRAINT ck_txn_receipt_line_no CHECK (line_no >= 1),
    CONSTRAINT ck_txn_receipt_line_length CHECK (char_length(line) BETWEEN 1 AND 100000)
);

COMMENT ON TABLE txn_receipt_line IS
    'A receipt''s text, one row per line as read, for search. Written with txn_receipt_text and going with it. '
    'Local only: never sent to a model or a server, never in a tool result, never logged.';

-- The text read before this step, line by line.
INSERT INTO txn_receipt_line (receipt_id, line_no, line)
SELECT x.receipt_id, row_number() OVER (PARTITION BY x.receipt_id ORDER BY l.ord), l.line
FROM txn_receipt_text x
CROSS JOIN LATERAL regexp_split_to_table(x.text, E'\n') WITH ORDINALITY AS l(line, ord)
WHERE x.state = 'READ' AND btrim(l.line) <> '';

-- Whether a receipt matches a search. p_words: the search's words, lower case, letters and digits only.
-- p_phrase: the same words joined by spaces. p_floor: the least word similarity that counts as a close spelling.
--
-- A receipt matches when every word of the search is on some line of it: as a whole word, or as a close spelling.
-- A word of one or two characters is too short for its own spelling to be close to anything, so for such a word
-- the whole phrase must be close to a line instead ("aa batteries" finds a line misread as "A BATTERIES").
--
-- Returns a boolean and nothing else: a caller learns that a receipt matched, never what is on it.
CREATE FUNCTION receipt_matches(p_receipt BIGINT, p_words TEXT[], p_phrase TEXT, p_floor REAL) RETURNS BOOLEAN
LANGUAGE sql STABLE AS $$
    SELECT cardinality(p_words) > 0 AND NOT EXISTS (
        SELECT 1 FROM unnest(p_words) AS w(word)
        WHERE NOT EXISTS (
            SELECT 1 FROM txn_receipt_line l
            WHERE l.receipt_id = p_receipt
              AND (to_tsvector('simple', l.line) @@ plainto_tsquery('simple', w.word)
                   OR word_similarity(CASE WHEN char_length(w.word) >= 3 THEN w.word ELSE p_phrase END, l.line)
                      >= p_floor)))
$$;

COMMENT ON FUNCTION receipt_matches(BIGINT, TEXT[], TEXT, REAL) IS
    'Whether a receipt''s text matches the words: true or false, nothing of the receipt.';
