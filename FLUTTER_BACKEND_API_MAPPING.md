# Flutter ↔ Java Backend API Mapping

| | |
| --- | --- |
| Flutter project (audited read-only) | `C:\Users\hp\Desktop\mygateapp` (package `society_app`, brand "Haven", v1.0.0+1) |
| Backend project | `C:\mygateappbackend\mygateapp-backend` (Spring Boot 4.1.2, Java 21) |
| Audit date | 2026-11-04 |
| Flutter files read | `pubspec.yaml`, `README.md`, `docs/API_INTEGRATION.md`, all of `lib/core/**`, `lib/shared/**`, every `lib/features/*/data|domain/**`, `lib/mock/**`, `lib/app/router/**`, selected screens |
| Flutter files changed | **None.** The Flutter project was treated as read-only. |

> **Legend — two kinds of contract are listed in this document**
> * **Flutter contract (existing)** — paths and JSON shapes that are already coded in the Flutter app
>   (`lib/core/network/api_endpoints.dart` and the `*_dto.dart` files). The Flutter README itself calls them
>   *proposals*: they have never been called against a real server.
> * **Java endpoint (proposed → implemented)** — what this backend exposes. The "Backend" column says whether it is
>   implemented in this repository. Nothing in this document claims that Flutter and the backend have been tested
>   together; see [§9 End-to-end checklist](#9-end-to-end-test-checklist).

> **Backend status (updated after implementation, 2026-11-04)**
> * "Implemented" = the endpoint exists in this repository and is exercised by the automated integration tests
>   (Testcontainers PostgreSQL + Redis) and/or the live smoke run against the dev server. Response shapes were captured
>   from the running server and compared with the Flutter `*_dto.dart` parsers (samples in
>   [docs/api-contracts.md](docs/api-contracts.md)).
> * **Not yet verified**: the Flutter app running against this backend (checklist §9), SMS delivery through Twilio, and
>   push delivery through Firebase (both need real credentials).

---

## 1. Flutter audit summary

### 1.1 What the Flutter app is

* One app for **residents** and **security guards**. The role returned by `GET /api/v1/users/me` decides the
  dashboard (`lib/app/router/route_guard.dart`). Roles other than `RESIDENT` / `GUARD`, or `status != ACTIVE`, block sign-in.
* Stack: Riverpod 3, GoRouter 17, Dio 5, `flutter_secure_storage` (JWT pair), `firebase_messaging` 17.
* Every feature has `domain/` (entities + repository interface), `data/` (DTO mapper, remote data source,
  repository impl, **mock repository**), `application/`, `presentation/`.
* `USE_MOCK=true` (default in debug) wires all repositories to an **in-memory mock backend** (`lib/mock/`), which
  enforces the same business rules the real backend must enforce. `USE_MOCK` is forced off when `APP_ENV=prod`.

### 1.2 Feature inventory

| Area | Screens (lib/features/…) | State in Flutter |
| --- | --- | --- |
| Auth: splash, onboarding, mobile entry, OTP, profile setup, logout, session restore | `auth/presentation/screens/*.dart` | **Working in mock mode**; real API calls coded (`auth_remote_data_source.dart`), never run against a server |
| Resident dashboard | `resident/presentation/screens/resident_home_screen.dart` | Mock-only (remote impl coded) |
| Resident activity feed | `resident/presentation/screens/resident_activity_screen.dart` | Mock-only (remote impl coded) |
| Resident visitors: pending approvals, approve/reject, invite, history, detail, cancel invite | `visitors/presentation/screens/resident_visitors_screen.dart`, `invite_visitor_screen.dart`, `visitor_detail_screen.dart` | Mock-only (remote impl coded) |
| Resident deliveries: approve / reject / leave at gate, history | `deliveries/presentation/screens/resident_deliveries_screen.dart`, `delivery_detail_screen.dart` | Mock-only (remote impl coded) |
| Resident domestic help: list, detail, attendance | `domestic_help/presentation/screens/resident_staff_screen.dart`, `staff_detail_screen.dart` | Mock-only (remote impl coded) |
| Resident complaints: list, raise (with optional photo), detail/timeline | `complaints/presentation/screens/*.dart` | Mock-only (remote impl coded) |
| Resident notices: list, filter, detail, mark read | `notices/presentation/screens/*.dart` | Mock-only (remote impl coded) |
| Resident profile: flats, family members (read-only), society card, edit profile | `profile/presentation/screens/resident_profile_screen.dart` | Mock-only; **family members are display-only** (no add/edit UI) |
| Notifications: list, unread badge, mark read / all, settings (per-type toggles) | `notifications/presentation/**`, `profile/presentation/screens/notification_settings_screen.dart` | Mock-only (remote impl coded) |
| Push notifications (FCM) | `shared/services/push/firebase_push_notification_service.dart`, `notifications/presentation/push_notification_handler.dart` | **Blocked**: no `google-services.json` / `GoogleService-Info.plist`; Android id still `com.example.mygateapp` |
| Guard dashboard + duty toggle | `guard/presentation/screens/guard_home_screen.dart`, `widgets/duty_status_card.dart` | Mock-only (remote impl coded) |
| Guard visitor entry (walk-in, with optional photo), approvals wait screen (polls every 5 s), invite-code check, mark entry, visitors inside / exit | `visitors/presentation/screens/guard_new_visitor_screen.dart`, `guard_approvals_screen.dart`, `verify_pass_screen.dart`, `visitor_exit_screen.dart` | Mock-only (remote impl coded) |
| Guard delivery entry, entry/exit | `deliveries/presentation/screens/guard_new_delivery_screen.dart` | Mock-only (remote impl coded) |
| Guard staff check-in / check-out | `domestic_help/presentation/screens/guard_staff_screen.dart` | Mock-only (remote impl coded) |
| Guard history (activity feed) | `guard/presentation/screens/guard_history_screen.dart` | Mock-only (remote impl coded) |
| Demo tools (simulate the other side) | `profile/presentation/widgets/demo_tools_card.dart`, `lib/mock/mock_simulator.dart` | **Mock-only by design** — no backend equivalent needed |
| Society admin features | — | **Not in Flutter** (React admin panel, separate project) |

### 1.3 Network layer facts that shape the backend

| Fact (source) | Backend consequence |
| --- | --- |
| `ApiClient.getJson/postJson` return the **raw decoded body** (`lib/core/network/api_client.dart`) | Success responses are **raw JSON DTOs**, not wrapped in an envelope (decision confirmed by the project owner, see §8 #1) |
| `Paginated.fromSpringPage` reads `content`, `number`, `size`, `totalElements`, `totalPages`, `last` (`lib/shared/models/paginated.dart`) | All list endpoints return a Spring-`Page`-shaped object (`PageResponse<T>`) |
| `mapDioException` reads `message` (or `error_description`/`detail`), `code` (or `errorCode`), `errors[{field,message}]` (or `fieldErrors`) (`dio_error_mapper.dart`) | Error body: `{ success:false, code, message, errors:[{field,message}], timestamp, path }` |
| 401 → one refresh via `POST /auth/refresh`; any 4xx from refresh signs out; 5xx/network does not (`auth_interceptor.dart`) | Refresh returns 401 for invalid/expired/revoked/reused tokens; access tokens are short-lived (15 min) |
| `AuthTokens.fromJson`: `accessToken`, `refreshToken`, `expiresIn` (seconds) | Token response uses exactly these names |
| Ids are opaque strings; dates parsed by `DateTime.tryParse` | UUID strings; ISO-8601 UTC instants (`2026-11-04T10:15:00Z`) |
| Enums are `UPPER_SNAKE_CASE`, parsed tolerantly (`enumFromWire`) | Java enums serialised by name |
| Multipart uploads: part `data` (JSON) + part `photo` (visitors) / `image` (complaints) | `@RequestPart("data")` + `@RequestPart("photo"|"image")` |
| Mobile input: 10 digits, `^[6-9]\d{9}$`, plus `countryCode: "+91"` (`core/utils/validators.dart`) | Same rule enforced server-side for `+91` |
| Vehicle `^[A-Z0-9 -]{4,13}$`, name `^[A-Za-z][A-Za-z .'-]*$` ≤ 60, purpose ≤ 120, complaint title 5–80, description 10–1000, reject reason ≤ 200, notes ≤ 200, guests ≤ 20, packages ≤ 20 (`app_constants.dart`) | Same limits as Bean Validation constraints |
| Flutter never sends society id or role; "the backend derives society, flats and gate from the JWT" (`API_INTEGRATION.md`) | Backend derives scope from the authenticated user's memberships; optional `X-Society-Id` header only to choose between several memberships |

### 1.4 Mock services that must be replaced by the backend

All are selected in `lib/mock/mock_providers.dart` / feature providers when `USE_MOCK=true`. Running with
`--dart-define=USE_MOCK=false` swaps in the `*RepositoryImpl` classes, which call the endpoints below.

| Flutter mock | Real implementation already coded in Flutter | Backend APIs it needs |
| --- | --- | --- |
| `MockAuthRepository` | `AuthRepositoryImpl` | `/auth/request-otp`, `/auth/verify-otp`, `/auth/refresh`, `/auth/logout`, `/users/me` |
| `MockProfileRepository` | `ProfileRepositoryImpl` | `PATCH /users/me` |
| `MockResidentRepository` | `ResidentRepositoryImpl` | `/residents/dashboard`, `/residents/activity` |
| `MockGuardRepository` | `GuardRepositoryImpl` | `/guards/dashboard`, `/guards/me/duty`, `/guards/activity` |
| `MockVisitorRepository` | `VisitorRepositoryImpl` | `/visitors/**` |
| `MockDeliveryRepository` | `DeliveryRepositoryImpl` | `/deliveries/**` |
| `MockDomesticHelpRepository` | `DomesticHelpRepositoryImpl` | `/domestic-staff/**` |
| `MockComplaintRepository` | `ComplaintRepositoryImpl` | `/complaints/**` |
| `MockNoticeRepository` | `NoticeRepositoryImpl` | `/notices/**` |
| `MockNotificationRepository` | `NotificationRepositoryImpl` | `/notifications/**`, `/devices`, `/users/me/notification-preferences` |
| `MockReferenceDataRepository` | `ReferenceDataRepositoryImpl` | `/config/lookups`, `/society/flats` |
| `MockPushNotificationService` | `FirebasePushNotificationService` | FCM via Firebase Admin SDK (server side) |
| `MockSimulator` (demo tools) | — | none (demo only) |

---

## 2. Conventions (backend)

| Topic | Contract |
| --- | --- |
| Base path | `/api/v1` |
| Auth header | `Authorization: Bearer <accessToken>` on everything except `/api/v1/auth/request-otp`, `/verify-otp`, `/refresh`, `/logout`, signed file URLs, Swagger, `/actuator/health` |
| Society context | Derived from memberships. A user with exactly one society needs nothing. Users with several societies may send `X-Society-Id: <uuid>`; otherwise the default is chosen by role precedence (RESIDENT → GUARD → SOCIETY_ADMIN). Admin APIs that take an explicit `societyId` validate it against the caller's memberships. |
| Success body | Raw DTO JSON (no envelope). `204 No Content` for actions with nothing to return. |
| Error body | `{ "success": false, "code": "VISITOR_ALREADY_EXITED", "message": "This visitor has already exited.", "errors": [ { "field": "mobile", "message": "..." } ], "timestamp": "2026-11-04T10:00:00Z", "path": "/api/v1/visitors/…/exit" }` |
| Status codes | 400 validation / bad state input · 401 unauthenticated · 403 forbidden · 404 not found **or not in your society** · 409 state conflict (already decided, already inside, already exited…) · 413 file too large · 415 bad file type · 429 rate limited · 500 generic (no internals) |
| Pagination | `page` (0-based), `size` (default 20, max 100), `sort=field,dir` on admin lists. Response: `{ content, number, size, totalElements, totalPages, first, last, numberOfElements, empty }` |
| Dates | Request and response instants are ISO-8601 (`2026-11-04T10:15:00Z`). Report ranges use local dates `from=2026-11-01&to=2026-11-04` in the society time zone (default `Asia/Kolkata`). |
| Ids | UUID strings |
| Idempotency | Optional `Idempotency-Key` header on `POST` requests: a retried request with the same key (same user, method, path) replays the first response for 24 h instead of creating a duplicate. State-changing actions (approve, entry, exit…) are additionally protected by the state machine and row locks. |
| Images | Responses contain short-lived **signed URLs** (`/api/v1/files/{id}?expires=…&signature=…`, default 1 h) that load without an `Authorization` header. Do not persist them for longer than that. |

---

## 3. Authentication and users

| Flutter feature (source) | Flutter contract (existing) | Java endpoint | Request | Response | Auth / permission | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Mobile entry → request OTP (`auth/presentation/screens/mobile_entry_screen.dart`, `auth_remote_data_source.dart`) | `POST /api/v1/auth/request-otp` | `POST /api/v1/auth/request-otp` | `{ "mobile": "9876543210", "countryCode": "+91" }` | `{ "requestId": "uuid", "resendAfterSeconds": 30, "expiresInSeconds": 300 }` | Public. Only **registered** users with an active/pending membership or platform role. Rate limited per mobile and per IP. | Mock-only | Implemented |
| OTP screen → verify (`otp_verification_screen.dart`) | `POST /api/v1/auth/verify-otp` | same | `{ "mobile", "otp", "requestId"? }` (`requestId` omitted when null) | `{ "accessToken", "refreshToken", "tokenType": "Bearer", "expiresIn": 900, "refreshExpiresIn": 2592000, "user": UserMe }` | Public. Max 5 attempts per OTP. | Mock-only | Implemented |
| Token refresh (`core/network/auth_interceptor.dart`) | `POST /api/v1/auth/refresh` | same | `{ "refreshToken" }` | same as verify-otp (new **rotated** refresh token) | Public. Reuse of an already-rotated token revokes the whole session (401 `REFRESH_TOKEN_REUSED`). | Coded, untested | Implemented |
| Logout (`auth_repository_impl.dart`) | `POST /api/v1/auth/logout` | same | `{ "refreshToken" }` | `204` | Public (identified by the refresh token); idempotent | Coded, untested | Implemented |
| Session restore / role routing (`auth_controller.dart`, `route_guard.dart`) | `GET /api/v1/users/me` | `GET /api/v1/users/me` **and** `GET /api/v1/auth/me` (alias required by master prompt) | — | `UserMe` (below) | Authenticated | Coded, untested | Implemented |
| Profile setup / edit (`profile_setup_screen.dart`, `profile_repository_impl.dart`) | `PATCH /api/v1/users/me` | same | `{ "name": "Aarav Mehta", "email": null }` | `UserMe` | Authenticated; society/flat/role not editable | Coded, untested | Implemented |
| Notification settings (`notification_settings_screen.dart`) | `GET` / `PUT /api/v1/users/me/notification-preferences` | same | `{ "VISITOR_CHECKED_IN": true, "DELIVERY_ARRIVAL": false, … }` | same map, all types present | Authenticated. `VISITOR_APPROVAL_REQUEST` is always `true` | Coded, untested | Implemented |
| Device registration (`push_notification_handler.dart`) | `POST /api/v1/devices` | same | `{ "token": "<FCM token / FID>", "platform": "ANDROID" \| "IOS" \| "WEB" }` | `{ "id", "platform", "active", "createdAt" }` (token not echoed) | Authenticated; a token moving to another user is re-assigned | Coded, untested | Implemented |
| Device removal on logout | `DELETE /api/v1/devices/{token}` | `DELETE /api/v1/devices/{idOrToken}` (master prompt uses `{id}`; both accepted) | — | `204` | Authenticated; own devices only | Coded, untested | Implemented |

**`UserMe`** (resident variant; guard variant has `"role": "GUARD"`, `"resident": null`):

```json
{
  "id": "0b6c…", "name": "Aarav Mehta", "mobile": "9876543210", "countryCode": "+91",
  "email": "aarav@example.com", "role": "RESIDENT", "roles": ["RESIDENT"],
  "status": "ACTIVE", "profileComplete": true, "avatarUrl": null, "activeSocietyId": "5d1e…",
  "resident": {
    "society": { "id": "5d1e…", "name": "Greenwood Residency", "city": "Pune" },
    "flats": [ { "id": "9a7f…", "tower": "A", "wing": null, "number": "1204", "label": "A-1204" } ],
    "primaryFlatId": "9a7f…", "occupancy": "OWNER",
    "familyMembers": [ { "id": "…", "name": "Priya Mehta", "relation": "Spouse", "mobile": "9876543211" } ]
  },
  "guard": null,
  "memberships": [ { "societyId": "5d1e…", "societyName": "Greenwood Residency", "role": "RESIDENT", "status": "ACTIVE" } ]
}
```

Guard block: `{ "id", "society": {…}, "gate": { "id", "name" }, "shift": "Day shift · 08:00 – 20:00", "onDuty": true, "permissions": ["VISITOR_ENTRY","DELIVERY_ENTRY","STAFF_ATTENDANCE"] }`.

Auth error codes used by Flutter: `USER_NOT_REGISTERED` (404), `USER_INACTIVE` (403), `OTP_RATE_LIMITED` / `RATE_LIMITED` (429),
`OTP_INVALID` (400, message *"Incorrect code. 4 attempts left."*), `OTP_EXPIRED` (400), `OTP_LOCKED` (400).

---

## 4. Reference data, dashboards and activity

| Flutter feature (source) | Flutter contract | Java endpoint | Request | Response | Auth / permission | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Lookups for all forms (`shared/services/reference_data/*`) — falls back to built-in defaults if missing | `GET /api/v1/config/lookups` | same | — | `{ visitorTypes[], deliveryCategories[{code,label,requiresApproval}], staffCategories[], complaintCategories[], noticeCategories[], visitPurposes[], deliveryCompanies[], maxInviteValidityHours, approvalTimeoutSeconds }` | Authenticated; society settings of the current society | Coded, untested | Implemented |
| Guard destination flat picker (`shared/widgets/flat_picker_field.dart`) | `GET /api/v1/society/flats` → **JSON array** | same | — | `[ FlatRef ]` (active flats of the caller's society) | Authenticated member of the society | Coded, untested | Implemented |
| Resident dashboard (`resident_home_screen.dart`) | `GET /api/v1/residents/dashboard` | same | — | `{ pendingVisitors[Visitor], pendingDeliveries[Delivery], todayVisitorCount, insideNowCount, todayDeliveryCount, staffInsideCount, openComplaintCount, unreadNoticeCount, latestNotices[Notice], recentActivity[ActivityItem] }` | RESIDENT; only the caller's active flats | Coded, untested | Implemented |
| Resident activity (`resident_activity_screen.dart`) | `GET /api/v1/residents/activity?kind=&page=&size=` | same | `kind`: `VISITOR\|DELIVERY\|STAFF\|COMPLAINT` | `Page<ActivityItem>` | RESIDENT; own flats | Coded, untested | Implemented |
| Guard dashboard (`guard_home_screen.dart`) | `GET /api/v1/guards/dashboard` | same | — | `{ todayVisitorCount, pendingApprovalCount, approvedWaitingCount, insideNowCount, deliveriesTodayCount, staffInsideCount, recentActivity[] }` | GUARD; own society | Coded, untested | Implemented |
| Duty toggle (`duty_status_card.dart`) | `POST /api/v1/guards/me/duty` | same | `{ "onDuty": true }` | `UserMe` | GUARD; logged in `guard_duty_logs` | Coded, untested | Implemented |
| Guard history (`guard_history_screen.dart`) | `GET /api/v1/guards/activity?kind=&page=&size=` | same | as resident | `Page<ActivityItem>` | GUARD; own society | Coded, untested | Implemented |

`ActivityItem`: `{ "id", "kind": "VISITOR|DELIVERY|STAFF|COMPLAINT", "title", "subtitle", "at", "referenceId", "status" }`.

---

## 5. Visitors (most important module)

### 5.1 Status model — **contract mismatch resolved**

| Flutter (single field) | Backend (two independent fields + source) |
| --- | --- |
| `status`: `PENDING, APPROVED, REJECTED, PRE_APPROVED, CHECKED_IN, CHECKED_OUT, CANCELLED, EXPIRED` | `approvalStatus`: `PENDING, APPROVED, REJECTED, CANCELLED, EXPIRED` · `movementStatus`: `NOT_ENTERED, INSIDE, EXITED` · `source`: `WALK_IN, INVITATION` |

The backend stores the master-prompt model (approval separate from gate movement) and **also returns the Flutter
`status`**, derived as: `INSIDE → CHECKED_IN`, `EXITED → CHECKED_OUT`, otherwise `APPROVED + INVITATION → PRE_APPROVED`,
otherwise `approvalStatus`. Flutter keeps working unchanged; React can use the precise fields.

Visitor types: Flutter `GUEST, FAMILY, SERVICE, CAB, OTHER`; master prompt adds *Delivery Agent*. Backend accepts
`GUEST, FAMILY, SERVICE, DELIVERY, CAB, OTHER` (labels served by `/config/lookups`).

### 5.2 Endpoints

| Flutter feature (source) | Flutter contract | Java endpoint | Request | Response | Auth / permission | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Lists: resident pending/expected/history; guard approvals, inside, history (`resident_visitors_screen.dart`, `guard_approvals_screen.dart`, `visitor_exit_screen.dart`) | `GET /api/v1/visitors?scope=&status=&q=&from=&page=&size=` | same | `scope`: `PENDING\|EXPECTED\|INSIDE\|HISTORY` (default HISTORY); `status` (Flutter status); `q` name/mobile/flat/purpose/vehicle; `from` instant | `Page<Visitor>` | RESIDENT: own flats; GUARD: own society; SOCIETY_ADMIN: own society | Coded, untested | Implemented |
| — (master prompt) | — | `GET /api/v1/guards/pending-visitors`, `GET /api/v1/guards/active-visitors` | `page,size` | `Page<Visitor>` | GUARD | n/a | Implemented (aliases of scope PENDING / INSIDE) |
| Visitor detail (`visitor_detail_screen.dart`) | `GET /api/v1/visitors/{id}` | same | — | `Visitor` | 403 for another flat in the same society; 404 across societies | Coded, untested | Implemented |
| Guard registers walk-in (`guard_new_visitor_screen.dart`) | `POST /api/v1/visitors` (JSON, or multipart `data` + `photo`) | same | `{ name, mobile, type, flatId, purpose, vehicleNumber?, guestCount? }` | `201 Visitor` (`PENDING`) | GUARD, on duty, `VISITOR_ENTRY`, has gate assignment; flat must be in guard's society. Notifies flat residents (`VISITOR_APPROVAL_REQUEST`) | Coded, untested | Implemented |
| Resident invites (`invite_visitor_screen.dart`) | `POST /api/v1/visitors/invites` | `POST /api/v1/visitors/invites` **and** `POST /api/v1/visitor-invitations` | `{ name, mobile, type, flatId, purpose, validFrom, validUntil, guestCount, vehicleNumber? }` | `201 Visitor` with `status: PRE_APPROVED`, 6-digit `passCode` | RESIDENT of that flat; window must end in the future, end > start, ≤ `maxInviteValidityHours` | Coded, untested | Implemented |
| — (master prompt) | — | `GET /api/v1/visitor-invitations` | `page,size` | `Page<Visitor>` (source INVITATION) | RESIDENT own flats / GUARD / ADMIN society | n/a | Implemented |
| Approve (`visitor_decision_buttons.dart`) | `POST /api/v1/visitors/{id}/approve` | same | — | `Visitor` | RESIDENT of the flat; only `PENDING` (else 409 `VISITOR_ALREADY_DECIDED`). Notifies gate guards | Coded, untested | Implemented |
| Reject | `POST /api/v1/visitors/{id}/reject` | same | `{ "reason": "Not at home" }` (optional, ≤ 200) | `Visitor` | same as approve | Coded, untested | Implemented |
| Cancel | `POST /api/v1/visitors/{id}/cancel` | same | — | `Visitor` | GUARD: pending walk-ins. RESIDENT: own upcoming invites | Coded, untested | Implemented |
| Mark entry (`guard_approvals_screen.dart`, `verify_pass_screen.dart`) | `POST /api/v1/visitors/{id}/entry` | same | — | `Visitor` | GUARD on duty with `VISITOR_ENTRY`. Only APPROVED (or invitation inside its window). Rejected → 403 `VISITOR_REJECTED`; pending → 409; already inside → 409 `VISITOR_ALREADY_INSIDE`. Notifies residents (`VISITOR_CHECKED_IN`) | Coded, untested | Implemented |
| Mark exit (`visitor_exit_screen.dart`) | `POST /api/v1/visitors/{id}/exit` | same | — | `Visitor` | GUARD. Only INSIDE; second call → 409 `VISITOR_ALREADY_EXITED`; never entered → 409 `VISITOR_NOT_INSIDE` | Coded, untested | Implemented |
| Verify invite code (`verify_pass_screen.dart`) | `POST /api/v1/visitors/verify-pass` | same | `{ "passCode": "482913" }` | `Visitor` | GUARD on duty; 404 unknown, 400 not valid now/expired/cancelled, 409 already used | Coded, untested | Implemented |

**Visitor JSON**

```json
{
  "id": "…", "name": "Vikram Iyer", "mobile": "9822011122", "type": "GUEST", "photoUrl": null,
  "flat": { "id": "…", "tower": "A", "wing": null, "number": "1204", "label": "A-1204" },
  "gate": { "id": "…", "name": "Main Gate" },
  "purpose": "Family visit", "status": "PENDING",
  "approvalStatus": "PENDING", "movementStatus": "NOT_ENTERED", "source": "WALK_IN",
  "requestedAt": "2026-11-04T10:15:00Z", "decidedAt": null, "decidedBy": null, "rejectionReason": null,
  "entryAt": null, "exitAt": null, "vehicleNumber": null, "createdBy": "Ramesh Yadav",
  "passCode": null, "validFrom": null, "validUntil": null, "guestCount": 1,
  "history": [ { "title": "Request created at Main Gate", "at": "…", "actor": "Ramesh Yadav", "status": "PENDING", "description": null } ]
}
```

`passCode` is only returned to residents of the flat, admins, and guards after a successful `verify-pass`.

---

## 6. Deliveries, domestic staff, complaints, notices, notifications

### 6.1 Deliveries

Flutter statuses `PENDING, APPROVED, REJECTED, LEFT_AT_GATE, ENTERED, COMPLETED, CANCELLED` are derived the same way
as visitors from `approvalStatus` (`PENDING, APPROVED, REJECTED, LEFT_AT_GATE, CANCELLED`) and the shared
`movementStatus` (`INSIDE → ENTERED`, `EXITED → COMPLETED`). Entry/exit use the **same gate-movement component** as visitors.

| Flutter feature (source) | Flutter contract | Java endpoint | Request | Response | Auth / permission | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Lists (`resident_deliveries_screen.dart`, guard home) | `GET /api/v1/deliveries?scope=&q=&from=&page=&size=` | same | `scope`: `PENDING\|ACTIVE\|HISTORY` | `Page<Delivery>` | RESIDENT own flats; GUARD/ADMIN society | Coded, untested | Implemented |
| Detail (`delivery_detail_screen.dart`) | `GET /api/v1/deliveries/{id}` | same | — | `Delivery` | as above | Coded, untested | Implemented |
| Guard registers (`guard_new_delivery_screen.dart`) | `POST /api/v1/deliveries` | same | `{ category, company, agentName, agentMobile?, flatId, packageCount, notes? }` | `201 Delivery` — `PENDING` or `APPROVED` from the society's category rule | GUARD on duty with `DELIVERY_ENTRY`. Notifies residents (`DELIVERY_ARRIVAL`) | Coded, untested | Implemented |
| Resident decision | `POST /api/v1/deliveries/{id}/approve` · `/reject` · `/leave-at-gate` | same | — | `Delivery` | RESIDENT of the flat; only `PENDING` | Coded, untested | Implemented |
| Guard movement | `POST /api/v1/deliveries/{id}/entry` · `/exit` | same | — | `Delivery` | GUARD on duty; `APPROVED → ENTERED → COMPLETED`; duplicates 409 | Coded, untested | Implemented |

`Delivery`: `{ id, category, company, agentName, agentMobile, flat, gate, status, approvalStatus, movementStatus, requestedAt, requiresApproval, decidedAt, decidedBy, entryAt, exitAt, packageCount, notes, history[] }`.

### 6.2 Domestic staff

| Flutter feature (source) | Flutter contract | Java endpoint | Request | Response | Auth / permission | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Staff list (`resident_staff_screen.dart`, `guard_staff_screen.dart`) | `GET /api/v1/domestic-staff?q=&presence=&category=&page=&size=` | same | `presence`: `INSIDE\|OUTSIDE` | `Page<DomesticStaff>` | RESIDENT: staff assigned to own flats; GUARD/ADMIN: society | Coded, untested | Implemented |
| Staff detail (`staff_detail_screen.dart`) | `GET /api/v1/domestic-staff/{id}` | same | — | `DomesticStaff` | as above | Coded, untested | Implemented |
| Attendance list | `GET /api/v1/domestic-staff/attendance?staffId=&from=&page=&size=` | same **and** `GET /api/v1/domestic-staff/{id}/attendance` (master prompt) | | `Page<Attendance>` | as above | Coded, untested | Implemented |
| Check-in / out | `POST /api/v1/domestic-staff/{id}/check-in` · `/check-out` | same | — | `DomesticStaff` | GUARD on duty with `STAFF_ATTENDANCE`; duplicate → 409. Check-in notifies residents (`DOMESTIC_HELP_ARRIVAL`) | Coded, untested | Implemented |
| — (React admin) | — | `POST /api/v1/domestic-staff`, `PUT /api/v1/domestic-staff/{id}`, `PATCH /api/v1/domestic-staff/{id}/status` | `{ name, mobile, category, flatIds[], passNumber?, workingSince? }` | `DomesticStaff` | SOCIETY_ADMIN | n/a | Implemented |

`DomesticStaff`: `{ id, name, mobile, category, photoUrl, assignedFlats[FlatRef], inside, lastCheckInAt, lastCheckOutAt, workingSince, passNumber, status }`.
`Attendance`: `{ id, staffId, staffName, category, checkInAt, checkOutAt, gate, recordedBy, checkOutRecordedBy }`.

### 6.3 Complaints

| Flutter feature (source) | Flutter contract | Java endpoint | Request | Response | Auth / permission | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| List (`complaints_screen.dart`) | `GET /api/v1/complaints?status=&page=&size=` | same (+ `category`, `flatId`, `q` for admins) | | `Page<Complaint>` | RESIDENT own flats; SOCIETY_ADMIN society | Coded, untested | Implemented |
| Detail (`complaint_detail_screen.dart`) | `GET /api/v1/complaints/{id}` | same | — | `Complaint` (with history, non-internal comments) | as above | Coded, untested | Implemented |
| Raise (`new_complaint_screen.dart`) | `POST /api/v1/complaints` (JSON, or multipart `data` + `image`) | same | `{ category, title, description, flatId }` | `201 Complaint` with `ticketNumber` `CMP-1001` | RESIDENT of the flat | Coded, untested | Implemented |
| — (React admin / master prompt) | — | `PUT /api/v1/complaints/{id}` · `PATCH /api/v1/complaints/{id}/status` · `POST /api/v1/complaints/{id}/comments` | `PUT`: `{ title?, description?, category?, assignedToUserId? }`; `PATCH`: `{ status, remarks? }`; comment: `{ body, internal? }` | `Complaint` / `Comment` | Status: SOCIETY_ADMIN (resident may only close a `RESOLVED` complaint). Sends `COMPLAINT_UPDATE` | Flutter: status changes "come from the admin panel" | Implemented |

`Complaint`: `{ id, ticketNumber, category, title, description, attachments[url], createdAt, updatedAt, status, adminRemarks, flat, raisedBy, assignedTo, history[], comments[] }`.

### 6.4 Notices

| Flutter feature (source) | Flutter contract | Java endpoint | Request | Response | Auth / permission | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| List (`notices_screen.dart`) | `GET /api/v1/notices?category=&unread=&page=&size=` | same | | `Page<Notice>` | Members see **published** notices for their society and audience; admins also see drafts | Coded, untested | Implemented |
| Detail (`notice_detail_screen.dart`) | `GET /api/v1/notices/{id}` | same | — | `Notice` | as above | Coded, untested | Implemented |
| Mark read | `POST /api/v1/notices/{id}/read` | same | — | `204` | as above; idempotent | Coded, untested | Implemented |
| — (React admin) | — | `POST /api/v1/notices` · `PUT /{id}` · `DELETE /{id}` · `POST /{id}/publish` · `POST /{id}/attachments` (multipart `file`) | `{ title, body, category, important, audience: ALL\|RESIDENTS\|GUARDS\|TOWERS, towerIds[], publish }` | `Notice` | SOCIETY_ADMIN. Publishing notifies the audience (`ANNOUNCEMENT`) | n/a | Implemented |

`Notice`: `{ id, title, body, category, publishedAt, postedBy, important, read, audience (label, e.g. "All residents", "Tower A"), audienceType, towerIds[], status, attachments[{name,url,size}] }`.

### 6.5 Notifications

| Flutter feature (source) | Flutter contract | Java endpoint | Request | Response | Auth | Flutter status | Backend |
| --- | --- | --- | --- | --- | --- | --- | --- |
| List (`notifications_screen.dart`) | `GET /api/v1/notifications?page=&size=` | same | | `Page<{ id, type, title, body, createdAt, read, referenceId, referenceType }>` | own only | Coded, untested | Implemented |
| Badge (`notification_bell.dart`) | `GET /api/v1/notifications/unread-count` | same | — | `{ "count": 3 }` | own only | Coded, untested | Implemented |
| Mark read | `POST /api/v1/notifications/{id}/read` | `POST` (Flutter) **and** `PATCH` (master prompt) | — | `204` | own only | Coded, untested | Implemented |
| Mark all read | `POST /api/v1/notifications/read-all` | same | — | `204` | own only | Coded, untested | Implemented |
| Push payload (`push_notification_service.dart`) | `notification{title,body}` + `data{type, referenceId, notificationId}` | Firebase Admin SDK, `Message` with the same keys (+ `referenceType`) | | | | **Blocked** (Firebase config) | Implemented; FCM delivery untested (no Firebase project) |

Types: `VISITOR_APPROVAL_REQUEST, VISITOR_APPROVED, VISITOR_REJECTED, VISITOR_CHECKED_IN, DELIVERY_ARRIVAL, DOMESTIC_HELP_ARRIVAL, COMPLAINT_UPDATE, ANNOUNCEMENT, GENERAL`.

---

## 7. Backend-only APIs (React admin dashboard and platform admin)

None of these exist in Flutter. All are implemented and covered by integration tests; see Swagger UI and [docs/api-contracts.md](docs/api-contracts.md).

| Area | Endpoints | Roles |
| --- | --- | --- |
| Societies | `POST/GET /societies`, `GET/PUT /societies/{id}`, `PATCH /societies/{id}/status`, `GET/PUT /societies/{id}/settings`, `GET/POST /societies/{id}/admins`, `DELETE /societies/{id}/admins/{userId}` | SUPER_ADMIN (all); SOCIETY_ADMIN (own society: read, update settings, list admins) |
| Platform | `GET /platform/stats`, `GET/PUT /platform/settings`, `PATCH /users/{id}/status` | SUPER_ADMIN |
| Towers / wings / flats | `POST/GET /towers`, `PUT /towers/{id}`, `POST/GET /towers/{id}/wings`, `POST/GET /flats`, `POST /flats/bulk`, `GET/PUT /flats/{id}`, `PATCH /flats/{id}/status`, `GET /flats/{id}/occupancy-history` | SOCIETY_ADMIN |
| Residents | `GET/POST /residents`, `GET/PUT /residents/{id}`, `POST /residents/{id}/approve`, `POST /residents/{id}/reject`, `POST /residents/{id}/end`, `GET /residents/me`, `GET/POST /residents/me/family-members`, `DELETE /residents/me/family-members/{id}` | SOCIETY_ADMIN; RESIDENT (owner can request a co-resident/tenant → `PENDING`, admin approves) |
| Guards & gates | `POST/GET /guards`, `GET/PUT /guards/{id}`, `PATCH /guards/{id}/status`, `POST /guards/{id}/assignments`, `GET /guards/{id}/activity`, `POST/GET /gates`, `PUT /gates/{id}`, `PATCH /gates/{id}/status` | SOCIETY_ADMIN |
| Reports & audit | `GET /admin/dashboard`, `GET /reports/visitors`, `GET /reports/deliveries`, `GET /reports/complaints`, `GET /audit-logs` | SOCIETY_ADMIN (own society), SUPER_ADMIN |

---

## 8. Contract mismatches and resolutions

| # | Mismatch | Resolution |
| --- | --- | --- |
| 1 | Master prompt §7 wraps successes in `{success, message, data, timestamp}`; Flutter reads raw bodies and Spring `Page` JSON | **Raw JSON** chosen by the project owner. Error responses follow §7 (`success:false, code, message, timestamp`) plus `errors[]`, which Flutter already parses. |
| 2 | Single visitor/delivery `status` (Flutter) vs approval + movement statuses (master prompt) | Both returned: precise `approvalStatus` + `movementStatus` and the derived Flutter `status` (§5.1). |
| 3 | `/auth/me` (prompt) vs `/users/me` (Flutter) | Both served by the same handler. |
| 4 | `/visitor-invitations` (prompt) vs `/visitors/invites` (Flutter) | Both served. |
| 5 | `DELETE /devices/{id}` (prompt) vs `DELETE /devices/{token}` (Flutter) | Path value is matched against the caller's device id first, then token. |
| 6 | `PATCH /notifications/{id}/read` (prompt) vs `POST` (Flutter) | Both methods mapped. |
| 7 | `/guards/pending-visitors`, `/guards/active-visitors` (prompt) vs `GET /visitors?scope=` (Flutter) | Both served. |
| 8 | Visitor types: Flutter has `CAB`, prompt has *Delivery Agent* | Union accepted: `GUEST, FAMILY, SERVICE, DELIVERY, CAB, OTHER`. |
| 9 | Flutter `AppUserDto` **requires** `guard.gate` (`reqObject('gate')`); a guard with no gate assignment would fail to parse | Backend returns `gate: null` when unassigned and rejects gate operations with 403 `GUARD_NO_GATE`. **Admins must assign a gate before a guard signs in.** Recommended Flutter change (needs approval): make `gate` optional. |
| 10 | `requestOtp` for an unknown number returns 404 `USER_NOT_REGISTERED` (Flutter contract) — enables account enumeration | Kept for UX parity; mitigated by per-mobile and per-IP rate limits. Can be switched to a generic 200 later if the UX changes. |
| 11 | Image URLs: Flutter caches `/users/me` JSON (incl. `avatarUrl`) | URLs are signed and expire (1 h). Flutter should refresh `/users/me` rather than rely on cached URLs. |
| 12 | FCM target: Flutter comments say firebase_messaging 17 reports a *Firebase Installation ID* via `onRegistered` and "the backend should use it as the FCM send target" | Backend sends to the registered value with the Admin SDK `Message.setToken(...)`. **Not verified** — needs a real Firebase project and device. If FCM rejects FIDs as tokens, Flutter must register the FCM registration token instead. |
| 13 | Complaint status changes in Flutter "come from the admin panel" | `PATCH /complaints/{id}/status` for admins; residents may close a `RESOLVED` complaint (optional for Flutter). |
| 14 | Family members: Flutter now manages them per flat (`/flats/{flatId}/family-members`, with `minor` and `appAccess`) | Served since V10 (§12). The older `/residents/me/family-members` stays for compatibility and still returns relation labels (`Spouse`). |
| 15 | Flutter has no society-context selector | Not needed for single-society users. Multi-society users get a default context; Flutter may send `X-Society-Id` later. |

---

## 9. End-to-end test checklist

To be executed once both projects run together (`flutter run --dart-define=USE_MOCK=false --dart-define=API_BASE_URL=…`).
**None of these have been executed yet.**

- [ ] OTP login as resident (`9876543210`) → resident dashboard; as guard (`9876500001`) → guard dashboard (dev OTP `123456`).
- [ ] Unregistered number → "not registered" message; inactive account (`9876500009`) → blocked message.
- [ ] Wrong OTP five times → `OTP_LOCKED`; request a new code works after the resend timer.
- [ ] Access token expiry → silent refresh → request retried; revoked session → app signs out.
- [ ] New user (`9876500002`) → profile setup → `PATCH /users/me` → dashboard.
- [ ] Guard toggles duty off → gate actions show "Start your shift…" (`GUARD_OFF_DUTY`).
- [ ] Guard registers walk-in visitor (with and without photo) → resident gets notification → approves → guard approvals screen updates within 5 s → mark entry → resident gets "has entered" → mark exit.
- [ ] Resident rejects → guard sees rejection → entry blocked (403).
- [ ] Resident creates invite → shares 6-digit code → guard verifies code → mark entry → code cannot be reused.
- [ ] Delivery: FOOD (needs approval) and COURIER (auto-approved) flows, leave-at-gate.
- [ ] Domestic staff check-in → resident notified → check-out → attendance history visible to resident.
- [ ] Complaint with photo → admin changes status (Swagger/React) → resident notified and timeline updated.
- [ ] Admin publishes notice → resident notified → unread badge → open → read state persists.
- [ ] Notification list, unread count, mark one / all read, preferences persist.
- [ ] Push on a physical device with real Firebase config (blocked until Firebase is configured).
- [ ] Logout → device token removed → refresh token rejected.

## 10. API base URL per environment (Flutter `API_BASE_URL`)

| Where the app runs | Value |
| --- | --- |
| Android emulator | `http://10.0.2.2:8080` (Flutter default) |
| iOS simulator | `http://localhost:8080` |
| Chrome / Flutter web | `http://localhost:8080` — add the dev server origin (e.g. `http://localhost:5000`) to `CORS_ALLOWED_ORIGINS` |
| Physical device on the same Wi-Fi | `http://<PC LAN IP>:8080` (allow port 8080 in Windows Firewall; debug builds allow HTTP) |
| Production | `https://api.<your-domain>` (HTTPS required by Flutter release builds) |

## 11. How the backend matches what the Flutter code parses (verified against captured responses)

| Flutter parser | Field checks |
| --- | --- |
| `AuthTokens.fromJson` | `accessToken`, `refreshToken`, `expiresIn` (seconds) present |
| `AppUserDto.fromJson` | `id`, `name`, `mobile`, `email`, `role` (`RESIDENT`/`GUARD`), `status` (`ACTIVE`), `profileComplete`, `avatarUrl`; `resident.society{id,name,city}`, `resident.flats[{id,tower,number}]`, `primaryFlatId`, `occupancy`, `familyMembers[{id,name,relation,mobile}]`; `guard.society`, `guard.gate{id,name}`, `guard.shift`, `guard.onDuty`, `guard.permissions[]` |
| `VisitorDto.fromJson` | all fields of §5.2 incl. `history[{title,at,actor,status,description}]`; `status` uses the Flutter enum names |
| `DeliveryDto.fromJson` | `category`, `company`, `agentName`, `agentMobile`, `flat`, `gate`, `status`, `requestedAt`, `requiresApproval`, `decidedAt`, `entryAt`, `exitAt`, `packageCount`, `notes`, `history` |
| `DomesticStaffDto` | `assignedFlats`, `inside`, `lastCheckInAt`, `lastCheckOutAt`, `workingSince` (date `2023-04-01`, parsed by `DateTime.tryParse`), `passNumber`; attendance `staffId`, `staffName`, `category`, `checkInAt`, `checkOutAt`, `gate`, `recordedBy` |
| `ComplaintDto` | `ticketNumber`, `attachments` (URL strings), `adminRemarks`, `flat`, `history` |
| `NoticeDto` | `publishedAt`, `postedBy`, `important`, `read`, `audience` (label), `attachments[{name,url,size}]` |
| `NotificationDto` | `type`, `title`, `body`, `createdAt`, `read`, `referenceId`; unread count `{ "count": n }` |
| `Paginated.fromSpringPage` | `content`, `number`, `size`, `totalElements`, `totalPages`, `last` |
| `mapDioException` | `message`, `code`, `errors[{field,message}]` |
| `ActivityItem.fromJson` | `id`, `kind`, `title`, `subtitle`, `at`, `referenceId`, `status` |
| `ReferenceData.fromJson` | `visitorTypes`, `deliveryCategories[{code,label,requiresApproval}]`, `staffCategories`, `complaintCategories`, `noticeCategories`, `visitPurposes`, `deliveryCompanies`, `maxInviteValidityHours`, `approvalTimeoutSeconds` |

Timestamps: the backend emits UTC instants with up to 6 fractional digits (`2026-11-04T07:01:03.545641Z`), which
`DateTime.tryParse` accepts.

## 12. Resident household, community and safety (V10, added 2026-11-27)

Built to the Flutter contract in `mygateapp/docs/API_INTEGRATION.md` and the JSON comments in the Flutter DTO files.
Migration `V10__resident_safety_and_community.sql`; tests `HouseholdIT`, `CommunityIT`, `SafetyIT`.

| Flutter feature | Endpoints | Who | Notes |
| --- | --- | --- | --- |
| Family members | `GET/POST /flats/{flatId}/family-members`, `PUT/DELETE /flats/{flatId}/family-members/{id}` | residents of the flat | Registered residents first (`registeredResident: true`, read-only, 403). Max 10 (409). `appAccess` needs a mobile and an adult; it creates a `FAMILY` flat membership (own OTP sign-in). Turning it off or deleting ends the membership and revokes the member's sessions (next call 401). |
| Pets | `GET/POST /flats/{flatId}/pets`, `PUT/DELETE /flats/{flatId}/pets/{id}` | residents of the flat | Max 6 (409); `vaccinatedUntil` is a date within 3 years. |
| Service visits | `GET /visitors?type=SERVICE` | both | New `type` filter (any visitor type code). |
| Directory | `GET /directory/contacts`, `GET /directory/residents?q=`, `GET/PUT /directory/me` | residents | Contacts = society office phone, guards on duty at their gate, national emergency numbers (no committee data source yet). `mobile` is null unless that resident set `showMobile`. |
| Polls | `GET /polls?scope=OPEN\|CLOSED`, `GET /polls/{id}`, `POST /polls`, `POST /polls/{id}/vote`, `POST /polls/{id}/close` | residents | Sends `POLL`. Vote changeable while open; close = creator only. |
| Events | `GET /events?scope=UPCOMING\|PAST`, `GET /events/{id}`, `POST /events`, `PUT /events/{id}/rsvp`, `POST /events/{id}/cancel` | residents | Sends `EVENT`; organizer marked going (1); cancel = organizer only, tells everyone who RSVP'd. |
| Feedback | `POST /feedback` | any signed-in user | 201 `{id, createdAt}`; at most 10 per hour per user. |
| Gate passes | `GET /gate-passes?scope=CURRENT\|PAST`, `GET /gate-passes/{id}`, `GET /gate-passes/verify?code=`, `POST /gate-passes`, `POST /gate-passes/{id}/cancel`, `/allow-exit`, `/reject` | resident creates / cancels; guard (on duty, `VISITOR_ENTRY`) verifies, lets out, stops | One use; 6-digit code unique among ACTIVE passes; exit from 30 min before `validFrom`; sends `GATE_PASS_UPDATE`; unused passes expire (job). |
| Kid exit passes | `GET /kid-exit-passes?scope=CURRENT\|PAST`, `GET /kid-exit-passes/{id}`, `POST /kid-exit-passes`, `POST /kid-exit-passes/{id}/cancel`, `/exit`, `/return` | parent creates / cancels; guard records exit / return | Child must be a minor family member of the flat; overlap 409; exit from 15 min before `validFrom`; sends `KID_EXIT_UPDATE`. |
| Emergency alerts (SOS) | `GET /emergency-alerts?active=`, `GET /emergency-alerts/{id}`, `POST /emergency-alerts`, `POST /emergency-alerts/{id}/acknowledge`, `/respond`, `/resolve`, `/cancel` | resident raises / cancels; any guard of the society responds | One open alert per flat (409). `EMERGENCY_ALERT` to every guard (on or off duty) and the flat's other residents; `EMERGENCY_ALERT_UPDATE` on every change. Both mandatory (high-priority push). `Idempotency-Key` honoured. |

V16 (2026-12-06) lets the society office use the same endpoints from the dashboard: it reads SOS, passes, polls and
events, acknowledges / resolves an SOS (note required), closes polls and cancels events (reason required). See
`docs/api-contracts.md` § Permissions. For the app: `PollResponse` gained `closedEarlyBy`, `EventResponse` gained
`rsvpCount`, `cancelledAt`, `cancelledBy`, `cancellationReason`, and the organizer may send `{ "reason" }` with
`POST /events/{id}/cancel` (optional). An SOS may now be acknowledged by the office (history: "Acknowledged by the
society office").

Notification types added: `EMERGENCY_ALERT`, `EMERGENCY_ALERT_UPDATE`, `KID_EXIT_UPDATE`, `GATE_PASS_UPDATE`, `POLL`,
`EVENT`. `PUT /users/me/notification-preferences` now ignores type codes it does not know instead of failing with 400.

Not done (needs a decision or Flutter work): SMS/call to family members without app access during an SOS;
a committee/contacts admin API; Flutter `OccupancyType` has no `FAMILY`, so a family member with app access is shown
as "Owner" on the Society screen.

SOS pushes (`EMERGENCY_ALERT` only, not its updates) carry `android.notification.channel_id = "emergency_alerts"`,
the alarm channel the app creates in `MainActivity`. Every other push uses the app's default channel (`gate_updates`).

## 13. Amenity booking and maintenance bills (V11, added 2026-11-30)

Built to the Flutter contract in `mygateapp/docs/AMENITY_BILLING_API.md`. Migration
`V11__amenities_and_maintenance_bills.sql`; tests `AmenityBookingIT`, `MaintenanceBillIT`, and the app's live contract test
`test/live/amenity_billing_live_api_test.dart`. The app shows both features by default; a build for a server older
than V11 sets `--dart-define=AMENITY_API=false` / `--dart-define=BILLING_API=false`.

| Flutter feature | Endpoints | Who | Notes |
| --- | --- | --- | --- |
| Amenities | `GET /amenities`, `GET /amenities/{id}`, `GET /amenities/{id}/slots?date=` | residents, society office | Open amenities first. Slots run from `opensAt` every `slotMinutes` until `closesAt` (society time zone). `available` is false when held, started, beyond `maxAdvanceDays` or the amenity is closed; `bookedByMe` = one of the caller's flats holds it. |
| Amenity bookings | `GET /amenity-bookings?scope=UPCOMING\|PAST`, `GET /amenity-bookings/{id}`, `POST /amenity-bookings`, `POST /amenity-bookings/{id}/cancel` | residents (own flats); office sees all | `PENDING` when the amenity needs approval, else `CONFIRMED`; a confirmed booking that is over reads `COMPLETED`. Field errors 400 (`startsAt`, `guests`, `note`, all at once); 409 `AMENITY_CLOSED`, `AMENITY_SLOT_TAKEN`, `AMENITY_BOOKING_LIMIT` (2 upcoming per flat per amenity); cancel until `cancelCutoffMinutes` before start, else 409. Fee and cutoff are copied at booking time. |
| Maintenance bills | `GET /maintenance-bills/summary`, `GET /maintenance-bills?scope=DUE\|PAID`, `GET /maintenance-bills/{id}` | residents (own flats, read-only); office sees all | `overdueCount` = unsettled bills whose `dueDate` has passed; `nextDueDate` = earliest due date of the unsettled bills not yet overdue. |

Society office endpoints (admin panel, not called by the app): `POST /amenities`, `PUT /amenities/{id}` (opening hours,
slot length, fee, rules, `active`), `POST /amenity-bookings/{id}/approve`, `POST /amenity-bookings/{id}/reject`
(`{reason}`), `POST /maintenance-bills` (`{flatId, period: first day of month, dueDate, lines: [{label, amount}], note}`;
one bill per flat per month, number `{societyCode}/{yyyy-MM}/{flat}`), `POST /maintenance-bills/{id}/payments`
(`{amount, method, reference?, paidAt?}`, up to the balance), `POST /maintenance-bills/{id}/waive` (`{note?}`).
Permissions: `AMENITY_BOOK`, `BILL_VIEW_OWN` (residents); `AMENITY_MANAGE`, `BILLING_MANAGE` (society and super admins).

Notification types added: `AMENITY_BOOKING` (office confirmed or rejected a booking) and `MAINTENANCE_BILL` (bill
issued). The app opens the booking or the bill when one is tapped.

Not done: the "3 days before the due date" bill reminder push, blocking amenity dates/slots by the office (no `blocked`
reason yet besides `active=false`), bulk bill generation and the defaulters report (admin dashboard work).

## 14. Add Home: self sign-up and flat requests (V12, added 2026-12-01)

Built to the Flutter contract in `mygateapp/docs/HOME_SETUP_API.md`. Migration `V12__self_service_flat_requests.sql`;
tests `OnboardingIT`, `AuthServiceSelfSignupTest`, updated `AuthFlowIT` / `OtpRateLimitIT`, and the app's live contract
test `test/live/home_setup_live_api_test.dart`. The admin panel is unchanged.

**Sign-in.** With `app.auth.self-signup-enabled` (`SELF_SIGNUP_ENABLED`, default `true`) any number gets an OTP; the
account is created when the OTP is verified (`role: null`, `profileComplete: false`). Inactive accounts are still
refused (403 `USER_INACTIVE`) and the OTP rate limits apply to new numbers too. With `false` the old rule applies
(404 `USER_NOT_REGISTERED`, 403 `NO_ACTIVE_MEMBERSHIP`). A user without an ACTIVE society membership has no role, so
every society endpoint still answers 403 until the office approves a flat.

| Flutter feature | Endpoints | Who | Notes |
| --- | --- | --- | --- |
| Add Home lists | `GET /onboarding/countries`, `/onboarding/cities?country=&q=`, `/onboarding/societies?country=&city=&q=`, `/onboarding/societies/{id}/buildings`, `/onboarding/buildings/{id}/flats?q=` | any signed-in user | Active societies, towers and flats only. No contact details, no residents. Societies capped at 50; the 9 cities with most societies are `popular`. |
| Ask to join a flat | `POST /onboarding/flat-requests` (JSON, or multipart `data` + up to 3 `documents`) | any signed-in user with a name | Creates a PENDING flat membership (`self_requested`), so the panel's Pending approvals list shows it. `relation` OWNER / CO_OWNER / OWNER_FAMILY / TENANT maps to occupancy OWNER / OWNER / FAMILY / TENANT. LET_OUT and VACANT only for owners. Owner name/mobile kept for tenants. 409 `RESIDENT_ALREADY_LINKED`, 409 `FLAT_REQUEST_LIMIT` (3 waiting). Admins notified with the details in the text. |
| My homes / Manage Flats | `GET /onboarding/flat-requests`, `DELETE /onboarding/flat-requests/{id}` | the requester | ACTIVE, PENDING and the last 30 days' REJECTED (with `rejectionReason`). Withdraw only a PENDING self request (row and documents deleted). |
| Test notification | `POST /notifications/test` | any signed-in user | GENERAL push to the caller, sent even if general notifications are off. |

**Decisions.** The office keeps using `POST /residents/{id}/approve|reject`. Approval now notifies with
`referenceType: RESIDENCE` (the app reloads `/users/me` and opens the home); rejection now notifies too, with the
reason. An approved OWNER_FAMILY request is also listed in the flat's My Family (relation OTHER, app access) so the
owner can remove it. `GET /residents` and `/residents/{id}` add `selfRequested`, `relation`, `occupancyStatus`,
`ownerName`, `ownerMobile` and `documents` (signed links) for the panel to show later.

**Config.** `spring.servlet.multipart.max-request-size` is now 16 MB (3 documents of 5 MB); a reverse proxy in front
of the API needs a body limit of at least that much for `POST /onboarding/flat-requests`.

Not done: showing the new request fields and documents in the admin panel, a per-society switch for self sign-up,
letting the flat's owner approve a tenant or family request, and switching between several approved flats in the app.

---

## 15. Part 1: production launch features (V17-V22, added 2026-12-11)

Full request and response shapes: `BACKEND_API_CONTRACT.md`. Flutter endpoint constants are in
`lib/core/network/api_endpoints.dart`. Every feature below was built on both sides together. Each has backend tests
(`*IT`) and Flutter unit and widget tests. The ones marked "live" are also covered by the app's live contract tests
(`test/live/core_live_api_test.dart`) against a running backend.

### 15.1 OTP sign-in (feature 1) and authentication audit (feature 5)

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| Login, OTP, resend timer, session refresh, logout (`features/auth`) | `/auth/request-otp`, `/auth/verify-otp`, `/auth/refresh`, `/auth/logout` (unchanged) | SMS now via MSG91 / Fast2SMS (DLT) or Twilio, chosen by `SMS_PROVIDER`. Error messages are localized; `OTP_LOCKED`, `OTP_EXPIRED`, `OTP_RATE_LIMITED` map to their own messages. |
| Every request (`core/network/api_client.dart`) | headers `X-App-Version`, `X-Device-Platform` | Written with sign-in events in the audit log (`entityType=AUTH`). The debug log never prints request bodies (they carry OTPs and refresh tokens). |

### 15.2 Push notifications (feature 2)

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| Device registration (`shared/services/push`, `features/notifications`) | `POST /devices`, `DELETE /devices/{idOrToken}` (unchanged) | Registered after sign-in, removed at sign-out. Push only with `--dart-define=ENABLE_PUSH=true` and `google-services.json`. |
| Notification list and deep links (`notification_routing.dart`) | `GET /notifications`, unread count, mark read | New type `DOMESTIC_HELP_UPDATE` opens the resident's domestic help. `pushStatus` is for the office; the app ignores it. |
| Office broadcast | `POST /notifications/broadcast` | Dashboard only (not built yet, see `REACT_ADMIN_PENDING_TASKS.md`). Arrives in the app as `ANNOUNCEMENT`. |

### 15.3 Online payments, Razorpay (feature 3, V17)

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| "Pay now" on a bill (`billing/.../bill_detail_screen.dart`) and on pending parking payments (`parking/.../paid_parking_screen.dart`, `permits_screen.dart`, `payment_receipt_screen.dart`) via `payments/presentation/pay_online.dart` | `GET /payments/online/availability`, `POST /payments/online/orders` | The button shows only when `available`. The amount comes from the server. |
| Razorpay Checkout (`payments/data/razorpay_checkout_launcher.dart`, package `razorpay_flutter`) | `POST /payments/online/orders/{id}/verify`, `.../cancel` | Success hands the three Checkout values to `verify`; closing or a failure calls `cancel`. The app never decides that a payment succeeded. |
| Result screen (`/resident/payments/{id}`, `payment_result_screen.dart`) | `GET /payments/online/orders/{id}?refresh=true` | Shows paid, failed, cancelled or "confirming" (polls `refresh=true`). |
| Transaction history (`/resident/payments`, `online_payments_screen.dart`) | `GET /payments/online/orders` | The resident's own payments. |

### 15.4 Domestic help registration (feature 4, V18), live

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| My domestic help list (`features/domestic_help`) | `GET /domestic-staff/mine` | Shows `approvalStatus`: waiting, approved, or rejected with the reason. |
| Add help (`/resident/staff/add`, `staff_registration_screen.dart`) | `POST /domestic-staff/registrations`, photo `POST /domestic-staff/{id}/photo` | Categories include cleaner, babysitter, caretaker. The outcome `SUBMITTED` / `LINKED` / `LINKED_PENDING` / `ALREADY_ADDED` is shown as a message. |
| Correct or resubmit (`/resident/staff/{id}/edit`) | `PUT /domestic-staff/registrations/{id}` | Pending or rejected registrations only. |
| Remove from my flat | `DELETE /domestic-staff/{id}/flats/{flatId}` | |
| Attendance history | `GET /domestic-staff/{id}/attendance` (unchanged) | |

### 15.5 QR visitor passes (feature 6, V19) and recurring invitations (feature 7, V20), live

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| Invite form (`invite_visitor_screen.dart`): one-time, several entries (with a limit) or recurring (weekdays, daily window, date range) | `POST /visitor-invitations` with `entryMode`, `maxEntries`, `recurrenceDays`, `dailyStart`, `dailyEnd` | The form offers only values the server accepts: 2, 3, 5 or 10 entries or no limit; recurring for 1, 2, 4, 8 or 12 weeks starting within 30 days; a daily window within one day. |
| Pass card (`invite_code_card.dart`): QR (`qr_flutter`), 6-digit code, validity, entries left; share as a QR image with a message (`share_plus`) | `qrCode`, `passCode`, `entriesLeft`, `recurrenceDays` in the visitor response | Cancel = revoke (`POST /visitors/{id}/cancel`). |
| Guard scanner (`/guard/scan-pass`, `scan_pass_screen.dart`, `camera_pass_scanner.dart`, `mobile_scanner`) | `POST /visitors/verify-pass` `{ "qrCode": … }` | Camera permission denied → explanation and a button to type the code instead (`verify_pass_screen.dart`, `{ "passCode": … }`). Valid, expired, not-yet-valid, revoked, used up and invalid states each have their own screen. |
| Entry and exit confirmation | `POST /visitors/{id}/entry`, `/exit` | For a multiple-entry pass the entry returns a new visit (`passId`); the exit is recorded on that visit. |

### 15.6 Guard offline mode (feature 8, V21), live

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| Visitor, delivery and staff exits when the network is down (`runOrSaveOffline` in `visitor_providers.dart`, `delivery_providers.dart`, `domestic_help_providers.dart`) | `POST /gate/offline-actions` | Only exits are saved (`SavedOfflineException` tells the guard it was saved). Entries, pass checks and approvals always need the server. |
| Pending strip on the guard home (`gate_sync/presentation/gate_sync_strip.dart`) | same | Queue per user and society in local storage (`gate_sync.v1.`), survives restarts. Sent on reconnect, at start, every minute on a device and on "Send now"; batches of 100; refused exits are listed with the server's reason. |
| Office view | `GET /gate/offline-actions` | Dashboard only (not built yet). |

### 15.7 Hindi and English (feature 9) and production security (feature 10)

No API changes for Hindi: the app sends nothing language-specific, and server texts stay English
(`mygateapp/docs/LOCALIZATION.md`). Security, Flutter side: a production build without an `https://` `API_BASE_URL`
stops at a "Build configuration error" screen (`lib/app/misconfigured_build_app.dart`). Android backup and
phone-to-phone transfer of app data are off (`android:allowBackup="false"`, `res/xml/data_extraction_rules.xml`).

## 16. Part 2: advanced maintenance billing (§18, V23, added 2026-12-11), live

Full request and response shapes: `BACKEND_API_CONTRACT.md` section 10. Built on both sides together; backend tests
`AdvancedBillingIT`, `LateFeeScheduleTest`, `BillReceiptPdfTest` (plus `PermissionMatrixIT`, `RbacCatalogIT`,
`OnlinePaymentIT`); Flutter tests `test/unit/bill_late_fees_and_receipts_test.dart`,
`test/widget/bill_receipts_flow_test.dart` and the live test "the coming late fee, the receipt as JSON and PDF, and
the payment history" in `test/live/amenity_billing_live_api_test.dart`.

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| Bill detail (`billing/.../bill_detail_screen.dart`): late fee lines in red, a "Late fees" section (added or waived, with the % and the amount it was taken of), a banner "Pay by … to avoid a late fee of …" | `GET /maintenance-bills/{id}` → `lines[].kind`, `lateFees[]`, `upcomingLateFee` | The app does no late fee arithmetic: amounts and days come from the server. Older servers send none of these fields; the bill then reads as before. |
| Bills screen summary (`bills_screen.dart`) | `GET /maintenance-bills/summary` → `overdueAmount`, `lateFees` | "2 bills overdue · ₹x overdue" and "Includes ₹y in late fees". |
| Receipt button on each payment of a bill; payment history (`/resident/bill-payments`, `bill_payments_screen.dart`, from the receipt icon on the bills screen) | `GET /maintenance-bills/payments` | Newest first, paged; each opens its receipt. |
| Receipt screen (`/resident/bill-receipts/{id}`, `bill_receipt_screen.dart`) | `GET /maintenance-bills/receipts/{id}` | Society, flat, bill, method and reference, payer (online) or the office user, balance after the payment. |
| Download PDF and Share (`receipt_files.dart`) | `GET /maintenance-bills/receipts/{id}/pdf` via `ApiClient.getBytes` | The server draws the PDF. "Download" opens the phone's Save dialog (`file_picker` `saveFile`: Downloads, Drive…), "Share" the share sheet (`share_plus`). The app stores nothing itself. Error bodies of the byte download are decoded as JSON, so error codes still reach the app. |
| Reminders and late fee notices | `MAINTENANCE_BILL` notifications | Open the bill, like the other bill notifications. Titles and bodies come from the server (English). |

Office-only (no Flutter screens; dashboard work listed in `REACT_ADMIN_PENDING_TASKS.md`): `GET/PUT
/maintenance-bills/settings`, `POST /maintenance-bills/late-fees/{id}/waive`, `GET /maintenance-bills/dues`,
`GET /maintenance-bills/reconciliation`.

## 17. Part 2: complaint help-desk chat (§17, V24, added 2026-12-11), live

Full request and response shapes: `BACKEND_API_CONTRACT.md` section 11; the app's side:
`mygateapp/docs/COMPLAINT_CHAT_API.md`. Built on both sides together; backend tests `ComplaintChatIT`,
`ComplaintChatMigrationIT`, `ComplaintChatPreviewTest` (plus `PermissionMatrixIT`, `CrossSocietyIsolationIT`,
`ApplicationStartupIT`); Flutter tests `test/unit/complaint_chat_test.dart`, `test/widget/complaint_chat_flows_test.dart`,
the chat screens in `test/widget/resident_hindi_layout_test.dart` and the live test
`test/live/complaint_chat_live_api_test.dart`.

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| Chat screen (`/resident/complaints/{id}/chat`, `complaint_chat_screen.dart`): newest 30 messages, "Show earlier messages", day labels, a "New messages" line, ✓ sent / ✓✓ seen by the office | `GET /complaints/{id}/messages` (no cursor, then `before=<oldest number>`) | Residents never see internal notes, so numbers can skip. `read.office` gives the ✓✓. |
| New messages while the chat is open | `GET /complaints/{id}/messages?after=<newest number>` | Every 5 s while the app is in front, on a push and on reconnect; nothing in the background. |
| Message box: text (≤ 1000), up to 3 photos (camera or gallery) or PDFs, 5 MB each; "Sending…", "Not sent" with Retry and Remove | `POST /complaints/{id}/messages` as JSON, or multipart (`data` + `files`) | A new `clientId` per message; Retry sends the same one, so the server stores the message once. 409 `COMPLAINT_CLOSED`, 400, 403, 413 and 415 messages are shown as the server words them. |
| Read marks | `POST /complaints/{id}/messages/read` with `{ upTo }` | Sent when the chat shows messages newer than the read mark and the app is in front. |
| Unread counts: a chat pill on each complaint, a row on the complaint, a banner on My complaints | `GET /complaints` and `/complaints/{id}` → `unreadMessages`; `GET /complaints/unread` | Cleared in the list and the complaint once the chat is read. |
| Closed complaint | `canSend: false`, `status: CLOSED` in the chat page | The message box gives way to "This complaint is closed…" and a "Raise a complaint" button. |
| Notification taps | `COMPLAINT_UPDATE` with `referenceType: COMPLAINT_CHAT` | Opens the chat (`notification_routing.dart`). |

Office-only (no Flutter screens; dashboard work listed in `REACT_ADMIN_PENDING_TASKS.md`): replying and internal
notes (`internal: true`), the office's unread counts and read marks, and the new `number`, `side` and `attachments`
fields of `comments[]`.

## 18. Part 2: parcel handover (§22, V26, added 2026-12-12), live

Full request and response shapes: `BACKEND_API_CONTRACT.md` section 12; the app's side: `mygateapp/docs/API_INTEGRATION.md`
"Parcels". Built on both sides together; backend tests `ParcelIT`, `ParcelCodesTest` (plus `PermissionMatrixIT`,
`CrossSocietyIsolationIT`, `ApplicationStartupIT`, `DemoDataPurgeIT`); Flutter tests `test/unit/parcel_rules_test.dart`,
`test/widget/parcel_flows_test.dart`, the parcel screens in `test/widget/resident_hindi_layout_test.dart` and
`test/widget/guard_accessibility_test.dart`, and the live test `test/live/parcel_live_api_test.dart`.

| Flutter feature | Endpoints | Notes |
| --- | --- | --- |
| Resident: "Parcels" in Services (`/resident/parcels`), at the desk / history, the code on each waiting card | `GET /parcels?scope=PENDING\|HISTORY` | Waiting parcels refresh every 10 s while open. |
| Resident: home card "1 parcel at the security desk" (red when a code is blocked) | `GET /parcels?scope=PENDING&size=100` | Opens the parcel when there is one, else the list. |
| Resident: parcel screen (`/resident/parcels/{id}`) with the big code, where to show it, history; "Get a new code" (confirm) and the blocked banner | `GET /parcels/{id}`, `POST /parcels/{id}/new-code` | The code is only in the API response for the flat's residents, never in notifications. |
| Delivery left at the gate: "Show collection code" (resident) / "Open parcel" (guard) on the delivery | the waiting list, matched on `deliveryId` | Falls back to the parcel list once it is no longer waiting. |
| Guard: "Parcels" tile ("3 at the desk"), list with search (`/guard/parcels`) | `GET /parcels?scope=…&q=` | Codes are never shown to guards. |
| Guard: "Receive parcel" (`/guard/parcels/new`): flat, courier (chips from reference data or typed), packages, description | `POST /parcels` with an `Idempotency-Key` per form | Server field errors show on the fields. |
| Guard: parcel screen: "Hand over" sheet (6-digit code, optional "collected by"), "Return" with a reason | `POST /parcels/{id}/handover`, `POST /parcels/{id}/return` | A wrong code stays in the sheet with the server's message ("Wrong code. 4 tries left."); blocked or closed parcels close the sheet with the message. No handover button while the code is blocked or the parcel is in a locker. |
| Notification taps | `PARCEL_UPDATE`, `referenceType: PARCEL` | Opens the parcel (`notification_routing.dart`); new preference "Parcels at the desk". |

Office-only (no Flutter screens; dashboard work in `REACT_ADMIN_PENDING_TASKS.md` §10): the society's parcel log.
Lockers have no API yet (only the server interface `ParcelLockerGateway`); the app already shows locker parcels.
