# Demo data cleanup

`purge_demo_data.sql` removes the demo societies and everything that belongs to them. It is **a dry run unless you
confirm**: by default it deletes inside a transaction, prints what went, and rolls back. Nothing in the backend, the
deploy scripts or CI runs it against a real database; an operator runs it by hand.

## What it removes

- The societies **GREENWOOD** (created by `DevDataSeeder` in the dev profile) and **SUNRISE, LAKEVIEW, PALMGROVE,
  SKYLINE, RIVERSIDE** (from `scripts/seed/seed_demo_societies.sql`). A default code only counts while the society
  still has its demo name. A real society that happens to use one of these codes stops the script.
- Every row of those societies in every table with a `society_id`, plus the rows that hang off them (comments, poll
  options and votes, bill lines, read receipts...).
- Accounts that belonged only to those societies, together with their sessions, devices, notification preferences,
  personal notifications, app feedback, sign-in audit entries and uploads without a society.

## What it never touches

- **Other societies.** Every row of every other society, and every account that stays, is counted and checksummed
  before and after the deletes. A single difference (a cascade or an `ON DELETE SET NULL`, for example) rolls
  everything back.
- **Accounts still used elsewhere** are kept, and the report says why for each one. Examples:
  - a membership in another society;
  - a platform role such as `SUPER_ADMIN`;
  - data they created in another society;
  - a file of theirs that is attached somewhere else.
- **The uploaded files themselves.** The report lists their storage keys (paths under the upload folder) so they can
  be deleted after the commit.
- Global data: permissions, built-in roles, platform settings, the payment provider's webhook log.

## Run it

Always take a backup first and read the dry-run report before deleting.

Local database:

```bash
psql "postgresql://mygateapp:mygateapp@localhost:5432/mygateapp" -q -f scripts/cleanup/purge_demo_data.sql
```

The server (Docker stack from `deploy/`). Copy `purge_demo_data.sql` to `/opt/safegate-be` first:

```bash
cd /opt/safegate-be
./backup.sh
dc="docker compose -p safegate --env-file .env -f docker-compose.hostinger.yml"

# 1. Dry run: prints the report, changes nothing.
$dc exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -q -f -' < purge_demo_data.sql

# 2. Delete: copy the confirm value from the last lines of the dry-run report.
$dc exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -q -v execute=true \
  -v confirm=LAKEVIEW,PALMGROVE,RIVERSIDE,SKYLINE,SUNRISE -f -' < purge_demo_data.sql

# 3. Remove the files listed under "Uploaded files" (storage keys are relative to the upload folder):
$dc exec -T app sh -c 'cd /app/data/uploads && rm -f -- <key> <key> ...'
```

To purge other societies, pass their codes yourself: `-v codes=CODE1,CODE2`. Their names are **not** checked then, so
double-check the codes in the dry-run report.

## Good to know

- Everything runs in one transaction (`REPEATABLE READ`, 10 s lock timeout).
  - Any error, refusal or failed check leaves the database exactly as it was.
  - psql exits with code 3 in that case, and 0 after a dry run or a commit.
- **Run time:** the five seeded societies (about 83,000 rows) take about half a minute. A dry run takes just as long,
  because it really deletes and then rolls back. Run it in a quiet period: it locks the demo rows while it works.
- **Signed-in demo users are signed out at once.** Their sessions are deleted, and every request checks the session
  in the database, so their access tokens stop working immediately.
  - A deleted demo number that signs in again gets a new, empty account.
- **GREENWOOD comes back** the next time the backend starts with the dev profile and `DEV_SEED=true`. Production
  never runs the dev seeder.
- **Tested automatically:** `DemoDataPurgeIT` runs the script with psql on every backend test run, against a database
  holding demo societies next to a fully populated real one. It covers the dry run, the refused runs (no confirmation,
  wrong codes, a renamed society), the delete and a second run.
