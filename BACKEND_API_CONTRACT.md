# SafeGate backend API contract

The API the Flutter app and the admin dashboard use. This file is the entry point. The endpoints that existed before
Part 1 are documented in [docs/api-contracts.md](docs/api-contracts.md) (catalogue, permissions, captured samples) and
[docs/PARKING_API_CONTRACTS.md](docs/PARKING_API_CONTRACTS.md). This file adds every endpoint and field that Part 1
and Part 2 added or changed (Part 2 starts at [section 10](#10-advanced-maintenance-billing-part-2-18-v23)). The running
server also describes itself at `/swagger-ui.html` (development; off in production).

Updated 2026-12-11. Database version V25.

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

## 10. Advanced maintenance billing (Part 2 §18, V23)

Late fees, bill reminders, a receipt for every payment (also as a PDF), payment history, dues and reconciliation.
Nothing was removed or renamed: the new bill and summary fields are additions, and late fees are ordinary bill lines,
so `total`, `paid` and the balance stay correct for apps that do not know about them.

| Method | Path | Who |
|---|---|---|
| GET | `/maintenance-bills/settings` | office (BILL_VIEW) |
| PUT | `/maintenance-bills/settings` | office (BILL_SETTINGS_MANAGE, new) |
| POST | `/maintenance-bills/late-fees/{id}/waive` | office (BILL_WAIVE) |
| GET | `/maintenance-bills/payments?from=&to=&method=&page=&size=` | resident (own flats), office (whole society) |
| GET | `/maintenance-bills/receipts/{id}` | resident of the flat (BILL_VIEW_OWN), office (BILL_VIEW) |
| GET | `/maintenance-bills/receipts/{id}/pdf` | the same |
| GET | `/maintenance-bills/dues?towerId=&page=&size=` | office (BILL_VIEW) |
| GET | `/maintenance-bills/reconciliation?from=&to=` | office (BILL_VIEW) |
| GET | `/maintenance-bills/{id}` and the lists → new fields below | as before |
| GET | `/maintenance-bills/summary` → new `overdueAmount`, `lateFees` | as before |

### Late fee and reminder settings

`PUT /maintenance-bills/settings`

```json
{ "lateFeeType": "FLAT", "lateFeeAmount": "100", "lateFeePercent": null, "lateFeeGraceDays": 5,
  "lateFeeRepeat": "ONCE", "lateFeeCap": null, "lateFeeEffectiveFrom": null,
  "remindersEnabled": true, "reminderDays": [-3, 0, 7] }
```

- `lateFeeType`: `NONE` (the default for every society: no late fees), `FLAT` (`lateFeeAmount`, 1 to 100000) or
  `PERCENT` (`lateFeePercent`, 0.01 to 25, of the bill's unpaid charges; never of earlier late fees).
- `lateFeeGraceDays` (0 to 90, default 0): the first fee is charged on the day after the due date plus the grace
  days. A bill issued after its due date counts from its issue day instead.
- `lateFeeRepeat`: `ONCE`, or `MONTHLY` (again on the same day of each later month while the bill is unpaid).
- `lateFeeCap` (optional, 1 or more): the most late fees one bill can get in total; waived fees count. For `FLAT` it
  cannot be smaller than the fee.
- `lateFeeEffectiveFrom`: bills due before this day never get a late fee. Leave it out for today (or for the current
  start day when the terms do not change); a day in the past is refused.
- `reminderDays` (up to 6, -30 to 60): days relative to the due date (negative = before) on which the flat is reminded
  of an unpaid bill, between 09:00 and 21:00 society time, once per bill and day. Duplicates are removed and the list
  is sorted. `remindersEnabled: false` turns reminders off; enabled reminders need at least one day.
- → `200` the settings, with `updatedAt`. `GET` answers the same shape (the defaults when the society never saved any).
  Every change is audited (`BILLING_SETTINGS_UPDATED`). New terms apply from the next run of the billing job; fees
  already charged never change.

The billing job runs every 15 minutes (`APP_JOBS_BILLING_DELAY`, when `JOBS_ENABLED`). It charges each fee once, also
after a restart; if the server was down, fees missed in the last 7 days are caught up and older ones are skipped.

### Late fees on a bill

Bill responses gain:

```json
"lines": [ { "label": "Maintenance", "amount": { "amount": "4500.00", "currency": "INR" }, "kind": "CHARGE" },
           { "label": "Late fee (Dec 2026)", "amount": { … }, "kind": "LATE_FEE" } ],
"payments": [ { "id": "…", "amount": { … }, "paidAt": "…", "method": "UPI", "reference": "…",
                "receiptId": "…", "receiptNumber": "GREENWOOD-MR-2026-1001" } ],
"lateFees": [ { "id": "…", "chargeNo": 1, "chargedOn": "2026-11-21", "amount": { … }, "percent": "2.00",
                "base": { … }, "status": "ACTIVE", "waivedAt": null, "waiveNote": null } ],
"upcomingLateFee": { "chargeOn": "2026-12-21", "amount": { … }, "percent": "2.00", "monthly": true }
```

`lateFees` lists every fee, waived ones included (`status` `ACTIVE | WAIVED`); `percent` and `base` (the unpaid
charges it was applied to) are null for a flat fee. A waived fee's line leaves the bill. `upcomingLateFee` is the fee
the bill gets if it is still unpaid on `chargeOn`; it is null when none is coming (no policy, bill settled, cap
reached, a one-time fee already charged, or a bill due before the policy started). A resident is notified when a fee
is added or waived; both appear under `MAINTENANCE_BILL` notifications that open the bill.

`GET /maintenance-bills/summary` adds `overdueAmount` (what is left of the overdue bills) and `lateFees` (late fees,
not waived, included in `outstanding`).

`POST /maintenance-bills/late-fees/{id}/waive` with optional `{ "note": "First delay" }` (200 characters) → `200` the
bill. `409 BILL_LATE_FEE_NOT_WAIVABLE` when the fee is already waived or the payments already cover it;
`409 BILL_SETTLED` when the whole bill was waived; `404 BILL_LATE_FEE_NOT_FOUND`. Audited as `BILL_LATE_FEE_WAIVED`.

### Receipts

Every payment, recorded by the office or paid online, gets exactly one receipt, numbered per society
`{SOCIETY CODE}-MR-{year}-{n}` from 1001 (V23 gave existing payments receipts in payment order). Receipts never
change (a database trigger refuses updates).

`GET /maintenance-bills/receipts/{id}` →

```json
{ "id": "…", "receiptNumber": "GREENWOOD-MR-2026-1001", "issuedAt": "…", "societyName": "Greenwood Residency",
  "societyAddress": "1 MG Road, Pune, Maharashtra 411001", "flatId": "…", "flatLabel": "A-101",
  "payerName": "Aarav Mehta", "billId": "…", "billNumber": "GRW/2026-11/A-101", "billPeriod": "2026-11-01",
  "amount": { … }, "method": "ONLINE", "reference": "pay_…", "paidAt": "…", "billTotal": { … },
  "balanceAfter": { … }, "receivedBy": null }
```

`payerName` is the resident who paid online (null when the office recorded the payment); `receivedBy` is the office
user who recorded it (null for online payments). `balanceAfter` is what was left on the bill right after the payment.

`GET /maintenance-bills/receipts/{id}/pdf` → `200 application/pdf` (A4), `Content-Disposition: attachment;
filename="<receipt number>.pdf"`, `Cache-Control: no-store`. Errors are JSON as usual (send
`Accept: application/pdf, application/json`). Both receipt endpoints answer `404 BILL_RECEIPT_NOT_FOUND` for an
unknown receipt or one of another society, and `403 ACCESS_DENIED` to a resident asking for another flat's receipt.
The PDF shows the society's name and address, the receipt, flat, bill, payment and balance, the amount in words and
"This is a computer-generated receipt and needs no signature." It has no registration number or signatory, because
societies do not record them yet. The PDF uses the standard PDF font, which draws English letters only: Hindi
(Devanagari) parts of a name or address are left out and ₹ is written "Rs.". The receipt JSON keeps the full text, and
the app shows it there. A PDF in Hindi needs an embedded Unicode font (not yet done).

### Payment history, dues and reconciliation

`GET /maintenance-bills/payments` → a page of `{ id, billId, billNumber, period, flat, amount, paidAt, method,
reference, receiptId, receiptNumber }`, newest first. Residents get their own flats' payments; the office gets the
society's. Optional filters: `from`, `to` (society dates) and `method`.

`GET /maintenance-bills/dues` → `{ outstanding, overdue, lateFees, flatsWithDues, flats }`, where `flats` is a page of
`{ flat, unpaidBills, outstanding, overdue, lateFees, oldestDueDate }`, largest dues first. `towerId` narrows it to
one tower.

`GET /maintenance-bills/reconciliation?from=2026-11-01&to=2026-11-30` (default: this month so far; at most 366 days)
→ `{ from, to, billsIssued, billed, lateFeesCharged, lateFeesWaived, billsWaived, waivedAmount, collected:
[ { method, payments, amount } ], collectedTotal, online: { paidOrders, paidAmount, applied, appliedAmount,
needsRefund, needsRefundAmount, refunded, refundedAmount }, mismatches: [ { type, reference, amount, paidAt, orderId,
paymentId, billId } ] }`. `billed` counts the charges of bills issued in the period, without late fees. Mismatch
types: `ORDER_NOT_RECORDED` (the provider confirmed an online payment but no payment is on the bill),
`PAYMENT_WITHOUT_ORDER` (an `ONLINE` payment without a confirmed order) and `NEEDS_REFUND` (money received for a bill
that was settled meanwhile); at most 200 are listed.

## 11. Complaint help-desk chat (Part 2 §17, V24)

The flat that raised a complaint and the society office write to each other inside the complaint: text, photos and
PDFs, read marks and unread counts. The office can also add internal notes that residents never see. Older clients
keep working: the complaint's existing comments are the same conversation (V24 numbered them), `POST
/complaints/{id}/comments` still works, and the changed responses only gain fields.

| Method | Path | Who |
|---|---|---|
| GET | `/complaints/{id}/messages?before=&after=&size=` | residents of the complaint's flat (COMPLAINT_VIEW_OWN), office (COMPLAINT_VIEW) |
| POST | `/complaints/{id}/messages` (JSON, or multipart with files) | residents of the flat; office staff who may reply (COMPLAINT_EDIT) |
| POST | `/complaints/{id}/messages/read` | anyone who may read the chat |
| GET | `/complaints/unread` | residents (their flats' complaints; others get zeros) |
| GET | `/complaints`, `/complaints/{id}` → new `unreadMessages`; `comments[]` → new `number`, `side`, `attachments` | as before |

Guards and other roles without complaint access get 403. A complaint of another flat answers 403 ("This complaint
belongs to another flat."), and one of another society 404.

### Reading and polling

`GET /complaints/{id}/messages` →

```json
{ "messages": [ { "id": "…", "number": 2, "side": "OFFICE", "author": { "id": "…", "name": "Sana Shaikh" },
                  "body": "The plumber will come at 4 PM.", "internal": false,
                  "attachments": [ { "id": "…", "url": "<signed link>", "contentType": "image/jpeg",
                                     "name": "leak.jpg", "sizeBytes": 81234 } ],
                  "createdAt": "2026-12-11T10:30:00Z", "mine": false, "clientId": null } ],
  "hasMore": false, "lastNumber": 2, "read": { "mine": 1, "office": 2, "residents": 0 }, "unread": 1,
  "side": "RESIDENT", "canSend": true, "status": "IN_PROGRESS" }
```

- Messages come oldest first and are numbered 1, 2, 3 … per complaint in the order the server stored them.
  Residents never see internal notes, so the numbers they see can skip.
- No cursor: the newest `size` messages (default 30, at most 100); `hasMore` means older ones exist.
  `before=N`: the `size` messages before number N (reading back). `after=N`: the messages after N (polling);
  `hasMore` then means more than `size` new ones are waiting. Both cursors, `before` < 1 or `after` < 0 → 400.
- `lastNumber` is the newest number the caller may see. While the chat is open, poll with `after=lastNumber`
  (the app does it every 5 seconds while it is in front); the notifications below cover the rest of the time.
- `read` holds read positions as message numbers (0 = nothing): the caller's, the office's (anyone of it) and the
  flat's other residents'. A resident's message counts as seen by the office when `read.office >= number`.
- `unread` counts the messages of others after the caller's read position. `side` is the side the caller talks
  for: `RESIDENT` for residents of the flat (also when they hold an office role), `OFFICE` for staff.
- `canSend` is false when the complaint is `CLOSED`, and for staff who may only read (COMPLAINT_VIEW without
  COMPLAINT_EDIT). `mine` marks the caller's messages; `clientId` is returned only on those.
- Attachment links are signed and work without a token for 1 hour (`app.files.url-ttl`). Reading the
  conversation again gives fresh links.

### Sending

`POST /complaints/{id}/messages` with `{ "body": "…", "clientId": "<uuid>", "internal": false }` (JSON), or as
multipart: part `data` holding that JSON (the body may then be empty) and up to 3 parts `files`. Answer: 201 with the
message.

- `clientId` is a new random UUID from the app for each message. Sending the same one again (after a timeout) returns
  the message already stored instead of a second copy.
- `internal: true` is for the office only (403 for residents). Notes are never shown to residents and never
  announced.
- Files: JPEG, PNG, WebP or PDF, checked by their content, 5 MB each, 16 MB per request. A wrong type answers 415
  `UNSUPPORTED_MEDIA_TYPE`, a larger file 413 `FILE_TOO_LARGE`.
- 400 with field `body` for more than 1000 characters or a message with neither text nor files; 400 with field
  `files` for more than 3 files.
- A `CLOSED` complaint takes internal notes only: other messages answer 409 `COMPLAINT_CLOSED` ("This complaint is
  closed. Raise a new complaint if the problem is back."). Staff with COMPLAINT_VIEW only get 403.
- The sender's read position moves up to their own message.

`POST /complaints/{id}/messages/read` with `{ "upTo": 7 }` → `{ "mine", "office", "residents" }`. A read position
never moves back and stops at the last message the caller may see.

`GET /complaints/unread` → `{ "messages": 3, "complaints": 2 }` for the complaints of the caller's flats.

### Notifications

- An office message reaches every active resident of the flat except its author: type `COMPLAINT_UPDATE`, new
  `referenceType` `COMPLAINT_CHAT`, `referenceId` the complaint, title "New message on CMP-1042 from the society
  office" and the text as body (cut at 200 characters, or "Sent a file" / "Sent 2 files"). The app opens the chat.
  Public replies through the old comments endpoint now use the same reference type.
- A resident's message reaches the staff member the complaint is assigned to while they may still reply, otherwise
  everyone with COMPLAINT_EDIT or COMPLAINT_ASSIGN: type `GENERAL`, `referenceType` `COMPLAINT`, title "New message
  on CMP-1042", body "Aarav Mehta (A-1204): …".

### Changes to existing complaint responses

- `unreadMessages` on every complaint: the caller's unread chat messages. For the office it also counts internal
  notes of colleagues, unless the caller lives in the complaint's flat.
- `comments[]` items gain `number`, `side` (`RESIDENT` or `OFFICE`) and `attachments` (same shape as above), and come
  in number order. Comments and messages cannot be edited or deleted (the database refuses updates).

## 12. Parcel handover (Part 2 §22, V26)

Parcels kept at a gate's security desk for a flat, collected only against a 6-digit collection code that the flat's
residents see in the app. Nothing changes in existing responses; the delivery "leave at gate" decision now also keeps
a parcel (below).

| Method | Path | Who |
|---|---|---|
| GET | `/parcels?scope=PENDING\|HISTORY&q=&flatId=&page=&size=` | residents (their flats; DELIVERY_VIEW_OWN), guards (GATE_LOG_VIEW), office (DELIVERY_LOG_VIEW) |
| GET | `/parcels/{id}` (with `history`) | same |
| POST | `/parcels` → 201 | guards on duty with the delivery entry toggle (DELIVERY_ENTRY) |
| POST | `/parcels/{id}/handover` | same |
| POST | `/parcels/{id}/return` | same |
| POST | `/parcels/{id}/new-code` | residents of the parcel's flat (DELIVERY_DECIDE) |

- `scope` defaults to `PENDING` (waiting at the desk or in a locker, newest first); `HISTORY` is collected or
  returned, most recently closed first. `q` matches the courier, the flat number or the description. Lists carry no
  `history`.
- A parcel of another flat answers 403 ("This parcel belongs to another flat."), one of another society 404
  (`PARCEL_NOT_FOUND`). Guards off duty get 403 `GUARD_OFF_DUTY`. `POST /parcels` accepts `Idempotency-Key`.

`POST /parcels` `{ "flatId": "…", "courier": "Amazon", "packageCount": 2, "description": "Large box, fragile" }`
(`courier` required, at most 60 characters; `packageCount` 1 to 20, default 1; `description` at most 200). An
inactive flat or one of another society → 400 `INVALID_FLAT` on `flatId`. Response:

```json
{ "id": "…", "flat": { "id": "…", "tower": "A", "number": "1204", "label": "A-1204" },
  "gate": { "id": "…", "name": "Main Gate" }, "courier": "Amazon", "packageCount": 2,
  "description": "Large box, fragile", "status": "RECEIVED", "storage": "DESK", "lockerRef": null,
  "receivedAt": "2026-12-11T10:30:00Z", "receivedBy": "Ramesh Yadav", "deliveryId": null,
  "collectionCode": null, "codeBlocked": false, "closedAt": null, "closedBy": null, "closedGate": null,
  "collectedBy": null, "returnReason": null,
  "history": [ { "title": "Received at Main Gate", "at": "…", "actor": "Ramesh Yadav", "status": "RECEIVED" } ] }
```

- `status`: `RECEIVED` (waiting), `COLLECTED`, `RETURNED`. `storage`: `DESK` or `LOCKER` (with `lockerRef`).
- `collectionCode` is filled **only for residents of the parcel's flat**, only while it waits and its code is not
  blocked. Guards and the office always get `null`. The code is never put in a notification.
- `codeBlocked`: 5 wrong codes were tried; any handover then answers 409 `PARCEL_CODE_BLOCKED` until a resident of the
  flat calls `new-code`.

`POST /parcels/{id}/handover` `{ "code": "482913", "collectedBy": "Priya (daughter)" }` (`collectedBy` optional, at
most 60):

- Not 6 digits → 400 `VALIDATION_FAILED` on `code` ("Enter the 6-digit collection code"); not counted as a try.
- Wrong code → 400 `PARCEL_CODE_WRONG` with a field error on `code`: "Wrong code. 4 tries left." … "Wrong code. 1 try
  left.", the fifth "Wrong code. The code is now blocked: …". Each wrong try is kept (in `history` as "Wrong collection
  code entered at Main Gate") although the request fails; the fifth also notifies the flat.
- Already collected or returned → 409 `PARCEL_CLOSED` ("This parcel was already collected." / "… returned to the
  courier."). A locker parcel → 409 `PARCEL_IN_LOCKER`.
- Success → the parcel, `COLLECTED`, with `closedAt`, `closedBy`, `closedGate` (the guard's gate, any gate of the
  society may hand over) and `collectedBy`.

`POST /parcels/{id}/return` `{ "reason": "Wrong flat on the label" }`: reason required (400 on `reason`, "Say why the
parcel goes back"), at most 200. Closed parcels → 409 `PARCEL_CLOSED`.

`POST /parcels/{id}/new-code` (no body): the next code version; the old code stops working and wrong tries go back to
0. Someone outside the flat → 403 `NOT_FLAT_RESIDENT`; a closed parcel → 409 `PARCEL_CLOSED`. Codes are derived from
the server secret (`JWT_SECRET`) with HMAC-SHA256 and are not stored; changing the secret changes the code of every
waiting parcel (the app shows the new ones).

### Parcels from deliveries

When a resident answers a delivery with `POST /deliveries/{id}/leave-at-gate`, the server also keeps a parcel at that
delivery's gate: courier = the delivery company, the same package count, `deliveryId` set, `receivedBy` the guard who
logged the delivery, first history entry "Kept at Main Gate" / "The resident asked to leave it at the gate.". The
delivery response is unchanged. If the agent left with the parcel after all, the guard returns it with a reason.

### Notifications

Type `PARCEL_UPDATE`, `referenceType` `PARCEL`, `referenceId` the parcel, to every active resident of the flat:
"Parcel from Amazon is at the Main Gate" / "Show the collection code in the app at the security desk to collect it.";
"Parcel from Amazon collected" / "Handed over to Priya (daughter) at Main Gate by Ramesh Yadav."; "Parcel from Amazon
returned to the courier" / "Reason: …"; "Collection code blocked: parcel from Amazon". Older apps show them as general
notifications; preference key `PARCEL_UPDATE`.

### Parcel lockers (interface only)

No locker vendor is chosen, so there is no locker HTTP endpoint. A vendor adapter implements
`com.mygateapp.parcels.locker.ParcelLockerGateway` (told when a code is issued or replaced, and when a parcel is
released; the default does nothing) and calls `ParcelService.lockerDeposit` / `lockerPickup` from its own
authenticated webhook. Locker parcels use the same code; the desk refuses them (`PARCEL_IN_LOCKER`).

### Retention

The nightly retention job clears `description` and `collectedBy` of parcels closed longer than the society's
`visitor_retention_days` (default 365). The history (who acted: staff and the flat's residents) stays, as for
deliveries; its table refuses updates.
