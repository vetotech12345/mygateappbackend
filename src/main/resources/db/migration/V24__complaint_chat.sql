-- V24: complaint help-desk chat (Part 2 §17).
--
-- The complaint comments of V6 become the conversation between the flat and the society office:
--   * each message gets a number within its complaint (1, 2, 3 ...): the order, the position the app polls from and
--     the position read receipts point at. Numbers are given while the complaint row is locked, so they follow the
--     order in which messages are committed;
--   * the side that wrote it: the flat's residents or the office;
--   * up to 3 image or PDF attachments;
--   * an id chosen by the app, so a message sent again after a lost answer is stored once.
-- Each participant's read position (complaint_chat_reads) gives unread counts and "seen" marks.
-- Messages are never changed afterwards: an UPDATE is refused, like on the other history tables.

ALTER TABLE complaint_comments
    ADD COLUMN message_no  int,
    ADD COLUMN author_side varchar(10),
    ADD COLUMN client_id   uuid;

-- Existing comments are numbered in the order they were written.
UPDATE complaint_comments c
SET message_no = n.no
FROM (SELECT id, row_number() OVER (PARTITION BY complaint_id ORDER BY created_at, id) AS no
      FROM complaint_comments) n
WHERE n.id = c.id;

-- Until now the office wrote internal notes and replies, residents commented on their own flat's complaints. A comment
-- counts as the office's unless its author ever lived in the complaint's flat; internal notes are always the office's.
UPDATE complaint_comments c
SET author_side = CASE
        WHEN c.internal THEN 'OFFICE'
        WHEN EXISTS (SELECT 1
                     FROM complaints k
                     JOIN flat_memberships m ON m.flat_id = k.flat_id AND m.user_id = c.author_id
                     WHERE k.id = c.complaint_id AND m.status IN ('ACTIVE', 'ENDED')) THEN 'RESIDENT'
        ELSE 'OFFICE'
    END;

ALTER TABLE complaint_comments
    ALTER COLUMN message_no SET NOT NULL,
    ALTER COLUMN author_side SET NOT NULL,
    ADD CONSTRAINT ck_complaint_comments_side CHECK (author_side IN ('RESIDENT', 'OFFICE')),
    ADD CONSTRAINT ck_complaint_comments_no CHECK (message_no > 0),
    ADD CONSTRAINT uq_complaint_comments_no UNIQUE (complaint_id, message_no);

CREATE UNIQUE INDEX uq_complaint_comments_client ON complaint_comments (complaint_id, author_id, client_id)
    WHERE client_id IS NOT NULL;

CREATE TRIGGER trg_complaint_comments_immutable BEFORE UPDATE ON complaint_comments
    FOR EACH ROW EXECUTE FUNCTION forbid_row_update();

-- Images and PDFs sent in the chat (stored like complaint photos, purpose COMPLAINT_ATTACHMENT).
CREATE TABLE complaint_comment_attachments (
    comment_id uuid NOT NULL REFERENCES complaint_comments (id) ON DELETE CASCADE,
    file_id    uuid NOT NULL REFERENCES stored_files (id),
    position   int  NOT NULL CHECK (position BETWEEN 0 AND 2),
    PRIMARY KEY (comment_id, position)
);
CREATE INDEX ix_complaint_comment_attachments_file ON complaint_comment_attachments (file_id);

-- How far each participant has read a complaint's conversation (a message number; 0 = nothing yet).
CREATE TABLE complaint_chat_reads (
    complaint_id uuid        NOT NULL REFERENCES complaints (id) ON DELETE CASCADE,
    user_id      uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    side         varchar(10) NOT NULL CHECK (side IN ('RESIDENT', 'OFFICE')),
    read_no      int         NOT NULL CHECK (read_no >= 0),
    read_at      timestamptz NOT NULL,
    PRIMARY KEY (complaint_id, user_id)
);
CREATE INDEX ix_complaint_chat_reads_user ON complaint_chat_reads (user_id);

-- The app never showed these comments; residents heard of each office reply through its notification. So that old
-- complaints do not show up as unread after this release, the flat's current residents start with them read.
INSERT INTO complaint_chat_reads (complaint_id, user_id, side, read_no, read_at)
SELECT k.id, m.user_id, 'RESIDENT', max(c.message_no), now()
FROM complaints k
JOIN complaint_comments c ON c.complaint_id = k.id AND NOT c.internal
JOIN flat_memberships m ON m.flat_id = k.flat_id AND m.status = 'ACTIVE'
GROUP BY k.id, m.user_id;
