# SafeGate backend test report (Part 1 and Part 2)

Run on 2026-12-11 on the development PC (Windows 11, Java 21, Maven wrapper, Docker for Testcontainers).
**Automated tests.** The external services (SMS providers, Firebase, Razorpay) were replaced by HTTP stubs or mocks;
none was called for real (no accounts yet).

## Result

`./mvnw test` (CI runs `./mvnw -B verify`, the same tests):

| Run | Database | Tests | Failures | Errors | Skipped | Test classes | Time |
|---|---|---|---|---|---|---|---|
| End of Part 1 | V22 | **378** | **0** | **0** | **0** | 51 | 7 min 35 s |
| After Part 2 §18 (maintenance billing) | V23 | **408** | **0** | **0** | **0** | 54 | 7 min 51 s |
| After Part 2 §17 (complaint chat) | V25 | **425** | **0** | **0** | **0** | 57 | 8 min 30 s (other test runs shared the PC; 6 min 36 s alone on V24) |
| After Part 2 §22 (parcel handover): the current code | V26 | **438** | **0** | **0** | **0** | 59 | about 7 min |

The integration tests (`*IT`) run against real PostgreSQL 17 and Redis 7 containers. Flyway migrates an empty database
to the newest version for them (V22 at the end of Part 1, V26 now), so every run also checks all migrations. Part 2 §18
added 3 test classes with 22 tests and 8 cases in `PermissionMatrixIT` (378 + 30 = 408), and changed 3 more classes;
§17 added 3 test classes with 13 tests and 4 cases in `PermissionMatrixIT` (408 + 17 = 425), and changed 2 more;
§22 added 2 test classes with 11 tests and 2 cases in `PermissionMatrixIT` (425 + 13 = 438), and changed 3 more
([Part 2 tests](#part-2-tests)). Part 1 added 10 test classes with 46 tests (41 classes
before, 51 now) and changed 11 existing ones. Three gained new cases (`NotificationIT`, `PermissionMatrixIT`, `RbacCatalogIT`); eight
were only updated for new constructor arguments or counts (five unit tests that build the SMS settings, which have two new
fields; `AuthServiceSelfSignupTest` for the audit service, `ParkingMigrationIT` for 23 resident permissions after
V18, `ApplicationStartupIT` for 12 append-only tables after V17).

## Coverage by test type

| Type the master prompt asks for | Where |
|---|---|
| Unit | `OtpServiceTest`, `OtpBypassTest`, `OtpTestNumbersTest`, `IndianSmsProvidersTest`, `TwilioErrorTest`, `PaymentConfigTest`, `RazorpayClientTest`, `NotificationDispatcherTest`, `FirebasePushSenderTest`, `ProductionSafetyCheckTest`, `FileSniffingTest`, `DomainRulesTest`, `PricingCalculatorTest`, `LateFeeScheduleTest`, `BillReceiptPdfTest`, `ComplaintChatPreviewTest`, … |
| Integration | every `*IT` (real database and Redis, full HTTP layer) |
| Authentication | `AuthFlowIT`, `OtpRateLimitIT`, `AuthAuditIT`, `AuthServiceSelfSignupTest`, OTP unit tests |
| Authorization | `PermissionMatrixIT` (76 role/endpoint checks; 64 at the end of Part 1), `FineGrainedPermissionsIT`, `ConfigurableRolesIT`, `RoleManagementIT`, `RbacCatalogIT`, plus refusal checks inside each feature IT |
| API | every `*IT` calls the HTTP API as the apps do |
| Payment | `OnlinePaymentIT`, `RazorpayClientTest`, `PaymentConfigTest`, `ParkingPaymentIT`, `MaintenanceBillIT`, `AdvancedBillingIT` (late fees, receipts, reconciliation) |
| Webhook | `OnlinePaymentIT` (signature-verified, idempotent Razorpay webhooks), `RazorpayClientTest` (signature checks) |
| Multi-society isolation | `CrossSocietyIsolationIT`, plus "another society" cases in `StaffRegistrationIT`, `VisitorPassIT`, `GateOfflineSyncIT`, `NotificationIT`, `AdvancedBillingIT`, `ComplaintChatIT` |
| Offline synchronization | `GateOfflineSyncIT` |
| Scheduled jobs | `AdvancedBillingIT` (billing job run at fixed society times: charges once, reminders in the daytime only), `OnlinePaymentIT` (payment reconciliation job), `RetentionIT` |
| Regression | the whole suite, run on the final code |

## Part 1 tests

| Feature | Test class (new or changed) | What it proves |
|---|---|---|
| 1 OTP | `IndianSmsProvidersTest` (new, 8) | MSG91 flow template; MSG91 errors sent with HTTP 200 still fail; Fast2SMS DLT route fills the template variables in order; Fast2SMS OTP route; refusals and non-Indian numbers fail; providers refuse to start without their settings; error texts mask phone numbers |
| 1 OTP (regression) | `OtpServiceTest` (7), `OtpBypassTest` (4), `OtpTestNumbersTest` (5), `ProductionSafetyCheckTest` (3): existing tests, only updated for the two new SMS settings | the OTP rules Part 1 kept still hold: only an HMAC of the code is stored; wrong code → attempts left; the 6th attempt is locked even with the right code; cooldown and hourly limits; a failed SMS discards the code; bypass and test numbers need valid codes; prod refuses mock SMS and fixed OTPs |
| 2 Push | `NotificationIT` (7, of which 2 new), `NotificationDispatcherTest` (5, existing) | **new:** the history shows whether the push reached a device; an office broadcast reaches one group of its own society only. **Existing (regression):** push after commit to registered devices; no device → kept in app, push `SKIPPED`; read state and ownership; preferences (approval requests always sent); devices removed only by their owner; retries with back-off; payload matches the Flutter handler; only a new SOS uses the emergency channel |
| 3 Payments | `OnlinePaymentIT` (new, 5) | a resident pays a bill and only a verified payment counts; confirmation later by refresh, webhook or the reconciliation job; money for a bill settled meanwhile is kept as `NEEDS_REFUND` and refunded by the office (residents and guards refused); a pending parking payment paid online activates the permit; closed, changed, failed and abandoned checkouts |
| 3 Payments | `RazorpayClientTest` (new, 5), `PaymentConfigTest` (new, 4) | order with basic auth and the server's amount; payment reads; capture and refunds; provider errors and outages become one error code; checkout and webhook signatures; payments off unless configured; test keys; incomplete or unknown settings refused; live keys need `PAYMENTS_LIVE_CONFIRMED` |
| 4 Domestic help | `StaffRegistrationIT` (new, 7) | new help waits for the office and only then works at the gate; one person stored once and linked to every flat that adds them; rejection reason, correction and resubmission; removal, and withdrawal with the last flat; registrations stay inside the resident's flats and society; limits per flat and per day; new categories |
| 5 Auth audit | `AuthAuditIT` (new, 3) | login, refresh and logout audited with society, role and device; wrong codes, lockouts and refused numbers audited; AUTH events left out of the default audit view but available on request |
| 6 QR passes | `VisitorPassIT` (new, 7) | one-time QR pass works once and only the flat sees the code; forged, tampered, foreign and malformed codes refused; multiple-entry pass admits one visit at a time until its entries are used; revoking a pass in use stops the next entry but lets the visitor leave; concurrent entries with one pass admit one person; validity window; entry limits validated |
| 7 Recurring | `RecurringVisitorPassIT` (new, 2) | a recurring pass works only on its days and hours; schedules across weeks are validated (90 days, a visit ahead) |
| 8 Offline | `GateOfflineSyncIT` (new, 4) | exits recorded offline are applied at their time and only once; every action is checked again and refusals are kept for the office; the same action sent twice at once is applied once; only guards send, batches validated |
| 10 Security | `DemoDataPurgeIT` (new, 1) | the demo purge script on a database with demo and real societies: dry run changes nothing; it refuses to run without the right confirmation and refuses a renamed (possibly real) society; the confirmed run removes only the demo societies (the real society's checksum is unchanged, shared accounts are kept); a second run finds nothing |
| 10 Security | `ApplicationStartupIT` (changed, 6), `RetentionIT` (unchanged, 1) | the application starts on V22 with 12 append-only history tables (V17 payment events added); nightly retention runs with the V22 indexes |
| RBAC | `PermissionMatrixIT` (64), `RbacCatalogIT` (10) (changed) | approving, rejecting or switching on a resident's registration needs `STAFF_APPROVE` (`STAFF_EDIT` is not enough); the new permissions are granted to the right built-in roles (office: `STAFF_APPROVE`, residents: `STAFF_REGISTER_OWN`) |

## Part 2 tests

### §18 Advanced maintenance billing (V23)

| Test class (new or changed) | What it proves |
|---|---|
| `LateFeeScheduleTest` (new, 10, unit) | the late fee rules without a database: the first charge comes the day after the grace period, counted from the issue day for a bill issued after its due date; monthly charges fall on the same day of later months (the month end when that day is missing); a charge missed for more than a week is skipped, never charged late; a percentage is of the unpaid charges, never of earlier late fees; nothing more is charged once the charges are paid; the cap counts waived fees too; bills due before the policy started and settled bills are never charged; residents see the coming charge until it is made; a waiver shrinks the bill and may leave it paid |
| `BillReceiptPdfTest` (new, 3, unit) | the PDF shows what was paid, for which flat, and what is left; text the standard PDF font cannot draw (Hindi letters, the ₹ sign) is replaced or left out instead of failing; amounts in words use lakh and crore |
| `AdvancedBillingIT` (new, 9) | through the HTTP API, with the billing job run at fixed society times: a late fee is charged once after the grace period, also when the job runs again, and the office can waive it (residents cannot; a fee already paid cannot be waived); monthly percentage fees stop at the cap; a policy never reaches back to older bills and bad settings are refused; reminders go out on the schedule days, once, in the daytime only, and not at all when the society turns them off; every payment has a receipt, also as a PDF (another flat and the guard refused, unknown receipt 404); the office's dues report flat by flat and the reconciliation with its mismatches; a second society sees none of it (receipts, waiver, payment register, dues, reconciliation) and keeps its own policy |
| `PermissionMatrixIT` (changed, 64 → 72) | each new billing action needs exactly its own permission: waiving a late fee (`BILL_WAIVE`), setting the policy (`BILL_SETTINGS_MANAGE`), and reading the settings, the payment register, a receipt, its PDF, the dues and the reconciliation (`BILL_VIEW`) |
| `RbacCatalogIT` (changed, 10) | `BILL_SETTINGS_MANAGE` exists (maintenance bills, MANAGE, society scope) and the built-in roles that approve waivers hold it: Super Admin, Society Admin, Treasurer |
| `OnlinePaymentIT` (changed, 5) | a verified online payment gets a receipt made out to the resident who paid, with no "received by", the amount and the balance after it |
| `ApplicationStartupIT` (changed, 6) | the application starts on V23 with 13 append-only tables (V23 receipts added) |

### §17 Complaint help-desk chat (V24, V25)

| Test class (new or changed) | What it proves |
|---|---|
| `ComplaintChatIT` (new, 9) | through the HTTP API: the flat and the office write to each other, and each side sees the other's read mark and its own unread count (in the chat, on the complaint list and in `GET /complaints/unread`); the conversation reads back in pages (`before`) and is polled forward (`after`); files are JPEG, PNG, WebP or PDF, at most 3 of 5 MB each, checked by content, and open through signed links; a message sent again with the same `clientId` is stored once; internal notes stay with the office (not in a resident's page, unread count or notifications); another flat and the guard are refused, staff with `COMPLAINT_VIEW` only read along; another society's office and residents get "not found", and its own chats stay apart; a resident who also handles complaints talks for their own flat and answers other flats for the office; a closed complaint takes internal notes only; each side is notified of the other's messages (assignee first, else everyone who handles complaints) |
| `ComplaintChatMigrationIT` (new, 1) | the upgrade of a database with comments, migrated to V23 and then to the newest version: old comments are numbered in the order they were written and get their side (internal notes and staff: office; current and former residents: resident); current residents start with them read; a message cannot be changed, its number is unique per complaint and its side is RESIDENT or OFFICE. V25: comments inserted the pre-V24 way (no number, no side) get the next number of their complaint and the right side, and a row that sets both keeps them |
| `ComplaintChatPreviewTest` (new, 3, unit) | the notification text: a short message as it is, a long one cut to 200 characters, a message with only files says "Sent a file" or "Sent 3 files" |
| `PermissionMatrixIT` (changed, 72 → 76) | reading the chat and marking it read need `COMPLAINT_VIEW`; answering and writing internal notes need `COMPLAINT_EDIT` |
| `CrossSocietyIsolationIT` (changed, 3) | another society's office and residents can neither read nor write a complaint's chat, nor mark it read |
| `ApplicationStartupIT` (changed, 6) | the application starts on the newest version with 14 append-only tables (V24 complaint messages added) |

### §22 Parcel handover (V26)

| Test class (new or changed) | What it proves |
|---|---|
| `ParcelIT` (new, 7) | through the HTTP API: a parcel logged by the guard is collected with the flat's code; only the flat's residents see the code (not the guard, the office or another flat, and never in a notification); the arrival and collection notifications; pending and history scopes; a second handover is refused. Wrong codes: a typing slip is not counted, 4 wrong tries count down, the 5th blocks the code and tells the flat, the right code is then refused until a resident gets a new one, the old code no longer works; only the flat's residents may ask for a new code. "Leave at gate" keeps a parcel with the delivery's company, package count and guard, an approved delivery does not. Return to the courier needs a reason. Guards off duty, residents and the office cannot log or hand over; another society's guard, office and residents see nothing and get 404; search by flat number and courier. A locker parcel (through the service the vendor adapter will call) is refused at the desk and collected once at the locker. Retention clears the description and the collector's name after 365 days and keeps waiting parcels as they are |
| `ParcelCodesTest` (new, 4, unit) | codes are 6 digits, the same each time, different per version, parcel and server secret, only the current one matches, spread over all values with leading zeros kept |
| `PermissionMatrixIT` (changed, 76 → 78) | listing and opening parcels in the office need `DELIVERY_LOG_VIEW` |
| `CrossSocietyIsolationIT` (changed, 3) | another society cannot read, log, hand over, return or re-code a parcel, and its lists never contain it |
| `ApplicationStartupIT` (changed, 6) | the application starts on the newest version with 15 append-only tables (V26 parcel history added) |
| `DemoDataPurgeIT` (unchanged code, 1) | the demo seed now makes parcels (with history) for deliveries left at the gate, and the purge removes them |

## Other checks done on 2026-12-11

| Check | Result |
|---|---|
| Flutter live API suite (57 tests) against the jar built today, migrated V1 to V22 on an empty database | 57 passed (see `END_TO_END_TEST_REPORT.md`) |
| Dashboard-facing endpoints on that jar: AUTH audit filter, pending staff, offline actions, society payments, broadcast | as specified (see `END_TO_END_TEST_REPORT.md`) |
| `deploy/restore.sh` on a copy of the production compose stack | 6 scenarios passed: truncated dump, unconfirmed run and foreign dump refused; exact restore of database and uploads; undo through the safety backup; failure inside the transaction rolled back |
| `scripts/cleanup/purge_demo_data.sql` on the scratch database (about 82,600 demo rows) | dry run changed nothing (whole-database checksum identical); refusals worked; confirmed run removed exactly the demo societies, a copied real-looking society was unchanged |
| V22 indexes in a rolled-back transaction on the scratch database | created; the planner used each one |
| Part 2 §18: Flutter live API suite (58 tests) against a jar of the final code, migrated V1 to V23 on an empty database | 58 passed, 1 min 33 s (`END_TO_END_TEST_REPORT.md`, section D) |
| Part 2 §17: Flutter live API suite (62 tests) against a jar migrated V1 to V24 on an empty database, and again after the same database was upgraded to V25 with its chat data | 62 passed both times (1 min 35 s; 2 min 36 s while the backend suite ran) (`END_TO_END_TEST_REPORT.md`, section E) |
| Part 2 §17: rollback to the Part 1 backend (the committed code, migrations up to V22) on the V25 database, next to the current backend | starts (Flyway: schema newer than its migrations, nothing changed); its comments get numbers and sides from V25 and show in the new chat, internal note hidden from the resident; a bill it issues gets the V23 line kind `CHARGE`; a payment it records shows in the new payment register and bill without a receipt |
| Part 2 §22 (2026-12-12): Flutter live API suite (66 tests) against a jar of the final code, migrated V1 to V26 on an empty database | 66 passed, 1 min 36 s (`END_TO_END_TEST_REPORT.md`, section F) |
| Part 2 §22: rollback to the Part 1 backend on the V26 database, next to the current backend | starts (Flyway: schema newer than its migrations, nothing changed); the guard logs a delivery and the resident leaves it at the gate (no parcel is made by the old code); the current backend then logs and hands over a parcel |
| Part 2 §18: receipt PDFs rendered to images and looked at (a real one from the live test server, one with very long values) | one defect found and fixed (the row after a wrapped value sat too close); checked again after the fix |

## Not covered

- Real SMS delivery, Firebase push to a device, and real Razorpay test-mode calls: need the provider accounts.
- Load and performance tests: not done in Part 1 or Part 2 so far. The billing job has not been timed on many
  societies with many bills. It handles at most 500 bills per society and step (late fees, each reminder day) in one
  run; the rest wait for the next run, 15 minutes later.
- The production database: never touched.

## All test classes (final run of 2026-12-12, after Part 2 §22)

| Class (`com.mygateapp.`) | Tests | Seconds |
|---|---|---|
| `amenities.AmenityBookingIT` | 4 | 69.344 |
| `ApplicationStartupIT` | 6 | 11.968 |
| `auth.AuthAuditIT` | 3 | 3.543 |
| `auth.AuthFlowIT` | 11 | 1.307 |
| `auth.OtpRateLimitIT` | 2 | 18.232 |
| `auth.service.AuthServiceSelfSignupTest` | 5 | 5.175 |
| `auth.service.OtpBypassTest` | 4 | 1.164 |
| `auth.service.OtpServiceTest` | 7 | 0.076 |
| `auth.service.OtpTestNumbersTest` | 5 | 0.025 |
| `auth.sms.IndianSmsProvidersTest` | 8 | 0.22 |
| `auth.sms.TwilioErrorTest` | 3 | 0.014 |
| `billing.AdvancedBillingIT` | 9 | 16.867 |
| `billing.BillReceiptPdfTest` | 3 | 0.108 |
| `billing.LateFeeScheduleTest` | 10 | 0.024 |
| `billing.MaintenanceBillIT` | 3 | 3.503 |
| `common.DomainRulesTest` | 24 | 0.363 |
| `common.gate.GateMovementPolicyTest` | 4 | 0.015 |
| `community.CommunityIT` | 8 | 9.608 |
| `complaints.ComplaintChatIT` | 9 | 11.926 |
| `complaints.ComplaintChatMigrationIT` | 1 | 7.005 |
| `complaints.service.ComplaintChatPreviewTest` | 3 | 0.006 |
| `config.ClockConfigTest` | 3 | 0.018 |
| `config.ProductionSafetyCheckTest` | 3 | 0.025 |
| `domesticstaff.StaffRegistrationIT` | 7 | 8.665 |
| `files.service.FileSniffingTest` | 3 | 0.006 |
| `flats.service.FlatNumberingTest` | 6 | 0.013 |
| `guards.GateOfflineSyncIT` | 4 | 4.6 |
| `maintenance.DemoDataPurgeIT` | 1 | 44.627 |
| `maintenance.RetentionIT` | 1 | 0.947 |
| `notifications.NotificationIT` | 7 | 4.858 |
| `notifications.push.FirebasePushSenderTest` | 3 | 1.205 |
| `notifications.service.NotificationDispatcherTest` | 5 | 1.295 |
| `onboarding.OnboardingIT` | 9 | 7.716 |
| `operations.SocietyOperationsIT` | 7 | 5.745 |
| `parcels.ParcelIT` | 7 | 5.221 |
| `parcels.service.ParcelCodesTest` | 4 | 0.049 |
| `parking.ParkingGateIT` | 14 | 10.217 |
| `parking.ParkingInventoryIT` | 10 | 7.096 |
| `parking.ParkingMigrationIT` | 1 | 6.642 |
| `parking.ParkingPaymentIT` | 8 | 12.27 |
| `parking.VehicleRegistrationIT` | 9 | 5.011 |
| `parkingpayment.service.PricingCalculatorTest` | 9 | 0.013 |
| `payments.config.PaymentConfigTest` | 4 | 0.21 |
| `payments.gateway.RazorpayClientTest` | 5 | 0.07 |
| `payments.OnlinePaymentIT` | 5 | 19.884 |
| `rbac.RoleManagementIT` | 8 | 8.266 |
| `reports.DashboardsAndReportsIT` | 4 | 2.846 |
| `residents.HouseholdIT` | 8 | 3.297 |
| `safety.SafetyIT` | 9 | 4.765 |
| `security.ConfigurableRolesIT` | 8 | 5.714 |
| `security.CrossSocietyIsolationIT` | 3 | 3.237 |
| `security.FineGrainedPermissionsIT` | 8 | 4.084 |
| `security.PermissionMatrixIT` | 78 | 9.668 |
| `security.RbacCatalogIT` | 10 | 0.243 |
| `society.CoreManagementIT` | 9 | 4.423 |
| `vehicle.VehicleNumbersTest` | 4 | 0.003 |
| `visitors.RecurringVisitorPassIT` | 2 | 1.806 |
| `visitors.VisitorPassIT` | 7 | 3.897 |
| `visitors.VisitorWorkflowIT` | 13 | 7.642 |
