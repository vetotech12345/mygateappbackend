# SafeGate feature gap analysis (Part 1)

Each requirement of the master prompt's Part 1 (sections 5 to 16, numbered here in the order of section 36), with its status when Part 1 started (code at backend `7b81548` and
Flutter `a73ebbf`, read on 2026-12-07) and now (2026-12-11, uncommitted work in both projects).

Statuses, as the master prompt defines them: **Fully implemented**, **Partially implemented**, **Missing**,
**Requires external integration**, **Requires improvement**, **Requires testing**. "Requires testing" below
always means tests on a physical device or against the real provider; all code has automated tests.

## 1. Real OTP SMS authentication (master prompt §5)

| Requirement | At start | Now |
|---|---|---|
| MSG91 or Fast2SMS behind a configurable provider | Missing (Twilio and mock only) | Fully implemented (MSG91 flow API, Fast2SMS DLT/OTP routes, Twilio kept). Requires external integration (DLT + account) |
| Generation, sending, verification, expiry | Fully implemented | unchanged |
| Resend cooldown, maximum attempts | Fully implemented (30 s, 5 attempts) | unchanged |
| DLT sender id and template configuration | Missing | Fully implemented (`SMS_SENDER_ID`, `SMS_TEMPLATE_ID`, `SMS_ROUTE`) |
| Rate limiting | Fully implemented | unchanged |
| Provider error handling | Partially (Twilio) | Fully implemented (HTTP-200 errors, refusals, outages; numbers masked in logs; code discarded) |
| Secure OTP storage | Fully implemented (HMAC only) | unchanged |
| Remove the production OTP bypass | Bypass switch present (commit `7b81548`) | **Kept on the owner's decision (2026-12-07).** Off by default, code only from the environment, loud startup warning. Must stay off in production (`PRODUCTION_DEPLOYMENT_CHECKLIST.md`). |
| Authentication audit events | Missing | Fully implemented (feature 5) |
| Flutter: OTP login, verification, resend timer, invalid/expired codes, network errors, secure token storage, session expiry, logout, navigation | Fully implemented | unchanged; error texts translated; debug log no longer prints request bodies |
| Real SMS on a phone | — | Requires testing |

## 2. Firebase push notifications (§6)

| Requirement | At start | Now |
|---|---|---|
| Firebase Admin SDK | Fully implemented | unchanged. Requires external integration (Firebase project, service account) |
| Token registration and refresh, several devices, removal at logout | Fully implemented | unchanged |
| Individual notifications | Fully implemented | unchanged |
| Role-based and society-wide notifications | Missing | Fully implemented (`POST /notifications/broadcast` to `ALL`, `RESIDENTS`, `GUARDS` or `STAFF`, the office and committee; own society only) |
| History and delivery status | Partially (history only) | Fully implemented (`pushStatus` per notification) |
| Retries, invalid token cleanup | Fully implemented | unchanged |
| Flutter: FCM, permission, token registration, foreground/background/terminated handling, deep links, history and unread count | Fully implemented | unchanged; new type `DOMESTIC_HELP_UPDATE` deep-links to the person |
| Module events: visitor approval request, approved, rejected, arrival; deliveries; SOS; notices; bills; complaints; domestic help attendance; parking; gate passes; amenity bookings | Fully implemented | plus domestic help registration decisions (new) |
| Delivery to real phones | — | Requires testing |

## 3. Razorpay online payments (§7)

| Requirement | At start | Now |
|---|---|---|
| Order creation with the amount computed by the server | Missing | Fully implemented |
| Signature verification; webhook with verification and idempotency | Missing | Fully implemented |
| Success, failure, pending (confirming) states; transaction history | Missing | Fully implemented |
| Duplicate payment prevention | Missing | Fully implemented (one open checkout per target; extra money kept as `NEEDS_REFUND`) |
| Reconciliation; refund status | Missing | Fully implemented (job every 5 minutes; office refunds) |
| Society-level financial records | Partially (cash/UPI recorded by the office) | Fully implemented (orders per society, payments recorded with method `ONLINE`). The office screen is a dashboard task. |
| Flutter: Pay now for maintenance, parking and outstanding dues; success, failure, cancellation screens; history; status refresh | Missing | Fully implemented |
| Cash and manual UPI preserved | Fully implemented | unchanged |
| Settlement model and live keys | — | Owner decided: one platform account. Requires external integration (onboarding, keys) and confirmation before live (`PAYMENTS_LIVE_CONFIRMED`) |
| Real checkout on a phone | — | Requires testing |

## 4. Resident domestic help registration (§8)

| Requirement | At start | Now |
|---|---|---|
| Resident self-registration with office approval and status | Missing (office only) | Fully implemented (pending → approved / rejected with reason → resubmit; withdrawn with the last flat) |
| Staff profile management, flat association, attendance history | Fully implemented (office) | residents now link and unlink their own flats |
| Duplicate prevention | Partially (unique mobile per society) | Fully implemented (a known person is linked, never stored twice) |
| Categories maid, cook, driver, cleaner, babysitter, caretaker, other | Partially (no cleaner, babysitter, caretaker) | Fully implemented |
| Authorization and society isolation | Fully implemented | extended to registrations, with limits per flat and per day |
| Flutter: add screen, category, details, photo, submission, approval status, list, remove, attendance | Partially (list and attendance) | Fully implemented |
| Office approval screen | — | Dashboard task (`REACT_ADMIN_PENDING_TASKS.md`) |

## 5. Authentication audit logs (§9)

| Requirement | At start | Now |
|---|---|---|
| Login success and failure, OTP requested, OTP verification failure, logout, session expiry, token refresh, lockout | Missing | Fully implemented (11 event types, `entityType=AUTH`) |
| Role, society, timestamp, device | Missing | Fully implemented (device from `X-Device-Platform`, `X-App-Version`, user agent) |
| Never log OTPs, passwords, tokens | Fully implemented in logs | Fully implemented in the audit too (numbers masked); checked on the running jar |
| Flutter: sign-in and logout reach the backend correctly | Fully implemented | sends the device headers |

## 6. QR visitor passes (§10)

| Requirement | At start | Now |
|---|---|---|
| Secure QR generation, unique references | Missing (6-digit codes) | Fully implemented (signed with a server key, nothing usable stored) |
| Validation API, expiry, cancellation/revocation, entry/exit, history | Partially (6-digit code only) | Fully implemented (`verify-pass` takes the QR text; the server checks every scan) |
| One-time and multiple-entry passes | Partially (one-time only) | Fully implemented (limit 2-100 or none; one visit inside at a time) |
| Duplicate scan prevention | Partially | Fully implemented (concurrent scans admit one person) |
| Flutter resident: create, show QR, share QR, validity, history, cancel | Partially (code, no QR) | Fully implemented (QR shared as an image) |
| Flutter guard: scanner, camera permission, valid/invalid/expired/revoked states, entry and exit, manual code | Partially (manual code only) | Fully implemented. Camera scanning requires testing on phones |

## 7. Recurring visitor invitations (§11)

| Requirement | At start | Now |
|---|---|---|
| Daily, weekly, custom, selected weekdays | Missing | Fully implemented (any set of weekdays; daily = all seven) |
| **Monthly** | Missing | **Partially implemented**: a pass can run on chosen weekdays for up to 90 days (12 weeks in the app). "The same date every month" is not supported. Needs an owner decision on what "monthly" means. |
| Start and end dates, visiting hours, cancellation, automatic expiry | Missing | Fully implemented (window in society time; no windows across midnight) |
| Flutter: creation, date/time and weekday selection, list, details, cancel, guard verification | Missing | Fully implemented |
| Flutter: **edit** an invitation | Missing | **Missing**: cancel and create a new pass instead. Needs a decision on what may change once a pass has been used. |

## 8. Guard offline mode and synchronization (§12)

| Requirement | At start | Now |
|---|---|---|
| Sync API, batches, client-generated ids, idempotency, duplicate prevention, conflict detection, server-side authorization, original and received times, history, per-record results | Missing | Fully implemented |
| Which actions may wait | — | Defined: **exits only** (visitor, delivery, domestic help). Entries, pass checks and approvals always need the server, so revoked passes and approvals are never bypassed. |
| Flutter: connectivity detection, online/offline indicator, persistent queue, offline exit recording, automatic sync, manual retry, pending count, failures, duplicates, restart recovery | Partially (connectivity only) | Fully implemented. Real networks require testing on phones |
| Office view of offline actions | — | Dashboard task |

## 9. Hindi and English (§13)

| Requirement | At start | Now |
|---|---|---|
| Complete localization, all resident and guard screens | Partially (guard screens) | Fully implemented (1,984 messages in both languages) |
| Language in Settings, remembered | Fully implemented | unchanged |
| Validation, error and dialog texts | Partially | **Partially implemented**: every text the app owns is translated (its validation, dialog and general error messages). Specific reasons written by the server (for example "Please wait 30 seconds before requesting a new code") and the texts of notifications created by the server are shown in English. Translating them needs the app to map the server's error codes to its own texts, and the server to store notification texts per language or as codes. |
| Wording review by a native speaker | — | Requires testing |

## 10. Production security (§14)

| Requirement | At start | Now |
|---|---|---|
| JWT, refresh tokens, authorization, society isolation, rate limiting, input validation, CORS, SQL injection protection, environment secrets, upload security, exception handling, health checks, secure logging | Fully implemented (reviewed) | unchanged |
| Database indexing | Requires improvement (nightly clean-up scanned whole tables) | Fully implemented (V22) |
| Backup and restoration | Partially (backups, no restore procedure) | Fully implemented (`deploy/restore.sh`, tested on a copy of the stack) |
| Demo data cleanup script with dry run | Missing | Fully implemented (`scripts/cleanup/purge_demo_data.sql`, dry run by default, never automatic) |
| Flutter: token storage, session, logout cleanup, role navigation, error handling, permissions | Fully implemented | unchanged |
| Flutter: HTTPS | Requires improvement (release fell back to an `http://` emulator address) | Fully implemented (production builds require `https://`) |
| Flutter: sensitive local data | Requires improvement (Android auto-backup on) | Fully implemented (backup and device transfer off) |
| Flutter: debug logs | Requires improvement (request bodies printed in debug) | Fully implemented |

## 11 and 12. Regression testing and Android release (§15)

| Requirement | At start | Now |
|---|---|---|
| Backend and Flutter regression | — | Done: 378 backend tests, 327 Flutter tests, 57 live API tests, all passing |
| Application id | `com.example.mygateapp` | `com.safegate.app` (confirmed by the owner) |
| Display name, permissions, version, production URL, signing configuration | Partially | Fully implemented / reviewed (`ANDROID_RELEASE_CHECKLIST.md` in the Flutter repo) |
| App icon, adaptive icon, splash | Template | **Missing**: needs SafeGate artwork |
| Firebase configuration | — | Requires external integration |
| Release APK and AAB | Built locally before | Built by CI; on this PC blocked by Windows Smart App Control on 2026-12-11 (last local release APK: 2026-12-05) |
| In-app account deletion (Google Play and App Store rule, not in the master prompt) | Missing | **Missing**: needs an owner decision on record retention |

## Real device and poor network testing (§16)

Not done yet: needs phones and provider accounts. The plan with 18 checks is in `END_TO_END_TEST_REPORT.md`.
