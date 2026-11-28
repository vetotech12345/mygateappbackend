#!/usr/bin/env bash
# Install the SafeGate nginx vhosts on the shared VPS and get Let's Encrypt certificates. Run as root, after the
# DNS A records point at this server:
#
#   sudo bash setup-nginx.sh [--email you@example.com]
#
# Domains and ports are read from /opt/safegate-be/.env and /opt/safegate-admin/.env (setup-hostinger.sh).
# Order (HOSTINGER_DEPLOYMENT.md section 8): port-80-only vhosts -> certbot webroot -> full vhosts with 443.
# Every change is checked with "nginx -t" first; if the check fails our file is removed again, so the other
# sites on this nginx (TravelCRM) are never taken down. Safe to run again (for example after changing a domain).
set -euo pipefail
cd "$(dirname "$0")"

EMAIL=""
[ "${1:-}" = "--email" ] && EMAIL=${2:-}
[ "$(id -u)" = 0 ] || { echo "run as root (sudo)" >&2; exit 1; }

BE_ENV=/opt/safegate-be/.env
ADMIN_ENV=/opt/safegate-admin/.env
val() { grep -E "^$2=" "$1" | tail -1 | cut -d= -f2-; }
API=$(val "$BE_ENV" API_DOMAIN); ADMIN=$(val "$BE_ENV" ADMIN_DOMAIN); SITE=$(val "$BE_ENV" SITE_DOMAIN)
API_PORT=$(val "$BE_ENV" HOST_BIND_PORT); WEB_PORT=$(val "$ADMIN_ENV" HOST_BIND_PORT)
SITE_WWW=$(val "$BE_ENV" SITE_WWW || true); SITE_WWW=${SITE_WWW:-true}   # false for a subdomain site
if [ "$SITE_WWW" = true ]; then WWW_NAME="www.$SITE"; else WWW_NAME=""; fi
for v in API ADMIN SITE API_PORT WEB_PORT; do
  [ -n "${!v}" ] || { echo "$v is empty - run setup-hostinger.sh first" >&2; exit 1; }
done

AVAIL=/etc/nginx/sites-available
ENABLED=/etc/nginx/sites-enabled
my_ip=$(curl -fsS4 -m 5 https://api.ipify.org || hostname -I | awk '{print $1}')

echo "==> DNS check (this VPS: $my_ip)"
dns_ok=true
for d in "$API" "$ADMIN" "$SITE" $WWW_NAME; do
  got=$(getent ahostsv4 "$d" | awk 'NR==1{print $1}')
  if [ "$got" = "$my_ip" ]; then echo "   ok  $d"; else echo "   NO  $d -> ${got:-nothing}"; dns_ok=false; fi
done
$dns_ok || { echo "Fix the A records in hPanel and wait for DNS, then run this again." >&2; exit 1; }

render() {   # template -> stdout
  awk -v www="$SITE_WWW" '/^# BEGIN www/{skip=(www!="true")} !skip{print} /^# END www/{skip=0}' "$1" \
    | sed -e "s/__WWW_NAME__/$WWW_NAME/g" -e "s/__API_DOMAIN__/$API/g" -e "s/__ADMIN_DOMAIN__/$ADMIN/g" \
          -e "s/__SITE_DOMAIN__/$SITE/g" -e "s/__API_PORT__/$API_PORT/g" -e "s/__WEB_PORT__/$WEB_PORT/g"
}

http_only() {   # template -> stdout: just the first (port 80) server block
  render "$1" | awk '/^server \{/{n++} n==1'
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
}

# True when the certificate exists AND already covers every given name (a domain change needs a new one).
have_cert() {
  local pem="/etc/letsencrypt/live/$1/fullchain.pem" sans d; shift
  [ -f "$pem" ] || return 1
  sans=$(openssl x509 -in "$pem" -noout -ext subjectAltName 2>/dev/null | tr ',' '\n' | sed -n 's/.*DNS://p')
  for d in "$@"; do grep -qx "$d" <<<"$sans" || return 1; done
}

tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
mkdir -p /var/www/html

echo "==> Step 1: port-80 vhosts (ACME challenge + redirect)"
if ! have_cert safegate-api "$API"; then http_only nginx/safegate-api.conf > "$tmp/api"; install_site safegate-api "$tmp/api"; fi
if ! have_cert safegate-web "$SITE" $WWW_NAME "$ADMIN"; then http_only nginx/safegate-web.conf > "$tmp/web"; install_site safegate-web "$tmp/web"; fi

echo "==> Step 2: certificates"
acct=(--agree-tos --non-interactive)
if [ -n "$EMAIL" ]; then acct+=(-m "$EMAIL"); else acct+=(--register-unsafely-without-email); fi
# --cert-name fixes the folder name, so the apex/www ordering cannot break the paths in the vhosts.
certbot certonly --webroot -w /var/www/html --cert-name safegate-api -d "$API" \
  --deploy-hook "systemctl reload nginx" --keep-until-expiring "${acct[@]}"
web_names=(-d "$SITE"); [ -n "$WWW_NAME" ] && web_names+=(-d "$WWW_NAME"); web_names+=(-d "$ADMIN")
certbot certonly --webroot -w /var/www/html --cert-name safegate-web "${web_names[@]}" \
  --deploy-hook "systemctl reload nginx" --keep-until-expiring --expand "${acct[@]}"

echo "==> Step 3: full vhosts with HTTPS"
render nginx/safegate-api.conf > "$tmp/api"; install_site safegate-api "$tmp/api"
render nginx/safegate-web.conf > "$tmp/web"; install_site safegate-web "$tmp/web"

echo "==> Check"
certbot renew --dry-run --cert-name safegate-api >/dev/null && echo "   renewal dry-run ok"
for u in "https://$API/actuator/health" "https://$SITE/" "https://$ADMIN/"; do
  code=$(curl -s -o /dev/null -m 10 -w '%{http_code}' "$u" || true)
  echo "   $code  $u   (502 is expected until the first deploy has started the containers)"
done
