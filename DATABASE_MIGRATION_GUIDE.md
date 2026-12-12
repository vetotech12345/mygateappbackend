# SafeGate database migration guide

How the PostgreSQL schema changes, what Part 1 changed, and how to apply it to production safely.

Updated 2026-12-12. Current version **V26**; the next migration is **V27**. The full list of migrations and the data
model: [docs/database.md](docs/database.md).

## How migrations work

- **Flyway** owns the schema: versioned SQL files in `src/main/resources/db/migration`, named
  `V<number>__<what_it_does>.sql`. Hibernate only validates (`ddl-auto: validate`); it never changes tables.
- The backend applies pending migrations **when it starts**, in one transaction per file. A failed migration stops
  the startup and leaves the database as it was before that file.
- Every backend test run builds a fresh PostgreSQL 17 (Testcontainers) and applies V1 to V26 from scratch. The
  upgrade tests (`ParkingMigrationIT`, `ComplaintChatMigrationIT`, `DemoDataPurgeIT`) migrate throw-away databases
  with data in them.

## Rules

1. **Never edit a migration that has run anywhere.** Flyway refuses to start when a file's checksum changed. V13 has
   run on the developer database; V14 and V15 are frozen. Fix mistakes with a new migration.
2. **Next number: V27.** One change per file; the file header explains why.
3. Additive and backward compatible: new tables, new nullable columns or columns with defaults, new indexes.
   Renaming or dropping something the dashboard or an older app version uses needs two releases (add, move clients,
   then drop).
4. History tables are append-only: their triggers (`forbid_row_update`) refuse UPDATE. Correct them by adding rows.
5. Reference data (roles, permissions) is seeded by migrations, so every environment gets the same catalogue.
6. Large tables: `CREATE INDEX` blocks writes on that table while it builds. Today's tables are small (seconds). Once
   a table holds millions of rows, run `CREATE INDEX CONCURRENTLY` by hand before deploying, and make the migration
   `CREATE INDEX IF NOT EXISTS`.
7. Demo or bad data is never deleted by a migration. Use the dry-run script `scripts/cleanup/purge_demo_data.sql`
   (see `scripts/cleanup/README.md`) by hand, after a backup.

## Part 1 migrations (V17 to V22)

All six are additive. No column was dropped or renamed. Existing rows keep working: old invitations keep their
6-digit code, and staff added by the office are `APPROVED`.

| Migration | Changes | Notes for production |
|---|---|---|
| `V17__online_payments` | New tables `online_payment_orders`, `online_payment_order_events` (append-only), `payment_webhook_events`; 11 indexes, 2 of them unique (one open checkout per target, one order per provider payment) | Empty tables; nothing else touched. |
| `V18__resident_domestic_help_registration` | `domestic_staff`: approval status, registering flat and resident, decision and note; category check now allows CLEANER, BABYSITTER, CARETAKER; `domestic_staff_flat_assignments`: who added and who ended an assignment; permissions `STAFF_APPROVE`, `STAFF_REGISTER_OWN` granted to the matching built-in roles (`roles.version` bumped, so a role editor left open in the dashboard must reload before saving) | Existing staff become `APPROVED`. |
| `V19__visitor_qr_passes` | `visitors`: `qr_nonce`, `entry_mode`, `max_entries`, `entries_used`, `pass_id`; invitation check constraint replaced; index on `pass_id` | Backfills `entries_used = 1` for one-time invitations already used. |
| `V20__recurring_visitor_invitations` | `visitors`: `recurrence_days`, `daily_start`, `daily_end` with a check constraint | No data change. |
| `V21__gate_offline_actions` | New table `gate_offline_actions` (unique per guard and `client_action_id`) | Empty table. |
| `V22__indexes_for_cleanup_jobs` | 7 indexes on columns that reference `notifications` and `stored_files` (3 partial) | Measured: deleting 3,000 notifications over 60,000 push jobs took 11 s before, 0.1 s after. On the pilot's data it builds in seconds. |

Tested: the full backend suite (378 tests) on V22, plus the live Flutter suite (57 tests) against a jar migrated from
an empty database to V22. V22 was also applied inside a rolled-back transaction on a scratch database
with the demo data (about 100,000 rows); every index was created and the planner used each one.

## Part 2 migrations (V23 onward)

| Migration | Changes | Notes for production |
|---|---|---|
| `V23__advanced_maintenance_billing` (§18) | New tables `society_billing_settings` (one row per society, made when the office first saves), `maintenance_bill_late_fees`, `maintenance_bill_reminders`, `maintenance_bill_receipts` (append-only: `trg_maintenance_bill_receipts_immutable`). `maintenance_bill_lines`: `kind` (`CHARGE`, default) and `late_fee_id`. `maintenance_bills`: `late_fee_next_on` (the billing job's bookkeeping; the app does not map it) with a partial index on unsettled bills. Index on `maintenance_bill_payments (society_id, paid_at DESC)`. Permission `BILL_SETTINGS_MANAGE`, granted to the roles that hold `BILL_WAIVE` plus SUPER_ADMIN and SOCIETY_ADMIN (`roles.version` bumped, so a role editor open in the dashboard must reload before saving). | **Backfill:** every existing maintenance payment gets its receipt, numbered per society in payment order from `{CODE}-MR-{year}-1001`, and the `MAINTENANCE_RECEIPT` counter continues after them. Existing lines become `CHARGE`. No society gets late fees until its office sets a policy. **Reminders are on by default** (3 days before, on the due day, 7 days after; 09:00 to 21:00), so after the deploy residents with unpaid bills due on those days start getting reminders; an office turns them off with `PUT /maintenance-bills/settings` (the dashboard has no screen for it yet). |
| `V24__complaint_chat` (§17) | `complaint_comments` gains `message_no` (1, 2, 3 … per complaint, unique), `author_side` (`RESIDENT` or `OFFICE`) and `client_id` (unique per complaint and author when set), and refuses updates (`trg_complaint_comments_immutable`). New tables `complaint_comment_attachments` (up to 3 stored files per message) and `complaint_chat_reads` (read position per complaint and user). | **Backfill:** existing comments are numbered per complaint in the order they were written. Internal notes and people outside the flat become `OFFICE`; current and former residents of the flat become `RESIDENT`. The flat's current residents start with the existing replies read, so the deploy does not light up unread badges. The migration rewrites every complaint comment once, which takes seconds at the pilot's size. |
| `V25__complaint_comment_insert_defaults` (§17) | Trigger `trg_complaint_comments_defaults` (function `complaint_comment_defaults()`): when an insert leaves `message_no` or `author_side` empty, it takes the next number with the complaint row locked, and the side (internal notes and people who do not live in the flat: `OFFICE`). | Only matters after a rollback: the backend before V24 does not set these columns, so without V25 an image rolled back after V24 could not add comments. The current backend always sets both. |
| `V26__parcel_handover` (§22) | New tables `parcels` (a parcel kept at a gate's desk for a flat: courier, package count, description, `status` `RECEIVED`/`COLLECTED`/`RETURNED`, `storage` `DESK`/`LOCKER` with `locker_ref`, who received and who closed it at which gate, `code_version` and `code_failures` for the collection code, `delivery_id` when it came from "leave at gate" (unique), `anonymized_at`) and `parcel_events` (its history; refuses updates: `trg_parcel_events_immutable`). Checks keep the status, closing fields and locker reference consistent. | New tables only, so an older backend ignores them (a rollback stops parcels being created; "leave at gate" still works). No collection code is stored: codes are derived from `JWT_SECRET` and the code version. |

Tested: the full backend suite (408 tests) on V23, including the purge script with receipts in place
(`DemoDataPurgeIT`), and the live Flutter suite against a jar migrated from an empty database to V23. For §17: the
full backend suite (425 tests) on V25, including the purge script with chat messages and read marks in place; the
upgrade of a database with comments (`ComplaintChatMigrationIT`); the live Flutter suite on a jar migrated from an
empty database to V24, and again after that database was upgraded to V25 with its chat data; and a rollback check: the
Part 1 backend run on the V25 database added comments, issued a bill and recorded a payment without errors
(`END_TO_END_TEST_REPORT.md`, section E). For §22: the full backend suite on V26, including the purge script with parcels and their history in place (`DemoDataPurgeIT` seeds parcels for deliveries left at the gate), and the live Flutter suite against a jar migrated from an empty database to V26.

## Applying to production

The deploy (`deploy/deploy-hostinger.sh`, run by GitHub Actions on `main` when `DEPLOY_ENABLED=true`) does:

1. Validates the environment files, pulls the new image.
2. **Backs up the database** (`backup.sh`: `db-<stamp>.dump` + `uploads-<stamp>.tar.gz` in `/opt/safegate-be/backups`).
3. Starts the new container. Flyway applies V17 to V26 (or whatever is pending) before the app accepts traffic.
4. Waits for "healthy". If the new version never gets healthy, it switches back to the previous image.

**A rollback of the image does not undo migrations.** The old version keeps working on the newer schema, because
Part 1 and Part 2 only added things. The one exception, V24 making two complaint comment columns required, is covered
by V25, which fills them in when an older backend adds a comment (checked with the Part 1 backend on V25). Payments
that an older backend records while it runs get no receipt; they show without one. To really go back, restore the
backup taken in step 2:

```bash
cd /opt/safegate-be
./restore.sh backups/db-<stamp>.dump [backups/uploads-<stamp>.tar.gz]
```

`restore.sh` first reads the whole dump and checks that it is a SafeGate backup. It then asks you to type `RESTORE`,
takes a safety backup of the current state, replaces the database in **one transaction** (any error leaves the
database as it was), clears idempotency keys and restarts the backend. Restore with the same or a newer backend
version than the one that made the backup. Tested on a copy of the production compose stack: a correct restore, an
undo through the safety backup, and refusals of a truncated dump, a foreign dump and an unconfirmed run.

Before the first Part 1 deploy:
- Make sure the nightly backup ran (`ls -l /opt/safegate-be/backups`, `backups/backup.log`).
- Keep the deploy window short and quiet (night). V17 to V22 run in seconds on the pilot's data. V23 to V26 were only
  timed on test databases (under a second each; V26 only creates empty tables): V23 writes a receipt for every past payment and V24 rewrites every
  complaint comment once, so they take longer on real data.
- After the deploy, check the version:

```sql
SELECT version, description, success, installed_on
FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 9;
-- expect 25 ... 17, all success = true
```

## Local development

- IntelliJ / `mvnw spring-boot:run` with the `dev` profile migrates the database in `DB_URL` (native PostgreSQL
  5432 on the developer PC) and seeds the demo society GREENWOOD.
- The compose stack (`docker-compose.yml`) uses its own PostgreSQL on port 5433.
- To try a migration without touching either, start a throw-away PostgreSQL (for example on port 5434), run the jar
  against it and delete the container afterwards.
