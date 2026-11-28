#!/usr/bin/env bash
# One-time preparation of the (already running, shared) Hostinger VPS for SafeGate. Run as root:
#
#   sudo bash setup-hostinger.sh --site safegate.in --user <HOSTINGER_USER> [--api api.safegate.in] [--admin admin.safegate.in]
#
# Until SafeGate has its own domain it runs on subdomains of mytripsafar.com:
#   sudo bash setup-hostinger.sh --user <HOSTINGER_USER> --site safegate.mytripsafar.com \\
#     --api safegate-api.mytripsafar.com --admin safegate-admin.mytripsafar.com
#
# www.<site> is only used when --site is a bare domain (example.in); for a subdomain site it is skipped.
#
# It is safe on a VPS that already hosts other stacks (TravelCRM): it does NOT touch the firewall, Docker,
# nginx or any other app. It only:
#   - checks docker / compose v2 / nginx / certbot exist and that ports 8090 and 5180 are free on loopback
#   - creates /opt/safegate-be (backend stack), /opt/safegate-admin (dashboard) and /etc/safegate
#   - writes both compose .env files and /etc/safegate/safegate.env with generated passwords and JWT secret
#   - adds a nightly database backup to the deploy user's crontab
# Running it again keeps existing env files (and therefore passwords) untouched.
set -euo pipefail

SITE="" API="" ADMIN="" DEPLOY_USER="" WWW=""
BE_DIR=/opt/safegate-be
ADMIN_DIR=/opt/safegate-admin
SECRETS_DIR=/etc/safegate
BE_PORT=8090
ADMIN_PORT=5180

usage() { sed -n '2,12p' "$0" >&2; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --site) SITE=$2; shift 2 ;;
    --api) API=$2; shift 2 ;;
    --admin) ADMIN=$2; shift 2 ;;
    --user) DEPLOY_USER=$2; shift 2 ;;
    --www) WWW=true; shift ;;
    --no-www) WWW=false; shift ;;
    *) usage ;;
  esac
done
[ -n "$SITE" ] && [ -n "$DEPLOY_USER" ] || usage
API=${API:-api.$SITE}
ADMIN=${ADMIN:-admin.$SITE}
# Bare domain (one dot, e.g. safegate.in) -> also serve www.<site>; subdomain site -> no www.
if [ -z "$WWW" ]; then [ "$(tr -cd . <<<"$SITE" | wc -c)" -le 1 ] && WWW=true || WWW=false; fi
[ "$(id -u)" = 0 ] || { echo "run as root (sudo)" >&2; exit 1; }
id "$DEPLOY_USER" >/dev/null 2>&1 || { echo "user $DEPLOY_USER does not exist" >&2; exit 1; }

echo "==> Checking what this VPS already has"
missing=()
command -v docker >/dev/null || missing+=(docker.io)
docker compose version >/dev/null 2>&1 || missing+=(docker-compose-plugin)
command -v nginx >/dev/null || missing+=(nginx)
command -v certbot >/dev/null || missing+=(certbot)
if [ ${#missing[@]} -gt 0 ]; then
  echo "Missing: ${missing[*]}  ->  sudo apt install -y ${missing[*]}  (see HOSTINGER_DEPLOYMENT.md section 4)" >&2
  exit 1
fi
id -nG "$DEPLOY_USER" | tr ' ' '\n' | grep -qx docker \
  || { echo "$DEPLOY_USER is not in the docker group: sudo usermod -aG docker $DEPLOY_USER (then log in again)" >&2; exit 1; }

for p in "$BE_PORT" "$ADMIN_PORT"; do
  if ss -ltnH "( sport = :$p )" | grep -q .; then
    if ! docker ps --format '{{.Names}} {{.Ports}}' | grep -E "^safegate" | grep -q ":$p->"; then
      echo "Port $p is already used by something else on this VPS. Pick another and change HOST_BIND_PORT." >&2
      ss -ltnp "( sport = :$p )" >&2 || true
      exit 1
    fi
  fi
done

echo "==> Folders"
install -d -o "$DEPLOY_USER" -g "$DEPLOY_USER" -m 750 "$BE_DIR" "$BE_DIR/backups" "$BE_DIR/secrets" "$ADMIN_DIR"
install -d -o root -g "$DEPLOY_USER" -m 750 "$SECRETS_DIR"
install -d -m 755 /var/www/html          # ACME webroot used by certbot (shared with the other sites)

gen() { openssl rand -hex "$1"; }

if [ ! -f "$BE_DIR/.env" ]; then
  echo "==> Writing $BE_DIR/.env"
  cat > "$BE_DIR/.env" <<EOF
# SafeGate backend compose settings. See deploy/hostinger.compose.env.example for what each line means.
SAFEGATE_IMAGE=
HOST_BIND_PORT=$BE_PORT
APP_ENV_FILE=$SECRETS_DIR/safegate.env
API_DOMAIN=$API
ADMIN_DOMAIN=$ADMIN
SITE_DOMAIN=$SITE
SITE_WWW=$WWW
POSTGRES_DB=safegate
POSTGRES_USER=safegate
POSTGRES_PASSWORD=$(gen 24)
REDIS_PASSWORD=$(gen 24)
BACKEND_MEM_LIMIT=1g
POSTGRES_MEM_LIMIT=512m
PRUNE_OLD_IMAGES=true
TZ=Asia/Kolkata
EOF
else
  echo "==> Keeping existing $BE_DIR/.env"
fi
chown "$DEPLOY_USER:$DEPLOY_USER" "$BE_DIR/.env" && chmod 600 "$BE_DIR/.env"

if [ ! -f "$SECRETS_DIR/safegate.env" ]; then
  echo "==> Writing $SECRETS_DIR/safegate.env"
  cat > "$SECRETS_DIR/safegate.env" <<EOF
# SafeGate backend secrets. See deploy/safegate.env.example.
JWT_SECRET=$(gen 48)
SMS_PROVIDER=twilio
SMS_ACCOUNT_ID=CHANGE_ME
SMS_API_KEY=CHANGE_ME
SMS_SENDER_ID=CHANGE_ME
PUSH_PROVIDER=log
FIREBASE_CREDENTIALS_PATH=/run/secrets/safegate/firebase-service-account.json
RATE_LIMIT_PER_MINUTE=240
SWAGGER_ENABLED=false
EOF
else
  echo "==> Keeping existing $SECRETS_DIR/safegate.env"
fi
chown "root:$DEPLOY_USER" "$SECRETS_DIR/safegate.env" && chmod 640 "$SECRETS_DIR/safegate.env"

if [ ! -f "$ADMIN_DIR/.env" ]; then
  echo "==> Writing $ADMIN_DIR/.env"
  cat > "$ADMIN_DIR/.env" <<EOF
# SafeGate dashboard compose settings. See safegatedashboard/deploy/hostinger.compose.env.example.
SAFEGATE_ADMIN_IMAGE=
HOST_BIND_PORT=$ADMIN_PORT
API_ORIGIN=https://$API
PRUNE_OLD_IMAGES=true
TZ=Asia/Kolkata
EOF
else
  echo "==> Keeping existing $ADMIN_DIR/.env"
fi
chown "$DEPLOY_USER:$DEPLOY_USER" "$ADMIN_DIR/.env" && chmod 600 "$ADMIN_DIR/.env"

echo "==> Nightly backup at 02:15 (crontab of $DEPLOY_USER)"
( crontab -u "$DEPLOY_USER" -l 2>/dev/null | grep -v "$BE_DIR/backup.sh" || true
  echo "15 2 * * * [ -x $BE_DIR/backup.sh ] && $BE_DIR/backup.sh >> $BE_DIR/backups/backup.log 2>&1" ) | crontab -u "$DEPLOY_USER" -

cat <<EOF

=====================================================================================
 SafeGate folders are ready. Remaining steps (deploy/README.md has the details):
=====================================================================================
 1. SMS keys:   sudo nano $SECRETS_DIR/safegate.env    (replace every CHANGE_ME; deploy refuses them)
 2. DNS (hPanel -> Domains -> DNS), A records -> this VPS:  $SITE, $API, $ADMIN$([ "$WWW" = true ] && echo ", www.$SITE")
 3. nginx + HTTPS:  sudo bash setup-nginx.sh            (after DNS resolves)
 4. GitHub (both repos): secrets/variables listed in deploy/README.md, then push to main.
 5. First admin:  $BE_DIR/create-super-admin.sh 98XXXXXXXX "Your Name"

 Registry row for HOSTINGER_DEPLOYMENT.md section 2:
   SafeGate backend   mygateappbackend   main  safegate-backend  $BE_DIR     safegate        $BE_PORT  $API
   SafeGate dashboard safegatedashboard  main  safegate-admin    $ADMIN_DIR  safegate-admin  $ADMIN_PORT  $SITE, $ADMIN
EOF
