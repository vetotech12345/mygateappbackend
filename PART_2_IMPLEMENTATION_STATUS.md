# SafeGate Part 2 implementation status

**Part 2 has not started.** The master prompt allows it only after Part 1 is completed, tested, documented and
**approved by the project owner**. Part 1 is reported in `PART_1_IMPLEMENTATION_STATUS.md`; no approval for Part 2
has been given yet (2026-12-11).

The table records, for each Part 2 section, what already exists in the code that the feature would build on. It also
lists the decisions and accounts needed before work can start. Nothing in this table has been implemented for Part 2.

| § | Feature | Status | Existing base in the code today | Needed before starting |
|---|---|---|---|---|
| 17 | Complaint help-desk chat | Not started | Complaints with attachments and status history. The backend already accepts comments on a complaint (`POST /complaints/{id}/comments`, table from V6); the app has no screen for them. | Owner: near-real-time method (polling, or WebSocket/SSE through nginx); who may chat (resident, office, assigned staff) |
| 18 | Advanced maintenance billing | Not started | Bills, summaries, manual and online (Part 1) payments, waivers. Grace periods exist only for parking rates. | Owner: late fee rule (fixed or %; after how many days); reminder schedule; receipt layout (society name, registration, signatory) for PDFs |
| 19 | Society accounting (backend only) | Not started | Bill payments and parking payments are the only money records | Owner and the society's accountant: chart of accounts, financial year, whether GST applies; React screens stay out of scope (to be listed in `REACT_ADMIN_PENDING_TASKS.md`) |
| 20 | Staff attendance and payroll | Not started | Domestic help check-in and check-out by guards with attendance history; guard gate assignments and duty status. No QR for staff, leave or salary. | Owner: which staff are paid by the society; salary rules. **Face recognition needs separate approval, consent, a privacy review and biometric data handling** and is not planned without it |
| 21 | Guard patrol management | Not started | Nothing | Owner: checkpoint QR labels (printing, placement); missed-checkpoint alert rules |
| 22 | Parcel handover | Not started | Deliveries with resident approval, "leave at gate" and courier entry; no collection code or handover record | Owner: whether every parcel needs a collection OTP; locker vendor (only an interface is asked for) |
| 23 | Community marketplace | Not started | Nothing (the resident directory's "listing" is a contact listing, not a marketplace) | Owner: moderation rules, prohibited items, reporting process |
| 24 | Community interest groups | Not started | Nothing | Owner: who creates groups; moderation |
| 25 | Event photo gallery | Not started | Events with RSVPs; file uploads (5 MB, type-checked, signed links) | Owner: storage size and retention for photos; who may upload; photo consent policy |
| 26 | In-app intercom | Not started | Nothing; the app does not use the microphone | Provider evaluation (for example a WebRTC or masked-calling service) with costs; owner choice. Residents' numbers must stay hidden. |
| 27 | ANPR vehicle recognition | Not started | Parking: registered vehicles, number-plate verification by guards, entry and exit sessions, gate checks | Camera make and model with its documentation and test access. **A boom barrier is never opened only on an unverified camera reading.** |
| 28 | Committee analytics (backend only) | Not started | Report endpoints for visitors, deliveries, complaints, admin dashboard counts, parking overview, occupancy, sessions and revenue | Owner: which figures the committee needs first; export format (CSV, PDF) |
| 29 | WhatsApp notifications | Not started | In-app and push notifications with delivery status (Part 1) | WhatsApp Business account, Meta business verification, approved templates, a consent text and opt-in flow |
| 30 | iOS application | Not started (preparation documented) | Template iOS project; Part 1 updated the camera and photo permission texts | A Mac with Xcode, an Apple Developer account, an iPhone; see `IOS_RELEASE_CHECKLIST.md` in the Flutter repository |

## Rules that will apply (master prompt sections 31 to 34)

- Backend and Flutter are built together for each feature, against real APIs only; the React dashboard stays
  unchanged and its needs go to `REACT_ADMIN_PENDING_TASKS.md`.
- New database changes start at migration V23; applied migrations are never edited.
- Each feature gets its backend tests (unit, integration, authorization, society isolation) and Flutter tests (unit,
  widget, live API), and updates to this document.
