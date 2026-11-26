#!/usr/bin/env bash
# Pull and roll out a new image version. Called by GitHub Actions over SSH, or by hand.
#   ./deploy.sh backend ghcr.io/vetotech12345/mygateappbackend:<sha>
#   ./deploy.sh admin   ghcr.io/vetotech12345/safegatedashboard:<sha>
# Pins the tag in .env so a server reboot or `docker compose up` keeps the same version. Rolls back if the new
# backend does not become healthy.
set -euo pipefail
cd "$(dirname "$0")"
service=$1
image=$2
case "$service" in
  backend) var=BACKEND_IMAGE ;;
  admin) var=ADMIN_IMAGE ;;
  *) echo "usage: $0 backend|admin <image>" >&2; exit 2 ;;
esac

previous=$(grep -E "^$var=" .env | cut -d= -f2- || true)
docker pull "$image"
# New backend versions may run Flyway migrations, which a rollback cannot undo: take a backup first.
if [ "$service" = backend ] && docker compose -f compose.prod.yaml ps -q postgres | grep -q .; then
  ./backup.sh
fi
sed -i "s#^$var=.*#$var=$image#" .env
grep -q "^$var=" .env || echo "$var=$image" >> .env

# Starts anything that is not running yet (first deploy, reboot) and recreates only services whose image or
# settings changed, so deploying the dashboard does not restart the backend. Health is checked below.
if ! docker compose -f compose.prod.yaml up -d --remove-orphans; then
  # Typical on the very first deploy, when the other app's image is not published yet. Start what this
  # service needs; the next deploy of the other app completes the stack. A backend that never turns healthy
  # also lands here, and the check below rolls it back.
  docker compose -f compose.prod.yaml up -d --no-deps postgres redis || true
  docker compose -f compose.prod.yaml up -d --no-deps "$service" || true
fi
# The Caddyfile is bind-mounted as a single file: a new copy only takes effect when caddy is recreated.
if [ -f .caddyfile.sha ] && ! sha256sum -c --status .caddyfile.sha 2>/dev/null; then
  docker compose -f compose.prod.yaml up -d --no-deps --force-recreate caddy
fi
sha256sum Caddyfile > .caddyfile.sha

if [ "$service" = backend ]; then
  for _ in $(seq 1 100); do   # up to 5 minutes: Java starts slowly on a small VPS
    status=$(docker inspect -f '{{.State.Health.Status}}' "$(docker compose -f compose.prod.yaml ps -q backend)")
    [ "$status" = healthy ] && break
    sleep 3
  done
  if [ "$status" != healthy ]; then
    echo "backend did not become healthy ($status); rolling back to $previous" >&2
    docker compose -f compose.prod.yaml logs --tail 80 backend >&2 || true
    if [ -n "$previous" ]; then
      sed -i "s#^$var=.*#$var=$previous#" .env
      docker compose -f compose.prod.yaml up -d --no-deps backend
    fi
    exit 1
  fi
fi
docker image prune -f >/dev/null
echo "deployed $service $image"
