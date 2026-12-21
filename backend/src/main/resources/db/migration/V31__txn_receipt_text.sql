-- Receipt text (Phase 10 step 10-19, docs/plans/phase-10.md §25; ACC-03). The text the operating system's text
-- recognition read from a receipt image, on this computer, with when it was read and by what. One row per receipt,
-- in a table of its own: no query that reads txn_receipt picks the text up by accident. The table is also the
-- queue: a PENDING row is a receipt waiting to be read.
--
-- Local only: the text is never sent to a model or a server, is in no tool result and no export, and is never
-- written to the application log.

CREATE TABLE txn_receipt_text (
    receipt_id BIGINT      NOT NULL,
    state      TEXT        NOT NULL,
    reason     TEXT,
    text       TEXT,
    reader     TEXT,
    read_at    TIMESTAMPTZ,
    attempts   INTEGER     NOT NULL DEFAULT 0,
    queued_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_txn_receipt_text PRIMARY KEY (receipt_id),
    CONSTRAINT fk_txn_receipt_text_receipt FOREIGN KEY (receipt_id) REFERENCES txn_receipt (id) ON DELETE CASCADE,
    CONSTRAINT ck_txn_receipt_text_state CHECK (state IN ('PENDING', 'READ', 'NO_TEXT', 'FAILED', 'NOT_READ')),
    CONSTRAINT ck_txn_receipt_text_reason CHECK (reason IN
        ('PDF', 'NEEDS_MAC', 'TIMED_OUT', 'NOT_AN_IMAGE', 'READER_FAILED', 'FILE_MISSING')),
    -- a reason exactly where there is something to explain, text exactly where something was read
    CONSTRAINT ck_txn_receipt_text_reason_state CHECK ((reason IS NOT NULL) = (state IN ('FAILED', 'NOT_READ'))),
    CONSTRAINT ck_txn_receipt_text_text_state CHECK ((text IS NOT NULL) = (state = 'READ')),
    CONSTRAINT ck_txn_receipt_text_read_state CHECK ((read_at IS NOT NULL) = (state IN ('READ', 'NO_TEXT'))),
    CONSTRAINT ck_txn_receipt_text_length CHECK (char_length(text) BETWEEN 1 AND 100000),
    CONSTRAINT ck_txn_receipt_text_attempts CHECK (attempts >= 0)
);

CREATE INDEX ix_txn_receipt_text_pending ON txn_receipt_text (receipt_id) WHERE state = 'PENDING';

COMMENT ON TABLE txn_receipt_text IS
    'The text read from a receipt image by the operating system on this computer, and the reading''s state. '
    'Local only: never sent to a model or a server, never in a tool result, never logged.';
COMMENT ON COLUMN txn_receipt_text.reason IS
    'Why a receipt is FAILED or NOT_READ: one of a fixed set of codes, never anything from the file.';

-- A HEIC receipt's JPEG preview (§25, B): a second file beside the receipt, <stored_name>.preview.jpg, made on this
-- computer. The column says the file exists; its name is never stored, since it follows from stored_name.
ALTER TABLE txn_receipt ADD COLUMN has_preview BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE txn_receipt ADD CONSTRAINT ck_txn_receipt_preview CHECK (NOT has_preview OR kind = 'HEIC');
