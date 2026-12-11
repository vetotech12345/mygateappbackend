-- =====================================================================================================================
-- SafeGate: remove the DEMO societies and everything that belongs to them, plus demo-only user accounts.
--
-- DRY RUN BY DEFAULT. The deletes run inside one transaction that is ROLLED BACK, so the report shows exactly what
-- would be removed (per table, cascades included) and proves the delete would succeed, without changing anything.
-- Nothing in the application or the deploy scripts runs this file; an operator runs it by hand (see README.md).
--
--   Dry run (changes nothing):
--     psql "$DB_URL" -q -f scripts/cleanup/purge_demo_data.sql
--   Delete, after taking a backup (deploy/backup.sh) and reading the dry-run report:
--     psql "$DB_URL" -q -v execute=true -v confirm=<codes printed by the dry run> -f scripts/cleanup/purge_demo_data.sql
--   Other societies (their names are then not checked, so double-check the codes):
--     psql "$DB_URL" -q -v codes=CODE1,CODE2 -f scripts/cleanup/purge_demo_data.sql
--
-- Default societies: GREENWOOD (DevDataSeeder) and the five from scripts/seed/seed_demo_societies.sql.
--
-- Users: an account is removed only if it belonged to a purged society (membership, flat, guard or family record)
-- and nothing outside the purged societies refers to it any more (another society's data, platform roles such as
-- SUPER_ADMIN, files used elsewhere, global settings...). Such accounts are kept and listed. Their sessions, devices,
-- preferences and society-less records (sign-in audit entries, personal notifications, uploads) go with them.
--
-- Uploaded files: rows in stored_files are deleted; the files themselves are NOT. The report lists their storage
-- keys so they can be removed from the upload folder after the commit.
--
-- Safety checks; if any fails, everything is rolled back:
--   * a default code is accepted only while the society still has its demo name (a real society that happens to
--     use one of these codes stops the script);
--   * deleting needs -v execute=true AND -v confirm=<the exact codes of the societies being removed>;
--   * every row of every other society, and every account that stays, is counted and checksummed before and after
--     the deletes: if a single one changed or disappeared (through a cascade, for example), nothing is committed.
-- =====================================================================================================================

\set ON_ERROR_STOP on

\if :{?codes}
  \set custom_codes true
\else
  \set codes 'GREENWOOD,SUNRISE,LAKEVIEW,PALMGROVE,SKYLINE,RIVERSIDE'
  \set custom_codes false
\endif
\if :{?execute}
\else
  \set execute false
\endif
\if :{?confirm}
\else
  \set confirm ''
\endif

BEGIN ISOLATION LEVEL REPEATABLE READ;
SET LOCAL lock_timeout = '10s';
SET LOCAL client_min_messages = notice;

CREATE TEMP TABLE purge_params ON COMMIT DROP AS
SELECT string_to_array(upper(replace(:'codes', ' ', '')), ',') AS codes,
       :'custom_codes'::boolean                               AS custom_codes,
       :'execute'::boolean                                    AS do_delete,
       upper(replace(:'confirm', ' ', ''))                    AS confirm;

DO $purge$
DECLARE
    p              purge_params%ROWTYPE;
    demo_names     CONSTANT jsonb := '{"GREENWOOD": "Greenwood Residency", "SUNRISE": "Sunrise Heights",
                                       "LAKEVIEW": "Lakeview Residency", "PALMGROVE": "Palm Grove Enclave",
                                       "SKYLINE": "Skyline Towers", "RIVERSIDE": "Riverside Gardens"}';
    -- Society-less tables that only hold an account's own records: they go with a removed account.
    user_owned     CONSTANT text[] := ARRAY['refresh_sessions', 'user_devices', 'notification_preferences'];
    -- Tables whose rows without a society (society_id IS NULL) are an account's own records.
    user_level     CONSTANT text[] := ARRAY['audit_logs', 'notifications', 'app_feedback', 'stored_files'];
    r              record;
    t              regclass;
    found_codes    text;
    progress       boolean;
    nulled         bigint;
    n              bigint;
    h              numeric;
    rounds         int := 0;
    total          bigint := 0;
BEGIN
    SELECT * INTO p FROM purge_params;

    -- ---------------------------------------------------------------------------------------------- societies
    CREATE TEMP TABLE purge_societies ON COMMIT DROP AS
    SELECT id, code, name, created_at FROM societies WHERE upper(code) = ANY (p.codes);

    FOR r IN SELECT code FROM unnest(p.codes) AS c(code)
             WHERE code <> '' AND NOT EXISTS (SELECT 1 FROM purge_societies s WHERE upper(s.code) = c.code) LOOP
        RAISE NOTICE 'Society % not found: skipped.', r.code;
    END LOOP;
    IF NOT EXISTS (SELECT 1 FROM purge_societies) THEN
        RAISE NOTICE 'No demo society found. Nothing to do.';
        UPDATE purge_params SET do_delete = false;
        RETURN;
    END IF;
    IF NOT p.custom_codes THEN
        FOR r IN SELECT * FROM purge_societies LOOP
            IF demo_names ->> upper(r.code) IS DISTINCT FROM r.name THEN
                RAISE EXCEPTION 'Society % is "%", not the demo society "%". It may be a real society, so nothing was '
                                'changed. If it really is demo data, pass -v codes=% explicitly.',
                                r.code, r.name, demo_names ->> upper(r.code), r.code;
            END IF;
        END LOOP;
    END IF;
    SELECT string_agg(upper(code), ',' ORDER BY upper(code)) INTO found_codes FROM purge_societies;
    IF p.do_delete AND p.confirm IS DISTINCT FROM found_codes THEN
        RAISE EXCEPTION 'To delete, also pass -v confirm=% (the codes of the societies being removed). Nothing was changed.',
                        found_codes;
    END IF;
    FOR r IN SELECT * FROM purge_societies ORDER BY code LOOP
        RAISE NOTICE 'Purging society % "%" (created %)', r.code, r.name, r.created_at::date;
    END LOOP;

    -- ------------------------------------------------------- counts and checksums before anything is deleted
    -- scoped: the table has a society_id. "others": rows that must survive untouched (other societies, plus rows
    -- without a society that are not an account's own records, such as the built-in roles).
    CREATE TEMP TABLE purge_tables ON COMMIT DROP AS
    SELECT c.oid::regclass AS tbl,
           EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = c.oid AND a.attname = 'society_id'
                   AND NOT a.attisdropped) AS scoped,
           NULL::text AS others, NULL::bigint AS rows_before, NULL::bigint AS rows_after,
           NULL::bigint AS others_before, NULL::numeric AS others_sum_before,
           NULL::bigint AS others_after, NULL::numeric AS others_sum_after
    FROM pg_class c
    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'r' AND c.relname <> 'flyway_schema_history';
    UPDATE purge_tables SET others = CASE
        WHEN tbl = 'societies'::regclass THEN 'x.id NOT IN (SELECT id FROM purge_societies)'
        WHEN tbl::text = ANY (user_level) THEN 'x.society_id NOT IN (SELECT id FROM purge_societies)'
        ELSE 'x.society_id IS NULL OR x.society_id NOT IN (SELECT id FROM purge_societies)' END
    WHERE scoped OR tbl = 'societies'::regclass;

    FOR r IN SELECT * FROM purge_tables LOOP
        EXECUTE format('SELECT count(*) FROM %s', r.tbl) INTO n;
        UPDATE purge_tables SET rows_before = n WHERE tbl = r.tbl;
        IF r.others IS NOT NULL THEN
            EXECUTE format('SELECT count(*), coalesce(sum(hashtextextended(x::text, 0)), 0) FROM %s x WHERE %s',
                           r.tbl, r.others) INTO n, h;
            UPDATE purge_tables SET others_before = n, others_sum_before = h WHERE tbl = r.tbl;
        END IF;
    END LOOP;
    CREATE TEMP TABLE purge_user_rows ON COMMIT DROP AS SELECT u.id, hashtextextended(u::text, 0) AS h FROM users u;

    -- Foreign keys of the schema (child -> parent), used to order the deletes and to check references.
    CREATE TEMP TABLE purge_fk ON COMMIT DROP AS
    SELECT c.conname, c.conrelid::regclass AS child, c.confrelid::regclass AS parent,
           ARRAY(SELECT a.attname::text FROM unnest(c.conkey) k JOIN pg_attribute a
                 ON a.attrelid = c.conrelid AND a.attnum = k) AS cols
    FROM pg_constraint c WHERE c.contype = 'f' AND c.connamespace = 'public'::regnamespace;

    -- Accounts that belonged to a purged society (decided before their memberships are deleted).
    CREATE TEMP TABLE purge_users ON COMMIT DROP AS
    SELECT DISTINCT user_id AS id FROM (
        SELECT user_id FROM society_memberships WHERE society_id IN (SELECT id FROM purge_societies)
        UNION ALL SELECT user_id FROM flat_memberships WHERE society_id IN (SELECT id FROM purge_societies)
        UNION ALL SELECT user_id FROM security_guards WHERE society_id IN (SELECT id FROM purge_societies)
        UNION ALL SELECT user_id FROM family_members WHERE society_id IN (SELECT id FROM purge_societies)
    ) linked WHERE user_id IS NOT NULL;

    -- Uploaded files that go away, for the report (the files themselves stay in storage).
    CREATE TEMP TABLE purge_files ON COMMIT DROP AS
    SELECT storage_key FROM stored_files WHERE society_id IN (SELECT id FROM purge_societies);

    -- ------------------------------------------------------------------ phase A: everything in those societies
    -- Grants of a purged society's custom roles (user_roles has no society_id of its own).
    DELETE FROM user_roles WHERE role_code IN
        (SELECT code FROM roles WHERE society_id IN (SELECT id FROM purge_societies));

    CREATE TEMP TABLE purge_pending ON COMMIT DROP AS SELECT tbl FROM purge_tables WHERE scoped;

    -- Children before parents: each round deletes the tables no other pending table points at, then tries the rest
    -- (a table still referenced fails with a foreign-key error and waits for the next round). Rows of child tables
    -- without a society_id (comments, poll options, bill lines...) go by ON DELETE CASCADE.
    LOOP
        rounds := rounds + 1;
        progress := false;
        FOR t IN SELECT tbl FROM purge_pending pp
                 ORDER BY EXISTS (SELECT 1 FROM purge_fk f JOIN purge_pending q ON q.tbl = f.child
                                  WHERE f.parent = pp.tbl AND f.child <> pp.tbl), tbl::text LOOP
            BEGIN
                EXECUTE format('DELETE FROM %s WHERE society_id IN (SELECT id FROM purge_societies)', t);
                DELETE FROM purge_pending WHERE tbl = t;
                progress := true;
            EXCEPTION WHEN foreign_key_violation THEN
                NULL; -- still referenced by rows deleted later in this round or in the next one
            END;
        END LOOP;
        EXIT WHEN NOT EXISTS (SELECT 1 FROM purge_pending);
        IF NOT progress THEN
            -- A cycle between pending tables (e.g. parking requests <-> allocations): clear the nullable references
            -- inside the purged rows, then try again. Immutable history tables refuse updates and are skipped.
            nulled := 0;
            FOR r IN SELECT f.child, f.cols FROM purge_fk f
                     WHERE f.child IN (SELECT tbl FROM purge_pending) AND f.parent IN (SELECT tbl FROM purge_pending)
                       AND EXISTS (SELECT 1 FROM unnest(f.cols) col WHERE col <> 'society_id')
                       AND NOT EXISTS (SELECT 1 FROM unnest(f.cols) col JOIN pg_attribute a
                                       ON a.attrelid = f.child AND a.attname = col
                                       WHERE col <> 'society_id' AND a.attnotnull) LOOP
                BEGIN
                    EXECUTE format('UPDATE %s SET %s WHERE society_id IN (SELECT id FROM purge_societies) AND (%s)',
                                   r.child,
                                   (SELECT string_agg(format('%I = NULL', col), ', ') FROM unnest(r.cols) col
                                    WHERE col <> 'society_id'),
                                   (SELECT string_agg(format('%I IS NOT NULL', col), ' OR ') FROM unnest(r.cols) col
                                    WHERE col <> 'society_id'));
                    GET DIAGNOSTICS n = ROW_COUNT;
                    nulled := nulled + n;
                EXCEPTION WHEN restrict_violation OR check_violation OR not_null_violation THEN
                    NULL;
                END;
            END LOOP;
            IF nulled = 0 THEN
                RAISE EXCEPTION 'Could not delete rows of: % (still referenced from outside the purged societies?). '
                                'Nothing was changed.', (SELECT string_agg(tbl::text, ', ') FROM purge_pending);
            END IF;
        END IF;
        IF rounds > 50 THEN
            RAISE EXCEPTION 'Gave up after 50 rounds. Nothing was changed.';
        END IF;
    END LOOP;
    DELETE FROM societies WHERE id IN (SELECT id FROM purge_societies);

    -- ------------------------------------------------------------------------------- phase B: demo-only accounts
    CREATE TEMP TABLE purge_kept_users (id uuid, reason text) ON COMMIT DROP;
    FOR r IN SELECT f.child, f.cols[1] AS col,
                    EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = f.child AND a.attname = 'society_id'
                            AND NOT a.attisdropped) AS has_society
             FROM purge_fk f WHERE f.parent = 'users'::regclass AND cardinality(f.cols) = 1 LOOP
        IF r.has_society THEN
            -- Rows of another society (the purged ones are gone), or society-less rows that are not the account's own.
            EXECUTE format('INSERT INTO purge_kept_users SELECT DISTINCT x.%1$I, %2$L FROM %3$s x
                            WHERE x.%1$I IN (SELECT id FROM purge_users)
                              AND (x.society_id IS NOT NULL OR NOT (%4$L = ANY (%5$L::text[])))',
                           r.col, r.child::text || '.' || r.col, r.child, r.child::text, user_level);
        ELSIF NOT (r.child::text = ANY (user_owned)) THEN
            EXECUTE format('INSERT INTO purge_kept_users SELECT DISTINCT x.%1$I, %2$L FROM %3$s x
                            WHERE x.%1$I IN (SELECT id FROM purge_users)',
                           r.col, r.child::text || '.' || r.col, r.child);
        END IF;
    END LOOP;
    -- Society-less files the account uploaded that something staying still uses (an attachment, another photo...).
    FOR r IN SELECT f.child, f.cols[1] AS col FROM purge_fk f
             WHERE f.parent = 'stored_files'::regclass AND cardinality(f.cols) = 1 LOOP
        EXECUTE format('INSERT INTO purge_kept_users SELECT DISTINCT s.uploaded_by, %1$L
                        FROM stored_files s JOIN %2$s x ON x.%3$I = s.id
                        WHERE s.society_id IS NULL AND s.uploaded_by IN (SELECT id FROM purge_users)%4$s',
                       'a file used by ' || r.child::text || '.' || r.col, r.child, r.col,
                       CASE WHEN r.child = 'users'::regclass THEN ' AND x.id <> s.uploaded_by' ELSE '' END);
    END LOOP;
    DELETE FROM purge_users WHERE id IN (SELECT id FROM purge_kept_users);

    INSERT INTO purge_files
    SELECT storage_key FROM stored_files WHERE society_id IS NULL AND uploaded_by IN (SELECT id FROM purge_users);
    DELETE FROM audit_logs WHERE society_id IS NULL AND actor_user_id IN (SELECT id FROM purge_users);
    DELETE FROM stored_files WHERE society_id IS NULL AND uploaded_by IN (SELECT id FROM purge_users);
    -- Sessions, devices, preferences, personal notifications and feedback go by ON DELETE CASCADE.
    DELETE FROM users WHERE id IN (SELECT id FROM purge_users);

    -- --------------------------------------------------- nothing outside the purge may have changed or disappeared
    FOR r IN SELECT * FROM purge_tables LOOP
        EXECUTE format('SELECT count(*) FROM %s', r.tbl) INTO n;
        UPDATE purge_tables SET rows_after = n WHERE tbl = r.tbl;
        IF r.others IS NOT NULL THEN
            EXECUTE format('SELECT count(*), coalesce(sum(hashtextextended(x::text, 0)), 0) FROM %s x WHERE %s',
                           r.tbl, r.others) INTO n, h;
            UPDATE purge_tables SET others_after = n, others_sum_after = h WHERE tbl = r.tbl;
        END IF;
    END LOOP;
    IF EXISTS (SELECT 1 FROM purge_tables
               WHERE (others_before, others_sum_before) IS DISTINCT FROM (others_after, others_sum_after)) THEN
        RAISE EXCEPTION 'The purge would change or remove rows of OTHER societies in: %. Nothing was changed.',
            (SELECT string_agg(format('%s (%s rows before, %s after)', tbl, others_before, others_after), ', ')
             FROM purge_tables WHERE (others_before, others_sum_before) IS DISTINCT FROM (others_after, others_sum_after));
    END IF;
    SELECT count(*) INTO n FROM purge_user_rows b
    WHERE b.id NOT IN (SELECT id FROM purge_users)
      AND NOT EXISTS (SELECT 1 FROM users u WHERE u.id = b.id AND hashtextextended(u::text, 0) = b.h);
    IF n > 0 THEN
        RAISE EXCEPTION 'The purge would change or remove % account(s) that should stay. Nothing was changed.', n;
    END IF;

    -- ----------------------------------------------------------------------------------------------- report
    RAISE NOTICE '';
    RAISE NOTICE 'Rows removed per table:';
    FOR r IN SELECT tbl::text AS tbl, rows_before - rows_after AS removed FROM purge_tables
             WHERE rows_before <> rows_after ORDER BY rows_before - rows_after DESC, tbl::text LOOP
        RAISE NOTICE '  % %', rpad(r.tbl, 36), lpad(r.removed::text, 10);
        total := total + r.removed;
    END LOOP;
    RAISE NOTICE '  % %', rpad('TOTAL', 36), lpad(total::text, 10);

    RAISE NOTICE '';
    RAISE NOTICE 'Demo accounts removed: %', (SELECT count(*) FROM purge_users);
    IF EXISTS (SELECT 1 FROM purge_kept_users) THEN
        RAISE NOTICE 'Accounts kept because something outside the purged societies still refers to them: %',
                     (SELECT count(DISTINCT id) FROM purge_kept_users);
        FOR r IN SELECT reason, count(DISTINCT id) AS users FROM purge_kept_users GROUP BY reason ORDER BY 2 DESC, 1 LOOP
            RAISE NOTICE '  % account(s): %', r.users, r.reason;
        END LOOP;
    END IF;
    RAISE NOTICE 'Unchanged (checked row by row): % row(s) of % other society(ies), % account(s) that stay.',
                 (SELECT sum(others_after) FROM purge_tables), (SELECT count(*) FROM societies),
                 (SELECT count(*) FROM users);

    RAISE NOTICE '';
    RAISE NOTICE 'Uploaded files whose records are removed: % (delete them from storage after the commit)',
                 (SELECT count(*) FROM purge_files);
    FOR r IN SELECT storage_key FROM purge_files ORDER BY storage_key LIMIT 200 LOOP
        RAISE NOTICE '  %', r.storage_key;
    END LOOP;
    IF (SELECT count(*) FROM purge_files) > 200 THEN
        RAISE NOTICE '  ... and % more', (SELECT count(*) FROM purge_files) - 200;
    END IF;

    RAISE NOTICE '';
    IF NOT p.do_delete THEN
        RAISE NOTICE 'DRY RUN. To delete, take a backup first (deploy/backup.sh), then run again with';
        RAISE NOTICE '  -v execute=true -v confirm=%', found_codes;
    END IF;
END
$purge$;

-- Commit only what the checks above accepted with execute=true and the right confirmation.
SELECT do_delete AS purge_commit FROM purge_params \gset
\if :purge_commit
COMMIT;
\echo 'COMMITTED: the rows above are deleted. Remove the listed files from the upload storage.'
\else
ROLLBACK;
\echo 'Rolled back: nothing was changed.'
\endif
