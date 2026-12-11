#!/usr/bin/env bash
# Restore the SafeGate database, and optionally the uploaded files, from backups made by backup.sh.
# Run by hand only; it asks before changing anything.
#
#   ./restore.sh backups/db-20261211T021500Z.dump [backups/uploads-20261211T021500Z.tar.gz]
#   CONFIRM=RESTORE ./restore.sh ...         # without the question (scripts)
#   SKIP_SAFETY_BACKUP=true ./restore.sh ... # when backup.sh cannot run (the current database is broken)
#
# 1. Checks the backup files are complete (the dump is fully read and turned into SQL) while the backend keeps running.
# 2. Takes a fresh backup of the current state with backup.sh, so the restore itself can be undone.
# 3. Stops the backend and replaces the whole database in ONE transaction: the public schema is dropped and rebuilt
#    from the dump, so tables added after the backup go too. If anything fails, the database stays exactly as it was.
# 4. Replaces the uploaded files with the archive, if one was given.
# 5. Forgets cached idempotent responses in Redis (they may describe changes the restore undid), starts the backend
#    again (also after a failure) and waits until it is healthy.
#
# Restore a backup with the backend version that made it, or a newer one: a newer image migrates the restored
# database forward at start, an older one refuses to start on migrations it does not know.
set -euo pipefail
cd "$(dirname "$0")"
compose=(docker compose --project-name safegate --env-file .env -f docker-compose.hostinger.yml)

die() { echo "restore: $*" >&2; exit 1; }

dump=${1:-}
uploads=${2:-}
[ -n "$dump" ] || die "usage: ./restore.sh backups/db-<stamp>.dump [backups/uploads-<stamp>.tar.gz]"
[ -s "$dump" ] || die "$dump does not exist or is empty"
if [ -n "$uploads" ]; then
  [ -s "$uploads" ] || die "$uploads does not exist or is empty"
  tar -tzf "$uploads" > /dev/null || die "$uploads is not a readable .tar.gz"
fi
[ -n "$("${compose[@]}" ps -q postgres)" ] || die "the postgres container is not running"

# The dump and the SQL made from it stay inside the database container until the end.
pg() { "${compose[@]}" exec -T postgres sh -c "$1"; }
cleanup() { pg 'rm -f /tmp/safegate-restore.dump /tmp/safegate-restore.sql' > /dev/null 2>&1 || true; }

app_stopped=false
start_app() {
  echo "Starting the backend ..."
  "${compose[@]}" up -d app > /dev/null
  for _ in $(seq 1 60); do
    status=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' \
      "$("${compose[@]}" ps -q app)" 2> /dev/null || echo starting)
    case "$status" in
      healthy | running) echo "Backend is $status." && return 0 ;;
    esac
    sleep 5
  done
  echo "restore: the backend is not healthy after 5 minutes; check its logs (docker compose ... logs app)" >&2
  return 1
}
on_exit() {
  if [ "$app_stopped" = "true" ]; then
    app_stopped=false
    start_app || true
  fi
  cleanup
}
trap on_exit EXIT

echo "Checking $dump ..."
pg 'cat > /tmp/safegate-restore.dump' < "$dump"
pg 'pg_restore --no-owner --no-privileges -f /tmp/safegate-restore.sql /tmp/safegate-restore.dump' \
  || die "$dump cannot be read completely (truncated or not a backup.sh dump). Nothing was changed."
tables=$(pg 'pg_restore --list /tmp/safegate-restore.dump' | grep -c ' TABLE DATA ' || true)
backup_version=$(pg 'pg_restore --data-only --table=flyway_schema_history -f - /tmp/safegate-restore.dump' \
  | awk -F'\t' '$2 ~ /^[0-9.]+$/ && $NF == "t" { v = $2 } END { print v }')
live_version=$(pg 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -c "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1"' 2> /dev/null || true)
db_name=$(pg 'printf %s "$POSTGRES_DB"')
echo "  backup: $tables tables, schema version V${backup_version:-?}; live database \"$db_name\": V${live_version:-?}"
[ -n "$backup_version" ] || die "$dump has no SafeGate migration history: not a SafeGate backup. Nothing was changed."
if [ -n "$live_version" ] && [ "${backup_version%%.*}" -gt "${live_version%%.*}" ]; then
  echo "  warning: the backup is newer than the live database; this backend version may refuse to start on it."
fi
if [ -n "$uploads" ]; then
  echo "  uploads: $(tar -tzf "$uploads" | grep -vc '/$' || true) files from $uploads"
fi

if [ "${CONFIRM:-}" != "RESTORE" ]; then
  [ -t 0 ] || die "not confirmed: run it in a terminal, or with CONFIRM=RESTORE. Nothing was changed."
  printf 'This REPLACES the database "%s"%s with the backup. Type RESTORE to continue: ' "$db_name" \
    "$([ -n "$uploads" ] && echo ' and all uploaded files')"
  read -r answer
  [ "$answer" = "RESTORE" ] || die "not confirmed. Nothing was changed."
fi

if [ "${SKIP_SAFETY_BACKUP:-false}" = "true" ]; then
  echo "Safety backup skipped (SKIP_SAFETY_BACKUP=true)."
else
  echo "Safety backup of the current state ..."
  # No pruning now: an old backup copied back into backups/ (with its old date) must survive.
  KEEP_DAYS=36500 ./backup.sh
fi

if [ -n "$("${compose[@]}" ps -q app)" ]; then
  echo "Stopping the backend ..."
  app_stopped=true
  "${compose[@]}" stop app > /dev/null
fi

echo "Restoring the database (one transaction) ..."
pg 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -q -v ON_ERROR_STOP=1 --single-transaction \
      -c "SET client_min_messages = warning; DROP SCHEMA public CASCADE; CREATE SCHEMA public;" -f /tmp/safegate-restore.sql > /dev/null' \
  || die "the restore failed and was rolled back: the database is as it was before."
pg 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -q -c "ANALYZE"' || true
echo "Database restored."

if [ -n "$uploads" ]; then
  echo "Restoring uploaded files ..."
  "${compose[@]}" run --rm --no-deps -T --entrypoint sh app \
    -c 'set -e; mkdir -p /app/data/uploads; find /app/data/uploads -mindepth 1 -delete; tar -C /app/data -xzf -' \
    < "$uploads"
  echo "Uploaded files restored."
fi

"${compose[@]}" exec -T redis sh -c "redis-cli --scan --pattern 'idem:*' | xargs -r -n 500 redis-cli DEL > /dev/null" \
  || echo "restore: could not clear cached idempotent responses in Redis (they expire within 24 hours)" >&2

if [ "$app_stopped" = "true" ]; then
  app_stopped=false
  start_app
else
  echo "The backend was not running before; it was not started."
fi
echo "Restore complete."
