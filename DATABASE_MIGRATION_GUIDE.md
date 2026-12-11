# SafeGate database migration guide

How the PostgreSQL schema changes, what Part 1 changed, and how to apply it to production safely.

Updated 2026-12-11. Current version **V22**; the next migration is **V23**. The full list of migrations and the data
model: [docs/database.md](docs/database.md).

## How migrations work

- **Flyway** owns the schema: versioned SQL files in `src/main/resources/db/migration`, named
  `V<number>__<what_it_does>.sql`. Hibernate only validates (`ddl-auto: validate`); it never changes tables.
- The backend applies pending migrations **when it starts**, in one transaction per file. A failed migration stops
  the startup and leaves the database as it was before that file.
- Every backend test run builds a fresh PostgreSQL 17 (Testcontainers) and applies V1 to V22 from scratch. The
  upgrade tests (`ParkingMigrationIT`, `DemoDataPurgeIT`) migrate throw-away databases with data in them.

## Rules

1. **Never edit a migration that has run anywhere.** Flyway refuses to start when a file's checksum changed. V13 has
   run on the developer database; V14 and V15 are frozen. Fix mistakes with a new migration.
2. **Next number: V23.** One change per file; the file header explains why.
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

## Applying to production

The deploy (`deploy/deploy-hostinger.sh`, run by GitHub Actions on `main` when `DEPLOY_ENABLED=true`) does:

1. Validates the environment files, pulls the new image.
2. **Backs up the database** (`backup.sh`: `db-<stamp>.dump` + `uploads-<stamp>.tar.gz` in `/opt/safegate-be/backups`).
3. Starts the new container. Flyway applies V17 to V22 (or whatever is pending) before the app accepts traffic.
4. Waits for "healthy". If the new version never gets healthy, it switches back to the previous image.

**A rollback of the image does not undo migrations.** The old version keeps working on the newer schema, because
Part 1 only added things. To really go back, restore the backup taken in step 2:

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
- Keep the deploy window short and quiet (night). V17 to V22 run in seconds on the pilot's data.
- After the deploy, check the version:

```sql
SELECT version, description, success, installed_on
FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 7;
-- expect 22 ... 17, all success = true
```

## Local development

- IntelliJ / `mvnw spring-boot:run` with the `dev` profile migrates the database in `DB_URL` (native PostgreSQL
  5432 on the developer PC) and seeds the demo society GREENWOOD.
- The compose stack (`docker-compose.yml`) uses its own PostgreSQL on port 5433.
- To try a migration without touching either, start a throw-away PostgreSQL (for example on port 5434), run the jar
  against it and delete the container afterwards.
