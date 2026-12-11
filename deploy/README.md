# SafeGate – Hostinger VPS deployment

SafeGate usi Hostinger VPS par chalta hai jahan TravelCRM chal raha hai, aur **same pipeline** follow karta hai
(`HOSTINGER_DEPLOYMENT.md`): `git push main` → GitHub Actions tests → Docker Hub image `:<git-sha>` → SSH → VPS par
deploy → healthy → done. Host ka nginx HTTPS sambhalta hai; containers sirf `127.0.0.1` par sunte hain.

**VPS par haath se kuch copy nahi karna.** Folders, generated passwords, SMS keys (GitHub secrets se), nginx vhosts
aur Let's Encrypt certificates — sab pipeline karti hai. Aapka kaam: DNS records + GitHub secrets, phir "Run workflow".

**Abhi ke addresses** (SafeGate ka apna domain aane tak `mytripsafar.com` ke subdomains):

| Kaam | URL |
|---|---|
| API | `https://safegate-api.mytripsafar.com/api/v1` |
| Admin dashboard | `https://safegate-admin.mytripsafar.com` |
| Landing page | `https://safegate.mytripsafar.com` |

```
Browser ──443──▶ host nginx (Let's Encrypt)
                   ├─ safegate-api.mytripsafar.com    → 127.0.0.1:8090 → safegate app ─┬─ postgres (internal network)
                   └─ safegate(-admin).mytripsafar.com → 127.0.0.1:5180 → safegate-admin └─ redis    (internal network)
```

## 1. Registry (HOSTINGER_DEPLOYMENT.md §2 me ye rows add karo)

| Stack | Repo | Branch | Image name | Tag | VPS folder (`APP_DIR`) | Compose project | Host port | Domain |
|---|---|---|---|---|---|---|---|---|
| SafeGate backend | mygateappbackend | `main` | `safegate-backend` | `<sha>` + `latest` | `/opt/safegate-be` | `safegate` | `8090` | `safegate-api.mytripsafar.com` |
| SafeGate dashboard | safegatedashboard | `main` | `safegate-admin` | `<sha>` + `latest` | `/opt/safegate-admin` | `safegate-admin` | `5180` | `safegate.mytripsafar.com`, `safegate-admin.mytripsafar.com` |

Database: Postgres 17 + Redis 7 **SafeGate stack ke andar** (`internal` network, koi port bahar nahi). TravelCRM ke
Postgres se bilkul alag. Sirf `main` deploy hota hai; `master` par push deploy **nahi** karta.

## 2. Setup (ek baar)

### 2.1 DNS — hPanel → Domains → mytripsafar.com → DNS

| Type | Name | Points to |
|---|---|---|
| A | `safegate` | `<VPS_IP>` |
| A | `safegate-api` | `<VPS_IP>` |
| A | `safegate-admin` | `<VPS_IP>` |

TravelCRM ke records ko mat chhuna. Check: `dig +short safegate-api.mytripsafar.com` → VPS IP.

### 2.2 Deploy SSH key (laptop par)

```bash
ssh-keygen -t ed25519 -C "safegate-github-deploy" -f ./safegate_deploy_key -N ""
ssh-copy-id -i ./safegate_deploy_key.pub <user>@<VPS_IP>      # <user> = jo TravelCRM deploy karta hai
ssh-keyscan -p 22 <VPS_IP> > known_hosts.txt
```

GitHub me daalne ke baad dono files delete kar do.

### 2.3 Docker Hub

`safegate-backend` aur `safegate-admin` repos **Private** bana lo (warna pehla push unhe public bana sakta hai), aur
Read & Write access token banao.

### 2.4 GitHub — dono repos (mygateappbackend, safegatedashboard) → Settings → Secrets and variables → Actions

| Secret | Repo | Value |
|---|---|---|
| `DOCKERHUB_USERNAME`, `DOCKERHUB_TOKEN` | dono | Docker Hub |
| `HOSTINGER_HOST`, `HOSTINGER_USER` | dono | VPS IP, SSH user |
| `HOSTINGER_SSH_KEY` | dono | `safegate_deploy_key` ka poora content |
| `HOSTINGER_KNOWN_HOSTS` | dono | `known_hosts.txt` ka content (zaroori — keyscan fallback nahi) |
| `SAFEGATE_SMS_ACCOUNT_ID` | backend | Twilio Account SID (`AC…`) |
| `SAFEGATE_SMS_API_KEY` | backend | Twilio Auth Token |
| `SAFEGATE_SMS_SENDER_ID` | backend | Twilio number (`+1…`) ya Messaging Service SID (`MG…`) |
| `SAFEGATE_FIREBASE_JSON_B64` | backend, optional | `base64 -w0 firebase-service-account.json` — set hote hi push = firebase |
| `SAFEGATE_OTP_BYPASS_CODE` | backend, optional | 6 digit code; sirf tab use hota hai jab `SAFEGATE_OTP_BYPASS_ENABLED=true` |

| Variable | Repo | Value |
|---|---|---|
| `DEPLOY_ENABLED` | dono | `true` (tab tak image/deploy jobs skip) |
| `SAFEGATE_ACME_EMAIL` | backend, optional | Let's Encrypt expiry mails ke liye |
| `SAFEGATE_OTP_BYPASS_ENABLED` | backend, optional | `true` = kisi number pe SMS nahi, sab `SAFEGATE_OTP_BYPASS_CODE` se login (demo/staging). `false`/unset = normal OTP. Badal ke workflow dobara chalao. |

Domains ke defaults workflow me hain (upar wale mytripsafar.com subdomains); kuch set nahi karna.
Optional: Settings → Environments → `production` → Required reviewers (har prod deploy approval maangega).

> **SMS:** prod profile mock SMS nahi chalata, aur deploy `CHANGE_ME` dekh ke refuse karta hai — SMS secrets ke bina
> pehla deploy red hoga (clear message ke saath). Indian numbers ke liye TRAI **DLT registration** chahiye, aur backend
> ka Twilio code abhi live Twilio par test nahi hua — pehla OTP apne number par zaroor check karo.

### 2.5 Pehla deploy

Actions → **Backend CI/CD** → Run workflow (`main`) → green hone ke baad **Dashboard CI/CD** → Run workflow.
Phir pehla admin (VPS par): `/opt/safegate-be/create-super-admin.sh 98XXXXXXXX "Your Name"` aur
`https://safegate-admin.mytripsafar.com` par OTP login.

### Root / sudo

nginx aur certbot ke liye root chahiye. Agar `HOSTINGER_USER` root hai ya use passwordless sudo hai, pipeline ye bhi
khud karti hai. Nahi hai to pipeline **ek command** print karegi, use VPS par ek baar chala do:

- folders: `sudo mkdir -p /opt/safegate-be /opt/safegate-admin && sudo chown <user>: /opt/safegate-be /opt/safegate-admin`
- HTTPS (aur domain badalne par dobara): `sudo bash /opt/safegate-be/setup-nginx.sh --email you@example.com`

## 3. Pipeline kya karta hai

**Backend** (`.github/workflows/ci.yml`): `test` (unit + Testcontainers) → `api-security` (cross-society aur role attack,
1 leak/violation = fail) → `image` → `deploy`:

1. **Folders** `/opt/safegate-be`, `/opt/safegate-admin` (sirf pehli baar; sudo chahiye ho to).
2. **Upload** compose file, scripts, nginx templates (`scp`). `.env` / secrets kabhi repo se nahi aate.
3. **`bootstrap-hostinger.sh`** (settings stdin par, command line par nahi):
   - pehli baar: Postgres/Redis passwords aur JWT secret **VPS par hi generate** (kabhi dobara nahi), `.env`,
     `app.env`, dashboard `.env`, nightly backup cron;
   - har baar: domains, SMS keys, Firebase JSON GitHub se sync — GitHub me badlo, workflow chalao, bas;
   - `setup-nginx.sh`: certificate aur vhost pehle se sahi hain to kuch nahi (reload bhi nahi), warna port-80 vhost →
     certbot → 443. Har step par `nginx -t`; fail = apni file wapas, TravelCRM safe.
4. **`deploy-hostinger.sh`**: env check (`CHANGE_ME` refuse) → pull → **DB backup** → tag `.env` me pin → `up -d` →
   health (6 min tak) → unhealthy ho to **purane SHA par auto-rollback** + red pipeline.
5. **Smoke test** `https://safegate-api…/actuator/health`.

**Dashboard**: checks + Playwright → image (bundle me sahi API URL ka check) → folder/`.env` (`API_ORIGIN` sync) → deploy
(auto-rollback) → smoke test.

Main ka deploy beech me cancel nahi hota. PR par sirf checks.

**Security:** API vhost `X-Forwarded-For` ko `$remote_addr` se **overwrite** karta hai. Backend pehli XFF value ko client
IP maanta hai (OTP aur rate limits) — TravelCRM wala `$proxy_add_x_forwarded_for` yahan kabhi copy mat karna.

## 4. Files

| File | VPS par | Kaam |
|---|---|---|
| `docker-compose.hostinger.yml` | `/opt/safegate-be/` | app + postgres + redis, bounded logs, loopback port |
| `bootstrap-hostinger.sh` | `/opt/safegate-be/` | folders/secrets/cron + nginx (har deploy) |
| `setup-nginx.sh`, `nginx/*.conf` | `/opt/safegate-be/` | vhosts + certbot, idempotent |
| `deploy-hostinger.sh` | `/opt/safegate-be/` | rollout + auto-rollback |
| `backup.sh` | `/opt/safegate-be/` | `pg_dump` + uploads, 14 din |
| `restore.sh` | `/opt/safegate-be/` | backup se DB (+ uploads) wapas: pehle files check + safety backup, phir ek transaction (fail ho to DB jaisa tha waisa) |
| `create-super-admin.sh` | `/opt/safegate-be/` | pehla admin |
| `hostinger.compose.env.example`, `app.env.example` | – | `.env` aur `app.env` ki har line ka matlab |

## 5. Roz ke kaam

```bash
cd /opt/safegate-be
dc() { docker compose -p safegate --env-file .env -f docker-compose.hostinger.yml "$@"; }
dc ps
dc logs -f --tail=200 app
curl -fsS http://127.0.0.1:8090/actuator/health/readiness

# Rollback: GitHub → Actions → purane green run ka "Re-run all jobs", ya VPS par:
SAFEGATE_IMAGE=docker.io/<user>/safegate-backend:<purana-sha> ./deploy-hostinger.sh
cd /opt/safegate-admin && SAFEGATE_ADMIN_IMAGE=docker.io/<user>/safegate-admin:<purana-sha> ./deploy-hostinger.sh

./backup.sh            # backups/ me db-*.dump + uploads-*.tar.gz
./restore.sh backups/db-<stamp>.dump [backups/uploads-<stamp>.tar.gz]   # RESTORE type karna padta hai
# Demo societies hatana (dry run pehle, kuchh delete nahi hota): scripts/cleanup/README.md
```

> Rollback me DB migrations **wapas nahi hoti**. Backups ko VPS se bahar bhi copy karo (rclone/rsync).

> **Configurable roles (V13–V15):** backend aur dashboard saath deploy karo, pehle backend. V13 se purani image naye
> roles aur permission codes nahi jaanti — migrations ke baad rollback hua to jaldi fixed image deploy karo (fix forward).

## 6. Flutter app

Release build: `--dart-define=API_BASE_URL=https://safegate-api.mytripsafar.com/api/v1`. Testing ke liye theek, lekin
**Play Store release se pehle apna domain lo** — baad me URL badla to purane installs connect nahi kar paayenge.

## 7. Apna domain lene ke baad

1. DNS me naye A records (bare domain par `@`, `www`, `api`, `admin`).
2. Backend repo variables: `SAFEGATE_API_DOMAIN`, `SAFEGATE_ADMIN_DOMAIN`, `SAFEGATE_SITE_DOMAIN`.
   Dashboard repo variables: `API_BASE_URL=https://<api domain>/api/v1`, `SAFEGATE_ADMIN_DOMAIN`.
3. Backend → Run workflow (naye certificates, vhosts, CORS), phir Dashboard → Run workflow (naya bundle).
   Bare domain par `www.` → apex redirect apne aap banta hai.
4. Flutter ka `API_BASE_URL` badal ke naya release.

Database, uploads, users, passwords — sab waise hi rehte hain.

## 8. Troubleshooting

| Symptom | Wajah / fix |
|---|---|
| `SMS keys are not set` / `must be set to a real production value` | `SAFEGATE_SMS_*` secrets missing |
| `cannot create /opt/safegate-be … no passwordless sudo` | message wali ek command VPS par chalao, phir re-run |
| `No root/passwordless sudo … nginx and HTTPS were not configured` | `sudo bash /opt/safegate-be/setup-nginx.sh` ek baar |
| `nginx/HTTPS setup did not finish` | DNS A records abhi live nahi; `dig` se check karo, phir re-run |
| `Port 8090 is already in use` | koi aur service; mujhe batao, port badalenge |
| Backend unhealthy | pipeline khud rollback karti hai; log ki last 120 lines me wajah |
| Site par 502 | `dc ps`; `curl 127.0.0.1:8090/actuator/health` |
| Login par CORS error | domains galat; backend Run workflow |
| Browser console me CSP block | dashboard `API_BASE_URL` aur backend `SAFEGATE_API_DOMAIN` match nahi karte |
