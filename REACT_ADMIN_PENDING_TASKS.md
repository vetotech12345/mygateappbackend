# React admin dashboard: pending tasks from Part 1 and Part 2

The admin dashboard (`safegatedashboard`, last commit `cab09a6`) was **not changed** during Part 1 or Part 2, as
required. This file lists what the dashboard team needs to add so the office can use the new backend features. Every
endpoint below exists, is tested and keeps the dashboard's existing calls working: nothing the dashboard uses today was
removed or renamed. Part 2 items start at [section 8](#8-advanced-maintenance-billing-part-2-18-v23--p1).

Updated 2026-12-12. Full request and response details: [BACKEND_API_CONTRACT.md](BACKEND_API_CONTRACT.md).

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

## 8. Advanced maintenance billing (Part 2 §18, V23) — P1

Late fees, reminders and receipts work without the dashboard (no society is charged late fees until its office sets a
policy; reminders are on by default). Until the settings screen exists, the office can only change them through the
API.

| Task | API |
|---|---|
| **P1** Billing settings page: late fee type (none, fixed amount, % of unpaid charges), amount or %, grace days, once or monthly, optional cap, start date; reminders on or off and the reminder days (for example 3 days before, on the due day, 7 days after) | `GET /api/v1/maintenance-bills/settings`, `PUT /api/v1/maintenance-bills/settings` (BILL_SETTINGS_MANAGE; body and rules in the contract, section 10). Field errors come back per field (`lateFeeAmount`, `lateFeePercent`, `lateFeeCap`, `lateFeeEffectiveFrom`, `reminderDays`). |
| **P1** Show late fees on a bill: lines of kind `LATE_FEE`, the `lateFees` list (added on, %, base, waived) and `upcomingLateFee` | `GET /api/v1/maintenance-bills/{id}` (new fields) |
| **P1** "Waive late fee" button with a note | `POST /api/v1/maintenance-bills/late-fees/{id}/waive` `{ "note": "First delay" }` (BILL_WAIVE). `409 BILL_LATE_FEE_NOT_WAIVABLE` when already waived or already paid. |
| **P2** Receipt link on every payment (view and download the PDF; the bill detail already lists payments) | `receiptId`, `receiptNumber` on each payment; `GET /api/v1/maintenance-bills/receipts/{id}`, `GET /api/v1/maintenance-bills/receipts/{id}/pdf` (`application/pdf`, send the token; errors are JSON) |
| **P2** Society payment register with date and method filters | `GET /api/v1/maintenance-bills/payments?from=&to=&method=&page=&size=` |
| **P2** Outstanding dues, flat by flat (largest first), filter by tower | `GET /api/v1/maintenance-bills/dues?towerId=&page=&size=` |
| **P2** Monthly reconciliation: billed, late fees charged and waived, collected by method, online totals, mismatches to check | `GET /api/v1/maintenance-bills/reconciliation?from=&to=` (at most 366 days) |
| Role editor: the new permission appears in the catalog | `BILL_SETTINGS_MANAGE` (MAINTENANCE_BILLS / MANAGE), granted by V23 to roles holding BILL_WAIVE and to society admins |
| P3 New error codes and audit actions | `BILL_LATE_FEE_NOT_FOUND`, `BILL_LATE_FEE_NOT_WAIVABLE`, `BILL_RECEIPT_NOT_FOUND`; audit actions `BILLING_SETTINGS_UPDATED`, `BILL_LATE_FEE_WAIVED` |

## 9. Complaint help-desk chat (Part 2 §17, V24) — P1

Residents now talk to the office inside a complaint, with photos and PDFs. The dashboard's current complaint screen
keeps working: residents' messages are ordinary entries of `comments[]` and public replies through `POST
/complaints/{id}/comments` reach the resident's chat. What the office cannot do without new work is see the files
residents send (a message with only a photo looks empty), send files, and see what is unread or read.

| Task | API |
|---|---|
| **P1** Show the files of each comment or message: photos as thumbnails that open large, PDFs as links. Links are signed and last an hour, so reload the complaint for fresh ones. | `comments[].attachments` `[{ id, url, contentType, name, sizeBytes }]` on `GET /api/v1/complaints/{id}`, or the chat below |
| **P1** Conversation panel in the complaint: messages in `number` order, the flat's on one side and the office's on the other (`side`), author and time, internal notes marked; a reply box with up to 3 files (JPEG, PNG, WebP, PDF; 5 MB each) and an "internal note" switch. Send a new `clientId` (UUID) per message; repeat it when retrying. | `GET /api/v1/complaints/{id}/messages` (newest page, `before=` to read back, `after=<lastNumber>` to poll every few seconds while open); `POST /api/v1/complaints/{id}/messages` as JSON or multipart (`data` + `files`) (COMPLAINT_EDIT) |
| **P1** Closed complaints and read-only staff: hide or disable the reply box when `canSend` is false; a closed complaint still takes internal notes. | `canSend`, `status` in the chat page; `409 COMPLAINT_CLOSED` for a reply on a closed complaint, `403` for staff with COMPLAINT_VIEW only |
| **P2** Unread messages per complaint in the complaint list and detail; mark the chat read while it is open | `unreadMessages` on `GET /api/v1/complaints` and `/{id}` (counts colleagues' internal notes too); `POST /api/v1/complaints/{id}/messages/read` `{ "upTo": <lastNumber> }` |
| **P2** "Seen by the flat" on the office's messages | `read.residents` ≥ the message `number` |
| **P3** Notification for a resident's message: open the complaint (it goes to the assignee, or to everyone with COMPLAINT_EDIT or COMPLAINT_ASSIGN when nobody is assigned) | type `GENERAL`, `referenceType` `COMPLAINT`, `referenceId` the complaint |
| P3 New fields and codes | `comments[]` items gain `number`, `side` (`RESIDENT`, `OFFICE`), `attachments`; new error code `COMPLAINT_CLOSED`; new notification reference type `COMPLAINT_CHAT` (sent to residents only) |

No new permission: reading uses COMPLAINT_VIEW, replying and internal notes COMPLAINT_EDIT. Comments and messages
cannot be edited or deleted.

## 10. Parcel handover (Part 2 §22, V26) — P2

Guards log parcels left at the security desk and hand them over against a 6-digit collection code that only the
flat's residents see in the app. Everything at the gate happens in the guard app; the office only needs to look
things up (a resident asks where a parcel is, or a parcel was handed to the wrong person). Office users never get
collection codes, and the dashboard must not try to show or change them.

| Task | API |
|---|---|
| **P2** Parcel log: waiting parcels and history, searchable by flat number, courier or description, filter by flat; columns courier, flat, gate, received (time and guard), status, and for closed ones when, by which guard, at which gate, collected by or return reason. A "code blocked" badge for waiting parcels with `codeBlocked`. | `GET /api/v1/parcels?scope=PENDING\|HISTORY&q=&flatId=&page=&size=` (DELIVERY_LOG_VIEW) |
| **P2** Parcel detail with its history (received, wrong codes tried, new code asked for, collected or returned) | `GET /api/v1/parcels/{id}` |
| P3 Notification and permission texts | new notification type `PARCEL_UPDATE` and reference type `PARCEL` (sent to residents only); new error codes `PARCEL_NOT_FOUND`, `PARCEL_CLOSED`, `PARCEL_CODE_WRONG`, `PARCEL_CODE_BLOCKED`, `PARCEL_IN_LOCKER` |

No new permission: the office reads with DELIVERY_LOG_VIEW. Logging, handing over and returning parcels stay with
guards on duty; there is deliberately no office override of the code. Parcels made from deliveries left at the gate
carry the `deliveryId`, so the delivery screen could link to its parcel (P3).

## Notes for the dashboard team and operations

- Rotating `JWT_SECRET` signs everyone out **and invalidates every visitor QR code already shared** (QR codes are
  signed with a key derived from it); residents then share the pass again or use the 6-digit code.
- QR scanning with the camera and guard offline mode were tested with automated tests only; they still need tests on
  real phones (see `END_TO_END_TEST_REPORT.md`). Nothing in the dashboard depends on them.
- Verification that the dashboard was not touched: `git status` in `safegatedashboard` is clean at `cab09a6`
  (checked 2026-12-11).
