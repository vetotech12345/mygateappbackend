-- V25: keeps a backend from before V24 able to add complaint comments on the V24 schema.
--
-- V24 made complaint_comments.message_no and author_side NOT NULL without defaults, and the backend before V24 does
-- not set them. When a deploy is rolled back to such an image (deploy-hostinger.sh switches back to the previous image
-- if the new one never becomes healthy), adding a comment would fail. This trigger fills in what is missing:
--   * message_no: the next number of the complaint, with the complaint row locked like the current backend does;
--   * author_side: OFFICE for internal notes and for people who do not live in the flat, otherwise RESIDENT.
-- The current backend always sets both, so the trigger leaves its rows alone.

CREATE FUNCTION complaint_comment_defaults() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.message_no IS NULL THEN
        PERFORM 1 FROM complaints WHERE id = NEW.complaint_id FOR UPDATE;
        SELECT COALESCE(max(message_no), 0) + 1 INTO NEW.message_no
        FROM complaint_comments
        WHERE complaint_id = NEW.complaint_id;
    END IF;
    IF NEW.author_side IS NULL THEN
        NEW.author_side := CASE
            WHEN NEW.internal THEN 'OFFICE'
            WHEN EXISTS (SELECT 1
                         FROM complaints k
                                  JOIN flat_memberships m ON m.flat_id = k.flat_id AND m.user_id = NEW.author_id
                         WHERE k.id = NEW.complaint_id
                           AND m.status = 'ACTIVE') THEN 'RESIDENT'
            ELSE 'OFFICE' END;
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_complaint_comments_defaults
    BEFORE INSERT ON complaint_comments
    FOR EACH ROW
EXECUTE FUNCTION complaint_comment_defaults();
