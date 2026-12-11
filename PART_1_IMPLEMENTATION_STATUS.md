# SafeGate Part 1 implementation status

Updated 2026-12-11. Part 1 of the master prompt (sections 5 to 16), built in the order of section 36.

**State of the work**
- All Part 1 code is in the working trees of the backend (branch `newfeature`) and the Flutter app (branch
  `feature/flutter-phase2`). **Nothing is committed** (the owner commits and merges), nothing is deployed, and no live
  database was touched.
- The React admin dashboard is unchanged: `git status` is clean at `cab09a6`, checked on 2026-12-11. What it needs is
  in `REACT_ADMIN_PENDING_TASKS.md`.
- Tests: 378 backend tests, 327 Flutter tests and 57 live API tests, all passing (see the three test reports).
- **Not tested yet:** real SMS, real Firebase push, real Razorpay checkout, and the app on physical phones.
- **Part 2 has not started.** It needs the owner's approval (`PART_2_IMPLEMENTATION_STATUS.md`).

## Summary

| # | Feature (master prompt §) | Completion status | Still open |
|---|---|---|---|
| 1 | Real OTP SMS (§5) | Implemented, automated tests pass. **Requires external integration** (DLT registration, MSG91 or Fast2SMS account) | OTP bypass kept on the owner's decision; must be off in production |
| 2 | Firebase push (§6) | Implemented, automated tests pass. **Requires external integration** (Firebase project) and device testing | none in code |
| 3 | Razorpay payments (§7) | Implemented, automated tests pass with a Razorpay stub. **Requires external integration** (test keys, then merchant onboarding and `PAYMENTS_LIVE_CONFIRMED`) | Office screens for online payments and refunds (React) |
| 4 | Domestic help registration (§8) | Implemented, tests pass | Office approval screen (React); the current staff page can approve by switching a person on |
| 5 | Authentication audit (§9) | Implemented, tests pass | AUTH filter in the React audit page |
| 6 | QR visitor passes (§10) | Implemented, tests pass. **Requires testing** of camera scanning on phones | none in code |
| 7 | Recurring invitations (§11) | **Partially implemented**: weekly schedules on any days, daily hours, up to 90 days | "Monthly on a date" and editing a pass need owner decisions |
| 8 | Guard offline mode (§12) | Implemented for exits (entries always need the server, by design), tests pass. **Requires testing** on real networks | Office page for offline actions (React) |
| 9 | Hindi and English (§13) | Implemented for every text the app owns (1,984 messages). **Partially**: texts written by the server stay English | Native-speaker review |
| 10 | Production security (§14) | Implemented, tests pass | OTP bypass deviation (see feature 1) |
| 11 | Regression testing | Done: everything passes | Physical-device tests (plan in `END_TO_END_TEST_REPORT.md`) |
| 12 | Android release (§15) | **Partially**: permanent id `com.safegate.app`, permissions, signing, backups, HTTPS guard done | Artwork (icon, adaptive icon, splash), Firebase file, signing secrets, release build through CI, in-app account deletion |

## Deviations from the master prompt (for the owner's attention)

| Master prompt | What was done | Why |
|---|---|---|
| §5 "Remove production OTP bypass" | **Kept** (commit `7b81548`, off by default) | Owner's decision of 2026-12-07 ("keep it as it is"). While it is on, anyone with the code can sign in as any user, administrators included. `PRODUCTION_DEPLOYMENT_CHECKLIST.md` requires it off. |
| §11 "Monthly" schedules, "edit" of invitations | Not built | "Monthly" needs a definition (same date every month? which week?), and so does editing (what may change after a pass was used?). Today: weekly passes up to 90 days; cancel and recreate to change one. |
| §12 "Offline visitor entry and exit recording where permitted" | Exits only | An entry offline would skip the checks the master prompt forbids skipping: approval, revoked or used-up passes, the society's rules. Exits cannot let anyone in. |
| §13 error messages in both languages | The app's own texts only | Specific reasons written by the server and notification texts are English. This needs server-side work (codes or texts per language). |
| §15 release APK and AAB | Not built on this PC | Windows Smart App Control blocked the Flutter SDK's unsigned `gen_snapshot.exe` on this PC on 2026-12-11 (the last release APK built here is dated 2026-12-05). The Flutter CI workflow builds both on Linux. Bypassing the Windows policy was not attempted. |
| (not in the master prompt) account deletion | Not built | Google Play and the App Store require in-app account deletion for apps that create accounts. The owner must decide what happens to society records first. |

## Per-feature report

Paths are relative to `src/main/java/com/mygateapp/` in the backend and `lib/` in the Flutter app, unless shown
otherwise. "New" files did not exist before; the others were changed.

### 1. Real OTP SMS authentication (§5)

| Item | Detail |
|---|---|
| Existing status | OTP flow complete (HMAC storage, 5 attempts, 30 s cooldown, hourly limits, Redis, fail closed); Twilio and mock only; OTP bypass just added |
| Backend files | new: `auth/sms/Msg91SmsSender.java`, `auth/sms/Fast2SmsSender.java`. Changed: `auth/sms/SmsProviders.java`, `config/AppProperties.java`, `application.yml`, `src/test/resources/application-test.yml`, `.env.example`, `deploy/app.env.example`, `deploy/bootstrap-hostinger.sh`, `deploy/deploy-hostinger.sh` (refuses placeholder SMS settings per provider), `.github/workflows/ci.yml` |
| Flutter files | none specific (sign-in texts translated under feature 9) |
| APIs | unchanged (`POST /auth/request-otp`, `POST /auth/verify-otp`); provider failures answer `503 OTP_DELIVERY_FAILED` |
| Database | none (OTP state is in Redis) |
| Dependencies | none (HTTP calls with the existing client) |
| Tests executed | `IndianSmsProvidersTest` (8, new); OTP regression: `OtpServiceTest` (7), `OtpBypassTest` (4), `OtpTestNumbersTest` (5), `ProductionSafetyCheckTest` (3), `AuthFlowIT` (11), `OtpRateLimitIT` (2); every Flutter live test signs in through the real OTP endpoints |
| Results | all passed |
| External integration | DLT registration (entity, sender id, OTP template), an MSG91 or Fast2SMS account; settings `SMS_PROVIDER`, `SMS_API_KEY`, `SMS_SENDER_ID`, `SMS_TEMPLATE_ID`, `SMS_ROUTE` (`EXTERNAL_INTEGRATION_SETUP.md`) |
| Remaining | OTP bypass must be off in production; real SMS delivery not tested |
| Completion | Implemented; requires external integration |

### 2. Firebase push notifications (§6)

| Item | Detail |
|---|---|
| Existing status | Firebase Admin SDK sender, device tokens, outbox with retries, notification history and deep links already worked |
| Backend files | changed: `notifications/controller/NotificationController.java`, `notifications/dto/DeviceDtos.java` (broadcast request, audiences), `notifications/dto/NotificationResponse.java` (`pushStatus`), `notifications/enums/NotificationType.java` (`DOMESTIC_HELP_UPDATE`), `notifications/repository/OutboxRepository.java`, `notifications/service/NotificationService.java` |
| Flutter files | changed: `features/notifications/application/notification_routing.dart`, `features/notifications/domain/app_notification.dart`, `features/notifications/presentation/notification_ui.dart`, `features/profile/presentation/screens/notification_settings_screen.dart` |
| APIs | new `POST /notifications/broadcast` (`ALL`, `RESIDENTS`, `GUARDS`, `STAFF`; own society; `NOTICE_PUBLISH`); `GET /notifications` gains `pushStatus` |
| Database | none |
| Dependencies | none |
| Tests executed | `NotificationIT` (7, 2 new), `NotificationDispatcherTest` (5); Flutter notification parsing and routing in `domestic_help_registration_test`; live: notification list, unread count, mark read; running jar: broadcast to guards (2 recipients), guard refused |
| Results | all passed |
| External integration | Firebase project with Android app `com.safegate.app`; `google-services.json` in the app build; service account JSON on the server (`SAFEGATE_FIREBASE_JSON_B64`); `ENABLE_PUSH=true` for the app build |
| Remaining | delivery to real phones (foreground, background, closed app, SOS sound) not tested |
| Completion | Implemented; requires external integration and device testing |

### 3. Razorpay online payments (§7)

| Item | Detail |
|---|---|
| Existing status | none; the office recorded cash and UPI payments by hand |
| Backend files | new (13): `payments/config/PaymentConfig.java`, `PaymentProperties.java`; `payments/controller/OnlinePaymentController.java`; `payments/dto/OnlinePaymentDtos.java`; `payments/entity/OnlinePaymentOrder.java`, `OnlinePaymentOrderEvent.java`, `PaymentWebhookEvent.java`; `payments/gateway/RazorpayClient.java`, `RazorpayGateway.java`; three repositories; `payments/service/OnlinePaymentService.java`. Changed: `billing/service/MaintenanceBillService.java`, `parkingpayment/service/OnlinePaymentGateway.java`, `parkingpayment/service/ParkingPaymentService.java`, `parking/dto/ParkingDtos.java`, `security/SecurityConfig.java` (webhook path), `exception/ErrorCode.java`, `application.yml`, `.env.example`, deploy files, CI |
| Flutter files | new: `features/payments/` (8 files: domain, repository, Razorpay checkout launcher, providers, Pay now, result and history screens), `android/app/proguard-rules.pro`. Changed: `features/billing/presentation/screens/bill_detail_screen.dart`, `features/parking/presentation/resident/paid_parking_screen.dart`, `permits_screen.dart`, `features/parking/presentation/shared/payment_receipt_screen.dart`, `features/resident/presentation/screens/services_screen.dart`, router, API endpoints |
| APIs | new: `GET /payments/online/availability`; `POST /payments/online/orders`, `/{id}/verify`, `/{id}/cancel`, `/{id}/refund`; `GET /payments/online/orders[/{id}]`; `POST /payments/razorpay/webhook` |
| Database | V17: `online_payment_orders`, `online_payment_order_events` (append-only), `payment_webhook_events` |
| Dependencies | Flutter `razorpay_flutter ^1.4.7`; backend none |
| Tests executed | `OnlinePaymentIT` (5), `RazorpayClientTest` (5), `PaymentConfigTest` (4), regression `MaintenanceBillIT` (3), `ParkingPaymentIT` (8); Flutter `online_payment_test` (9), `online_payment_flows_test` (7); running jar with payments off: availability `false`, history, refund refused |
| Results | all passed |
| External integration | Razorpay account (one platform account, owner's decision), test keys, webhook secret and URL; before live: merchant onboarding, settlement model and `PAYMENTS_LIVE_CONFIRMED=true` |
| Remaining | real checkout (test mode) on a phone; React screens for society payments and refunds |
| Completion | Implemented; requires external integration |

### 4. Resident domestic help registration (§8)

| Item | Detail |
|---|---|
| Existing status | office-only registration, flat assignments, guard check-in and attendance; no cleaner, babysitter or caretaker categories |
| Backend files | changed: `domesticstaff/controller/DomesticStaffController.java`, `domesticstaff/dto/StaffDtos.java`, `domesticstaff/entity/DomesticStaff.java`, `domesticstaff/entity/StaffFlatAssignment.java`, `domesticstaff/repository/StaffAssignmentRepository.java`, `StaffRepository.java`, `domesticstaff/service/DomesticStaffService.java`, `security/Permission.java`, `exception/ErrorCode.java`, notification type |
| Flutter files | new: `features/domestic_help/presentation/screens/staff_registration_screen.dart`. Changed: the domestic help data, domain and presentation files, `shared/models/lookup_item.dart`, `shared/services/reference_data/reference_data.dart`, `mock/mock_backend.dart`, router |
| APIs | new: `GET /domestic-staff/mine`, `POST /domestic-staff/registrations`, `PUT /domestic-staff/registrations/{id}`, `DELETE /domestic-staff/{id}/flats/{flatId}`, `POST /domestic-staff/{id}/approve` and `/reject`, `GET /domestic-staff?approval=PENDING` |
| Database | V18: approval and decision columns on `domestic_staff`, who assigned and ended each flat link, permissions `STAFF_APPROVE` and `STAFF_REGISTER_OWN` |
| Dependencies | none |
| Tests executed | `StaffRegistrationIT` (7), `PermissionMatrixIT` (64, new approval cases), `RbacCatalogIT` (10); Flutter `domestic_help_registration_test` (7), `domestic_help_flows_test` (6); live: registration and linking (V18), guard check-in and check-out |
| Results | all passed |
| External integration | none |
| Remaining | office approval screen in React |
| Completion | Implemented |

### 5. Authentication audit logs (§9)

| Item | Detail |
|---|---|
| Existing status | business actions audited; no sign-in events |
| Backend files | new: `audit/service/AuthAuditService.java`. Changed: `auth/service/AuthService.java`, `auth/service/RefreshTokenService.java`, `audit/controller/AuditController.java`, `audit/repository/AuditLogRepository.java` |
| Flutter files | changed: `core/network/api_client.dart` (sends `X-App-Version` and `X-Device-Platform`) |
| APIs | `GET /audit-logs?entityType=AUTH`; AUTH events are left out of the default view |
| Database | none (`audit_logs`, details as JSON) |
| Dependencies | none |
| Tests executed | `AuthAuditIT` (3); running jar: 30 sign-in events with masked numbers and nothing that looks like an OTP or token; resident refused |
| Results | all passed |
| External integration | none |
| Remaining | AUTH filter in the React audit page |
| Completion | Implemented |

### 6. QR visitor passes (§10)

| Item | Detail |
|---|---|
| Existing status | one-time invitations with a 6-digit code |
| Backend files | new: `visitors/service/VisitorPassCodec.java`. Changed: `visitors/controller/VisitorController.java`, `visitors/dto/VisitorDtos.java`, `visitors/entity/Visitor.java`, `visitors/enums/VisitorEnums.java`, `visitors/repository/VisitorRepository.java`, `visitors/service/VisitorService.java`, `reports/service/DashboardService.java`, `exception/ErrorCode.java` |
| Flutter files | new: `features/visitors/application/pass_check.dart`, `features/visitors/presentation/screens/scan_pass_screen.dart`, `features/visitors/presentation/widgets/camera_pass_scanner.dart`. Changed: visitor domain, DTO, repository and data source, `invite_visitor_screen.dart`, `visitor_detail_screen.dart`, `invite_code_card.dart`, `visitor_card.dart`, `guard_approvals_screen.dart`, `features/guard/presentation/screens/guard_entry_hub_screen.dart`, `features/service_visit/presentation/screens/new_service_visit_screen.dart`, router |
| APIs | invitations gain `entryMode`, `maxEntries`, `qrCode`, `entriesUsed`; `POST /visitors/verify-pass` accepts the QR text; entry on a multiple-entry pass creates a visit |
| Database | V19: `entry_mode`, `max_entries`, `entries_used`, `qr_nonce`, `pass_id` on `visitors` |
| Dependencies | Flutter `qr_flutter ^4.1.0`, `mobile_scanner ^7.5.0` |
| Tests executed | `VisitorPassIT` (7), regression `VisitorWorkflowIT` (13); Flutter `visitor_pass_test` (14, with feature 7), `visitor_pass_flows_test` (6), `resident_extras_flows_test` (1 changed); live: QR pass for many entries |
| Results | all passed |
| External integration | none |
| Remaining | camera scanning on phones (light, focus, permission prompt); `JWT_SECRET` rotation makes existing QR codes invalid (their 6-digit codes keep working) |
| Completion | Implemented; requires device testing |

### 7. Recurring visitor invitations (§11)

| Item | Detail |
|---|---|
| Existing status | none |
| Backend files | changed: `visitors/entity/Visitor.java`, `visitors/dto/VisitorDtos.java`, `visitors/service/VisitorService.java`, `reports/service/DashboardService.java` (expected visitors only on scheduled days) |
| Flutter files | changed: `features/visitors/presentation/screens/invite_visitor_screen.dart`, `features/visitors/presentation/visitor_ui.dart`, visitor domain and DTO, `core/utils/formatters.dart` |
| APIs | invitations gain `recurrenceDays`, `dailyStart`, `dailyEnd` |
| Database | V20: `recurrence_days`, `daily_start`, `daily_end` on `visitors` |
| Dependencies | none |
| Tests executed | `RecurringVisitorPassIT` (2); Flutter schedule tests in `visitor_pass_test` and `visitor_pass_flows_test`; live: recurring pass |
| Results | all passed |
| External integration | none |
| Remaining | "monthly on a date" and editing a pass (owner decisions) |
| Completion | Partially implemented |

### 8. Guard offline mode and synchronization (§12)

| Item | Detail |
|---|---|
| Existing status | connectivity banner and a read cache only |
| Backend files | new: `guards/controller/GateOfflineController.java`, `guards/dto/GateSyncDtos.java`, `guards/entity/GateOfflineAction.java`, `guards/repository/GateOfflineActionRepository.java`, `guards/service/GateOfflineSyncService.java`. Changed: `security/AccessService.java` (an action done earlier in a shift may be sent after the shift), `visitors/service/VisitorService.java`, `deliveries/service/DeliveryService.java`, `domesticstaff/service/DomesticStaffService.java` (exits at their original time), `exception/ErrorCode.java` |
| Flutter files | new: `features/gate_sync/` (4 files: action model, queue storage and sender, providers, pending strip). Changed: `app/app.dart`, `core/errors/app_exception.dart` (`SavedOfflineException`), `features/visitors/application/visitor_providers.dart`, `features/deliveries/application/delivery_providers.dart`, `features/domestic_help/application/domestic_help_providers.dart`, `l10n/l10n.dart` |
| APIs | new `POST /gate/offline-actions` (batches up to 100, a client id per action, a result per action), `GET /gate/offline-actions` |
| Database | V21: `gate_offline_actions` |
| Dependencies | none |
| Tests executed | `GateOfflineSyncIT` (4); Flutter `gate_sync_test` (6), `gate_offline_flows_test` (3); live: offline exits applied once with refusals; running jar: office sees 1 applied and 1 refused action |
| Results | all passed |
| External integration | none |
| Remaining | airplane mode, weak signal and reconnection on phones; office page in React |
| Completion | Implemented (exits; entries need the server by design); requires device testing |

### 9. Hindi and English localization (§13)

| Item | Detail |
|---|---|
| Existing status | Hindi for guard screens only (893 messages); residents always English |
| Backend files | none |
| Flutter files | `l10n/app_en.arb`, `l10n/app_hi.arb` and the generated localizations (1,984 messages each); `app/locale_controller.dart` (residents may choose Hindi); `features/profile/presentation/widgets/resident_settings.dart` (language setting); in all, 115 of the 141 changed Dart files under `lib/` (outside `lib/l10n`) moved fixed English texts to translated ones, many of them alongside the feature changes above; `docs/LOCALIZATION.md` |
| APIs | none |
| Database | none |
| Dependencies | none |
| Tests executed | `l10n_test` (every message in both languages), `guard_accessibility_test` (guard screens in both languages, two text sizes), `resident_hindi_layout_test` (new: every resident screen in Hindi at 1.0 and 1.3), `network_and_language_test` (resident switches to Hindi and back) |
| Results | all passed |
| External integration | none |
| Remaining | server-written texts are English; a native speaker should review the wording |
| Completion | Implemented for app texts; partially for server texts |

### 10. Production security (§14)

| Item | Detail |
|---|---|
| Existing status | strong base (JWT checks per request, rotating refresh tokens, RBAC, society isolation, rate limits, upload checks, prod startup checks); gaps listed in `EXISTING_SYSTEM_ANALYSIS.md` |
| Backend files | new: `src/main/resources/db/migration/V22__indexes_for_cleanup_jobs.sql`, `deploy/restore.sh`, `scripts/cleanup/purge_demo_data.sql` and its `README.md`. Changed: `deploy/backup.sh` (comment), `deploy/README.md`, `.github/workflows/ci.yml` (copies `restore.sh` to the server), `docs/database.md` |
| Flutter files | new: `app/misconfigured_build_app.dart`, `android/app/src/main/res/xml/data_extraction_rules.xml`. Changed: `core/config/app_config.dart`, `app/bootstrap.dart` (production builds need `https://`), `core/network/api_client.dart` (no request bodies in debug logs), `android/app/src/main/AndroidManifest.xml` (backups off) |
| APIs | none |
| Database | V22: indexes for the nightly clean-up jobs |
| Dependencies | none |
| Tests executed | `DemoDataPurgeIT` (1, new), `ApplicationStartupIT` (6), `RetentionIT` (1), `ProductionSafetyCheckTest` (3), `CrossSocietyIsolationIT` (3); `restore.sh` in 6 scenarios on a copy of the stack; purge script on the scratch database (about 82,600 demo rows); V22 in a rolled-back transaction; Flutter `app_config_test` (1 new), `misconfigured_build_test` (1) |
| Results | all passed |
| External integration | none |
| Remaining | OTP bypass deviation; the demo purge runs only when the owner decides, by hand, after a backup |
| Completion | Implemented |

### 11. Backend and Flutter regression testing

Backend `./mvnw test`: 378 tests, 0 failures. Flutter `flutter analyze`: no issues; `flutter test`: 327 passed;
live API suite against the Part 1 jar on a new database: 57 passed. Details in `BACKEND_TEST_REPORT.md`,
`FLUTTER_TEST_REPORT.md` (Flutter repository) and `END_TO_END_TEST_REPORT.md`.

### 12. Android release preparation (§15)

| Item | Detail |
|---|---|
| Done | application id and namespace `com.safegate.app` (confirmed by the owner); `MainActivity.kt` moved to the new package; display name SafeGate; permissions reviewed; R8 rules for Razorpay; backups off; production URL guard; release signing through `key.properties` and CI secrets; iOS camera and photo texts updated; `ANDROID_RELEASE_CHECKLIST.md` and `IOS_RELEASE_CHECKLIST.md` (Flutter repository) |
| Built | debug APK (merged manifest checked) |
| Not built here | release APK and AAB (Windows Smart App Control); the Flutter CI workflow builds both |
| Needs the owner | app icon, adaptive icon and splash artwork; Firebase `google-services.json`; upload key and its 4 CI secrets; Play Console listing and data safety form; account deletion decision |
| Completion | Partially implemented |

## Configuration the owner must provide before launch

See `ENVIRONMENT_VARIABLES.md`, `EXTERNAL_INTEGRATION_SETUP.md` and `PRODUCTION_DEPLOYMENT_CHECKLIST.md`:
1. DLT-approved SMS provider settings.
2. Firebase project files.
3. Razorpay test keys, then the live confirmation.
4. `OTP_BYPASS_ENABLED=false` in production.
5. The app's `API_BASE_URL`, `PRIVACY_URL` and `TERMS_URL`.
6. Signing secrets.
7. Artwork.
