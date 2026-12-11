# SafeGate production deployment checklist (backend, Part 1)

For the first production deploy that contains Part 1 (database V17 to V22). Nothing here happens automatically: the
owner merges, deploys and changes production settings. Server layout and first-time VPS setup:
[deploy/README.md](deploy/README.md). Settings: [ENVIRONMENT_VARIABLES.md](ENVIRONMENT_VARIABLES.md). Provider
accounts: [EXTERNAL_INTEGRATION_SETUP.md](EXTERNAL_INTEGRATION_SETUP.md).

Updated 2026-12-11.

## 1. Before merging

- [ ] Review the uncommitted Part 1 changes in both repositories (`git status`, `git diff`). Nothing has been
      committed; the owner commits.
- [ ] CI is green on the branch: backend `mvnw verify` (378 tests on 2026-12-11), Flutter analyze and tests.
- [ ] `PART_1_IMPLEMENTATION_STATUS.md` reviewed and Part 1 approved by the owner.

## 2. Production settings (GitHub secrets and variables of the backend repo)

- [ ] **OTP bypass off**: variable `SAFEGATE_OTP_BYPASS_ENABLED` unset or `false`; delete the secret
      `SAFEGATE_OTP_BYPASS_CODE`. (The switch was kept on the owner's decision. With it on, anyone who knows the code
      signs in as anyone.)
- [ ] **SMS**: `SAFEGATE_SMS_PROVIDER` = `msg91` or `fast2sms` (unset means `twilio`), with `SAFEGATE_SMS_TEMPLATE_ID`,
      `SAFEGATE_SMS_ROUTE` and the secrets `SAFEGATE_SMS_API_KEY`, `SAFEGATE_SMS_SENDER_ID`. DLT header and template
      approved.
- [ ] **Store review numbers** (optional): `SAFEGATE_OTP_TEST_NUMBERS` + `SAFEGATE_OTP_TEST_CODE`, at most 10 numbers
      that belong to no real resident.
- [ ] **Firebase**: `SAFEGATE_FIREBASE_JSON_B64` (service account of the project that has the Android app
      `com.safegate.app`).
- [ ] **Payments**: start with `SAFEGATE_PAYMENT_PROVIDER` unset (`none`) or `razorpay` with **test** keys. Live keys
      only after merchant onboarding and the society settlement model are confirmed; then also
      `SAFEGATE_PAYMENTS_LIVE_CONFIRMED=true`. Webhook added in the Razorpay dashboard with the same secret.
- [ ] `CORS_ALLOWED_ORIGINS` (server `app.env`) lists exactly the admin dashboard origin(s).
- [ ] `SWAGGER_ENABLED` not set (API docs off in production).

## 3. Before the deploy (on the server)

- [ ] The nightly backup works: `ls -l /opt/safegate-be/backups`, `tail /opt/safegate-be/backups/backup.log`.
- [ ] Enough disk for a new image plus a backup: `df -h /`.
- [ ] Optional: a manual backup now, `cd /opt/safegate-be && ./backup.sh`. The deploy takes one too.
- [ ] Pick a quiet hour. The migrations take seconds; the backend restarts once.

## 4. Deploy

- [ ] Merge to `main`. With the repository variable `DEPLOY_ENABLED=true`, the pipeline tests, builds the image,
      copies the deploy files (including `restore.sh`), writes the provider settings, backs up the database and
      starts the new version.
- [ ] The job ends green. If the new version does not become healthy, the script switches back to the previous image
      and the job turns red. Migrations are not undone (see section 7).

## 5. Check right after the deploy

- [ ] `curl -s https://<API_DOMAIN>/actuator/health` → `{"status":"UP"}`.
- [ ] Database version 22:
      `docker compose -p safegate --env-file .env -f docker-compose.hostinger.yml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT max(version::int) FROM flyway_schema_history WHERE success"'`
- [ ] Startup log (`... logs app | head -200`) shows the intended providers and **no** "OTP BYPASS IS ON":
      `SMS provider: MSG91 (template …)` or `SMS provider: Fast2SMS (route dlt)`;
      `Push notifications: Firebase Cloud Messaging`;
      `Online payments: off (PAYMENT_PROVIDER=none)…` or `Online payments: Razorpay (test mode)`.
- [ ] Sign in to the app with a real number: the SMS arrives, the home screen opens.
- [ ] Push: as a resident, Profile → settings → send a test notification; or have the guard register a visitor for
      your flat.
- [ ] Admin dashboard: sign in, open visitors, residents and domestic help (the dashboard is unchanged and must work
      as before).
- [ ] Audit: `GET /api/v1/audit-logs?entityType=AUTH` (dashboard user) shows your sign-in with a masked number.
- [ ] If Razorpay test mode is on: pay a test bill from the app; the bill shows paid only after the server confirmed it,
      and the Razorpay dashboard shows the webhook delivered.
- [ ] Gate: a guard checks in a pre-approved visitor with the QR code and records the exit.

## 6. After the deploy

- [ ] Demo data on production: if demo societies exist there, run the purge script **as a dry run** first, read its
      report, then decide (`scripts/cleanup/README.md`). It never runs by itself and refuses anything that looks like
      a real society.
- [ ] Watch for a day: `... logs app | grep -E "ERROR|WARN"`, `backups/backup.log`, disk.
- [ ] Release the Flutter app (Flutter repo, `ANDROID_RELEASE_CHECKLIST.md`) with
      `API_BASE_URL=https://<API_DOMAIN>`. A production build with any other address stops at a configuration error
      screen.
- [ ] Give the dashboard team `REACT_ADMIN_PENDING_TASKS.md` (domestic help approvals and online payment refunds come
      first).

## 7. If something goes wrong

| Problem | Action |
|---|---|
| New version unhealthy | Automatic switch back to the previous image. Read `... logs app`. Usually a missing or invalid setting: the startup checks name it, e.g. "Live Razorpay keys are configured but PAYMENTS_LIVE_CONFIRMED is not true". |
| Wrong behaviour, data fine | Deploy the previous image by hand: `APP_DIR=/opt/safegate-be SAFEGATE_IMAGE=…:<older sha> ./deploy-hostinger.sh`. Part 1 only added tables and columns, so the old version runs on V22. |
| Data must go back | `./restore.sh backups/db-<stamp>.dump [backups/uploads-<stamp>.tar.gz]` with the backup taken by the deploy. It checks the file, takes a safety backup, restores in one transaction and restarts the backend. Online payments made after the backup are still in Razorpay: reconcile them from the Razorpay dashboard. |
| SMS not arriving | Log line `SMS delivery … failed` with the provider's answer (numbers masked). Check DLT template and header approval and the provider balance. Temporary measure for a closed group: test numbers, never the bypass. |
| Push not arriving | Notification history `pushStatus`: `SKIPPED` = no device registered (app built without `ENABLE_PUSH`, or notifications not allowed); `FAILED` = Firebase refused (check the service account project). |
