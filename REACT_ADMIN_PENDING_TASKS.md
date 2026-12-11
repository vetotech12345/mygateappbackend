# React admin dashboard: pending tasks from Part 1

The admin dashboard (`safegatedashboard`, last commit `cab09a6`) was **not changed** during Part 1, as required. This
file lists what the dashboard team needs to add so the office can use the new backend features. Every endpoint below
exists, is tested and keeps the dashboard's existing calls working: nothing the dashboard uses today was removed or
renamed.

Updated 2026-12-11. Full request and response details: [BACKEND_API_CONTRACT.md](BACKEND_API_CONTRACT.md).

Priority: **P1** = the office cannot do its part without it; **P2** = useful, a workaround exists; **P3** = display only.

## 1. Domestic help registered by residents (V18) — P1

Residents now add their own maid, cook, driver and others from the app. Someone new to the society waits as `PENDING`
(inactive, the gate cannot check them in) until the office approves.

| Task | API |
|---|---|
| "Waiting for approval" list on the domestic help page | `GET /api/v1/domestic-staff?approval=PENDING` (also `REJECTED`, `APPROVED`) |
| Approve, optionally handing out a pass number | `POST /api/v1/domestic-staff/{id}/approve` `{ "passNumber": "S-104", "note": "ID checked" }` (both optional) |
| Reject with a reason (the resident sees it and may correct and resubmit) | `POST /api/v1/domestic-staff/{id}/reject` `{ "reason": "Police verification missing" }` |
| Show the new fields in the list and detail | `approvalStatus` (PENDING / APPROVED / REJECTED / CANCELLED), `registeredFlat`, `registeredBy`, `submittedAt`, `decidedAt`, `rejectionReason` |
| Add the new categories to filters and forms | `CLEANER`, `BABYSITTER`, `CARETAKER` (besides MAID, COOK, DRIVER, ...) |
| Role editor: the new permissions appear in the catalog | `STAFF_APPROVE` (office), `STAFF_REGISTER_OWN` (resident app) |

Notes: `409 STAFF_REGISTRATION_CLOSED` when another office user decided first. Activating a pending person on the
existing staff page also counts as approval. Residents are notified (`DOMESTIC_HELP_UPDATE`).

## 2. Online payments (Razorpay, V17) — P1 before live payments

| Task | API |
|---|---|
| Transaction history of the society (filters: purpose, status, settlement) | `GET /api/v1/payments/online/orders?society=true&purpose=&status=&settlement=&page=&size=` (BILL_VIEW or PARKING_LOG_VIEW) |
| "Needs refund" queue: money that arrived for a bill already settled meanwhile | same, `settlement=NEEDS_REFUND` |
| Refund button with a reason | `POST /api/v1/payments/online/orders/{id}/refund` `{ "reason": "Paid twice" }` (maintenance: BILL_WAIVE, parking: PARKING_PAYMENT_MANAGE) |
| Payment detail with its history | `GET /api/v1/payments/online/orders/{id}` (`history`, `providerPaymentId`, `method`, `refundedAmount`) |
| Label the payment method `ONLINE` ("Paid online") on bill payments and parking payments | a confirmed online payment is recorded as a payment with method `ONLINE` |

The platform owner needs this list to pay each society what was collected for it (one platform Razorpay account).

## 3. Authentication audit (feature 5) — P2

Sign-in events are in the audit log with `entityType=AUTH` and are **left out of the default audit view** (they are
many). Add an "Authentication" filter to the audit page: `GET /api/v1/audit-logs?entityType=AUTH` (or `action=...`).
Actions: `OTP_REQUESTED`, `OTP_REQUEST_REFUSED`, `OTP_VERIFY_FAILED`, `ACCOUNT_LOCKED`, `LOGIN_SUCCESS`,
`LOGIN_FAILURE`, `TOKEN_REFRESHED`, `TOKEN_REUSE_DETECTED`, `SESSION_EXPIRED`, `SESSION_REVOKED`, `LOGOUT`. Details
carry the role, society, IP and app version/platform; mobile numbers are masked to the last 4 digits.

## 4. Society broadcast push (feature 2) — P2

A screen (or a button on the notices page) to push one announcement: `POST /api/v1/notifications/broadcast`
`{ "societyId": "...", "audience": "ALL" | "RESIDENTS" | "GUARDS" | "STAFF", "title": "...", "body": "..." }`
→ `{ "recipients": 412 }`. Needs NOTICE_PUBLISH. Workaround today: publishing a notice notifies residents.

## 5. Offline gate actions (V21) — P2

Gate phones without network record exits only and send them later. A page under Guards / Gate log:
`GET /api/v1/gate/offline-actions?outcome=REJECTED&page=&size=` (VISITOR_LOG_VIEW or GATE_LOG_VIEW). Show guard,
gate, type (`VISITOR_EXIT`, `DELIVERY_EXIT`, `STAFF_EXIT`), when it happened (`occurredAt`), when it arrived
(`receivedAt`), outcome (`APPLIED`, `ALREADY_DONE`, `REJECTED`) and the reason (`code`, `message`). `REJECTED` rows are
the ones the office may need to correct by hand (for example an exit older than 24 hours).

## 6. Visitor passes: QR, multiple entries, recurring (V19, V20) — P3

The visitor list and detail return new fields; show them so the office understands pass visits:

| Field | Meaning |
|---|---|
| `entryMode` | `SINGLE` (one entry) or `MULTIPLE` |
| `maxEntries`, `entriesUsed`, `entriesLeft` | limits of a multiple-entry pass (`maxEntries` null = no limit) |
| `passId` | a visit made with a multiple-entry pass points to its pass |
| `recurrenceDays`, `dailyStart`, `dailyEnd` | recurring pass: weekdays and daily window (society time) |

`qrCode` is returned only to residents of the flat; the dashboard never needs it. New event types in visitor timelines:
`PASS_VERIFIED`, `PASS_USED`.

## 7. Smaller display items — P3

- Notification history: `pushStatus` (`PENDING`, `SENT`, `FAILED`, `SKIPPED`) shows whether a push reached a device.
- New notification type label: `DOMESTIC_HELP_UPDATE`.
- New error codes to translate if the dashboard maps codes: `STAFF_REGISTRATION_CLOSED`, `STAFF_REGISTRATION_LIMIT`,
  `STAFF_FLAT_LIMIT`, `STAFF_ADD_LIMIT`, `INVITE_ENTRIES_USED`, `OFFLINE_ACTION_TOO_OLD`, `PAYMENT_PROVIDER_ERROR`,
  `PAYMENT_SIGNATURE_INVALID`, `ONLINE_ORDER_NOT_FOUND` (and `PAYMENT_WEBHOOK_REJECTED`, which only Razorpay sees).

## Notes for the dashboard team and operations

- Rotating `JWT_SECRET` signs everyone out **and invalidates every visitor QR code already shared** (QR codes are
  signed with a key derived from it); residents then share the pass again or use the 6-digit code.
- QR scanning with the camera and guard offline mode were tested with automated tests only; they still need tests on
  real phones (see `END_TO_END_TEST_REPORT.md`). Nothing in the dashboard depends on them.
- Verification that the dashboard was not touched: `git status` in `safegatedashboard` is clean at `cab09a6`
  (checked 2026-12-11).
