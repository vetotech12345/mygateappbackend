# Deploying SafeGate to a single VPS

One Linux server runs everything with Docker Compose:

```
Internet ──443──▶ Caddy (auto HTTPS) ──▶ backend :8080 ──▶ PostgreSQL, Redis (internal network only)
                         └────────────▶ admin dashboard + landing page (nginx :8080)
```

| File | Purpose |
| --- | --- |
| `compose.prod.yaml` | The stack: caddy, backend, admin, postgres, redis |
| `Caddyfile` | HTTPS for `SITE_DOMAIN`, `API_DOMAIN` and `ADMIN_DOMAIN`, security headers, real client IP |
| `.env.prod.example` | Every setting and secret; copy to `/opt/safegate/.env` |
| `setup-server.sh` | One-time: prepare a fresh VPS (Docker, firewall, swap, deploy user, `.env`, CI SSH key) |
| `deploy.sh` | Pull an image version, back up, roll out, roll back if unhealthy (used by CI) |
| `backup.sh` | Nightly `pg_dump` + uploads archive, 14-day retention |
| `create-super-admin.sh` | One-time: create the first platform admin |

Images are built by GitHub Actions in each repo and published to GHCR:
`ghcr.io/vetotech12345/mygateappbackend` and `ghcr.io/vetotech12345/safegatedashboard`.

## Quick start on a Hostinger KVM VPS

After this, every push to `main` in `mygateappbackend` or `safegatedashboard` goes live by itself: CI runs the
tests, builds the image, copies this folder to the server and rolls out the new version (rolling back a backend
that does not become healthy).

1. hPanel → VPS → choose the **Ubuntu 24.04** template (plain, no panel). KVM 2 (8 GB) is comfortable; KVM 1 works
   for a pilot.
2. Open the browser terminal (or `ssh root@<server-ip>`) and run, with your domain and email:
   ```bash
   curl -fsSL https://raw.githubusercontent.com/vetotech12345/mygateappbackend/main/deploy/setup-server.sh \
     | bash -s -- yourdomain.com you@example.com
   ```
3. Do the three steps it prints: DNS A records (`@`, `www`, `api`, `admin`) in hPanel → Domains → DNS, the Twilio
   SMS keys in `/opt/safegate/.env`, and the GitHub secrets and variables in **both** repos.
4. GitHub → each repo → Actions → the latest run → **Re-run all jobs** (or push any commit).
5. Create the first admin: `sudo -u deploy /opt/safegate/create-super-admin.sh 98XXXXXXXX "Your Name"`, then sign
   in at `https://admin.yourdomain.com`.

The sections below explain the same setup step by step.

## 1. Server

- Ubuntu 24.04+, **2 vCPU / 4 GB RAM recommended** (2 GB works for one or two societies; lower `BACKEND_MEM_LIMIT` to `768m`).
- DNS: `A` records for `<your-domain>`, `www.<your-domain>`, `api.<your-domain>` and `admin.<your-domain>`
  pointing at the server.
- Firewall: allow only 22, 80, 443.

```bash
sudo apt update && sudo apt install -y docker.io docker-compose-v2 ufw
sudo ufw allow OpenSSH && sudo ufw allow 80 && sudo ufw allow 443 && sudo ufw allow 443/udp && sudo ufw enable
sudo adduser --disabled-password deploy && sudo usermod -aG docker deploy
sudo mkdir -p /opt/safegate/secrets && sudo chown -R deploy:deploy /opt/safegate
```

## 2. Files and secrets

Copy the contents of this `deploy/` folder to `/opt/safegate/`, then as `deploy`:

```bash
cd /opt/safegate
cp .env.prod.example .env && chmod 600 .env
# fill in domains, ACME_EMAIL, and generate secrets:
sed -i "s|^POSTGRES_PASSWORD=.*|POSTGRES_PASSWORD=$(openssl rand -hex 24)|" .env
sed -i "s|^REDIS_PASSWORD=.*|REDIS_PASSWORD=$(openssl rand -hex 24)|" .env
sed -i "s|^JWT_SECRET=.*|JWT_SECRET=$(openssl rand -base64 48)|" .env
chmod +x deploy.sh backup.sh
```

- **SMS (required)**: the prod profile refuses the mock provider. Fill `SMS_*` (Twilio today; an Indian DLT provider
  such as MSG91 needs a small `SmsSender` implementation).
- **Push**: `PUSH_PROVIDER=log` sends nothing. For real notifications put the Firebase service-account JSON at
  `secrets/firebase-service-account.json` and set `PUSH_PROVIDER=firebase`.
- GHCR packages may be private: the CI deploy logs the server in for each release. For a manual deploy run
  `docker login ghcr.io -u <github-user>` with a token that has `read:packages`.

## 3. First start

```bash
docker compose -f compose.prod.yaml up -d
docker compose -f compose.prod.yaml ps          # all healthy within ~2 minutes
curl -s https://api.<your-domain>/actuator/health
```

Flyway creates the schema on first start. There is **no demo data in production**. Create the first platform admin
once, then sign in to `https://admin.<your-domain>` with that mobile number (OTP by SMS) and create societies there:

```bash
./create-super-admin.sh 98XXXXXXXX "Your Name"
```

### Landing page

The landing page is part of the dashboard app (`safegatedashboard/src/features/landing`). Signed-out visitors see it
at `https://<your-domain>/` and at `https://admin.<your-domain>/`; "Sign in" opens the dashboard login, and signed-in
admins go straight to their dashboard. It ships with every dashboard deploy. Before going live, edit
`LandingPage.tsx`: the prices, `CONTACT_EMAIL` (a placeholder) and the FAQ promises. The demo form does not send
anything yet; it shows the details for the visitor to email.

## 4. Backups

```bash
crontab -e
15 2 * * * /opt/safegate/backup.sh >> /opt/safegate/backups/backup.log 2>&1
```

Copy `/opt/safegate/backups` off the server (rclone to S3/B2/Google Drive). Restore steps are at the bottom of
`backup.sh`. `deploy.sh` also takes a backup before every backend rollout, because a rollback cannot undo a migration —
keep migrations backward compatible (add columns, don't rename/drop in the same release).

## 5. Continuous deployment (GitHub Actions)

Each repo has `.github/workflows/ci.yml`. Pull requests run the checks only; pushes to `main` also build and push
an image, and deploy when enabled.

| Repo | Settings → Secrets and variables → Actions |
| --- | --- |
| all three | Variable `DEPLOY_ENABLED=true` (backend, dashboard) to turn on deploys |
| backend, dashboard | Secrets `DEPLOY_HOST`, `DEPLOY_USER` (`deploy`), `DEPLOY_SSH_KEY` (private key whose public half is in `~deploy/.ssh/authorized_keys`), `DEPLOY_KNOWN_HOSTS` (output of `ssh-keyscan <host>`) |
| dashboard | Variable `API_BASE_URL=https://api.<your-domain>/api/v1` (baked into the bundle) |
| mobile | Variable `API_BASE_URL=https://api.<your-domain>`; secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, optional `GOOGLE_SERVICES_JSON` |

Create a GitHub **environment** named `production` with required reviewers if you want to approve each deploy.

The backend pipeline also starts the app with demo data and runs `scripts/security/tenant_attack.py`: a release is
blocked if any cross-society request succeeds.

Manual deploy or rollback to a specific version:

```bash
/opt/safegate/deploy.sh backend ghcr.io/vetotech12345/mygateappbackend:<commit-sha>
/opt/safegate/deploy.sh admin   ghcr.io/vetotech12345/safegatedashboard:<commit-sha>
```

## 6. Operating

```bash
docker compose -f compose.prod.yaml logs -f backend          # structured JSON logs
docker compose -f compose.prod.yaml exec postgres psql -U safegate safegate
docker compose -f compose.prod.yaml pull && docker compose -f compose.prod.yaml up -d   # update Caddy/Postgres/Redis images
```

Before going live, check: SMS sends a real OTP, push arrives on a real phone, HTTPS grades A on ssllabs.com,
a backup restores into a scratch database, and the Android `applicationId` is no longer `com.example.mygateapp`.
