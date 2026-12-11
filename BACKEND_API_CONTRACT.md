# SafeGate backend API contract

The API the Flutter app and the admin dashboard use. This file is the entry point. The endpoints that existed before
Part 1 are documented in [docs/api-contracts.md](docs/api-contracts.md) (catalogue, permissions, captured samples) and
[docs/PARKING_API_CONTRACTS.md](docs/PARKING_API_CONTRACTS.md). This file adds every endpoint and field that Part 1
added or changed. The running server also describes itself at `/swagger-ui.html` (development; off in production).

Updated 2026-12-11. Database version V22.

## Conventions (unchanged)

Base `https://<api host>/api/v1`, `Authorization: Bearer <accessToken>`, JSON without an envelope, UUID ids,
`UPPER_SNAKE_CASE` enums, ISO-8601 UTC instants. A user in several societies sends `X-Society-Id`. Pages:
`content, number, size, totalElements, totalPages, first, last, numberOfElements, empty` (`page`, `size` ≤ 100).
Errors: `{ "success": false, "code", "message", "errors": [{ "field", "message" }], "timestamp", "path" }`, and
`message` is safe to show. Records of another society answer 404. Optional `Idempotency-Key` on POST (24 h replay).
Details: [docs/api-contracts.md → Conventions](docs/api-contracts.md#conventions).

**Compatibility:** Part 1 removed or renamed nothing. Every new request field is optional, unless it belongs to a new
endpoint. Clients that ignore unknown response fields (Flutter and the dashboard both do) keep working.

## Part 1 endpoints at a glance

| Method | Path | Who | Feature |
|---|---|---|---|
| any | (all requests) optional headers `X-App-Version`, `X-Device-Platform` | app | 5 audit |
| GET | `/audit-logs?entityType=AUTH` | office (AUDIT_VIEW), super admin | 5 audit |
| POST | `/notifications/broadcast` | office (NOTICE_PUBLISH) | 2 push |
| GET | `/notifications` → new field `pushStatus` | everyone | 2 push |
| GET | `/payments/online/availability` | signed-in | 3 payments |
| POST | `/payments/online/orders` | resident | 3 payments |
| POST | `/payments/online/orders/{id}/verify` | the payer | 3 payments |
| POST | `/payments/online/orders/{id}/cancel` | the payer | 3 payments |
| GET | `/payments/online/orders/{id}[?refresh=true]` | the payer, office | 3 payments |
| GET | `/payments/online/orders[?society=true]` | own; office for the society | 3 payments |
| POST | `/payments/online/orders/{id}/refund` | office (BILL_WAIVE / PARKING_PAYMENT_MANAGE) | 3 payments |
| POST | `/payments/razorpay/webhook` | Razorpay (signature, no token) | 3 payments |
| GET | `/domestic-staff/mine` | resident | 4 domestic help |
| POST | `/domestic-staff/registrations` | resident (STAFF_REGISTER_OWN) | 4 domestic help |
| PUT | `/domestic-staff/registrations/{id}` | resident of the flat | 4 domestic help |
| DELETE | `/domestic-staff/{id}/flats/{flatId}` | resident of the flat | 4 domestic help |
| POST | `/domestic-staff/{id}/approve`, `/{id}/reject` | office (STAFF_APPROVE) | 4 domestic help |
| GET | `/domestic-staff?approval=PENDING` | office | 4 domestic help |
| POST | `/visitor-invitations` (also `/visitors/invites`) → new fields | resident | 6 QR, 7 recurring |
| POST | `/visitors/verify-pass` → accepts `qrCode` | guard | 6 QR |
| POST | `/visitors/{id}/entry` on a multiple-entry pass → creates a visit | guard | 6 QR |
| POST | `/gate/offline-actions` | guard | 8 offline |
| GET | `/gate/offline-actions` | guard, office (VISITOR_LOG_VIEW / GATE_LOG_VIEW) | 8 offline |

## 1. OTP sign-in (feature 1)

Endpoints unchanged (`/auth/request-otp`, `/auth/verify-otp`, `/auth/refresh`, `/auth/logout`, `/auth/me`). SMS now
goes through MSG91 or Fast2SMS (DLT) or Twilio, chosen by configuration. Limits: 6 digits, valid 5 minutes, 5 wrong
attempts lock the code, 30 s resend cooldown, 5 requests per number and 30 per IP per hour.

| Code | HTTP | When |
|---|---|---|
| `OTP_INVALID` | 400 | wrong code (`message` says how many attempts are left) |
| `OTP_EXPIRED` | 400 | expired, used, or unknown request |
| `OTP_LOCKED` | 400 | 5 wrong attempts: the code no longer works, even the right one; request a new code |
| `OTP_RATE_LIMITED` | 429 | cooldown or hourly limit (`Retry-After`) |
| `OTP_DELIVERY_FAILED` | 503 | the SMS provider refused or did not answer; the code was discarded |

## 2. Push notifications (feature 2)

Device registration is unchanged (`POST /devices`, `DELETE /devices/{idOrToken}`, several devices per user, removed at
logout; tokens Firebase rejects are deleted).

`GET /notifications` items have a new field `pushStatus`: `PENDING`, `SENT`, `FAILED`, `SKIPPED` (no device or push
turned off), or `null` (no push attempted). New type `DOMESTIC_HELP_UPDATE`.

`POST /notifications/broadcast` (NOTICE_PUBLISH)

```json
{ "societyId": "optional for single-society users", "audience": "ALL | RESIDENTS | GUARDS | STAFF",
  "title": "Water supply", "body": "No water 10:00-12:00 tomorrow." }
```

→ `200 { "recipients": 412 }`. Every active member of the audience in that society gets an in-app notification
(`ANNOUNCEMENT`) and a push on their registered devices. `STAFF` = office and committee roles.

`POST /notifications/test` → `204`: a test push to the caller's own devices.

## 3. Online payments (feature 3, V17)

The server decides every amount. A payment counts only after the server verified it: the checkout signature plus the
payment fetched from Razorpay, a signature-verified webhook, or the reconciliation job (every 5 minutes). The app's
callback alone never marks anything paid.

`GET /payments/online/availability` → `{ "available": true, "provider": "razorpay", "testMode": true }`
(`available: false, provider: null` when `PAYMENT_PROVIDER=none`; then creating, paying and refunding answer
`503 ONLINE_PAYMENT_UNAVAILABLE`, while the history still lists past orders).

`POST /payments/online/orders` → `201` order

```json
{ "purpose": "MAINTENANCE_BILL", "targetId": "<bill id>" }
{ "purpose": "PARKING_PAYMENT",  "targetId": "<pending parking payment id>" }
```

Only a resident of the bill's flat (or the parking payment's payer) may pay. An open checkout for the same target is
returned again instead of a second one. Errors: `409 BILL_SETTLED`, `409 NOTHING_TO_PAY`, `403 ACCESS_DENIED`,
`502 PAYMENT_PROVIDER_ERROR`.

Order (all order endpoints return it):

```json
{
  "id": "…", "purpose": "MAINTENANCE_BILL", "targetId": "…", "description": "Maintenance Dec 2026, A-1204",
  "amount": { "amount": "3500.00", "currency": "INR" },
  "status": "CREATED", "settlement": "NONE", "confirming": false,
  "provider": "razorpay", "providerOrderId": "order_…", "providerPaymentId": null, "method": null,
  "failureReason": null, "createdAt": "…", "paidAt": null, "refundedAmount": null, "refundedAt": null,
  "checkout": { "keyId": "rzp_test_…", "orderId": "order_…", "amount": 350000, "currency": "INR",
                "name": "SafeGate", "description": "…", "prefill": { "name": "…", "contact": "…", "email": null } },
  "history": [ { "status": "CREATED", "source": "APP", "detail": null, "occurredAt": "…" } ]
}
```

- `status`: `CREATED` (checkout open), `PAID`, `FAILED`, `CANCELLED`, `EXPIRED` (closed after `PAYMENT_ORDER_TTL`),
  `REFUND_PENDING`, `REFUNDED`.
- `settlement`: `NONE`, `APPLIED` (bill or parking payment updated), `NEEDS_REFUND` (money arrived for a target settled
  meanwhile: kept for the office to refund, never lost).
- `checkout` is present only while the order is open; it is exactly what Razorpay Checkout needs (`amount` in paise).
- `history[].source`: `APP`, `CHECKOUT`, `WEBHOOK`, `RECONCILIATION`, `OFFICE`, `SYSTEM`.
- `confirming: true`: the payer finished, but Razorpay has not confirmed the money yet. Poll
  `GET /payments/online/orders/{id}?refresh=true`.

`POST /payments/online/orders/{id}/verify` with what Checkout returned:

```json
{ "providerPaymentId": "pay_…", "providerOrderId": "order_…", "signature": "…" }
```

→ order (`PAID`, or `confirming: true`). `400 PAYMENT_SIGNATURE_INVALID` when the signature does not match.

`POST /payments/online/orders/{id}/cancel` with an optional body
`{ "reason": "DISMISSED | FAILED", "code": "…", "description": "…" }`: the checkout was closed or failed. A payment that
went through anyway still counts.

`GET /payments/online/orders?society=false&purpose=&status=&settlement=&page=&size=`: the caller's history. With
`society=true` (BILL_VIEW or PARKING_LOG_VIEW), the whole society's.

`POST /payments/online/orders/{id}/refund` `{ "reason": "…" }`: office only, for `NEEDS_REFUND` orders.

`POST /payments/razorpay/webhook`: no token. Verified with `X-Razorpay-Signature` (HMAC of the raw body). Idempotent
per `X-Razorpay-Event-Id`. A bad signature gets `401 PAYMENT_WEBHOOK_REJECTED`. Events: `payment.authorized`,
`payment.captured`, `payment.failed`, `order.paid`, `refund.created`, `refund.processed`, `refund.failed`.

A confirmed payment is also recorded on the bill or parking payment with method `ONLINE`. Cash, UPI, cheque and bank
transfer recorded by the office work as before.

## 4. Domestic help registered by residents (feature 4, V18)

Staff responses have new fields: `approvalStatus` (`PENDING`, `APPROVED`, `REJECTED`, `CANCELLED`),
`registeredFlat`, `registeredBy`, `submittedAt`, `decidedAt`, `rejectionReason`. Residents see only their own flats in
`assignedFlats`. New categories: `CLEANER`, `BABYSITTER`, `CARETAKER`.

`POST /domestic-staff/registrations` (resident, one of their flats)

```json
{ "flatId": "…", "name": "Sunita Devi", "mobile": "9876512345", "category": "MAID", "workingSince": "2025-04-01" }
```

→ `{ "outcome": "SUBMITTED | LINKED | LINKED_PENDING | ALREADY_ADDED", "staff": { …StaffResponse } }`

- `SUBMITTED`: new to the society, waits for the office (inactive, cannot be checked in).
- `LINKED`: the society already approved this mobile number; linked to the flat at once, with the name the society has
  on record. One person is one record per society.
- `LINKED_PENDING`: someone else already registered them; the flat joins that registration.
- People the office deactivated cannot be added by residents.

Limits: 5 open registrations per flat (`409 STAFF_REGISTRATION_LIMIT`), 20 people per flat (`409 STAFF_FLAT_LIMIT`),
10 additions per resident per day (`429 STAFF_ADD_LIMIT`).

`PUT /domestic-staff/registrations/{id}` (same body without `flatId`): correct a pending registration or resubmit a
rejected one. `409 STAFF_REGISTRATION_CLOSED` once approved.

`DELETE /domestic-staff/{id}/flats/{flatId}` → `204`: remove the person from the resident's flat. Removing an open
registration from its last flat withdraws it (`CANCELLED`).

`GET /domestic-staff/mine`: the help of the caller's flats, any approval status. Attendance:
`GET /domestic-staff/{id}/attendance` (unchanged).

Office: `GET /domestic-staff?approval=PENDING`, `POST /domestic-staff/{id}/approve`
`{ "passNumber": "optional", "note": "optional" }`, `POST /domestic-staff/{id}/reject` `{ "reason": "required" }`. The
resident is notified (`DOMESTIC_HELP_UPDATE`).

## 5. Authentication audit (feature 5)

Recorded in `audit_logs` with `entityType = "AUTH"`: `OTP_REQUESTED`, `OTP_REQUEST_REFUSED`, `OTP_VERIFY_FAILED`,
`ACCOUNT_LOCKED`, `LOGIN_SUCCESS`, `LOGIN_FAILURE`, `TOKEN_REFRESHED`, `TOKEN_REUSE_DETECTED`, `SESSION_EXPIRED`,
`SESSION_REVOKED`, `LOGOUT`. Each row has the user (when known), society, time and IP. Its details hold the role,
masked mobile (`******0100`), device (`X-Device-Platform`, `X-App-Version`, user agent) and session id. OTP codes,
tokens and full numbers are never written.

`GET /audit-logs` leaves AUTH rows out unless asked: `GET /audit-logs?entityType=AUTH` or `?action=LOGIN_FAILURE`.

## 6. QR visitor passes (feature 6, V19)

`POST /visitor-invitations` (alias `POST /visitors/invites`) takes new optional fields:

```json
{ "name": "Ravi Kumar", "mobile": "9876500077", "type": "GUEST", "flatId": "…", "purpose": "Visit",
  "validFrom": "2026-12-12T04:30:00Z", "validUntil": "2026-12-12T16:30:00Z",
  "entryMode": "SINGLE | MULTIPLE", "maxEntries": 5 }
```

`entryMode` defaults to `SINGLE` (one entry, as before). `MULTIPLE` admits the visitor again and again inside the
window, at most `maxEntries` times (2-100; omit for no limit).

Visitor responses have new fields: `entryMode`, `maxEntries`, `entriesUsed`, `entriesLeft`, `qrCode` (signed pass,
only for residents of the flat; null for passes created before V19), `passId` (a visit made with a multiple-entry pass
points to its pass), `recurrenceDays`, `dailyStart`, `dailyEnd`.

`POST /visitors/verify-pass` (guard on duty) takes either the 6-digit code or the scanned QR text:

```json
{ "passCode": "482913" }
{ "qrCode": "<text read from the QR code>" }
```

Every scan is checked by the server (signature, society, status, window, entries left, nobody inside). The QR code
alone never lets anyone in. Answers: the pass (`200`), or `404 INVITE_NOT_FOUND` (unknown, forged, tampered or from
another society), `400 VALIDATION_FAILED` (not a SafeGate code at all, e.g. too long or neither field given),
`400 INVITE_NOT_VALID_NOW`, `400 INVITE_EXPIRED`, `400 INVITE_CANCELLED` (revoked),
`409 INVITE_ALREADY_USED`, `409 INVITE_ENTRIES_USED`, `409 VISITOR_ALREADY_INSIDE`.

`POST /visitors/{id}/entry`: for a `MULTIPLE` pass, each entry creates a new visit (`passId` = the pass), which is
returned; the guard records the exit on that visit. Only one visit of a pass can be inside at a time, and concurrent
scans admit one person. Revoking (`POST /visitors/{id}/cancel`) stops the next entry; someone already inside can
still leave.

## 7. Recurring invitations (feature 7, V20)

The same invitation call with a weekly schedule (this makes it a `MULTIPLE` pass):

```json
{ "name": "Tutor", "mobile": "9876500078", "type": "SERVICE", "flatId": "…",
  "validFrom": "2026-12-14T00:00:00Z", "validUntil": "2027-01-31T18:29:59Z",
  "recurrenceDays": ["MONDAY", "WEDNESDAY", "FRIDAY"], "dailyStart": "16:00", "dailyEnd": "18:00" }
```

Daily, weekly or custom schedules all use `recurrenceDays`, so every day is all seven. The visitor can enter only on
those days between `dailyStart` and `dailyEnd` (society time), between `validFrom` and `validUntil`. Rules: dates span
at most 90 days and start within 30 days; `dailyEnd` is after `dailyStart` (no windows across midnight); at least one
visit must still be ahead. Cancelling stops all future days; the pass expires automatically after `validUntil`.

## 8. Guard offline mode (feature 8, V21)

Only exits can wait for the network. Entries, pass checks and approvals always need the server, so offline mode
never lets anyone in.

`POST /gate/offline-actions` (guard)

```json
{ "actions": [
  { "clientActionId": "9f1c2d3e-4b5a-6789-abcd-ef0123456789", "type": "VISITOR_EXIT",
    "targetId": "<visitor id>", "occurredAt": "2026-12-11T09:12:00Z" } ] }
```

At most 100 actions. `type`: `VISITOR_EXIT`, `DELIVERY_EXIT`, `STAFF_EXIT`. `clientActionId` is made on the phone
(8-64 letters, digits, `-`, `_`), and sending it again changes nothing. `occurredAt` older than 24 hours is refused
(`OFFLINE_ACTION_TOO_OLD`); a time in the future is applied as now.

→ `200 { "results": [ { "clientActionId": "…", "outcome": "APPLIED | ALREADY_DONE | REJECTED", "duplicate": false,
"appliedAt": "…", "code": null, "message": null } ] }`, in request order. Each action is checked again on the server
(society, rights, the person's state); a refused action carries its `code`, for example `VISITOR_NOT_INSIDE`.

`GET /gate/offline-actions?outcome=&page=&size=`: what was recorded offline, newest first, with `guardName`,
`gateId`, `occurredAt`, `appliedAt`, `receivedAt`, `outcome`, `code`, `message`.

## 9. Production behaviour worth knowing (feature 10)

- Access tokens last 15 minutes. Refresh tokens rotate on every use; reusing an old one revokes the session
  (`REFRESH_TOKEN_REUSED`). Every request checks that the user is active and the session is not revoked.
- `GET /actuator/health` (liveness and readiness) is public; everything else needs a token.
- Uploads: at most 5 MB; the file type is checked from its content (images and PDF only).
