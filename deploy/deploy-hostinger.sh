#!/usr/bin/env bash
# Roll out one SafeGate image on the Hostinger VPS. GitHub Actions copies this file to APP_DIR and runs it:
#
#   APP_DIR=/opt/safegate-be SAFEGATE_IMAGE=docker.io/<user>/safegate-backend:<git-sha> ./deploy-hostinger.sh
#
# Rollback by hand = the same command with an older SHA (the tag must still exist on Docker Hub).
#
# Steps: validate env files (refuse placeholders) -> docker login -> pull -> back up the database ->
# pin the tag in .env -> up -d -> wait for "healthy" -> prune old images.
# If the new version does not become healthy it is rolled back to the previous tag automatically, and the
# script exits 1 so the pipeline turns red. Flyway migrations are NOT undone by a rollback; the backup taken
# just before the rollout is in $APP_DIR/backups.
set -euo pipefail

# ---- per-stack settings (the dashboard repo has its own copy with different defaults) ----
APP_DIR="${APP_DIR:-/opt/safegate-be}"
COMPOSE_FILE="${COMPOSE_FILE:-docker-compose.hostinger.yml}"
COMPOSE_ENV_FILE="${COMPOSE_ENV_FILE:-.env}"
COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-safegate}"
SERVICE_NAME_IN_COMPOSE="${SERVICE_NAME_IN_COMPOSE:-app}"
IMAGE_VAR=SAFEGATE_IMAGE
BACKUP_BEFORE_DEPLOY="${BACKUP_BEFORE_DEPLOY:-true}"
HEALTH_TRIES="${HEALTH_TRIES:-72}"          # x 5 s = 6 minutes (Java starts slowly on a busy VPS)
PRUNE_OLD_IMAGES="${PRUNE_OLD_IMAGES:-true}"

log() { printf '[deploy %s] %s\n' "$(date +%H:%M:%S)" "$*"; }
die() { printf '[deploy] ERROR: %s\n' "$*" >&2; exit 1; }

cd "$APP_DIR"
NEW_IMAGE="${!IMAGE_VAR:-}"
[ -n "$NEW_IMAGE" ] || die "$IMAGE_VAR is required, e.g. docker.io/<user>/safegate-backend:<git-sha>"
# From here on compose must read the image from .env only, so a rollback can switch it back.
unset "$IMAGE_VAR"

[ -f "$COMPOSE_FILE" ]     || die "Missing $APP_DIR/$COMPOSE_FILE"
[ -f "$COMPOSE_ENV_FILE" ] || die "Missing $APP_DIR/$COMPOSE_ENV_FILE - bootstrap-hostinger.sh writes it (the pipeline runs it first)"
docker compose version >/dev/null 2>&1 || die "Docker Compose v2 is required"

# ---- env file checks ----
env_value() { grep -E "^$2=" "$1" | tail -1 | cut -d= -f2- || true; }

validate_env_file() {
  local file=$1 n=0 line
  [ -r "$file" ] || die "Cannot read $file (owner/permissions?)"
  while IFS= read -r line || [ -n "$line" ]; do
    n=$((n + 1))
    [[ -z "$line" || "$line" =~ ^[[:space:]]*# ]] && continue
    [[ "$line" =~ ^export[[:space:]] ]] && die "$file:$n: remove 'export' (plain KEY=value only)"
    [[ "$line" =~ ^[A-Za-z_][A-Za-z0-9_]*= ]] || die "$file:$n: not a KEY=value line (no spaces around '=')"
  done < "$file"
}

reject_placeholder() {   # file key [min-length]
  local value; value=$(env_value "$1" "$2")
  if [ -z "$value" ] || [[ "$value" == *CHANGE_ME* ]] || [[ "$value" == *example.com* ]]; then
    die "$2 in $1 must be set to a real production value"
  fi
  if [ -n "${3:-}" ] && [ "${#value}" -lt "$3" ]; then
    die "$2 in $1 is too short (at least $3 characters)"
  fi
}

validate_env_file "$COMPOSE_ENV_FILE"
reject_placeholder "$COMPOSE_ENV_FILE" POSTGRES_PASSWORD 16
reject_placeholder "$COMPOSE_ENV_FILE" REDIS_PASSWORD 16
reject_placeholder "$COMPOSE_ENV_FILE" API_DOMAIN
reject_placeholder "$COMPOSE_ENV_FILE" ADMIN_DOMAIN
reject_placeholder "$COMPOSE_ENV_FILE" SITE_DOMAIN

APP_ENV_FILE=$(env_value "$COMPOSE_ENV_FILE" APP_ENV_FILE)
APP_ENV_FILE=${APP_ENV_FILE:-./app.env}
validate_env_file "$APP_ENV_FILE"
reject_placeholder "$APP_ENV_FILE" JWT_SECRET 32
case "$(env_value "$APP_ENV_FILE" SMS_PROVIDER)" in
  mock) ;;
  msg91)
    reject_placeholder "$APP_ENV_FILE" SMS_API_KEY
    reject_placeholder "$APP_ENV_FILE" SMS_TEMPLATE_ID ;;
  fast2sms)
    reject_placeholder "$APP_ENV_FILE" SMS_API_KEY
    if [ "$(env_value "$APP_ENV_FILE" SMS_ROUTE)" != "otp" ]; then
      reject_placeholder "$APP_ENV_FILE" SMS_SENDER_ID
      reject_placeholder "$APP_ENV_FILE" SMS_TEMPLATE_ID
    fi ;;
  *)
    reject_placeholder "$APP_ENV_FILE" SMS_ACCOUNT_ID
    reject_placeholder "$APP_ENV_FILE" SMS_API_KEY
    reject_placeholder "$APP_ENV_FILE" SMS_SENDER_ID ;;
esac
if [ "$(env_value "$APP_ENV_FILE" PAYMENT_PROVIDER)" = razorpay ]; then
  reject_placeholder "$APP_ENV_FILE" RAZORPAY_KEY_ID
  reject_placeholder "$APP_ENV_FILE" RAZORPAY_KEY_SECRET
  reject_placeholder "$APP_ENV_FILE" RAZORPAY_WEBHOOK_SECRET
fi

# ---- pull ----
compose=(docker compose --project-name "$COMPOSE_PROJECT_NAME" --env-file "$COMPOSE_ENV_FILE" -f "$COMPOSE_FILE")

if [ -n "${DOCKERHUB_USERNAME:-}" ] && [ -n "${DOCKERHUB_TOKEN:-}" ]; then
  printf '%s' "$DOCKERHUB_TOKEN" | docker login docker.io -u "$DOCKERHUB_USERNAME" --password-stdin >/dev/null
fi

log "Pulling $NEW_IMAGE"
docker pull "$NEW_IMAGE" >/dev/null

PREVIOUS_IMAGE=$(env_value "$COMPOSE_ENV_FILE" "$IMAGE_VAR")

# ---- backup (a new backend version may run Flyway migrations) ----
if [ "$BACKUP_BEFORE_DEPLOY" = "true" ] && [ -x ./backup.sh ] && "${compose[@]}" ps -q postgres 2>/dev/null | grep -q .; then
  log "Backing up the database before the rollout"
  ./backup.sh
fi

pin_image() {
  if grep -qE "^$IMAGE_VAR=" "$COMPOSE_ENV_FILE"; then
    sed -i "s#^$IMAGE_VAR=.*#$IMAGE_VAR=$1#" "$COMPOSE_ENV_FILE"
  else
    printf '%s=%s\n' "$IMAGE_VAR" "$1" >> "$COMPOSE_ENV_FILE"
  fi
}

wait_healthy() {
  local cid h
  cid=$("${compose[@]}" ps -q "$SERVICE_NAME_IN_COMPOSE")
  [ -n "$cid" ] || { log "no $SERVICE_NAME_IN_COMPOSE container was created"; return 1; }
  for _ in $(seq 1 "$HEALTH_TRIES"); do
    h=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$cid" 2>/dev/null || echo gone)
    case "$h" in
      healthy) return 0 ;;
      unhealthy|gone) log "container is $h"; return 1 ;;
    esac
    sleep 5
  done
  log "timed out waiting for a healthy container"
  return 1
}

# ---- roll out ----
pin_image "$NEW_IMAGE"
log "Starting $NEW_IMAGE (previous: ${PREVIOUS_IMAGE:-none})"
up_ok=true
"${compose[@]}" up -d --remove-orphans || up_ok=false

if $up_ok && wait_healthy; then
  log "Deployment healthy"
  "${compose[@]}" ps
  # Dangling images only (no -a): this VPS also runs other stacks whose rollback images must stay.
  if [ "$PRUNE_OLD_IMAGES" = "true" ]; then
    docker image prune -f --filter "until=168h" >/dev/null || true
  fi
  exit 0
fi

echo "---- last 120 log lines of the failed version ----" >&2
"${compose[@]}" logs --tail=120 "$SERVICE_NAME_IN_COMPOSE" >&2 || true

if [ -n "$PREVIOUS_IMAGE" ] && [ "$PREVIOUS_IMAGE" != "$NEW_IMAGE" ] && [[ "$PREVIOUS_IMAGE" != *:latest ]]; then
  log "ROLLING BACK to $PREVIOUS_IMAGE"
  pin_image "$PREVIOUS_IMAGE"
  "${compose[@]}" up -d --no-deps "$SERVICE_NAME_IN_COMPOSE" || true
  if wait_healthy; then
    log "Rollback healthy; the site is up on the previous version"
  else
    log "Rollback is not healthy either - check '${compose[*]} logs $SERVICE_NAME_IN_COMPOSE'"
  fi
else
  log "No earlier SHA-pinned version to roll back to"
fi
exit 1
