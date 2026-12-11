# SafeGate end-to-end test report (Part 1)

Updated 2026-12-11. This report keeps three kinds of testing apart:

| Kind | What runs | Status |
|---|---|---|
| A. App data layer against the real backend | The Flutter app's repositories, DTO parsing and error mapping call a running backend jar (`flutter test test/live`) | **Done: 57/57 passed** |
| B. API checks of the running jar | A script calls the endpoints the dashboard team will use, as office, resident and guard | **Done: all as specified** |
| C. The app on physical phones with real providers | People use release builds on real Android phones, with real SMS, Firebase push and Razorpay test mode | **Not done yet**: needs the provider accounts and phones (plan below) |

Backend and Flutter unit and integration results are in `BACKEND_TEST_REPORT.md` and the Flutter repo's
`FLUTTER_TEST_REPORT.md`.

## Setup for A and B

- Backend: the jar built on 2026-12-11 from the Part 1 code, profile `dev`, port 8081.
- Database: a new PostgreSQL 17 container (port 5434), migrated from empty to V22 at startup, with the demo society
  GREENWOOD; Redis 7 container (port 6381). Nothing on the developer's own database or on production was touched;
  the containers are deleted afterwards.
- Providers: SMS `mock` with the development OTP; push `log` (no Firebase); payments `none`.
- For the test only, the OTP resend cooldown was 0 and the hourly OTP limits 1000. The live tests sign the same demo
  numbers in many times in parallel. With the real limits the first run had 35 passed and 4 failed: setup steps were
  refused with "Please wait 30 seconds before requesting a new code", which is the cooldown doing its job.

## A. Live API suite: 57 passed, 0 failed (1 min 28 s)

| Group | Tests |
|---|---|
| Visitors | walk-in approved, entry, exit; walk-in rejected cannot enter; invite verified by code; resident cancels an invite; **QR pass for many entries: scanned, one visit inside at a time, revoked, tampered code refused (V19)**; **recurring pass works only on its days and hours (V20)**; **guard offline mode: saved exits applied once, refusals per action (V21)**; guard history |
| Deliveries | food delivery approve/leave at gate/reject; courier without approval |
| Domestic staff | guard check-in and check-out with attendance; **resident registers new help (waits for the office) and links approved help at once (V18)** |
| Complaints, notices, notifications | raise and see a complaint; notices; notifications, unread count, mark read; a resident cannot act as a guard |
| Add Home | a new number asks for a home as a tenant with a document and the office approves; withdrawal; rejection reason |
| Parking (resident and guard) | 17 tests: vehicle registration and approval, slot requests, permits, rates and fee estimates, visitor parking (and a full bay), gate entry and exit, paid parking with a receipt, guard duty and permission refusals |
| Safety and community | SOS raise/acknowledge/resolve and false alarm; polls; events; gate passes; kid exit passes; family and pets; directory and feedback |
| Amenities and bills | slots, booking conflicts, hall booking approval; bill summary, payment and waiver |
| Dashboards and profile | resident and guard dashboards, duty toggle, profile update |

## B. API checks of the running jar

| Check | Result |
|---|---|
| Resident: `GET /payments/online/availability` with payments off | `200 {"available":false,"provider":null,"testMode":false}` (the app hides "Pay now") |
| Resident: online payment history | `200`, empty |
| Resident: refund with payments off | refused, `503 ONLINE_PAYMENT_UNAVAILABLE` (with payments on, residents and guards get 403: `OnlinePaymentIT`) |
| Resident: `GET /audit-logs` | `403 ACCESS_DENIED` |
| Office: `GET /audit-logs?entityType=AUTH` | `200`, 30 sign-in events (`OTP_REQUESTED`, `LOGIN_SUCCESS`) from the test run. Details hold role, masked number (`******0100`), device and session id. **No row contained anything that looks like an OTP or a token.** |
| Office: `GET /audit-logs` (default view) | `200`, no AUTH rows (they are left out unless asked for) |
| Office: `GET /domestic-staff?approval=PENDING` | `200`, 0 (the live test's registration was removed again) |
| Office: `GET /gate/offline-actions` | `200`, the 2 exits the live test sent offline: one `APPLIED`, one `REJECTED` with `VISITOR_NOT_INSIDE` |
| Office: `GET /payments/online/orders?society=true` | `200`, empty |
| Office: `POST /notifications/broadcast` to `GUARDS` | `200 {"recipients":2}`; the guard finds it in `/notifications` as `ANNOUNCEMENT`, `pushStatus=SKIPPED` (no device registered on this test server) |
| Guard: `POST /notifications/broadcast` | `403 ACCESS_DENIED` |
| Backend log | OTPs logged only as "OTP issued for +91 ******3210 (code not logged; use the configured development OTP)" |

Not checked at this level: creating an online order (the demo data has no unpaid bill; covered by `OnlinePaymentIT`
with a Razorpay stub).

## C. Physical-device tests (master prompt section 16): to do

Prerequisites: a release build with `APP_ENV=prod`, an `https://` staging or production API, `ENABLE_PUSH=true` with
the Firebase project, an approved DLT SMS template, Razorpay **test** keys, two or three Android phones (one low-end
with 2-3 GB RAM), and one resident, one guard and one office account.

| # | Test | Automated coverage so far | On the phone, check |
|---|---|---|---|
| 1 | Resident login | live suite, `AuthFlowIT` | real SMS arrives; resend after 30 s; wrong and expired code messages; stays signed in after a restart |
| 2 | Guard login | live suite | guard lands on the guard home; an off-duty guard is refused where required |
| 3 | OTP verification | `OtpServiceTest`, `AuthFlowIT`, `IndianSmsProvidersTest` (stubs) | delivery time; DLT text; 5 wrong codes lock the code |
| 4 | Push notifications | `NotificationIT`, dispatcher tests (Firebase mocked) | permission prompt; foreground, background and closed-app delivery; tap opens the right screen; SOS sound and lock screen |
| 5 | Visitor approval | live suite | guard registers, resident approves from the notification, guard admits |
| 6 | QR invitations | live suite, `VisitorPassIT`, widget tests | create one-time, multiple-entry and recurring passes; share the QR image on WhatsApp |
| 7 | QR scanning | `VisitorPassIT`, widget tests (scanner faked) | scanning in sunlight and at night; a revoked or used-up pass is refused; camera permission denied → "enter the code" |
| 8 | Domestic help registration | live suite, `StaffRegistrationIT` | photo from camera and gallery; office approves on the server; guard checks the person in |
| 9 | Maintenance payments | `OnlinePaymentIT` (stub), widget tests (fake checkout) | Razorpay test card and UPI; the bill shows paid only after the server confirmed it |
| 10 | Parking payments | `OnlinePaymentIT` | pay a pending parking charge; the permit becomes active |
| 11 | Payment failure handling | widget and unit tests | failed card, closed checkout, network lost during payment (stays "confirming", then resolves) |
| 12 | Offline guard workflows | live suite, `GateOfflineSyncIT`, widget tests | airplane mode: exits saved; entries refused with a clear message |
| 13 | Network reconnection | unit tests | saved exits sent automatically after the network returns |
| 14 | Duplicate synchronization | `GateOfflineSyncIT`, live suite | send twice, switch the network on and off during a send: each exit recorded once |
| 15 | App restart | unit tests | kill the app with saved exits; they are sent after the restart |
| 16 | Hindi and English | layout tests at two text sizes | every screen readable on a small phone; a native speaker reviews the wording |
| 17 | Low-end Android | none | start-up time, scrolling long lists, camera scanner, memory |
| 18 | Existing modules (regression) | full suites (378 backend, 327 Flutter, 57 live) | a short pass through deliveries, complaints, notices, parking, amenities, SOS and the admin dashboard |

Record each run with the phone model, Android version, app build number, date and result.
