# SafeGate end-to-end test report (Part 1 and Part 2)

Updated 2026-12-11. This report keeps three kinds of testing apart:

| Kind | What runs | Status |
|---|---|---|
| A. App data layer against the real backend | The Flutter app's repositories, DTO parsing and error mapping call a running backend jar (`flutter test test/live`) | **Done: 57/57 passed** on V22 (Part 1); **58/58** on V23 after Part 2 §18 (section D); **62/62** on V24 and again on V25 after §17 (section E); **66/66** on V26 after §22 (section F) |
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
| 18 | Existing modules (regression) | full suites (Part 1: 378 backend, 327 Flutter, 57 live; after §18: 408 backend, 338 Flutter, 58 live; after §17: 425 backend, 362 Flutter, 62 live; after §22: 438 backend, 381 Flutter, 66 live) | a short pass through deliveries, complaints, notices, parking, amenities, SOS and the admin dashboard |
| 19 | Bill receipts (§18) | live suite (receipt JSON and PDF), widget tests (Save dialog and share sheet faked) | "Download PDF" saves into Downloads or Drive and the file opens in a PDF viewer; "Share" to WhatsApp attaches the PDF; Hindi screens |
| 20 | Bill reminders and late fees (§18) | `AdvancedBillingIT` (server clock moved day by day) | with a policy set through the API: a reminder push arrives on a reminder day between 09:00 and 21:00 and opens the bill; the late fee shows on the bill after the grace days; a waiver removes it |
| 21 | Complaint chat (§17) | live suite (both sides, files, read marks, a closed complaint), widget tests (camera, gallery and PDF picker faked) | a photo from the camera and one from the gallery, and a PDF, sent on mobile data; the photo opens full screen, the PDF in a viewer; an office reply appears within about 5 s while the chat is open; ✓✓ once the office has read; Hindi screens; a long conversation scrolls smoothly on the low-end phone |
| 22 | Chat notifications (§17) | `ComplaintChatIT` (who is notified), routing unit test | with the app closed or in the background, an office reply arrives as a push and opens the chat; the unread marks on the complaint list and the complaint clear after reading |
| 23 | Parcels at the desk (§22) | live suite (guard logs, resident code, wrong codes and block, new code, return, leave at gate), widget tests (both apps) | the guard logs a parcel on the gate phone; the resident's phone gets the push, the code reads easily at arm's length in sunlight; the guard types it and hands over; a wrong code shows the tries left; "Get a new code" after a block; Hindi screens on both phones |
| 24 | Parcel notifications (§22) | `ParcelIT` (texts, no code in them), routing unit test | with the app closed, the arrival push opens the parcel with its code; the collected push names who took it |

Record each run with the phone model, Android version, app build number, date and result.

## D. Part 2 §18: advanced maintenance billing (V23), 2026-12-11

Same setup as A (a new jar on port 8081, a new PostgreSQL 17 on 5434 migrated from empty to **V23**, Redis on 6381,
dev profile, relaxed OTP limits; the containers were deleted afterwards).

| Check | Result |
|---|---|
| Whole live suite (`flutter test --concurrency=1 test/live`) | **58 passed, 0 failed** (1 min 35 s): the 57 Part 1 tests unchanged, plus the new one below. Run again on the final code (a new jar with the PDF fix below, a new empty database, the app after its last change): **58 passed**, 1 min 33 s |
| New live test "the coming late fee, the receipt as JSON and PDF, and the payment history" | The office sets a ₹150 late fee with 2 days of grace through the API; a new bill shows the coming fee on the 18th; a cheque payment gets a receipt (number, amounts, balance after it), its PDF downloads (`%PDF-`, about 1.6 KB) and it appears in the payment history; the neighbour can read neither the receipt nor its PDF, and does not see the payment; after the waiver no fee is coming; the society's settings are put back |
| Receipt PDF, looked at | A real receipt from that server and one with very long values (society name, address, bill number) were rendered to images and checked. One defect found and fixed: the row after a wrapped value sat 8 pt too close; the fix was checked the same way |
| Headers of the PDF download | `application/pdf`, `attachment; filename="GREENWOOD-MR-2026-1004.pdf"`, `Cache-Control: no-store` |

Not covered here: the late fee and reminder job over real days on a running server (covered by `AdvancedBillingIT`
with a controlled clock, see `BACKEND_TEST_REPORT.md`), and everything on a physical phone (rows 19 and 20 above).

## E. Part 2 §17: complaint help-desk chat (V24, V25), 2026-12-11

Same setup as A: a new jar on port 8081, a new PostgreSQL 17 on 5434 migrated from empty to **V24**, Redis on 6381,
dev profile, relaxed OTP limits. The containers were deleted afterwards.

| Check | Result |
|---|---|
| Whole live suite (`flutter test --concurrency=1 test/live`) | **62 passed, 0 failed** (1 min 35 s): the 58 earlier tests unchanged, plus the 4 below |
| The same suite after V25 | The database above, with the chat messages of the first run, was upgraded by a new jar: Flyway applied V25 only. **62 passed**, 2 min 36 s (the backend suite was running on the same PC) |
| New live tests (`complaint_chat_live_api_test.dart`) | 1. The flat and the office write to each other: numbers, sides, the writer's name, a message sent again with the same id stored once, the office's internal note not shown to the flat, the office's read mark, unread counts on the complaint, the list and the totals, read marks that never move back, older pages, and the flat's notification of the reply. 2. Photos and PDFs go with a message and open through signed links; a wrong file type is refused (415) with its message. 3. Another flat and the guard can neither read nor write the chat. 4. A closed complaint keeps its chat but takes no new messages from the flat. |
| Rollback to the Part 1 backend | The committed Part 1 code (migrations up to V22) was built and started on port 8082 against the V25 database, next to the current jar. Flyway warned that the schema (25) is newer than its migrations (22) and changed nothing, and Hibernate accepted the schema. Through the old jar, on complaint CMP-1006: a resident comment, an office reply and an internal note got the numbers 1, 2 and 3 and the sides RESIDENT, OFFICE, OFFICE (from V25). The current jar showed the resident #1 and #2 and the office all three, and its next message got #4. A bill issued by the old jar got the V23 line kind `CHARGE`. A ₹1,000 cash payment recorded by the old jar appeared in the current jar's payment register and on the bill without a receipt, with no error; the reconciliation and the waiver worked. |

Not covered here: everything on a physical phone (rows 21 and 22 above).

## F. Part 2 §22: parcel handover (V26), 2026-12-12

Same setup as A: a new jar of the final code on port 8081, a new PostgreSQL 17 on 5434 migrated from empty to **V26**,
Redis on 6381, dev profile, relaxed OTP limits. The containers were deleted afterwards.

| Check | Result |
|---|---|
| Whole live suite (`flutter test --concurrency=1 test/live`) | **66 passed, 0 failed** (1 min 36 s): the 62 earlier tests unchanged, plus the 4 below |
| New live tests (`parcel_live_api_test.dart`) | 1. The guard logs a parcel (a retried save with the same `Idempotency-Key` returns the same parcel); only the resident gets the code, in the list and the detail; the arrival notification has no code and routes to the parcel; another flat gets 403 and `NOT_FLAT_RESIDENT`, the guard cannot ask for a code; a typing slip and a wrong code give the field errors; the right code with "collected by" closes it, with the history received / wrong code / collected; a second handover is `PARCEL_CLOSED`. 2. Five wrong codes block the code (`PARCEL_CODE_BLOCKED`, `codeBlocked` for resident and guard), a new code unblocks it and collects. 3. Return needs a reason and tells the flat. 4. A delivery the resident leaves at the gate is kept as a parcel with the company and package count and "Kept at …", and is handed over with its code |
| Rollback to the Part 1 backend | The committed Part 1 code was started on port 8082 against the V26 database, next to the current jar. Flyway warned that the schema (26) is newer than its migrations (22) and changed nothing. The guard logged a delivery and the resident left it at the gate on the old backend (no parcel made, as expected); the resident's home and the delivery list worked. The current backend then logged a parcel, the resident read its code and the guard handed it over |

Not covered here: everything on a physical phone (rows 23 and 24 above).
