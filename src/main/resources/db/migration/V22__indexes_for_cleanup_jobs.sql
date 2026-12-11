-- V22: indexes the nightly clean-up needs as the tables grow.
--
-- When a row is deleted, PostgreSQL looks up every row that references it (to cascade, clear or refuse the delete).
-- Without an index on the referencing column, that lookup reads the whole referencing table, once per deleted row.
--
-- 1. The retention job deletes notifications older than 180 days every night; each one cascades to its push job in
--    notification_outbox, which keeps every job ever sent. Measured on 60,000 jobs: deleting 3,000 notifications took
--    11 s without the index and 0.1 s with it, and the cost grows with both numbers.
-- 2. Uploaded files are deleted when the retention job anonymises old visitors (their photo), when a staff photo is
--    replaced and when an Add Home request's proof is discarded. Six columns refer to stored_files; each delete
--    checked all six tables in full. The photo/avatar columns are mostly empty, so their indexes are partial.

CREATE INDEX ix_notification_outbox_notification ON notification_outbox (notification_id);

CREATE INDEX ix_visitors_photo_file ON visitors (photo_file_id) WHERE photo_file_id IS NOT NULL;
CREATE INDEX ix_domestic_staff_photo_file ON domestic_staff (photo_file_id) WHERE photo_file_id IS NOT NULL;
CREATE INDEX ix_users_avatar_file ON users (avatar_file_id) WHERE avatar_file_id IS NOT NULL;
CREATE INDEX ix_complaint_attachments_file ON complaint_attachments (file_id);
CREATE INDEX ix_notice_attachments_file ON notice_attachments (file_id);
CREATE INDEX ix_flat_membership_documents_file ON flat_membership_documents (file_id);
