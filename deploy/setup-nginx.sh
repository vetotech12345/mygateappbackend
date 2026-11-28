#!/usr/bin/env bash
# SafeGate nginx vhosts + Let's Encrypt certificates on the shared VPS. Needs root. The pipeline runs it on every
# backend deploy (through bootstrap-hostinger.sh, when the SSH user is root or has passwordless sudo); by hand:
#
#   sudo bash /opt/safegate-be/setup-nginx.sh [--email you@example.com]
#
# Domains and ports come from /opt/safegate-be/.env and /opt/safegate-admin/.env (written by the pipeline).
# Idempotent: when the certificates already cover the domains and the installed vhosts match, it changes nothing
# and does not reload nginx. Otherwise (HOSTINGER_DEPLOYMENT.md section 8): port-80 vhost -> certbot webroot ->
# full vhost with 443. Every change is checked with "nginx -t" first; on failure our file is restored or removed
# and nginx is not reloaded, so the other sites on this nginx (TravelCRM) are never taken down.
set -euo pipefail
cd "$(dirname "$0")"

EMAIL=${ACME_EMAIL:-}
[ "${1:-}" = "--email" ] && EMAIL=${2:-}
[ "$(id -u)" = 0 ] || { echo "run as root (sudo)" >&2; exit 1; }

BE_ENV=/opt/safegate-be/.env
ADMIN_ENV=/opt/safegate-admin/.env
val() { grep -E "^$2=" "$1" 2>/dev/null | tail -1 | cut -d= -f2- || true; }
API=$(val "$BE_ENV" API_DOMAIN); ADMIN=$(val "$BE_ENV" ADMIN_DOMAIN); SITE=$(val "$BE_ENV" SITE_DOMAIN)
API_PORT=$(val "$BE_ENV" HOST_BIND_PORT); WEB_PORT=$(val "$ADMIN_ENV" HOST_BIND_PORT)
SITE_WWW=$(val "$BE_ENV" SITE_WWW); SITE_WWW=${SITE_WWW:-true}   # false for a subdomain site
if [ "$SITE_WWW" = true ]; then WWW_NAME="www.$SITE"; else WWW_NAME=""; fi
for v in API ADMIN SITE API_PORT WEB_PORT; do
  [ -n "${!v}" ] || { echo "$v is empty in $BE_ENV / $ADMIN_ENV - run a backend deploy first" >&2; exit 1; }
done

AVAIL=/etc/nginx/sites-available
ENABLED=/etc/nginx/sites-enabled

render() {   # template -> stdout
  awk -v www="$SITE_WWW" '/^# BEGIN www/{skip=(www!="true")} !skip{print} /^# END www/{skip=0}' "$1" \
    | sed -e "s/__WWW_NAME__/$WWW_NAME/g" -e "s/__API_DOMAIN__/$API/g" -e "s/__ADMIN_DOMAIN__/$ADMIN/g" \
          -e "s/__SITE_DOMAIN__/$SITE/g" -e "s/__API_PORT__/$API_PORT/g" -e "s/__WEB_PORT__/$WEB_PORT/g"
}

http_only() {   # template -> stdout: just the first (port 80) server block
  render "$1" | awk '/^server \{/{n++} n==1'
}

# True when the certificate exists AND already covers every given name (a domain change needs a new one).
have_cert() {
  local pem="/etc/letsencrypt/live/$1/fullchain.pem" sans d; shift
  [ -f "$pem" ] || return 1
  sans=$(openssl x509 -in "$pem" -noout -ext subjectAltName 2>/dev/null | tr ',' '\n' | sed -n 's/.*DNS://p')
  for d in "$@"; do grep -qx "$d" <<<"$sans" || return 1; done
}

installed_matches() {   # name rendered-file
  [ -f "$AVAIL/$1" ] && [ -L "$ENABLED/$1" ] && cmp -s "$2" "$AVAIL/$1"
}

install_site() {   # name content-file
  local name=$1 file=$2 backup=""
  [ -f "$AVAIL/$name" ] && { backup=$(mktemp); cp "$AVAIL/$name" "$backup"; }
  cp "$file" "$AVAIL/$name"
  ln -sf "$AVAIL/$name" "$ENABLED/$name"
  if ! nginx -t 2>/tmp/safegate-nginx-test.log; then
    cat /tmp/safegate-nginx-test.log >&2
    if [ -n "$backup" ]; then cp "$backup" "$AVAIL/$name"; else rm -f "$ENABLED/$name" "$AVAIL/$name"; fi
    echo "nginx -t failed for $name; restored the previous state, nothing reloaded." >&2
    exit 1
  fi
  systemctl reload nginx
  echo "   installed $name"
}

tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
render nginx/safegate-api.conf > "$tmp/api.full"
render nginx/safegate-web.conf > "$tmp/web.full"

api_cert_ok=false; web_cert_ok=false
have_cert safegate-api "$API" && api_cert_ok=true
# shellcheck disable=SC2086  # WWW_NAME is empty or one word
have_cert safegate-web "$SITE" $WWW_NAME "$ADMIN" && web_cert_ok=true

if $api_cert_ok && $web_cert_ok && installed_matches safegate-api "$tmp/api.full" && installed_matches safegate-web "$tmp/web.full"; then
  echo "nginx: SafeGate vhosts and certificates are up to date"
  exit 0
fi

if ! { $api_cert_ok && $web_cert_ok; }; then
  my_ip=$(curl -fsS4 -m 5 https://api.ipify.org || hostname -I | awk '{print $1}')
  echo "==> DNS check (this VPS: $my_ip)"
  dns_ok=true
  for d in "$API" "$ADMIN" "$SITE" $WWW_NAME; do
    got=$(getent ahostsv4 "$d" | awk 'NR==1{print $1}')
    if [ "$got" = "$my_ip" ]; then echo "   ok  $d"; else echo "   NO  $d -> ${got:-nothing}"; dns_ok=false; fi
  done
  $dns_ok || { echo "Add the A records in hPanel (-> $my_ip), wait for DNS, then deploy again." >&2; exit 1; }

  mkdir -p /var/www/html
  echo "==> Port-80 vhosts for the ACME challenge"
  $api_cert_ok || { http_only nginx/safegate-api.conf > "$tmp/api"; install_site safegate-api "$tmp/api"; }
  $web_cert_ok || { http_only nginx/safegate-web.conf > "$tmp/web"; install_site safegate-web "$tmp/web"; }

  echo "==> Certificates"
  acct=(--agree-tos --non-interactive)
  if [ -n "$EMAIL" ]; then acct+=(-m "$EMAIL"); else acct+=(--register-unsafely-without-email); fi
  # --cert-name fixes the folder name, so the apex/www ordering cannot break the paths in the vhosts.
  $api_cert_ok || certbot certonly --webroot -w /var/www/html --cert-name safegate-api -d "$API" \
    --deploy-hook "systemctl reload nginx" "${acct[@]}"
  if ! $web_cert_ok; then
    web_names=(-d "$SITE"); [ -n "$WWW_NAME" ] && web_names+=(-d "$WWW_NAME"); web_names+=(-d "$ADMIN")
    certbot certonly --webroot -w /var/www/html --cert-name safegate-web "${web_names[@]}" \
      --deploy-hook "systemctl reload nginx" "${acct[@]}"
  fi
fi

echo "==> HTTPS vhosts"
installed_matches safegate-api "$tmp/api.full" || install_site safegate-api "$tmp/api.full"
installed_matches safegate-web "$tmp/web.full" || install_site safegate-web "$tmp/web.full"
