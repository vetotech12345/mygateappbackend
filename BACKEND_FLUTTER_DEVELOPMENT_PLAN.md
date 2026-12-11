# SafeGate backend and Flutter development plan

The plan Part 1 followed, where it stands, and what comes next. Updated 2026-12-11.

## How each feature is built (master prompt section 31)

For every feature, backend and Flutter together, before the next feature starts:

1. Read the existing backend code and the Flutter screens for the feature; check what the React dashboard does with
   the same data (read only).
2. Define the API change; keep existing fields and endpoints working for the dashboard and for older app versions.
3. Backend: a new Flyway migration when the database changes (never edit an applied one), entities, repositories,
   services, controllers, permissions (RBAC) and society isolation.
4. Backend tests: unit and integration tests, including refusals for the wrong role and for another society.
5. Flutter: models and DTOs, repositories, providers, screens with loading, empty, error and success states, English
   and Hindi texts.
6. Flutter tests: unit, widget and a live test against the real backend.
7. Update the documents: API mapping and contract, migration guide, environment variables, React pending tasks, the
   status reports.

## Part 1: order and outcome

| Step | Feature | Backend | Flutter | Migration | Status |
|---|---|---|---|---|---|
| 1 | OTP SMS | MSG91 and Fast2SMS providers, DLT settings | (texts only) | none | Done; needs the provider account |
| 2 | Push | broadcast, push status | new notification type, status | none | Done; needs the Firebase project |
| 3 | Payments | Razorpay orders, verification, webhook, reconciliation, refunds | Pay now, result, history | V17 | Done; needs Razorpay keys |
| 4 | Domestic help | resident registration, office approval | add help, status, resubmit, remove | V18 | Done |
| 5 | Auth audit | sign-in events in the audit log | device headers | none | Done |
| 6 | QR passes | signed QR, multiple entries, revocation | QR card and share, camera scanner | V19 | Done |
| 7 | Recurring | weekly schedule with daily hours | schedule form | V20 | Done except "monthly on a date" and editing |
| 8 | Offline | offline actions API | queue, strip, retry | V21 | Done (exits) |
| 9 | Hindi | — | all resident and guard screens | none | Done for app texts |
| 10 | Security | indexes, restore, demo purge | HTTPS guard, backup exclusion, logs | V22 | Done |
| 11 | Regression | 378 tests | 327 tests + 57 live | — | Done |
| 12 | Android | — | permanent id, release prep | — | Partly (artwork, Firebase, signing secrets, account deletion) |

Details per feature: `PART_1_IMPLEMENTATION_STATUS.md`.

## Before launch (owner)

In this order:

1. **Review and commit** the Part 1 changes in both projects. Nothing is committed yet.
2. Merge the backend into `main`. The deploy workflow runs from `main`, and migrations V17 to V22 apply at startup;
   read `DATABASE_MIGRATION_GUIDE.md` first. Merge the Flutter branch the same way.
3. **Accounts and files:**
   - DLT registration and an MSG91 or Fast2SMS account;
   - the Firebase project (`com.safegate.app`);
   - Razorpay test keys;
   - the release upload key;
   - the app icon, adaptive icon and splash.
4. Deploy to the server with `OTP_BYPASS_ENABLED=false`, following `PRODUCTION_DEPLOYMENT_CHECKLIST.md`.
5. Build the release app in CI with the production `API_BASE_URL` and `ENABLE_PUSH=true`.
6. Run the physical-device tests in `END_TO_END_TEST_REPORT.md` (part C) with one pilot society.
7. **Decisions:**
   - account deletion (required by both stores);
   - "monthly" passes and editing passes;
   - removing the demo societies from the live database (`scripts/cleanup/`, dry run first).
8. React dashboard work in `REACT_ADMIN_PENDING_TASKS.md`, by whoever owns the dashboard.
9. Razorpay live: merchant onboarding and settlement confirmed, then `PAYMENTS_LIVE_CONFIRMED=true` with live keys.

## Part 2 (only after the owner approves)

The master prompt gives no order for Part 2. This proposal starts with features that build on existing modules and
need no hardware or new provider. Each entry gives what it builds on and its external needs
(`PART_2_IMPLEMENTATION_STATUS.md`).

| Order | § | Feature | Builds on | External needs |
|---|---|---|---|---|
| 1 | 18 | Advanced maintenance billing | bills, online payments (Part 1) | none |
| 2 | 17 | Complaint help-desk chat | complaint comments already in the backend | none |
| 3 | 22 | Parcel handover | deliveries | none |
| 4 | 20 | Staff attendance and payroll | domestic help attendance, guard shifts | none (face recognition excluded unless approved separately) |
| 5 | 21 | Guard patrol | guard duty, QR scanner (Part 1) | printed checkpoint labels |
| 6 | 28 | Committee analytics (backend) | reports, parking reports | none |
| 7 | 19 | Society accounting (backend) | payments | accountant's chart of accounts |
| 8 | 25 | Event photo gallery | events, file uploads | storage size and photo policy |
| 9 | 23, 24 | Marketplace, interest groups | directory, notifications | moderation rules |
| 10 | 29 | WhatsApp notifications | notification outbox | WhatsApp Business account and templates |
| 11 | 30 | iOS | the Flutter app | Mac, Xcode, Apple Developer account |
| 12 | 26 | In-app intercom | notifications | calling provider |
| 13 | 27 | ANPR | parking gate checks | camera hardware and documentation |

New migrations start at V23.
