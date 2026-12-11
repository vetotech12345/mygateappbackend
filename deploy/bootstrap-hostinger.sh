#!/usr/bin/env bash
# Prepares and syncs the SafeGate folders on the shared Hostinger VPS. The backend pipeline runs it on EVERY deploy,
# as the SSH user, from /opt/safegate-be, with settings on stdin (KEY=value lines, from GitHub secrets/variables):
#
#   API_DOMAIN ADMIN_DOMAIN SITE_DOMAIN ACME_EMAIL SMS_PROVIDER SMS_ACCOUNT_ID SMS_API_KEY SMS_SENDER_ID
#   SMS_TEMPLATE_ID SMS_ROUTE
#   FIREBASE_JSON_B64 OTP_TEST_NUMBERS OTP_TEST_CODE OTP_BYPASS_ENABLED OTP_BYPASS_CODE
#   PAYMENT_PROVIDER RAZORPAY_KEY_ID RAZORPAY_KEY_SECRET RAZORPAY_WEBHOOK_SECRET PAYMENTS_LIVE_CONFIRMED
#
# First run: writes /opt/safegate-be/.env with generated Postgres/Redis passwords, app.env with a generated JWT
# secret, /opt/safegate-admin/.env, and the nightly backup cron. Generated secrets never leave the server and are
# never regenerated. Every run: domains, SMS keys and Firebase credentials are updated from the pipeline, so
# changing them in GitHub and re-running the workflow is all it takes. Then nginx + HTTPS (setup-nginx.sh) when the
# SSH user is root or has passwordless sudo; otherwise it prints the one command to run by hand.
# It never touches the firewall, Docker, or any other stack on this VPS.
set -euo pipefail
cd "$(dirname "$0")"
BE_DIR=$(pwd)
ADMIN_DIR=${ADMIN_DIR:-/opt/safegate-admin}
BE_PORT=8090
ADMIN_PORT=5180
umask 077

log() { printf '[bootstrap] %s\n' "$*"; }
warn() { printf '::warning::%s\n' "$*"; }
die() { printf '::error::%s\n' "$*" >&2; exit 1; }

# ---- settings from the pipeline (stdin) ----
declare -A IN=()
while IFS= read -r line || [ -n "$line" ]; do
  [[ "$line" =~ ^(API_DOMAIN|ADMIN_DOMAIN|SITE_DOMAIN|ACME_EMAIL|SMS_PROVIDER|SMS_ACCOUNT_ID|SMS_API_KEY|SMS_SENDER_ID|SMS_TEMPLATE_ID|SMS_ROUTE|FIREBASE_JSON_B64|OTP_TEST_NUMBERS|OTP_TEST_CODE|OTP_BYPASS_ENABLED|OTP_BYPASS_CODE|PAYMENT_PROVIDER|RAZORPAY_KEY_ID|RAZORPAY_KEY_SECRET|RAZORPAY_WEBHOOK_SECRET|PAYMENTS_LIVE_CONFIRMED)=(.*)$ ]] \
    && IN[${BASH_REMATCH[1]}]=${BASH_REMATCH[2]}
done
for k in API_DOMAIN ADMIN_DOMAIN SITE_DOMAIN; do
  [[ "${IN[$k]:-}" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]] \
    || die "$k '${IN[$k]:-}' is not a valid lower-case host name"
done
for k in SMS_ACCOUNT_ID SMS_API_KEY SMS_SENDER_ID SMS_TEMPLATE_ID SMS_ROUTE SMS_PROVIDER ACME_EMAIL; do
  [[ "${IN[$k]:-}" =~ ^[A-Za-z0-9@.+_:-]*$ ]] || die "$k contains characters that are not allowed"
done
[[ "${IN[OTP_TEST_NUMBERS]:-}" =~ ^[0-9+,\ -]*$ ]] || die "SAFEGATE_OTP_TEST_NUMBERS may only contain digits, +, commas, spaces and dashes"
[[ "${IN[OTP_TEST_CODE]:-}" =~ ^[0-9]*$ ]] || die "SAFEGATE_OTP_TEST_CODE must be digits only"
IN[OTP_BYPASS_ENABLED]=$(tr '[:upper:]' '[:lower:]' <<<"${IN[OTP_BYPASS_ENABLED]:-false}")
[[ "${IN[OTP_BYPASS_ENABLED]}" =~ ^(true|false|)$ ]] || die "SAFEGATE_OTP_BYPASS_ENABLED must be true or false"
[[ "${IN[OTP_BYPASS_CODE]:-}" =~ ^[0-9]*$ ]] || die "SAFEGATE_OTP_BYPASS_CODE must be digits only"
if [ "${IN[OTP_BYPASS_ENABLED]}" = true ] && ! [[ "${IN[OTP_BYPASS_CODE]:-}" =~ ^[0-9]{6}$ ]]; then
  die "SAFEGATE_OTP_BYPASS_ENABLED=true needs the secret SAFEGATE_OTP_BYPASS_CODE (6 digits)"
fi
IN[PAYMENT_PROVIDER]=$(tr '[:upper:]' '[:lower:]' <<<"${IN[PAYMENT_PROVIDER]:-none}")
[[ "${IN[PAYMENT_PROVIDER]}" =~ ^(none|razorpay|)$ ]] || die "SAFEGATE_PAYMENT_PROVIDER must be none or razorpay"
IN[PAYMENTS_LIVE_CONFIRMED]=$(tr '[:upper:]' '[:lower:]' <<<"${IN[PAYMENTS_LIVE_CONFIRMED]:-false}")
[[ "${IN[PAYMENTS_LIVE_CONFIRMED]}" =~ ^(true|false|)$ ]] || die "SAFEGATE_PAYMENTS_LIVE_CONFIRMED must be true or false"
[[ "${IN[RAZORPAY_KEY_ID]:-}" =~ ^(rzp_(test|live)_[A-Za-z0-9]+)?$ ]] || die "SAFEGATE_RAZORPAY_KEY_ID must look like rzp_test_... or rzp_live_..."
for k in RAZORPAY_KEY_SECRET RAZORPAY_WEBHOOK_SECRET; do
  [[ "${IN[$k]:-}" =~ ^[A-Za-z0-9@.+_:-]*$ ]] || die "SAFEGATE_$k contains characters that are not allowed (use letters, digits and @ . + _ : -)"
done
if [ "${IN[PAYMENT_PROVIDER]}" = razorpay ]; then
  for k in RAZORPAY_KEY_ID RAZORPAY_KEY_SECRET RAZORPAY_WEBHOOK_SECRET; do
    [ -n "${IN[$k]:-}" ] || die "SAFEGATE_PAYMENT_PROVIDER=razorpay needs the secret SAFEGATE_$k"
  done
  if [[ "${IN[RAZORPAY_KEY_ID]}" == rzp_live_* ]] && [ "${IN[PAYMENTS_LIVE_CONFIRMED]}" != true ]; then
    die "Live Razorpay keys need the variable SAFEGATE_PAYMENTS_LIVE_CONFIRMED=true (confirm merchant onboarding and settlement to societies first)"
  fi
fi
SITE=${IN[SITE_DOMAIN]}
# Bare domain (one dot, e.g. safegate.in) -> also serve www.<site>; a subdomain site -> no www.
if [ "$(tr -cd . <<<"$SITE" | wc -c)" -le 1 ]; then WWW=true; else WWW=false; fi

set_kv() {   # file key value: replace the line or append it
  if grep -qE "^$2=" "$1"; then
    local tmp; tmp=$(mktemp); awk -v k="$2" -v v="$3" 'index($0, k"=")==1 {print k"="v; next} {print}' "$1" > "$tmp"
    cat "$tmp" > "$1"; rm -f "$tmp"
  else
    printf '%s=%s\n' "$2" "$3" >> "$1"
  fi
}
gen() { openssl rand -hex "$1"; }

[ -w "$BE_DIR" ] && [ -w "$ADMIN_DIR" ] || die "$BE_DIR and $ADMIN_DIR must exist and be writable by $(id -un)"
docker compose version >/dev/null 2>&1 || die "Docker Compose v2 is missing on the VPS (HOSTINGER_DEPLOYMENT.md section 4)"
mkdir -p "$BE_DIR/backups"
install -d -m 711 "$BE_DIR/secrets"   # mounted read-only into the app container, which runs as another uid

# ---- backend compose .env ----
if [ ! -f .env ]; then
  for p in "$BE_PORT" "$ADMIN_PORT"; do
    ss -ltnH "( sport = :$p )" | grep -q . && die "Port $p is already in use on this VPS; pick another HOST_BIND_PORT"
  done
  log "first run: writing $BE_DIR/.env with generated passwords"
  cat > .env <<EOF
# SafeGate backend compose settings, managed by bootstrap-hostinger.sh (see hostinger.compose.env.example).
# Passwords were generated on this server; domains are synced from GitHub on every deploy.
SAFEGATE_IMAGE=
HOST_BIND_PORT=$BE_PORT
APP_ENV_FILE=./app.env
POSTGRES_DB=safegate
POSTGRES_USER=safegate
POSTGRES_PASSWORD=$(gen 24)
REDIS_PASSWORD=$(gen 24)
BACKEND_MEM_LIMIT=1g
POSTGRES_MEM_LIMIT=512m
PRUNE_OLD_IMAGES=true
TZ=Asia/Kolkata
EOF
fi
set_kv .env API_DOMAIN "${IN[API_DOMAIN]}"
set_kv .env ADMIN_DOMAIN "${IN[ADMIN_DOMAIN]}"
set_kv .env SITE_DOMAIN "$SITE"
set_kv .env SITE_WWW "$WWW"
chmod 600 .env

# ---- backend app secrets ----
if [ ! -f app.env ]; then
  log "first run: writing $BE_DIR/app.env with a generated JWT secret"
  cat > app.env <<EOF
# SafeGate backend secrets, managed by bootstrap-hostinger.sh (see app.env.example).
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
fi
for k in SMS_PROVIDER SMS_ACCOUNT_ID SMS_API_KEY SMS_SENDER_ID SMS_TEMPLATE_ID SMS_ROUTE; do
  [ -n "${IN[$k]:-}" ] && set_kv app.env "$k" "${IN[$k]}"
done
# MSG91 and Fast2SMS do not use an account id: clear the first-run placeholder so the deploy accepts the file.
case "${IN[SMS_PROVIDER]:-}" in
  msg91|fast2sms) if grep -q '^SMS_ACCOUNT_ID=CHANGE_ME$' app.env; then set_kv app.env SMS_ACCOUNT_ID ""; fi ;;
esac
if [ -n "${IN[FIREBASE_JSON_B64]:-}" ]; then
  base64 -d <<<"${IN[FIREBASE_JSON_B64]}" > secrets/firebase-service-account.json.new \
    || die "SAFEGATE_FIREBASE_JSON_B64 is not valid base64"
  python3 -c 'import json,sys; json.load(open(sys.argv[1]))' secrets/firebase-service-account.json.new 2>/dev/null \
    || die "SAFEGATE_FIREBASE_JSON_B64 does not decode to JSON"
  chmod 644 secrets/firebase-service-account.json.new        # readable by the container user; dir is 711
  mv secrets/firebase-service-account.json.new secrets/firebase-service-account.json
  set_kv app.env PUSH_PROVIDER firebase
fi
# Demo/review numbers with a fixed OTP: always synced, so deleting the GitHub secrets switches them off.
set_kv app.env OTP_TEST_NUMBERS "$(tr -d ' ' <<<"${IN[OTP_TEST_NUMBERS]:-}")"
set_kv app.env OTP_TEST_CODE "${IN[OTP_TEST_CODE]:-}"
[ -n "${IN[OTP_TEST_NUMBERS]:-}" ] && warn "Fixed-OTP test numbers are ON (SAFEGATE_OTP_TEST_NUMBERS): anyone who knows one of them can sign in as it. Delete the secret once real SMS works."
# OTP bypass switch: always synced, so setting the variable to false (or deleting it) restores normal OTP.
set_kv app.env OTP_BYPASS_ENABLED "${IN[OTP_BYPASS_ENABLED]:-false}"
set_kv app.env OTP_BYPASS_CODE "${IN[OTP_BYPASS_CODE]:-}"
[ "${IN[OTP_BYPASS_ENABLED]:-false}" = true ] && warn "OTP BYPASS IS ON (SAFEGATE_OTP_BYPASS_ENABLED=true): no SMS is sent and anyone who knows SAFEGATE_OTP_BYPASS_CODE can sign in as ANY user. Set the variable to false to restore normal OTP."
# Online payments: always synced, so setting the variable back to none (or deleting it) switches them off.
set_kv app.env PAYMENT_PROVIDER "${IN[PAYMENT_PROVIDER]:-none}"
set_kv app.env RAZORPAY_KEY_ID "${IN[RAZORPAY_KEY_ID]:-}"
set_kv app.env RAZORPAY_KEY_SECRET "${IN[RAZORPAY_KEY_SECRET]:-}"
set_kv app.env RAZORPAY_WEBHOOK_SECRET "${IN[RAZORPAY_WEBHOOK_SECRET]:-}"
set_kv app.env PAYMENTS_LIVE_CONFIRMED "${IN[PAYMENTS_LIVE_CONFIRMED]:-false}"
if [ "${IN[PAYMENT_PROVIDER]}" = razorpay ] && [[ "${IN[RAZORPAY_KEY_ID]}" == rzp_test_* ]]; then
  warn "Online payments use Razorpay TEST keys: no real money moves."
fi
chmod 600 app.env
grep -q "CHANGE_ME" app.env && warn "SMS keys are not set: add SAFEGATE_SMS_API_KEY and SAFEGATE_SMS_SENDER_ID (plus SAFEGATE_SMS_ACCOUNT_ID for twilio, the variable SAFEGATE_SMS_TEMPLATE_ID for msg91/fast2sms) to the repository (the deploy refuses CHANGE_ME)"

# ---- dashboard compose .env ----
if [ ! -f "$ADMIN_DIR/.env" ]; then
  log "first run: writing $ADMIN_DIR/.env"
  cat > "$ADMIN_DIR/.env" <<EOF
# SafeGate dashboard compose settings, managed by the pipelines (see safegatedashboard/deploy/hostinger.compose.env.example).
SAFEGATE_ADMIN_IMAGE=
HOST_BIND_PORT=$ADMIN_PORT
PRUNE_OLD_IMAGES=true
TZ=Asia/Kolkata
EOF
fi
set_kv "$ADMIN_DIR/.env" API_ORIGIN "https://${IN[API_DOMAIN]}"
chmod 600 "$ADMIN_DIR/.env"

# ---- nightly backup ----
cron_line="15 2 * * * [ -x $BE_DIR/backup.sh ] && $BE_DIR/backup.sh >> $BE_DIR/backups/backup.log 2>&1"
if ! command -v crontab >/dev/null; then
  warn "crontab is not installed, so there is no nightly backup (sudo apt install cron). Deploys still back up first."
elif ! crontab -l 2>/dev/null | grep -qF "$BE_DIR/backup.sh"; then
  ( crontab -l 2>/dev/null || true; echo "$cron_line" ) | crontab - && log "nightly backup cron added (02:15)"
fi

# ---- nginx + HTTPS (root only) ----
if [ "$(id -u)" = 0 ]; then as_root=(); elif sudo -n true 2>/dev/null; then as_root=(sudo -n); else as_root=(none); fi
if [ "${as_root[0]:-}" = none ]; then
  warn "No root/passwordless sudo for $(id -un): nginx and HTTPS were not configured. Once (and after a domain change) run on the VPS: sudo ACME_EMAIL=${IN[ACME_EMAIL]:-you@example.com} bash $BE_DIR/setup-nginx.sh"
elif ! "${as_root[@]}" env ACME_EMAIL="${IN[ACME_EMAIL]:-}" bash "$BE_DIR/setup-nginx.sh"; then
  warn "nginx/HTTPS setup did not finish (often: DNS A records not live yet). The containers still deploy; the next deploy retries."
fi
log "done"
