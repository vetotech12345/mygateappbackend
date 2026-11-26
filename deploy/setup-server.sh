#!/usr/bin/env bash
# One-time setup of a fresh Hostinger KVM VPS (Ubuntu 22.04/24.04) for SafeGate. Run as root:
#
#   curl -fsSL https://raw.githubusercontent.com/vetotech12345/mygateappbackend/main/deploy/setup-server.sh \
#     | bash -s -- <your-domain> <your-email>
#
# It installs Docker and a firewall, creates the "deploy" user that GitHub Actions logs in as, writes
# /opt/safegate/.env with generated passwords, and prints the values to paste into GitHub. Safe to run again:
# it keeps an existing .env and SSH key.
set -euo pipefail

domain=${1:?usage: setup-server.sh <domain> <email>   e.g. setup-server.sh safegate.in me@example.com}
email=${2:?usage: setup-server.sh <domain> <email>}
[ "$(id -u)" = 0 ] || { echo "run as root (sudo -i)" >&2; exit 1; }
dir=/opt/safegate
raw=https://raw.githubusercontent.com/vetotech12345/mygateappbackend/main/deploy

echo "==> Packages: Docker, firewall"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
if ! command -v docker >/dev/null; then
  curl -fsSL https://get.docker.com | sh
fi
apt-get install -y -q ufw cron openssl curl
systemctl enable --now docker cron

echo "==> Firewall: only SSH, HTTP, HTTPS"
ufw allow OpenSSH >/dev/null
ufw allow 80/tcp >/dev/null
ufw allow 443/tcp >/dev/null
ufw allow 443/udp >/dev/null
ufw --force enable >/dev/null

echo "==> Swap (helps 1-4 GB plans survive Java start-up)"
if ! swapon --show | grep -q .; then
  fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile >/dev/null && swapon /swapfile
  echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

echo "==> deploy user and $dir"
id deploy >/dev/null 2>&1 || adduser --disabled-password --gecos "" deploy >/dev/null
usermod -aG docker deploy
install -d -o deploy -g deploy "$dir" "$dir/secrets" "$dir/backups"

# The rest of the deploy files arrive with every backend deploy; fetch them now so the first start works.
for f in compose.prod.yaml Caddyfile deploy.sh backup.sh create-super-admin.sh .env.prod.example; do
  curl -fsSL "$raw/$f" -o "$dir/$f"
done
chmod +x "$dir"/*.sh

if [ ! -f "$dir/.env" ]; then
  echo "==> Writing $dir/.env with generated passwords"
  cp "$dir/.env.prod.example" "$dir/.env"
  sed -i \
    -e "s|^SITE_DOMAIN=.*|SITE_DOMAIN=$domain|" \
    -e "s|^API_DOMAIN=.*|API_DOMAIN=api.$domain|" \
    -e "s|^ADMIN_DOMAIN=.*|ADMIN_DOMAIN=admin.$domain|" \
    -e "s|^ACME_EMAIL=.*|ACME_EMAIL=$email|" \
    -e "s|^POSTGRES_PASSWORD=.*|POSTGRES_PASSWORD=$(openssl rand -hex 24)|" \
    -e "s|^REDIS_PASSWORD=.*|REDIS_PASSWORD=$(openssl rand -hex 24)|" \
    -e "s|^JWT_SECRET=.*|JWT_SECRET=$(openssl rand -hex 48)|" \
    "$dir/.env"
fi
chown -R deploy:deploy "$dir"
chmod 600 "$dir/.env"

echo "==> SSH key for GitHub Actions"
ssh_dir=/home/deploy/.ssh
install -d -m 700 -o deploy -g deploy "$ssh_dir"
if [ ! -f "$ssh_dir/github_actions" ]; then
  sudo -u deploy ssh-keygen -q -t ed25519 -N "" -C "github-actions-deploy" -f "$ssh_dir/github_actions"
  cat "$ssh_dir/github_actions.pub" >> "$ssh_dir/authorized_keys"
  chown deploy:deploy "$ssh_dir/authorized_keys" && chmod 600 "$ssh_dir/authorized_keys"
fi

echo "==> Nightly backup at 02:15"
( crontab -u deploy -l 2>/dev/null | grep -v backup.sh || true
  echo "15 2 * * * $dir/backup.sh >> $dir/backups/backup.log 2>&1" ) | crontab -u deploy -

ip=$(curl -fsS4 https://api.ipify.org || hostname -I | awk '{print $1}')
cat <<EOF

=====================================================================================
 Server ready. Do these three things, then push to main (or re-run the workflows).
=====================================================================================

1) DNS (Hostinger hPanel -> Domains -> DNS): A records pointing at $ip
     @      -> $ip
     www    -> $ip
     api    -> $ip
     admin  -> $ip

2) SMS for OTP login: edit $dir/.env and fill SMS_ACCOUNT_ID, SMS_API_KEY, SMS_SENDER_ID
   (Twilio). The backend refuses to start in production without a real SMS provider.
     nano $dir/.env

3) GitHub -> each repo (mygateappbackend AND safegatedashboard)
   -> Settings -> Secrets and variables -> Actions

   Secrets:
     DEPLOY_HOST          $ip
     DEPLOY_USER          deploy
     DEPLOY_KNOWN_HOSTS   (the lines below)
$(ssh-keyscan -t ed25519,rsa localhost 2>/dev/null | sed "s/^localhost/$ip/" | sed 's/^/       /')
     DEPLOY_SSH_KEY       (the whole private key below, including the BEGIN/END lines)
$(sed 's/^/       /' "$ssh_dir/github_actions")

   Variables:
     DEPLOY_ENABLED       true
     API_BASE_URL         https://api.$domain/api/v1     (safegatedashboard only)

After the first deploy, create the first admin:
     sudo -u deploy $dir/create-super-admin.sh 98XXXXXXXX "Your Name"
Then open https://admin.$domain and sign in with that mobile number.
EOF
