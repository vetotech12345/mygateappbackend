# MyGateApp Backend (Phase 1 )

Spring Boot backend for **MyGateApp**: one REST API for the Flutter app (residents and security guards) and the
React society-admin dashboard. Multi-society, PostgreSQL, Redis, JWT + refresh tokens, Firebase push.

| | |
| --- | --- |
| Stack | Java 21 · Spring Boot 4.1.2 · Spring Security 7 (OAuth2 resource server, HS256 JWT) · Spring Data JPA / Hibernate 7 · Flyway · PostgreSQL 17 · Redis 7 · springdoc-openapi 3 · Firebase Admin SDK 9 |
| Architecture | Modular monolith, package per feature (`com.mygateapp.<module>`) — see [docs/architecture.md](docs/architecture.md) |
| Database | 84 tables, 22 Flyway migrations (V1–V22) — see [docs/database.md](docs/database.md) and [docs/PARKING_DATABASE_DESIGN.md](docs/PARKING_DATABASE_DESIGN.md) |
| API | 234 paths under `/api/v1` (2026-12-11) — see [docs/api-contracts.md](docs/api-contracts.md); vehicles & parking (55 of them): [docs/PARKING_API_CONTRACTS.md](docs/PARKING_API_CONTRACTS.md); Swagger UI for all |
| Flutter contract | [FLUTTER_BACKEND_API_MAPPING.md](FLUTTER_BACKEND_API_MAPPING.md); Part 1 endpoints: [BACKEND_API_CONTRACT.md](BACKEND_API_CONTRACT.md) |
| Production launch (Part 1) | [PART_1_IMPLEMENTATION_STATUS.md](PART_1_IMPLEMENTATION_STATUS.md) and the other documents listed under [Documents](#documents) |

## Status

| Area | State |
| --- | --- |
| All 12 Phase 1 modules (auth, societies, structure, residents, guards/gates, visitors, deliveries, domestic staff, complaints, notices, notifications, reports/audit) | Implemented and covered by automated tests |
| Vehicles & parking (V9): society parking settings, vehicle registry and approval, areas, slots, allocations, permits, resident and visitor parking requests, gate verification / entry / exit, pricing, quotes, manual and gate payments, receipts, refunds, waivers, reports, notifications, jobs | Implemented and covered by automated tests. Online payments through Razorpay since V17 (Part 1), off until keys are configured. Flutter / React parking integration **not tested end to end** — see [docs/FLUTTER_PARKING_API_MAPPING.md](docs/FLUTTER_PARKING_API_MAPPING.md) and [docs/REACT_ADMIN_PARKING_API_MAPPING.md](docs/REACT_ADMIN_PARKING_API_MAPPING.md) |
| Configurable roles (V13–V15): 17 predefined roles (Super Admin, Society Admin, Resident, Guard and 13 staff templates such as Treasurer, Accountant, Auditor, Read-Only Admin, Helpdesk Manager), custom roles per society, one permission per operation (view, create, edit, delete, approve, assign, manage, export), role management API that refuses privilege escalation and self-change and audits every change | Implemented and covered by automated tests, plus a black-box role attack in CI ([scripts/security/](scripts/security/README.md)). The dashboard (safegatedashboard) has the Roles page and shows only the actions a role may take |
| Automated tests | **378 tests** (JUnit 5, Mockito, Spring Boot Test, Testcontainers PostgreSQL + Redis) — all passing on 2026-12-11 ([BACKEND_TEST_REPORT.md](BACKEND_TEST_REPORT.md)) |
| Local run | Verified with `mvnw spring-boot:run` and with the Docker image (`docker compose --profile app`): migrations, Redis, demo data and a 26-step live smoke test against the running server |
| SMS (OTP) | Mock provider (dev) works. Twilio, MSG91 and Fast2SMS (DLT) providers implemented and tested against HTTP stubs, **not against the live services** (no accounts yet) |
| Push (FCM) | Outbox, retries and token cleanup tested with the log provider; Firebase SDK initialisation tested with a generated key. **Real delivery not tested** (needs a Firebase project and device) |
| Flutter / React integration | Flutter: the app's live API suite (57 tests) passes against this backend on a new database at V22 ([END_TO_END_TEST_REPORT.md](END_TO_END_TEST_REPORT.md)); tests on physical phones still to do. React: not tested end to end here |

## Documents

Part 1 (production launch, December 2026). The Flutter app's own reports are in the Flutter repository root.

| Document | Content |
| --- | --- |
| [EXISTING_SYSTEM_ANALYSIS.md](EXISTING_SYSTEM_ANALYSIS.md) | The three projects as found when Part 1 started |
| [FEATURE_GAP_ANALYSIS.md](FEATURE_GAP_ANALYSIS.md) | Every Part 1 requirement, before and after |
| [BACKEND_FLUTTER_DEVELOPMENT_PLAN.md](BACKEND_FLUTTER_DEVELOPMENT_PLAN.md) | How features are built, launch steps, proposed Part 2 order |
| [PART_1_IMPLEMENTATION_STATUS.md](PART_1_IMPLEMENTATION_STATUS.md) | Per-feature report: files, APIs, migrations, tests, open items |
| [PART_2_IMPLEMENTATION_STATUS.md](PART_2_IMPLEMENTATION_STATUS.md) | Part 2 (not started; needs the owner's approval) |
| [FLUTTER_BACKEND_API_MAPPING.md](FLUTTER_BACKEND_API_MAPPING.md) | Every Flutter screen and the endpoints it uses (section 15: Part 1) |
| [BACKEND_API_CONTRACT.md](BACKEND_API_CONTRACT.md) | Part 1 endpoints in detail |
| [DATABASE_MIGRATION_GUIDE.md](DATABASE_MIGRATION_GUIDE.md) | V17–V22, applying them in production, rollback |
| [ENVIRONMENT_VARIABLES.md](ENVIRONMENT_VARIABLES.md) | Backend settings, server `.env`, CI secrets, Flutter build options |
| [EXTERNAL_INTEGRATION_SETUP.md](EXTERNAL_INTEGRATION_SETUP.md) | SMS (DLT), Firebase, Razorpay, Google Play accounts |
| [BACKEND_TEST_REPORT.md](BACKEND_TEST_REPORT.md) | Backend test results |
| [END_TO_END_TEST_REPORT.md](END_TO_END_TEST_REPORT.md) | App against the real backend; physical-device test plan |
| [REACT_ADMIN_PENDING_TASKS.md](REACT_ADMIN_PENDING_TASKS.md) | Dashboard work Part 1 needs (the dashboard itself was not changed) |
| [PRODUCTION_DEPLOYMENT_CHECKLIST.md](PRODUCTION_DEPLOYMENT_CHECKLIST.md) | Settings, deploy and post-deploy checks |
| Flutter repository: `FLUTTER_TEST_REPORT.md`, `ANDROID_RELEASE_CHECKLIST.md`, `IOS_RELEASE_CHECKLIST.md` | App tests, Android and iOS release preparation |

## Production deployment

Hostinger VPS setup (Docker Compose behind the host nginx, Docker Hub images, backups, auto-rollback) and GitHub Actions CI/CD: see
[deploy/README.md](deploy/README.md). Authorization regression tests: [scripts/security/](scripts/security/README.md).

### Rolling out configurable roles (V13–V15)

- **Deploy the backend and the dashboard together**, backend first. The dashboard checks the V15 permission codes: with
  an older backend it hides the actions guarded by them, and an older dashboard hides them with this backend.
- Flyway applies V13–V15 on start-up; there are no manual steps. Each old permission became all of its replacements,
  and the templates were then aligned with their descriptions. The only access taken away: the Accountant no longer
  waives bills (the Treasurer and Society Admin do). The Accountant now also records parking payments, and the
  Read-Only Admin and Auditor see more modules. Codes and operations:
  [docs/api-contracts.md](docs/api-contracts.md#permissions).
- Predefined roles belong to the platform: only a super admin edits the templates, and nobody edits the built-in roles
  (Super Admin, Society Admin, Resident, Guard). Society admins copy a template, or start from scratch, to make a custom
  role for their society, and can hand out only permissions they hold themselves.
- The dashboard shows the CSV export buttons only to roles holding `REPORT_EXPORT` (before V15, to everyone who could
  open the page); V15 gave it to the staff roles that see reports, except the Read-Only Admin. It is a dashboard
  permission: the data is guarded by each module's view permission (there is no export endpoint).
- Migrations do not roll back, and an image from before V13 does not know the new roles and permission codes. If a
  deploy rolls back after the migrations ran, deploy a fixed image soon rather than staying on the older one.

## Quick start (Windows)

Prerequisites: JDK 21+ (`java -version`), Docker Desktop running. Maven is not needed (the wrapper downloads it).

```powershell
# 1. Start PostgreSQL and Redis
docker compose up -d

# 2. Run the backend with demo data (dev profile)
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
```

CMD: `mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=dev`. Git Bash / macOS / Linux: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`.

If PostgreSQL or Redis already run natively on your machine (ports 5432 / 6379 taken), start the containers on other
ports and point the app at them:

```powershell
$env:POSTGRES_HOST_PORT="5433"; $env:REDIS_HOST_PORT="6380"; docker compose up -d
$env:DB_URL="jdbc:postgresql://localhost:5433/mygateapp"; $env:REDIS_PORT="6380"
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
```

| URL | |
| --- | --- |
| API | http://localhost:8080/api/v1 |
| Swagger UI | http://localhost:8080/swagger-ui/index.html |
| OpenAPI JSON | http://localhost:8080/v3/api-docs |
| Health | http://localhost:8080/actuator/health (also `/liveness`, `/readiness`) |

### Demo accounts (dev profile only)

The `dev` profile seeds society **Greenwood Residency** (towers A–C, 168 flats, Main and Service gates) with the same
mobile numbers as the Flutter app's mock mode. The development OTP is **123456** (`OTP_FIXED_CODE`, refused in prod).

| Mobile | Account |
| --- | --- |
| 9876543210 | Resident Aarav Mehta — owner of A-1204, 2 family members, 2 domestic staff |
| 9876500001 | Guard Ramesh Yadav — Main Gate, day shift, on duty, all gate permissions |
| 9876500002 | New resident (no name yet → profile setup), tenant of B-402 |
| 9876500003 | Guard Suresh Patil — Service Gate, off duty, no staff-attendance permission |
| 9876500004 | Resident Neha Sharma — owner of B-703 |
| 9876500009 | Inactive account (sign-in is refused) |
| 9876500100 | Society admin of Greenwood (React panel) |
| 9876500000 | Platform super admin |

Seeding runs once (skipped when the `GREENWOOD` society exists). Reset everything with `docker compose down -v`.

### Try it

```powershell
$otp = Invoke-RestMethod -Method Post http://localhost:8080/api/v1/auth/request-otp -ContentType 'application/json' -Body '{"mobile":"9876543210","countryCode":"+91"}'
$auth = Invoke-RestMethod -Method Post http://localhost:8080/api/v1/auth/verify-otp -ContentType 'application/json' -Body (@{mobile="9876543210"; otp="123456"; requestId=$otp.requestId} | ConvertTo-Json)
Invoke-RestMethod http://localhost:8080/api/v1/users/me -Headers @{Authorization = "Bearer $($auth.accessToken)"}
```

In Swagger UI: call `request-otp` and `verify-otp`, copy `accessToken`, press **Authorize** and paste it.

## Configuration

Profiles: `dev` (local, demo data, mock SMS, fixed OTP), `prod` (everything from environment variables, Swagger off by
default, structured JSON logs), and `test` (automated tests). Without a profile the app uses safe defaults and will not
send OTPs (`SMS_PROVIDER=none`).

All variables are listed in [.env.example](.env.example). The important ones:

| Variable | Notes |
| --- | --- |
| `SPRING_PROFILES_ACTIVE` | `dev` or `prod` |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL 13+ (17 used in development and tests) |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | Redis: OTPs, rate limits, idempotency keys |
| `JWT_SECRET` | ≥ 32 bytes, random. The app refuses to start with a shorter secret |
| `JWT_ACCESS_EXPIRATION`, `JWT_REFRESH_EXPIRATION` | ISO-8601 durations, default `PT15M` / `P30D` |
| `SMS_PROVIDER`, `SMS_ACCOUNT_ID`, `SMS_API_KEY`, `SMS_SENDER_ID` | `twilio` in production; `mock` is refused by the prod profile |
| `PUSH_PROVIDER`, `FIREBASE_CREDENTIALS_PATH` | `firebase` + path to a mounted service-account JSON |
| `CORS_ALLOWED_ORIGINS` | Comma-separated browser origins (React admin, Flutter web). Wildcards refused in prod |
| `PUBLIC_BASE_URL` | Public API URL used in signed image links when behind a proxy |

The prod profile fails fast on unsafe settings (`ProductionSafetyCheck`): short JWT secret, mock SMS, fixed OTP,
wildcard CORS.

## Tests

```powershell
.\mvnw.cmd test
```

Docker must be running: integration tests start throw-away PostgreSQL and Redis containers (Testcontainers). The first
run downloads the images. No test touches a shared or production database.

| Suite | What it proves |
| --- | --- |
| `ApplicationStartupIT` | All Flyway migrations apply; Hibernate validates every entity against the schema; immutable-history triggers; health and OpenAPI; unauthenticated access denied |
| `AuthFlowIT`, `OtpRateLimitIT`, `OtpServiceTest` | OTP issue/verify, wrong/expired/locked codes, rate limits, refresh rotation and reuse detection, logout, deactivation |
| `CoreManagementIT` | Societies, towers/wings/flats, residents (approval, tenant requests, move-out), guards, gates, lookups |
| `VisitorWorkflowIT` | Walk-in approval → entry → exit, rejection, duplicate/out-of-order movements, **concurrent duplicate entry**, invitations and pass codes, expiry, photo upload via signed URLs, idempotency keys |
| `SocietyOperationsIT` | Deliveries, domestic-staff attendance, complaints, notices |
| `NotificationIT`, `NotificationDispatcherTest`, `FirebasePushSenderTest` | In-app notifications, preferences, devices, push outbox outcomes, Firebase SDK initialisation |
| `DashboardsAndReportsIT` | Resident / guard / admin dashboards, activity feeds, reports, audit log |
| `CrossSocietyIsolationIT` | Users of society B cannot read or change any record of society A by id, list or header |
| `VehicleRegistrationIT` | Vehicle registration, number validation, duplicates, per-flat limit, submit/approve/reject/suspend, re-approval after a number change (slot and permits suspended), resident scoping |
| `ParkingInventoryIT` | Society parking settings and isolation, `/societies/my`, areas and slots, slot state dimensions, overlapping and **concurrent** allocations, the database exclusion constraint, transfer/cancel, availability |
| `ParkingGateIT` | Resident, society and visitor vehicle entry/exit, permit requirement, single-use verifications, **concurrent duplicate entry**, idempotent retries, visitor-approval integration, guard toggle and duty, emergency override, overstay job, retention of visitor data, cross-society gate isolation |
| `ParkingPaymentIT` | Paid sessions, server quotes, payment before exit, gate and office payments, receipts, stale quotes and client amounts rejected, payment history immutability, refunds, waivers, paid monthly permits, reports, accountants record payments but only treasurers refund or waive |
| `ParkingMigrationIT` | Upgrade path: a V8 database with Phase 1 data migrates to V9 with data intact and the new constraints enforced |
| `RbacCatalogIT` | Permission catalogue and predefined roles (V13–V15): every permission on the matrix, templates seeded as system roles, original roles keep their access, admins hold every society permission, only finance roles handle money and only approvers waive, read-only templates change nothing, the V15 split, and database checks that keep platform and app permissions off society roles and roles inside their society |
| `ConfigurableRolesIT` | Staff roles at work: the Treasurer gets finance but not administration, the Read-Only Admin views but changes nothing, staff roles never reach another society, the Helpdesk Manager is notified of and assigned complaints, a resident who is also Treasurer keeps the resident app, deactivated or empty roles grant nothing, the super admin's platform permissions |
| `FineGrainedPermissionsIT` | One permission per operation (V15): the Accountant keeps the books but only the Treasurer waives, assigning vs working on complaints, writing vs publishing notices, joining requests go to the approvers, vehicles registered by the office still need an approver, guards seen, recruited and posted separately, approving bookings vs setting up amenities |
| `RoleManagementIT` | Role management API: custom roles belong to their society and give exactly their permissions until changed, nobody hands out permissions they do not hold, templates belong to the platform, only staff roles are handed out, a society always keeps an admin, a person's roles and effective permissions, the permission matrix |
| `PermissionMatrixIT` | Each of 48 guarded dashboard operations needs exactly its own permission: refused while holding every other society permission, allowed with just that one (plus its module's view); the Read-Only Admin sees every module and, like the Auditor, changes nothing |
| Unit tests | Gate movement rules, complaint transitions, mobile normalisation, file sniffing, flat numbering, production safety, production clock, **parking pricing** (grace, free minutes, daily cap, overstay, tax rounding), vehicle number formats |

Black-box authorization tests against a running backend (cross-society, same-society and role attacks) run in the CI
job `api-security`: see [scripts/security/](scripts/security/README.md).

## Docker

```powershell
docker build -t mygateapp-backend .
docker compose --profile app up -d      # PostgreSQL + Redis + backend (dev profile by default)
```

The image runs as a non-root user on a JRE, with a liveness health check. Uploaded files are stored in the
`/app/data/uploads` volume.

## Deployment (VPS / cloud)

1. Provision PostgreSQL (≥ 13) and Redis (with a password) — managed services are recommended.
2. Run the container with `SPRING_PROFILES_ACTIVE=prod` and all variables marked REQUIRED in `.env.example`
   (use the platform's secret store; never bake secrets into the image).
3. Mount the Firebase service-account file read-only and set `FIREBASE_CREDENTIALS_PATH`.
4. Put the app behind an HTTPS reverse proxy / load balancer (`server.forward-headers-strategy=framework` is enabled in
   prod, so client IPs for rate limiting come from `X-Forwarded-For`; make sure the proxy overwrites that header).
5. Mount a persistent volume at `FILE_STORAGE_DIR` (or a shared volume when running several instances).
6. Flyway migrates the schema on start-up. Several instances may run at once: background jobs are idempotent and the
   push outbox uses `SKIP LOCKED`.
7. Expose only `/api/**` and `/actuator/health`; keep Swagger disabled unless `SWAGGER_ENABLED=true` is wanted.

## Connecting the Flutter app

The Flutter app already contains the HTTP layer; switch it from mock data to this backend:

```bash
flutter run --dart-define=USE_MOCK=false --dart-define=API_BASE_URL=http://10.0.2.2:8080
```

| Where the app runs | `API_BASE_URL` |
| --- | --- |
| Android emulator | `http://10.0.2.2:8080` |
| iOS simulator / Chrome | `http://localhost:8080` (for Chrome add the web origin to `CORS_ALLOWED_ORIGINS`) |
| Physical phone on the same Wi-Fi | `http://<your PC's LAN IP>:8080` (allow port 8080 in Windows Firewall) |
| Production | `https://api.<your-domain>` (release builds require HTTPS) |

Contract details, mismatches and the end-to-end checklist: [FLUTTER_BACKEND_API_MAPPING.md](FLUTTER_BACKEND_API_MAPPING.md).

## Project layout

```text
src/main/java/com/mygateapp/
├── MyGateAppApplication.java
├── config/          AppProperties, ProductionSafetyCheck, OpenAPI, JPA, async/scheduling
├── security/        SecurityConfig, JWT, AccessService (tenant + permission checks), roles/permissions
├── rbac/            configurable roles: templates, custom roles, assignments, permission catalogue (/roles, /permissions)
├── common/          base entities, paging, gate-movement policy, rate limiting, idempotency, helpers
├── exception/       ErrorCode, ApiException, GlobalExceptionHandler
├── auth/            OTP, SMS providers, refresh sessions, /auth/*
├── users/           users, /users/me
├── society/         societies, settings, admins, platform, /config/lookups
├── flats/           towers, wings, flats
├── residents/       flat memberships, family members
├── guards/          guards, gates, assignments, duty
├── visitors/        walk-ins, invitations, approvals, entry/exit
├── deliveries/      deliveries
├── domesticstaff/   staff, flat assignments, attendance
├── complaints/      complaints, comments, status history
├── notices/         notices, attachments, read receipts
├── notifications/   notifications, outbox dispatcher, devices, FCM
├── activity/        unified activity feed
├── reports/         dashboards and reports
├── audit/           audit log
├── files/           uploads and signed URLs
├── maintenance/     expiry and retention jobs
├── vehicle/         vehicle registry, number validation, approval workflow
├── parking/         parking settings, areas, slots, allocations, permits, requests, gate sessions, jobs
├── parkingpayment/  rate plans, pricing calculator, quotes, payments, receipts
├── parkingreport/   parking reports
└── dev/             demo data seeder (dev profile only)
src/main/resources/db/migration/   Flyway migrations V1–V15
```

## Known limitations / next steps

- SMS (Twilio, MSG91, Fast2SMS), Firebase delivery and Razorpay are implemented but untested against the live
  services (no credentials here): [EXTERNAL_INTEGRATION_SETUP.md](EXTERNAL_INTEGRATION_SETUP.md).
- Uploaded files are stored on local disk; use a shared volume or swap `FileStorage` for object storage when running
  several instances.
- Self-registration of residents is not in Phase 1: residents are created by admins or requested by a flat owner.
- `X-Society-Id` lets multi-society users pick a society; the Flutter app does not send it yet (single-society users
  need nothing).
- Online payments (maintenance bills and parking) use Razorpay when it is configured (V17), and are off until
  then. Cash / UPI / card at the gate and office payments (incl. bank transfer) work as before.
- Parking: guards created before V9 do not have the `VEHICLE_ENTRY` toggle; grant it with `PUT /guards/{id}`. The
  React admin knows only three guard toggles: the Edit guard form of a guard that has `VEHICLE_ENTRY` fails its
  validation and cannot be saved, and guards created from React never get `VEHICLE_ENTRY` — see
  [docs/REACT_ADMIN_PARKING_API_MAPPING.md](docs/REACT_ADMIN_PARKING_API_MAPPING.md).
- Parking: V9 needs the PostgreSQL extension `btree_gist` (trusted since PostgreSQL 13; created by the migration).
- Parking: the dev seeder does not create parking demo data yet; create areas, slots and rates through the admin API.
