-- "Add Home" in the resident app: anyone who signs in can ask to join a flat; the society office approves.
-- The request is a PENDING flat membership, so the admin panel's existing pending list, approve and reject work as is.

ALTER TABLE flat_memberships
    ADD COLUMN relation         varchar(20) CHECK (relation IN ('OWNER', 'CO_OWNER', 'OWNER_FAMILY', 'TENANT')),
    ADD COLUMN occupancy_status varchar(20) CHECK (occupancy_status IN ('RESIDING', 'MOVING_IN', 'LET_OUT', 'VACANT')),
    ADD COLUMN owner_name       varchar(60),
    ADD COLUMN owner_mobile     varchar(15),
    ADD COLUMN self_requested   boolean NOT NULL DEFAULT false;

-- Proof sent with a request: sale deed (owners) or rental agreement (tenants). Visible to the society office and
-- the requester only.
CREATE TABLE flat_membership_documents (
    id            uuid        PRIMARY KEY,
    membership_id uuid        NOT NULL REFERENCES flat_memberships (id) ON DELETE CASCADE,
    file_id       uuid        NOT NULL REFERENCES stored_files (id),
    kind          varchar(20) NOT NULL CHECK (kind IN ('SALE_DEED', 'RENTAL_AGREEMENT')),
    created_at    timestamptz NOT NULL
);
CREATE INDEX ix_flat_membership_documents_membership ON flat_membership_documents (membership_id);

ALTER TABLE stored_files DROP CONSTRAINT stored_files_purpose_check;
ALTER TABLE stored_files ADD CONSTRAINT stored_files_purpose_check
    CHECK (purpose IN ('VISITOR_PHOTO', 'COMPLAINT_ATTACHMENT', 'NOTICE_ATTACHMENT', 'STAFF_PHOTO', 'AVATAR',
                       'RESIDENCE_PROOF'));
