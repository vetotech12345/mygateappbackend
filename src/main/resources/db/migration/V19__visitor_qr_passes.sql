-- V19: QR visitor passes, one-time or multiple entries.
--
-- An invitation (source INVITATION) is the resident's pass. Besides its 6-digit code it now carries a signed QR code:
-- the app builds it from the row id and qr_nonce with a server key, so it cannot be guessed or forged, and nothing
-- usable is stored. Invitations created before V19 have no nonce and keep working with their 6-digit code only.
--
--   * SINGLE (one-time, as before): the invitation row itself records the one entry and exit.
--   * MULTIPLE: the pass row never enters. Every entry at the gate is its own visit row (pass_id = the pass), so the
--     gate log, the "inside" list and reports see each visit, and the pass can be revoked (cancelled) or expire while
--     it is in use. max_entries caps the entries (NULL: any number inside the validity window); entries_used counts
--     them. Only one visit of a pass can be inside at a time (duplicate scans are refused).
--
-- Every scan is validated by the server (status, window, entries left, nobody inside): a QR code never authorizes
-- entry on its own.

ALTER TABLE visitors
    ADD COLUMN entry_mode   varchar(10) NOT NULL DEFAULT 'SINGLE',
    ADD COLUMN max_entries  int,
    ADD COLUMN entries_used int         NOT NULL DEFAULT 0,
    ADD COLUMN qr_nonce     varchar(32),
    ADD COLUMN pass_id      uuid;

-- One-time invitations already used count as one entry.
UPDATE visitors SET entries_used = 1 WHERE source = 'INVITATION' AND movement_status <> 'NOT_ENTERED';

-- A visit made with a multiple-entry pass has no code of its own: it points at the pass.
ALTER TABLE visitors DROP CONSTRAINT ck_visitors_invitation;
ALTER TABLE visitors
    ADD CONSTRAINT ck_visitors_invitation CHECK (source <> 'INVITATION' OR pass_id IS NOT NULL
        OR (pass_code IS NOT NULL AND valid_from IS NOT NULL AND valid_until IS NOT NULL AND valid_until > valid_from)),
    ADD CONSTRAINT ck_visitors_entry_mode CHECK (entry_mode IN ('SINGLE', 'MULTIPLE')),
    ADD CONSTRAINT ck_visitors_multiple_is_pass CHECK (entry_mode = 'SINGLE'
        OR (source = 'INVITATION' AND pass_id IS NULL AND movement_status = 'NOT_ENTERED')),
    ADD CONSTRAINT ck_visitors_max_entries CHECK (max_entries IS NULL
        OR (entry_mode = 'MULTIPLE' AND max_entries BETWEEN 2 AND 100)),
    ADD CONSTRAINT ck_visitors_entries_used CHECK (entries_used >= 0
        AND (entry_mode = 'MULTIPLE' OR entries_used <= 1)
        AND (max_entries IS NULL OR entries_used <= max_entries)),
    ADD CONSTRAINT ck_visitors_pass_visit CHECK (pass_id IS NULL
        OR (source = 'INVITATION' AND pass_code IS NULL AND qr_nonce IS NULL)),
    ADD CONSTRAINT fk_visitors_pass FOREIGN KEY (pass_id, society_id) REFERENCES visitors (id, society_id);

-- Visits of a pass, and "is somebody of this pass inside?".
CREATE INDEX ix_visitors_pass ON visitors (pass_id, movement_status) WHERE pass_id IS NOT NULL;
