# SafeGate backend test report (Part 1)

Run on 2026-12-11 on the development PC (Windows 11, Java 21, Maven wrapper, Docker for Testcontainers).
**Automated tests.** The external services (SMS providers, Firebase, Razorpay) were replaced by HTTP stubs or mocks;
none was called for real (no accounts yet).

## Result

`./mvnw test` (CI runs `./mvnw -B verify`, the same tests):

| Tests | Failures | Errors | Skipped | Test classes | Time |
|---|---|---|---|---|---|
| **378** | **0** | **0** | **0** | 51 | 7 min 35 s |

The integration tests (`*IT`) run against real PostgreSQL 17 and Redis 7 containers. Flyway migrates an empty database
to V22 for them, so every run also checks all migrations. Part 1 added 10 test classes with 46 tests (41 classes
before, 51 now) and changed 11 existing ones. Three gained new cases (`NotificationIT`, `PermissionMatrixIT`, `RbacCatalogIT`); eight
were only updated for new constructor arguments or counts (five unit tests that build the SMS settings, which have two new
fields; `AuthServiceSelfSignupTest` for the audit service, `ParkingMigrationIT` for 23 resident permissions after
V18, `ApplicationStartupIT` for 12 append-only tables after V17).

## Coverage by test type

| Type the master prompt asks for | Where |
|---|---|
| Unit | `OtpServiceTest`, `OtpBypassTest`, `OtpTestNumbersTest`, `IndianSmsProvidersTest`, `TwilioErrorTest`, `PaymentConfigTest`, `RazorpayClientTest`, `NotificationDispatcherTest`, `FirebasePushSenderTest`, `ProductionSafetyCheckTest`, `FileSniffingTest`, `DomainRulesTest`, `PricingCalculatorTest`, … |
| Integration | every `*IT` (real database and Redis, full HTTP layer) |
| Authentication | `AuthFlowIT`, `OtpRateLimitIT`, `AuthAuditIT`, `AuthServiceSelfSignupTest`, OTP unit tests |
| Authorization | `PermissionMatrixIT` (64 role/endpoint checks), `FineGrainedPermissionsIT`, `ConfigurableRolesIT`, `RoleManagementIT`, `RbacCatalogIT`, plus refusal checks inside each feature IT |
| API | every `*IT` calls the HTTP API as the apps do |
| Payment | `OnlinePaymentIT`, `RazorpayClientTest`, `PaymentConfigTest`, `ParkingPaymentIT`, `MaintenanceBillIT` |
| Webhook | `OnlinePaymentIT` (signature-verified, idempotent Razorpay webhooks), `RazorpayClientTest` (signature checks) |
| Multi-society isolation | `CrossSocietyIsolationIT`, plus "another society" cases in `StaffRegistrationIT`, `VisitorPassIT`, `GateOfflineSyncIT`, `NotificationIT` |
| Offline synchronization | `GateOfflineSyncIT` |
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

## Other checks done on 2026-12-11

| Check | Result |
|---|---|
| Flutter live API suite (57 tests) against the jar built today, migrated V1 to V22 on an empty database | 57 passed (see `END_TO_END_TEST_REPORT.md`) |
| Dashboard-facing endpoints on that jar: AUTH audit filter, pending staff, offline actions, society payments, broadcast | as specified (see `END_TO_END_TEST_REPORT.md`) |
| `deploy/restore.sh` on a copy of the production compose stack | 6 scenarios passed: truncated dump, unconfirmed run and foreign dump refused; exact restore of database and uploads; undo through the safety backup; failure inside the transaction rolled back |
| `scripts/cleanup/purge_demo_data.sql` on the scratch database (about 82,600 demo rows) | dry run changed nothing (whole-database checksum identical); refusals worked; confirmed run removed exactly the demo societies, a copied real-looking society was unchanged |
| V22 indexes in a rolled-back transaction on the scratch database | created; the planner used each one |

## Not covered

- Real SMS delivery, Firebase push to a device, and real Razorpay test-mode calls: need the provider accounts.
- Load and performance tests: not done in Part 1.
- The production database: never touched.

## All test classes (2026-12-11)

| Class (`com.mygateapp.`) | Tests | Seconds |
|---|---|---|
| `ApplicationStartupIT` | 6 | 9.469 |
| `amenities.AmenityBookingIT` | 4 | 44.96 |
| `auth.AuthAuditIT` | 3 | 2.473 |
| `auth.AuthFlowIT` | 11 | 1.336 |
| `auth.OtpRateLimitIT` | 2 | 14.70 |
| `auth.service.AuthServiceSelfSignupTest` | 5 | 2.904 |
| `auth.service.OtpBypassTest` | 4 | 2.186 |
| `auth.service.OtpServiceTest` | 7 | 0.093 |
| `auth.service.OtpTestNumbersTest` | 5 | 0.055 |
| `auth.sms.IndianSmsProvidersTest` | 8 | 0.329 |
| `auth.sms.TwilioErrorTest` | 3 | 0.015 |
| `billing.MaintenanceBillIT` | 3 | 7.371 |
| `common.DomainRulesTest` | 24 | 0.251 |
| `common.gate.GateMovementPolicyTest` | 4 | 0.012 |
| `community.CommunityIT` | 8 | 10.24 |
| `config.ClockConfigTest` | 3 | 0.007 |
| `config.ProductionSafetyCheckTest` | 3 | 0.007 |
| `domesticstaff.StaffRegistrationIT` | 7 | 12.63 |
| `files.service.FileSniffingTest` | 3 | 0.012 |
| `flats.service.FlatNumberingTest` | 6 | 0.037 |
| `guards.GateOfflineSyncIT` | 4 | 10.78 |
| `maintenance.DemoDataPurgeIT` | 1 | 72.26 |
| `maintenance.RetentionIT` | 1 | 0.992 |
| `notifications.NotificationIT` | 7 | 5.367 |
| `notifications.push.FirebasePushSenderTest` | 3 | 0.857 |
| `notifications.service.NotificationDispatcherTest` | 5 | 1.030 |
| `onboarding.OnboardingIT` | 9 | 6.870 |
| `operations.SocietyOperationsIT` | 7 | 8.625 |
| `parking.ParkingGateIT` | 14 | 38.72 |
| `parking.ParkingInventoryIT` | 10 | 17.99 |
| `parking.ParkingMigrationIT` | 1 | 17.01 |
| `parking.ParkingPaymentIT` | 8 | 13.98 |
| `parking.VehicleRegistrationIT` | 9 | 9.079 |
| `parkingpayment.service.PricingCalculatorTest` | 9 | 0.053 |
| `payments.OnlinePaymentIT` | 5 | 38.13 |
| `payments.config.PaymentConfigTest` | 4 | 0.501 |
| `payments.gateway.RazorpayClientTest` | 5 | 0.060 |
| `rbac.RoleManagementIT` | 8 | 16.22 |
| `reports.DashboardsAndReportsIT` | 4 | 7.332 |
| `residents.HouseholdIT` | 8 | 7.037 |
| `safety.SafetyIT` | 9 | 8.971 |
| `security.ConfigurableRolesIT` | 8 | 9.253 |
| `security.CrossSocietyIsolationIT` | 3 | 5.046 |
| `security.FineGrainedPermissionsIT` | 8 | 6.727 |
| `security.PermissionMatrixIT` | 64 | 14.85 |
| `security.RbacCatalogIT` | 10 | 0.277 |
| `society.CoreManagementIT` | 9 | 3.943 |
| `vehicle.VehicleNumbersTest` | 4 | 0.005 |
| `visitors.RecurringVisitorPassIT` | 2 | 1.840 |
| `visitors.VisitorPassIT` | 7 | 3.740 |
| `visitors.VisitorWorkflowIT` | 13 | 6.936 |
