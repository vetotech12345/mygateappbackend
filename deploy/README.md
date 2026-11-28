# SafeGate – Hostinger VPS deployment

SafeGate usi Hostinger VPS par chalta hai jahan TravelCRM chal raha hai, aur **same pipeline** follow karta hai
(`HOSTINGER_DEPLOYMENT.md`): `git push main` → GitHub Actions tests → Docker Hub image `:<git-sha>` → SSH → VPS par
`deploy-hostinger.sh` → healthy → done. Host ka nginx HTTPS sambhalta hai; containers sirf `127.0.0.1` par sunte hain.

**Abhi ke addresses** (SafeGate ka apna domain aane tak `mytripsafar.com` ke subdomains):

| Kaam | URL |
|---|---|
| API | `https://safegate-api.mytripsafar.com/api/v1` |
| Admin dashboard | `https://safegate-admin.mytripsafar.com` |
| Landing page | `https://safegate.mytripsafar.com` |

Apna domain lene ke baad §7 dekho.

```
Browser ──443──▶ host nginx (Let's Encrypt)
                   ├─ api.<domain>                 → 127.0.0.1:8090 → safegate app ─┬─ postgres (internal network)
                   └─ <domain>, www., admin.<domain> → 127.0.0.1:5180 → safegate-admin └─ redis    (internal network)
```

## 1. Registry (HOSTINGER_DEPLOYMENT.md §2 me ye rows add karo)

| Stack | Repo | Branch | Image name | Tag | VPS folder (`APP_DIR`) | Compose project | Host port | Domain |
|---|---|---|---|---|---|---|---|---|
| SafeGate backend | mygateappbackend | `main` | `safegate-backend` | `<sha>` + `latest` | `/opt/safegate-be` | `safegate` | `8090` | `safegate-api.mytripsafar.com` |
| SafeGate dashboard | safegatedashboard | `main` | `safegate-admin` | `<sha>` + `latest` | `/opt/safegate-admin` | `safegate-admin` | `5180` | `safegate.mytripsafar.com`, `safegate-admin.mytripsafar.com` |

Database: Postgres 17 + Redis 7 **SafeGate stack ke andar** (`internal` network, koi port bahar nahi, internet route bhi
nahi). TravelCRM ke Postgres se bilkul alag. Secrets: `/opt/safegate-be/.env` (compose) aur `/etc/safegate/safegate.env` (app).

> Sirf `main` deploy hota hai. `master` branch par push **deploy nahi** karta — kaam `main` me merge karo.

## 2. Files

| File (repo) | VPS par | Kaam |
|---|---|---|
| `deploy/docker-compose.hostinger.yml` | `/opt/safegate-be/` | app + postgres + redis, bounded logs, loopback port |
| `deploy/deploy-hostinger.sh` | `/opt/safegate-be/` | env validate → pull → **backup** → pin tag → up → health wait → **auto-rollback** |
| `deploy/backup.sh` | `/opt/safegate-be/` | Docker Postgres se `pg_dump` + uploads; nightly cron + har deploy se pehle |
| `deploy/create-super-admin.sh` | `/opt/safegate-be/` | pehla platform admin banata hai |
| `deploy/setup-hostinger.sh` | ek baar, root | folders, generated passwords, env files, cron |
| `deploy/setup-nginx.sh` + `deploy/nginx/*.conf` | ek baar, root | nginx vhosts + certbot (TravelCRM ko chhue bina) |
| `deploy/hostinger.compose.env.example`, `deploy/safegate.env.example` | – | har setting ka matlab |
| `safegatedashboard/deploy/*` | `/opt/safegate-admin/` | dashboard ka compose + deploy script |

CI har deploy me compose file aur scripts copy karta hai. **`.env` aur secrets kabhi copy nahi hote** — wo VPS par hi rehte hain.

## 3. Pehli baar setup (order follow karo)

VPS par Docker, compose v2, nginx, certbot aur deploy user (docker group me) pehle se hain (TravelCRM ke liye
HOSTINGER_DEPLOYMENT.md §4). SafeGate ke liye kuch naya install nahi hota; firewall bhi nahi badalta.

### 3.1 Folders aur secrets

Laptop se script VPS par bhejo aur chalao (`<user>` = `HOSTINGER_USER`):

```bash
scp mygateappbackend/deploy/setup-hostinger.sh <user>@<VPS_IP>:/tmp/
ssh <user>@<VPS_IP>
sudo bash /tmp/setup-hostinger.sh --user <user> \
  --site  safegate.mytripsafar.com \
  --api   safegate-api.mytripsafar.com \
  --admin safegate-admin.mytripsafar.com
```

Subdomain site ke liye `www.` apne aap band rehta hai (`SITE_WWW=false`). Apne bare domain par (`--site safegate.in`)
`www.safegate.in` → `safegate.in` redirect apne aap ban jaata hai.

Ye ports 8090/5180 free hain check karta hai, `/opt/safegate-be`, `/opt/safegate-admin`, `/etc/safegate` banata hai,
Postgres/Redis passwords aur JWT secret generate karta hai, aur nightly backup cron lagata hai. Dobara chalao to
purane passwords nahi badalte.

Phir SMS (OTP login) keys bharo — prod profile mock SMS nahi chalata, aur deploy `CHANGE_ME` dekh ke refuse karega:

```bash
sudo nano /etc/safegate/safegate.env      # SMS_ACCOUNT_ID, SMS_API_KEY, SMS_SENDER_ID (Twilio)
```

Push notifications: Firebase service-account JSON ko `/opt/safegate-be/secrets/firebase-service-account.json` me
rakho aur `PUSH_PROVIDER=firebase` karo. Tab tak `log` rehne do (app chalta hai, push nahi jaata).

### 3.2 DNS

hPanel → Domains → **mytripsafar.com** → DNS → 3 A records (TTL default), sab TravelCRM wale VPS ka IP:

| Type | Name | Points to |
|---|---|---|
| A | `safegate` | `<VPS_IP>` |
| A | `safegate-api` | `<VPS_IP>` |
| A | `safegate-admin` | `<VPS_IP>` |

Check: `dig +short safegate-api.mytripsafar.com` → VPS IP. TravelCRM ke maujooda records ko mat chhuna.

### 3.3 nginx + HTTPS

```bash
cd /opt/safegate-be    # setup-nginx.sh aur nginx/ pehli CI deploy ke saath aate hain; usse pehle repo se scp karo
sudo bash setup-nginx.sh --email you@example.com
```

Script: DNS check → pehle sirf port-80 vhost → `certbot --webroot` (`--cert-name safegate-api` / `safegate-web`,
`--deploy-hook "systemctl reload nginx"`) → phir 443 wale vhost. Har step par `nginx -t`; fail hua to apni file
hata deta hai aur reload nahi karta, isliye TravelCRM ki sites kabhi down nahi hoti.

**Security note:** API vhost `X-Forwarded-For` ko `$remote_addr` se **overwrite** karta hai (append nahi). Backend
pehli XFF value ko client IP maanta hai (OTP aur rate limits), isliye TravelCRM wala `$proxy_add_x_forwarded_for`
yahan copy mat karna — warna koi bhi header bhej ke OTP limit bypass kar lega.

### 3.4 GitHub (dono repos: mygateappbackend aur safegatedashboard)

**Settings → Secrets and variables → Actions.** TravelCRM wale hi Docker Hub account aur SSH key reuse kar sakte ho.

| Secret | Value |
|---|---|
| `DOCKERHUB_USERNAME`, `DOCKERHUB_TOKEN` | Docker Hub (token: Read & Write) |
| `HOSTINGER_HOST`, `HOSTINGER_USER` | VPS IP, SSH user (secret ya variable) |
| `HOSTINGER_SSH_KEY` | deploy private key |
| `HOSTINGER_KNOWN_HOSTS` | `ssh-keyscan -p 22 <VPS_IP>` ka output — **zaroori**, keyscan fallback nahi hai |
| `HOSTINGER_PORT` | optional, default 22 |

| Variable | Repo | Value |
|---|---|---|
| `DEPLOY_ENABLED` | dono | `true` (tab tak image/deploy jobs skip rehte hain) |
| `API_BASE_URL` | dashboard | `https://safegate-api.mytripsafar.com/api/v1` — build-time, bina iske build fail |
| `SAFEGATE_BE_APP_DIR` / `SAFEGATE_ADMIN_APP_DIR` | optional | default `/opt/safegate-be` / `/opt/safegate-admin` |

**Settings → Environments → `production`** banao; "Required reviewers" lagao to har prod deploy approval maangega.

Docker Hub par `safegate-backend` aur `safegate-admin` repos **private** rakho.

### 3.5 Pehla deploy

Pehle backend, phir dashboard: Actions → "Backend CI/CD" → Run workflow (branch `main`), phir "Dashboard CI/CD".
Phir pehla admin:

```bash
/opt/safegate-be/create-super-admin.sh 98XXXXXXXX "Your Name"
```

`https://safegate-admin.mytripsafar.com` kholo aur us number se OTP login karo.

## 4. Pipeline kya karta hai

**Backend** (`.github/workflows/ci.yml`): `test` (unit + Testcontainers integration) → `api-security` (cross-society
attack, 1 bhi leak = fail) → `image` (Docker Hub `:<sha>` + `:latest`) → `deploy`.
**Dashboard**: typecheck, lint, unit, build → Playwright → image (bundle me sahi API URL check) → deploy.
PR par sirf checks chalte hain. Main ka deploy beech me cancel nahi hota (concurrency).

`deploy-hostinger.sh` (VPS par):

1. `.env` / app env format check (`KEY=value`, no `export`), `CHANGE_ME` / `example.com` / chhote passwords → **refuse**.
2. `docker login` → `docker pull <image>:<sha>`.
3. **Backup** (`backup.sh`) — kyunki naya version Flyway migration chala sakta hai.
4. Tag `.env` me pin (`SAFEGATE_IMAGE=…:<sha>`) — reboot ke baad bhi wahi version.
5. `up -d --remove-orphans` → har 5 s health (backend 6 min tak, dashboard 2.5 min).
6. Healthy → dangling images prune (`-a` nahi, taaki TravelCRM ki rollback images bachi rahein).
   Unhealthy → last 120 log lines, **purane SHA par auto-rollback**, pipeline red.

## 5. Roz ke kaam

```bash
cd /opt/safegate-be
dc() { docker compose -p safegate --env-file .env -f docker-compose.hostinger.yml "$@"; }
dc ps
dc logs -f --tail=200 app
curl -fsS http://127.0.0.1:8090/actuator/health/readiness
curl -fsS http://127.0.0.1:5180/healthz

# Manual rollback / kisi bhi SHA par deploy
SAFEGATE_IMAGE=docker.io/<user>/safegate-backend:<purana-sha> ./deploy-hostinger.sh
cd /opt/safegate-admin && SAFEGATE_ADMIN_IMAGE=docker.io/<user>/safegate-admin:<purana-sha> ./deploy-hostinger.sh

# Backup / restore
./backup.sh            # backups/ me db-*.dump + uploads-*.tar.gz, 14 din
# restore ke steps backup.sh ke end me likhe hain
```

> Rollback me DB migrations **wapas nahi hoti**. Purana image naye schema par chalega ya nahi, pehle check karo;
> zaroorat ho to deploy se pehle wala dump restore karo. Backups ko VPS se bahar bhi copy karo (rclone/rsync).

## 6. Flutter app

Release build me API URL andar chala jaata hai: `--dart-define=API_BASE_URL=https://safegate-api.mytripsafar.com/api/v1`
(flutter repo ka CI variable `API_BASE_URL`). Testing ke liye theek hai, lekin **Play Store release se pehle apna
domain le lo**: baad me URL badla to purane installs backend se connect nahi kar paayenge.

## 7. Apna domain lene ke baad

1. DNS me naye A records (bare domain par `@`, `www`, `api`, `admin`).
2. `/opt/safegate-be/.env` me `API_DOMAIN`, `ADMIN_DOMAIN`, `SITE_DOMAIN` badlo, bare domain ho to `SITE_WWW=true`;
   `/opt/safegate-admin/.env` me `API_ORIGIN=https://<naya api domain>`.
3. `sudo bash /opt/safegate-be/setup-nginx.sh` — naye certificates aur vhosts (purane subdomain vhost isi file me replace ho jaate hain).
4. GitHub: dashboard ka `API_BASE_URL` badlo → dono repos me Run workflow (backend naye CORS ke liye, dashboard naye bundle ke liye).
5. Flutter ka `API_BASE_URL` badal ke naya release.

Database, uploads aur users waise hi rehte hain.

## 8. Troubleshooting

| Symptom | Wajah / fix |
|---|---|
| `… must be set to a real production value` | `/etc/safegate/safegate.env` ya `.env` me `CHANGE_ME` bacha hai (aksar SMS keys) |
| `Cannot read /etc/safegate/safegate.env` | file `root:<user>` aur `chmod 640` honi chahiye; user `docker` group me ho |
| `.env missing on the VPS` (CI) | `setup-hostinger.sh` nahi chala |
| `Port 8090 is already used` | koi aur service us port par; `.env` me `HOST_BIND_PORT` badlo aur vhost dobara render karo (`setup-nginx.sh`) |
| Backend unhealthy, log me `SMS provider` | prod profile mock/none SMS nahi chalata — Twilio keys bharo |
| Site par 502 | container down: `dc ps`, `curl 127.0.0.1:8090/actuator/health` |
| Login par CORS error | `.env` me `ADMIN_DOMAIN` / `SITE_DOMAIN` galat; backend dobara deploy karo |
| Dashboard galat API par | `API_BASE_URL` build-time hai → variable badal ke dashboard **rebuild** (Run workflow) |
| Browser console me CSP block | `/opt/safegate-admin/.env` ka `API_ORIGIN` image ke `API_BASE_URL` se match nahi karta |
