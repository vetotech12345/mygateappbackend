# SafeGate Part 2 implementation status

**Approved by the owner on 2026-12-11**, to be built in this order: §18, §17, §22, §20, §21, §28, §19, then §25,
§23, §24, §29, then §30, §26, §27 (these last three need a Mac, a calling provider and camera hardware). Part 1 is
reported in `PART_1_IMPLEMENTATION_STATUS.md`.

The table records, for each Part 2 section, its status, what already exists in the code that the feature builds on,
and the decisions and accounts needed. Done so far: §18, §17 and §22 (details below the table). Nothing is committed; the owner
reviews and commits.

| § | Feature | Status | Existing base in the code today | Needed before starting |
|---|---|---|---|---|
| 17 | Complaint help-desk chat | **Built and tested (automated), 2026-12-11; phone tests to do** | V24 and V25: a conversation per complaint between the flat and the office (text, up to 3 photos or PDFs per message), read marks, unread counts, internal office notes, notifications; Flutter chat screen for residents, updated every 5 s while open | Owner to confirm the defaults below (polling rather than a WebSocket; who takes part). Open: dashboard screens (`REACT_ADMIN_PENDING_TASKS.md` §9) |
| 18 | Advanced maintenance billing | **Built and tested (automated), 2026-12-11; phone tests to do** | V23: late fees (fixed or % of unpaid charges, grace days, once or monthly, cap, start date), reminders on chosen days, a receipt for every payment with a PDF, payment history, dues and reconciliation reports; Flutter screens for residents | Each society's office sets its own late fee rule and reminder days (no late fees until it does; reminders on by default). Open: dashboard screens (`REACT_ADMIN_PENDING_TASKS.md` §8); registration number and signatory on the PDF (societies do not record them yet) |
| 19 | Society accounting (backend only) | Not started | Bill payments and parking payments are the only money records | Owner and the society's accountant: chart of accounts, financial year, whether GST applies; React screens stay out of scope (to be listed in `REACT_ADMIN_PENDING_TASKS.md`) |
| 20 | Staff attendance and payroll | Not started | Domestic help check-in and check-out by guards with attendance history; guard gate assignments and duty status. No QR for staff, leave or salary. | Owner: which staff are paid by the society; salary rules. **Face recognition needs separate approval, consent, a privacy review and biometric data handling** and is not planned without it |
| 21 | Guard patrol management | Not started | Nothing | Owner: checkpoint QR labels (printing, placement); missed-checkpoint alert rules |
| 22 | Parcel handover | **Built and tested (automated), 2026-12-12; phone tests to do** | V26: parcels kept at the security desk (logged by the guard, or kept automatically when a resident says "leave at gate"), a 6-digit collection code for the flat only, wrong-code limit, handover or return with history, notifications to the flat, a locker interface for later | Owner: confirm the decisions in the §22 section below; a locker vendor if lockers are wanted |
| 23 | Community marketplace | Not started | Nothing (the resident directory's "listing" is a contact listing, not a marketplace) | Owner: moderation rules, prohibited items, reporting process |
| 24 | Community interest groups | Not started | Nothing | Owner: who creates groups; moderation |
| 25 | Event photo gallery | Not started | Events with RSVPs; file uploads (5 MB, type-checked, signed links) | Owner: storage size and retention for photos; who may upload; photo consent policy |
| 26 | In-app intercom | Not started | Nothing; the app does not use the microphone | Provider evaluation (for example a WebRTC or masked-calling service) with costs; owner choice. Residents' numbers must stay hidden. |
| 27 | ANPR vehicle recognition | Not started | Parking: registered vehicles, number-plate verification by guards, entry and exit sessions, gate checks | Camera make and model with its documentation and test access. **A boom barrier is never opened only on an unverified camera reading.** |
| 28 | Committee analytics (backend only) | Not started | Report endpoints for visitors, deliveries, complaints, admin dashboard counts, parking overview, occupancy, sessions and revenue | Owner: which figures the committee needs first; export format (CSV, PDF) |
| 29 | WhatsApp notifications | Not started | In-app and push notifications with delivery status (Part 1) | WhatsApp Business account, Meta business verification, approved templates, a consent text and opt-in flow |
| 30 | iOS application | Not started (preparation documented) | Template iOS project; Part 1 updated the camera and photo permission texts | A Mac with Xcode, an Apple Developer account, an iPhone; see `IOS_RELEASE_CHECKLIST.md` in the Flutter repository |

## §22 Parcel handover: what was built (2026-12-12)

Status: **built and tested with automated tests** (backend, Flutter, live API against a real server migrated from an
empty database to V26). **Not yet tested on a physical phone** (the code screen at a real desk, a push opening the
parcel): see `END_TO_END_TEST_REPORT.md`. Nothing is deployed or committed.

| Asked for in §22 | Backend (V26) | Flutter |
|---|---|---|
| Parcel received status | `parcels` with `RECEIVED` → `COLLECTED` or `RETURNED`, desk or locker, who received it at which gate; `POST /parcels` for guards on duty (`Idempotency-Key` accepted). A delivery the resident asks to "leave at gate" becomes a parcel at that desk automatically | Guard: "Parcels" tile and list with search, "Receive parcel" form (flat, courier, packages, description) |
| Resident notifications | `PARCEL_UPDATE` (reference `PARCEL`) to every resident of the flat: arrived, collected (by whom, where, which guard), returned (reason), code blocked. The code is never in a notification | Notification opens the parcel; new preference "Parcels at the desk"; home card "1 parcel at the security desk" |
| Secure parcel collection OTP | A 6-digit code per parcel, derived with HMAC-SHA256 from the server secret, the parcel and a code version, so it is not stored; only the flat's residents receive it; a resident can replace it (`new-code`) | Resident parcel screen: the code in large digits, where to show it, "Get a new code" |
| OTP verification | `POST /parcels/{id}/handover` compares in constant time; a wrong code counts (kept although the request fails); 5 wrong codes block the code until a resident gets a new one; a typing slip (not 6 digits) does not count | Hand-over sheet: code boxes, the server's message under them ("Wrong code. 4 tries left."); blocked banner on both sides |
| Handover confirmation | `COLLECTED` with time, guard, gate and an optional "collected by" name; the flat is told | Snackbar, the parcel moves to history with the details |
| Pending parcel list | `GET /parcels?scope=PENDING` (flat's for residents, society's for guards and office), search `q` | Resident "At the desk" tab with the code on each card; guard list, refreshed every 10 s |
| Handover history | `GET /parcels?scope=HISTORY`, `GET /parcels/{id}` with an append-only history (received / kept, wrong codes, new code, collected / returned) | "History" tab; history on the parcel screen |
| Future parcel locker interface | `ParcelLockerGateway` (told when a code is issued or replaced and when a parcel is released; default does nothing) and `ParcelService.lockerDeposit` / `lockerPickup` for a vendor adapter; locker parcels use the same code; the desk refuses them | Locker parcels are shown ("Open locker L-07 with this code"); nothing else until a vendor is chosen |

Tests: backend `ParcelIT` (7: the main flow with who sees the code, wrong codes and the block, leave at gate, return,
duty and society isolation with search, lockers, retention), `ParcelCodesTest` (4), plus new cases in
`PermissionMatrixIT`, `CrossSocietyIsolationIT`, `ApplicationStartupIT` and demo parcels in the purge script test;
Flutter `parcel_rules_test.dart` (13), `parcel_flows_test.dart` (6), the parcel screens in the Hindi and large-text
layout tests (resident and guard), and `parcel_live_api_test.dart` (4). Results: `BACKEND_TEST_REPORT.md`,
`FLUTTER_TEST_REPORT.md` (Flutter repo), `END_TO_END_TEST_REPORT.md`.

Decisions taken in the code, for the owner to confirm:
- **Every handover needs the code**; there is no guard or office override. A flat with no app user cannot get the
  code, so its parcels can only be returned to the courier (or the resident signs up).
- **"Leave at gate" keeps a parcel automatically** at the gate where the delivery was logged, received by the guard
  who logged it. If the agent left with it after all, the guard returns it with a reason.
- **5 wrong codes block the code** until a resident of the flat gets a new one; each wrong try is in the history.
- **Any gate may hand over** a parcel (the closing gate is recorded); the notification names the gate that keeps it.
- **Codes are not stored**: they are derived from `JWT_SECRET`. Rotating that secret changes the code of every
  waiting parcel (the app shows the new one; a code someone wrote down stops working).
- **Permissions reuse the delivery ones**: guards need the delivery entry toggle and duty; the office reads with
  DELIVERY_LOG_VIEW; a new code needs DELIVERY_DECIDE. No new permission.
- **Not built**: a photo of the parcel, reminders for parcels left uncollected, a resident "someone else collects"
  note. Each is a small addition if wanted.
- **Retention**: description and "collected by" are cleared `visitor_retention_days` after the parcel was closed, like
  visitor and delivery details; the history stays.

Open: the office parcel log on the dashboard (`REACT_ADMIN_PENDING_TASKS.md` §10); a locker vendor (adapter + its
webhook); the phone tests above.

## §17 Complaint help-desk chat: what was built (2026-12-11)

Status: **built and tested with automated tests** (backend, Flutter, live API against a real server that was
upgraded from V24 with chat data to V25). **Not yet tested on a physical phone** (camera, gallery and PDF picker,
opening files, a push opening the chat): see `END_TO_END_TEST_REPORT.md`. Nothing is deployed or committed.

| Asked for in §17 | Backend (V24, V25) | Flutter |
|---|---|---|
| Complaint conversation APIs and history | The complaint's comments became its conversation: messages numbered 1, 2, 3 … per complaint, the side that wrote them (flat or office), never changed afterwards. `GET /complaints/{id}/messages` reads the newest page, older pages (`before`) or new messages (`after`). The old comments endpoint keeps working and its entries are the same messages. | Chat screen per complaint (`/resident/complaints/{id}/chat`), opened from the complaint: newest 30 messages, "Show earlier messages", day labels, the writer's name on office messages |
| Text messages | `POST /complaints/{id}/messages`, up to 1000 characters; a `clientId` per message so a resend after a lost answer is stored once | Message box; a message shows at once ("Sending…"); a failed one stays with Retry (same id) and Remove |
| Image and document attachments | Up to 3 files per message: JPEG, PNG, WebP or PDF, checked by content, 5 MB each; signed links valid for an hour | Camera, gallery or PDF picker; photos in the bubble (full screen with zoom), PDFs open in another app |
| Read status | Read position per person (`POST /complaints/{id}/messages/read`); every page tells how far the caller, the office and the flat's other residents have read | ✓ sent, ✓✓ seen by the office; a "New messages" line; read while the chat is open and the app is in front |
| Unread count | `unread` per chat, `unreadMessages` on every complaint, `GET /complaints/unread` for the flat's total | A chat pill on each complaint in the list, the count on the complaint's chat row, a banner on My complaints |
| Real-time or near-real-time updates | Polling with `after=<last number>` (no WebSocket, no nginx change) | Asks every 5 s while the chat is open and the app is in front; stops in the background; a push or a reconnect also triggers a check |
| Notifications and push navigation | Office message → every resident of the flat (`COMPLAINT_UPDATE`, reference type `COMPLAINT_CHAT`); resident message → the assigned staff member, or everyone who handles complaints; internal notes are not announced | Tapping a chat notification opens the chat |
| Office side | Replies and internal notes (`internal: true`, never shown to residents) for staff with COMPLAINT_EDIT; staff with COMPLAINT_VIEW only can read | Not in the app (office work; dashboard task) |

Tests: backend `ComplaintChatIT` (9: both sides with read marks and unread counts, paging and polling, files and
signed links, a resend stored once, internal notes, who may take part, a resident who also handles complaints, a
closed complaint, notifications), `ComplaintChatMigrationIT` (V24 numbering of old comments and V25 for an older
backend), `ComplaintChatPreviewTest` (3), plus new cases in `PermissionMatrixIT`, `CrossSocietyIsolationIT` and
`ApplicationStartupIT`; Flutter `complaint_chat_test.dart` (18), `complaint_chat_flows_test.dart` (5), a routing
test, the chat screens in the Hindi layout test, and `complaint_chat_live_api_test.dart` (4). Results:
`BACKEND_TEST_REPORT.md`, `FLUTTER_TEST_REPORT.md` (Flutter repo), `END_TO_END_TEST_REPORT.md`.

Decisions taken in the code, for the owner to confirm:
- **Polling instead of a WebSocket**: no server push channel or nginx change. Messages arrive within about 5 seconds
  while the chat is open; otherwise the push notification tells the resident. A WebSocket can be added later without
  changing these APIs.
- **Who takes part**: everyone living in the flat sees the same conversation and can write. In the office, staff with
  COMPLAINT_EDIT reply, and staff with COMPLAINT_VIEW only can read. A resident who also has an office role talks for
  the flat in their own flat's complaints.
- **Internal notes** are for the office only and are never shown or announced to residents. Residents can notice gaps
  in the message numbers, but not what the notes say.
- **A closed complaint** keeps its conversation but takes no new messages from the flat ("raise a new complaint");
  the office can still add internal notes. Resolved complaints still take messages.
- **Who hears of a resident's message**: the staff member it is assigned to, while they may still reply; otherwise
  everyone who handles complaints (COMPLAINT_EDIT or COMPLAINT_ASSIGN).
- **After the deploy**, the existing replies count as read for the flat's current residents, so no unread badges light
  up at once.
- Messages cannot be edited or deleted, like the status history; a mistake needs a follow-up message.
- Files are photos and PDFs only (no video or voice notes). Notification texts are written by the server in English.
- **V25** was added so that a rolled-back deploy (the old backend on the new schema) can still add comments. Checked
  with the Part 1 backend on a V25 database: its comments, bills and payments work (`END_TO_END_TEST_REPORT.md`, E).

Open: the dashboard screens for the office (`REACT_ADMIN_PENDING_TASKS.md` §9); the phone tests above.

## §18 Advanced maintenance billing: what was built (2026-12-11)

Status: **built and tested with automated tests** (backend, Flutter, live API against a real V23 server). **Not yet
tested on a physical phone** (receipt download and sharing, reminder pushes): see `END_TO_END_TEST_REPORT.md`, rows 19
and 20. Nothing is deployed or committed.

| Asked for in §18 | Backend (V23) | Flutter |
|---|---|---|
| Automatic bill reminders, configurable schedule | Billing job every 15 min: reminders on the society's reminder days (default 3 days before, on the due day, 7 days after), 09:00 to 21:00 society time, once per bill and day; office settings `GET/PUT /maintenance-bills/settings` (new permission `BILL_SETTINGS_MANAGE`) | Reminder notifications open the bill |
| Late fee calculation, grace periods | Per-society policy: none, fixed amount or % of the unpaid charges; grace days; once or monthly; optional cap; start date (bills due earlier are never charged). Fees are bill lines, charged once each, also after restarts; the office can waive one (`BILL_WAIVE`), unless it is already paid | Late fee lines, a "Late fees" section (added or waived), and "Pay by … to avoid a late fee of …" |
| Outstanding dues | Summary adds the overdue amount and late fees; office dues report flat by flat (`GET /maintenance-bills/dues`) | Summary card: "… overdue", "Includes … in late fees" |
| PDF receipts | One receipt per payment (office or online), numbered `{CODE}-MR-{year}-{n}`, never changed afterwards; A4 PDF drawn by the server (PDFBox); existing payments got receipts in V23 | Receipt screen; "Download PDF" (phone's Save dialog) and "Share" |
| Payment reconciliation | `GET /maintenance-bills/reconciliation`: billed, late fees charged and waived, collected by method, online totals, mismatches (online payment not recorded, payment without order, money needing a refund) | Not in the app (office work; dashboard task) |
| Billing history | `GET /maintenance-bills/payments` (resident: own flats; office: society) | Payment history screen (newest first) |

Tests: backend `LateFeeScheduleTest` (10), `BillReceiptPdfTest` (3), `AdvancedBillingIT` (9, including a second
society that sees none of it and keeps its own policy), plus new cases in `PermissionMatrixIT`, `RbacCatalogIT`,
`OnlinePaymentIT`, `ApplicationStartupIT`; Flutter `bill_late_fees_and_receipts_test.dart` (9),
`bill_receipts_flow_test.dart` (2), the Hindi layout test, and one new live test. Results:
`BACKEND_TEST_REPORT.md`, `FLUTTER_TEST_REPORT.md` (Flutter repo), `END_TO_END_TEST_REPORT.md`.

Decisions taken in the code, for the owner to confirm:
- **No late fees until a society's office sets a policy**, and a policy never reaches back to bills due before it
  started.
- **Reminders are on by default** (3 days before, due day, 7 days after). After the deploy, residents with unpaid bills
  due on those days get reminders without anyone switching them on. Changing the default is one value in the code
  and migration, as long as V23 has not run anywhere that matters.
- The PDF says "This is a computer-generated receipt and needs no signature." It shows no registration number and no
  signatory, because societies do not record them; adding them needs new society fields (a later migration).
- The PDF is drawn with the standard PDF font, which has English letters only: Hindi parts of a name or address are
  left out of the PDF (the receipt screen in the app shows them) and ₹ is written "Rs.". A Hindi PDF needs a Unicode
  font file shipped with the server and embedded in each PDF; not done.
- Reminder and late fee notification texts are written by the server in English, like the other notifications.

Open: the dashboard screens (settings, waiver button, receipts, dues, reconciliation) in
`REACT_ADMIN_PENDING_TASKS.md` §8; the phone tests above.

## Rules that will apply (master prompt sections 31 to 34)

- Backend and Flutter are built together for each feature, against real APIs only; the React dashboard stays
  unchanged and its needs go to `REACT_ADMIN_PENDING_TASKS.md`.
- Part 2 database changes started at migration V23 (§18); V24 and V25 are §17's; V26 is §22's; the next one is V27. Applied
  migrations are never edited.
- Each feature gets its backend tests (unit, integration, authorization, society isolation) and Flutter tests (unit,
  widget, live API), and updates to this document.
