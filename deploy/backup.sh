#!/usr/bin/env bash
# Nightly backup of the SafeGate database and uploaded files. Keeps the last $KEEP_DAYS days locally.
# Cron (as the deploy user):  15 2 * * *  /opt/safegate/backup.sh >> /opt/safegate/backups/backup.log 2>&1
# Copy /opt/safegate/backups off the server too (rclone/rsync to object storage) — a backup on the same disk is not a backup.
set -euo pipefail
cd "$(dirname "$0")"
set -a; . ./.env; set +a
KEEP_DAYS=${KEEP_DAYS:-14}
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
OUT=backups
mkdir -p "$OUT"

docker compose -f compose.prod.yaml exec -T postgres \
  pg_dump -U "${POSTGRES_USER:-safegate}" -d "${POSTGRES_DB:-safegate}" --format=custom --no-owner \
  > "$OUT/db-$STAMP.dump"

docker compose -f compose.prod.yaml exec -T backend tar -C /app/data -czf - uploads > "$OUT/uploads-$STAMP.tar.gz"

find "$OUT" -name 'db-*.dump' -mtime +"$KEEP_DAYS" -delete
find "$OUT" -name 'uploads-*.tar.gz' -mtime +"$KEEP_DAYS" -delete
echo "$(date -u) backup ok: db-$STAMP.dump ($(du -h "$OUT/db-$STAMP.dump" | cut -f1))"

# Restore (stop the backend first):
#   docker compose -f compose.prod.yaml stop backend
#   docker compose -f compose.prod.yaml exec -T postgres pg_restore -U safegate -d safegate --clean --if-exists < backups/db-XXXX.dump
#   docker compose -f compose.prod.yaml start backend
