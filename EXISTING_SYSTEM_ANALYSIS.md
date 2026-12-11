# SafeGate existing system analysis

The system as found when Part 1 started (2026-12-07), read from the code rather than taken from the status
reported in the master prompt. The state after Part 1 is in `PART_1_IMPLEMENTATION_STATUS.md`.

## Projects

| Project | Path on the development PC | Path named in the master prompt | Baseline | Rule |
|---|---|---|---|---|
| Java backend | `C:\mygateappbackend\mygateapp-backend` (branch `newfeature`) | `C:\Users\hp\Desktop\mygateapp-backend` (does not exist) | commit `7b81548` (2026-12-06), working tree clean | read and modify |
| Flutter app (residents and guards) | `C:\Users\hp\Desktop\mygateapp` (branch `feature/flutter-phase2`) | same | commit `a73ebbf` (2026-12-01); three generated plugin files for macOS and Windows were already modified and are left as they were | read and modify |
| React admin dashboard | `C:\Users\hp\Desktop\safegatedashboard` (branch `main`) | `C:\Users\hp\Desktop\mygateapp-admin` (does not exist) | commit `cab09a6`, clean | **read only, unchanged** |

## Backend

| Area | Found |
|---|---|
| Stack | Spring Boot 4.1.2, Java 21, Maven wrapper; PostgreSQL 17 with Flyway (V1 to V16); Redis 7 (rate limits, OTP state, idempotency keys); OpenAPI/Swagger (off in production) |
| Size | 34 REST controllers, 63 JPA entities, 42 test classes (Testcontainers integration tests and unit tests) |
| Modules | activity, amenities, audit, auth, billing, community (polls, events), complaints, deliveries, domestic staff, files, flats, guards and gates, maintenance jobs, notices, notifications, onboarding (Add Home), parking, parking payments and reports, RBAC, reports and dashboards, residents (family, pets, directory), safety (SOS, gate passes, kid exit passes), society and platform, users, vehicles, visitors |
| Authentication | OTP sign-in by mobile number. OTP stored only as an HMAC; attempts, resend cooldown and hourly limits; SMS through Twilio or a development mock. JWT access tokens (HS256, 15 min, issuer, audience and session checked) and rotating refresh tokens (30 days, hashed, reuse revokes the session). Every request re-checks that the user is active and the session valid. |
| Authorization | Configurable roles and fine-grained permissions (V13 to V16) checked per endpoint and per society; a permission matrix test covers role × endpoint. |
| Society isolation | Every society-owned row carries `society_id`; the society context comes from the user's memberships (`X-Society-Id` for multi-society users); another society's records answer 404. Super admins manage all societies. |
| Notifications | In-app notifications + a push outbox with retries; Firebase Admin SDK sender; device tokens per user, invalid tokens removed; SOS uses an emergency Android channel. |
| Files | Uploads up to 5 MB, type checked from the content, served by signed links. |
| Audit | `audit_logs` for business actions (no sign-in events). |
| Operations | Docker image; Hostinger VPS with docker compose, nginx and TLS; GitHub Actions builds, tests and deploys `main`; nightly `backup.sh` (database + uploads) and a backup before each deploy. No restore script. |

## Flutter app

| Area | Found |
|---|---|
| Stack | Flutter 3.44, Dart 3.12; Riverpod 3 (state), go_router (navigation with role redirects), Dio (API client with auth and error interceptors), `flutter_secure_storage` (tokens and the cached user), SharedPreferences (settings, offline read cache) |
| Size | 26 feature folders, 87 screens, 42 test files (unit, widget, live API) |
| One app, two roles | Residents and guards sign in with OTP and land on their own home. Routes are guarded by role, so a resident cannot open guard screens and the reverse. |
| Modes | `USE_MOCK` for an in-memory demo; feature switches for parking, amenities and billing APIs |
| Localization | English, plus Hindi for the **guard** screens only (893 messages) |
| Offline | Read-only cache of recent screens; no offline gate actions |
| Android | application id `com.example.mygateapp` (template); release signing through `key.properties`; Firebase optional (`google-services.json`); a release build without `API_BASE_URL` silently used `http://10.0.2.2:8080`; Android auto-backup on (default) |
| iOS | Template project, never built (no Mac) |

## React admin dashboard (read only)

React 19, TypeScript, Vite, react-router, TanStack Query, Vitest; development-only mock API handlers in `src/mocks`.
Feature folders: auth, complaints, dashboard, deliveries, domestic-help, flats, guards, landing, notices,
notifications, parking, reports, residents, roles, settings, societies, towers, users, visitors. It uses the backend's `/api/v1` endpoints. The office's approval and payment work for
the new Part 1 features needs dashboard screens, listed in `REACT_ADMIN_PENDING_TASKS.md`.

## Existing modules (master prompt section 4)

All of them were found implemented in the backend and the Flutter app and were kept: visitors and invitations,
deliveries, domestic help, complaints, notices, vehicles, parking slots, permits, sessions and rates, SOS alerts, polls
and events, gate passes, kid exit passes, amenity booking, maintenance billing, pets, resident directory, roles and
permissions, team management, audit logs, multi-society super admin, CI/CD and VPS deployment. Part 1 extended
domestic help, invitations, notifications, audit logs and billing/parking payments in place. It added no duplicate
module.

## Mock data, hardcoded values, temporary code and defects found

| Kind | Found | What happened in Part 1 |
|---|---|---|
| Temporary | **OTP bypass** (commit `7b81548`): when the GitHub variable `SAFEGATE_OTP_BYPASS_ENABLED` is `true`, every number signs in with one 6-digit code (secret `SAFEGATE_OTP_BYPASS_CODE`) and no SMS is sent, administrators included. Off by default; each deploy writes the current value to the server. | Kept on the owner's decision of 2026-12-07; must stay off in production (`PRODUCTION_DEPLOYMENT_CHECKLIST.md`) |
| Temporary | **Fixed-OTP demo numbers** (`OTP_TEST_NUMBERS`, `OTP_TEST_CODE`; commit `008a5f5` "until real SMS works") | Kept for store reviewers and demos: production allows at most 10 numbers and requires a 6-digit code |
| Demo data | `scripts/seed/seed_demo_societies.sql`: 5 fictional societies with data for every module, loaded by hand with `psql`. `DevDataSeeder`: the GREENWOOD demo society, dev profile only. | Added `scripts/cleanup/purge_demo_data.sql` (dry run by default; run by hand only) to remove GREENWOOD and the 5 seeded societies from a live database once the owner decides to |
| Mock data | Flutter: 26 mock repositories behind `USE_MOCK` (always off in production builds). Dashboard: development-only mock API handlers. | none |
| Hardcoded | Flutter API address `http://10.0.2.2:8080` (the Android emulator's address for the PC), used by any build made without `API_BASE_URL`, release builds included | Production builds now stop with an explanation unless `API_BASE_URL` is `https://` |
| Hardcoded | Android application id and iOS bundle id `com.example.mygateapp`; template app icon and splash | Android id now `com.safegate.app`; iOS id, icon and splash listed in the release checklists |
| Defect | Debug builds logged every request body, so the OTP of a sign-in appeared in the debug console | Request bodies no longer logged |
| Defect | Android auto-backup was on: app data could be copied to cloud backups and to a new phone | Backups and device transfer excluded |
| Defect | The nightly retention jobs scanned whole tables (no index on their columns) | Indexes added (V22) |
| Gap | Backups were taken but there was no restore procedure | `deploy/restore.sh` with safety backup, tested on a copy of the stack |
| By design | Residents' screens were English-only (commit `672e646` "Keep the resident app in English") | Translated on the owner's decision (Hindi for residents and guards) |

## What Part 1 had to add or fix (found at the start)

| Topic | Found | Detail in |
|---|---|---|
| OTP SMS | Twilio and mock only, no Indian DLT provider; an OTP bypass switch had just been added (commit `7b81548`) | `FEATURE_GAP_ANALYSIS.md` 1 |
| Push | Working base; no office broadcast to a group, no delivery status in the history | 2 |
| Online payments | None: the office recorded cash and UPI by hand | 3 |
| Domestic help | Only the office could add people; no categories for cleaner, babysitter, caretaker | 4 |
| Sign-in audit | Not recorded | 5 |
| Visitor passes | One-time 6-digit codes only; no QR, no multiple entries | 6 |
| Recurring invitations | None | 7 |
| Guard offline mode | None for gate actions | 8 |
| Hindi | Guard screens only | 9 |
| Production security | Strong base. Missing: a restore procedure, demo-data cleanup, indexes the nightly clean-up needs, a guard against non-HTTPS production builds, and Android backup exclusion | 10 |
| Android release | Template application id, template icon and splash | 12 |
