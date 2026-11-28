#!/usr/bin/env bash
# Back up the SafeGate database (from the Docker Postgres) and uploaded files. Keeps the last $KEEP_DAYS days.
# Runs nightly from cron (bootstrap-hostinger.sh adds it) and before every backend deploy.
#   15 2 * * *  /opt/safegate-be/backup.sh >> /opt/safegate-be/backups/backup.log 2>&1
# Copy /opt/safegate-be/backups off the server too (rclone/rsync) - a backup on the same disk is not a backup.
set -euo pipefail
cd "$(dirname "$0")"
KEEP_DAYS=${KEEP_DAYS:-14}
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
OUT=backups
mkdir -p "$OUT"
compose=(docker compose --project-name safegate --env-file .env -f docker-compose.hostinger.yml)

# pg_dump runs inside the container, using the container's own POSTGRES_USER / POSTGRES_DB.
"${compose[@]}" exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom --no-owner' \
  > "$OUT/db-$STAMP.dump.part"
mv "$OUT/db-$STAMP.dump.part" "$OUT/db-$STAMP.dump"

if "${compose[@]}" ps -q app | grep -q .; then
  "${compose[@]}" exec -T app tar -C /app/data -czf - uploads > "$OUT/uploads-$STAMP.tar.gz"
fi

find "$OUT" -name 'db-*.dump' -mtime +"$KEEP_DAYS" -delete
find "$OUT" -name 'uploads-*.tar.gz' -mtime +"$KEEP_DAYS" -delete
echo "$(date -u) backup ok: db-$STAMP.dump ($(du -h "$OUT/db-$STAMP.dump" | cut -f1))"

# Restore (stops the backend while the database is replaced):
#   cd /opt/safegate-be
#   docker compose -p safegate --env-file .env -f docker-compose.hostinger.yml stop app
#   docker compose -p safegate --env-file .env -f docker-compose.hostinger.yml exec -T postgres \
#     sh -c 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists' < backups/db-XXXX.dump
#   docker compose -p safegate --env-file .env -f docker-compose.hostinger.yml start app
