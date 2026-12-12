# Database

PostgreSQL (17 in development and tests; 13+ supported). The schema is owned by Flyway
(`src/main/resources/db/migration`); Hibernate only validates it (`ddl-auto=validate`).

| Migration | Contents |
| --- | --- |
| `V1__identity_and_access` | roles, permissions, role_permissions, users, user_roles, refresh_sessions, platform_settings, `forbid_row_update()` trigger function |
| `V2__society_structure` | societies, society_settings, society_delivery_rules, society_memberships, society_counters, stored_files, towers, wings, flats, flat_memberships, family_members |
| `V3__guards_and_gates` | society_gates, security_guards, guard_permissions, guard_assignments, guard_duty_logs |
| `V4__visitors_and_deliveries` | visitors, visitor_events, deliveries, delivery_events |
| `V5__domestic_staff` | domestic_staff, domestic_staff_flat_assignments, domestic_staff_attendance |
| `V6__complaints_and_notices` | complaints, complaint_attachments, complaint_comments, complaint_status_history, notices, notice_audience_towers, notice_attachments, notice_read_receipts |
| `V7__notifications_and_audit` | notifications, notification_outbox, user_devices, notification_preferences, audit_logs |
| `V8__seed_roles_and_permissions` | role and permission reference data, default platform settings |
| `V9__vehicles_and_parking` | society_parking_settings, vehicles, parking_areas, parking_slots, parking_rate_plans, parking_requests, parking_allocations, parking_permits, parking_verifications, parking_sessions, parking_movements, parking_quotes, parking_payments, parking_payment_events, parking_receipts; parking permissions; `VEHICLE_ENTRY` guard toggle. Design, ER diagram and migration notes: [PARKING_DATABASE_DESIGN.md](PARKING_DATABASE_DESIGN.md) |

| `V13__rbac_dynamic_roles` | Configurable roles: `permission_modules`; `roles` gains name, category, `base_type`, `society_id` (custom roles), `is_system`, status and audit columns; `permissions` gains `module_code`, `action`, `scope`; `role_permissions.granted_at/by`; `society_memberships.assigned_by`; 13 new administrative role templates; `ROLE_VIEW`, `ROLE_MANAGE`, `ROLE_ASSIGN`, `PLATFORM_ROLE_MANAGE`; scope triggers. See [Roles and permissions](#roles-and-permissions-v13) |
| `V14__role_management` | Role management API: `roles.id` (uuid, referenced by audit entries), `EMERGENCY_RESPOND` becomes a guard app permission (removed from the Security Admin / Security Manager templates, module `EMERGENCY_ALERTS` dropped), index `society_memberships (society_id, role_code, status)` |
| `V15__fine_grained_permissions` | One permission per operation: the coarse `*_MANAGE` codes of residents, domestic help, vehicles, guards, bills, complaints and notices become view / create / edit / delete / approve / assign codes, plus `AMENITY_VIEW` / `AMENITY_APPROVE`, `PARKING_PAYMENT_RECORD` and `REPORT_EXPORT`. Roles keep their access (each old grant becomes all of its replacements); the Accountant template no longer waives bills; the Read-Only Admin and Auditor templates see more modules. Mapping in the migration header; operations per permission in `docs/api-contracts.md` ("Permissions") |
| `V16__staff_safety_and_community` | The society office on emergency alerts, polls & events and gate passes: `EMERGENCY_ALERT_VIEW`, `EMERGENCY_ALERT_MANAGE`, `GATE_PASS_LOG_VIEW`, `COMMUNITY_VIEW`, `COMMUNITY_MODERATE` (module `EMERGENCY_ALERTS` back); polls record who closed them early, events who cancelled them and why |
| `V17__online_payments` | Online payments (one Razorpay platform account) for maintenance bills and pending parking payments: online_payment_orders, online_payment_order_events, payment_webhook_events. A payment counts only after the server verified it with the provider |
| `V18__resident_domestic_help_registration` | Residents register their own domestic help: `domestic_staff` approval status (PENDING until the office approves), registering flat and resident, the decision and its note; categories CLEANER, BABYSITTER, CARETAKER; who added and who ended a flat assignment |
| `V19__visitor_qr_passes` | Signed QR visitor passes, one-time or multiple entries: `visitors` gains `qr_nonce`, entry mode, `max_entries`, `entries_used` and `pass_id` (each entry of a multiple-entry pass is its own visit) |
| `V20__recurring_visitor_invitations` | Recurring invitations: `visitors.recurrence_days`, `daily_start`, `daily_end` (weekly schedule of a multiple-entry pass, at most 90 days) |
| `V21__gate_offline_actions` | Guard offline mode: gate_offline_actions keeps every exit the gate phone recorded without network and sent later (applied or refused, with the reason) |
| `V22__indexes_for_cleanup_jobs` | Indexes for the nightly clean-up: `notification_outbox (notification_id)` (old notifications cascade to their push jobs) and every column that refers to `stored_files` (visitor and staff photos, avatars, complaint and notice attachments, Add Home proofs) |
| `V23__advanced_maintenance_billing` | Late fees, bill reminders and receipts: society_billing_settings, maintenance_bill_late_fees, maintenance_bill_reminders, maintenance_bill_receipts (append-only); `maintenance_bill_lines.kind` and `late_fee_id`, `maintenance_bills.late_fee_next_on`; permission `BILL_SETTINGS_MANAGE`. Every existing payment gets its receipt |
| `V24__complaint_chat` | Complaint chat between the flat and the society office: complaint_comments gains `message_no` (1, 2, 3 … per complaint), `author_side` (RESIDENT / OFFICE) and `client_id` (a resend is stored once) and becomes append-only; complaint_comment_attachments (up to 3 files per message), complaint_chat_reads (read position per complaint and user). Existing comments are numbered in the order they were written |
| `V25__complaint_comment_insert_defaults` | Trigger `trg_complaint_comments_defaults`: numbers a comment and sets its side when an older backend (an image rolled back after V24) inserts one without them |
| `V26__parcel_handover` | Parcels kept at a gate's security desk for a flat: parcels (courier, packages, status RECEIVED / COLLECTED / RETURNED, desk or locker, collection-code version and wrong tries, the delivery it came from), parcel_events (append-only history). Collection codes are derived from the server secret, never stored |

New changes always go into a new `V<next>__...` file; applied migrations are never edited.

## Entity relationship diagram

```mermaid
erDiagram
    USERS ||--o{ USER_ROLES : "platform role"
    USERS ||--o{ REFRESH_SESSIONS : "logs in"
    USERS ||--o{ SOCIETY_MEMBERSHIPS : "has role in"
    SOCIETIES ||--o{ SOCIETY_MEMBERSHIPS : ""
    SOCIETIES ||--|| SOCIETY_SETTINGS : ""
    SOCIETY_SETTINGS ||--o{ SOCIETY_DELIVERY_RULES : ""
    ROLES ||--o{ ROLE_PERMISSIONS : ""
    PERMISSIONS ||--o{ ROLE_PERMISSIONS : ""

    SOCIETIES ||--o{ TOWERS : ""
    TOWERS ||--o{ WINGS : "optional"
    TOWERS ||--o{ FLATS : ""
    WINGS |o--o{ FLATS : ""
    FLATS ||--o{ FLAT_MEMBERSHIPS : "occupied by"
    USERS ||--o{ FLAT_MEMBERSHIPS : "resides in"
    FLAT_MEMBERSHIPS ||--o{ FAMILY_MEMBERS : ""

    SOCIETIES ||--o{ SOCIETY_GATES : ""
    USERS ||--o{ SECURITY_GUARDS : ""
    SOCIETIES ||--o{ SECURITY_GUARDS : ""
    SECURITY_GUARDS ||--o{ GUARD_PERMISSIONS : ""
    SECURITY_GUARDS ||--o{ GUARD_ASSIGNMENTS : "shift at"
    SOCIETY_GATES ||--o{ GUARD_ASSIGNMENTS : ""
    SECURITY_GUARDS ||--o{ GUARD_DUTY_LOGS : ""

    FLATS ||--o{ VISITORS : "visits"
    SOCIETY_GATES |o--o{ VISITORS : "at gate"
    VISITORS ||--o{ VISITOR_EVENTS : "immutable history"
    FLATS ||--o{ DELIVERIES : ""
    SOCIETY_GATES ||--o{ DELIVERIES : ""
    DELIVERIES ||--o{ DELIVERY_EVENTS : "immutable history"
    FLATS ||--o{ PARCELS : ""
    SOCIETY_GATES ||--o{ PARCELS : "kept at"
    DELIVERIES |o--o| PARCELS : "left at the gate"
    PARCELS ||--o{ PARCEL_EVENTS : "immutable history"

    SOCIETIES ||--o{ DOMESTIC_STAFF : ""
    DOMESTIC_STAFF ||--o{ DOMESTIC_STAFF_FLAT_ASSIGNMENTS : ""
    FLATS ||--o{ DOMESTIC_STAFF_FLAT_ASSIGNMENTS : ""
    DOMESTIC_STAFF ||--o{ DOMESTIC_STAFF_ATTENDANCE : ""

    FLATS ||--o{ COMPLAINTS : ""
    USERS ||--o{ COMPLAINTS : "raised by"
    COMPLAINTS ||--o{ COMPLAINT_COMMENTS : ""
    COMPLAINTS ||--o{ COMPLAINT_STATUS_HISTORY : "immutable history"
    COMPLAINTS ||--o{ COMPLAINT_ATTACHMENTS : ""

    SOCIETIES ||--o{ NOTICES : ""
    NOTICES ||--o{ NOTICE_AUDIENCE_TOWERS : ""
    NOTICES ||--o{ NOTICE_ATTACHMENTS : ""
    NOTICES ||--o{ NOTICE_READ_RECEIPTS : ""
    USERS ||--o{ NOTICE_READ_RECEIPTS : ""

    USERS ||--o{ NOTIFICATIONS : ""
    NOTIFICATIONS ||--o| NOTIFICATION_OUTBOX : "push job"
    USERS ||--o{ USER_DEVICES : ""
    USERS ||--o{ NOTIFICATION_PREFERENCES : ""
    SOCIETIES ||--o{ AUDIT_LOGS : ""
    STORED_FILES ||--o{ VISITORS : "photo"

    USERS {
        uuid id PK
        varchar country_code
        varchar mobile "unique with country_code"
        varchar name
        varchar status "ACTIVE | INACTIVE"
    }
    SOCIETIES {
        uuid id PK
        varchar code UK
        varchar name
        varchar time_zone
        varchar status
        varchar subscription_plan
    }
    FLATS {
        uuid id PK
        uuid society_id FK
        uuid tower_id FK
        uuid wing_id FK "nullable"
        int floor_number
        varchar flat_number "unique per tower/wing"
    }
    VISITORS {
        uuid id PK
        uuid society_id FK
        uuid flat_id FK
        varchar source "WALK_IN | INVITATION"
        varchar approval_status
        varchar movement_status
        varchar pass_code "invitations"
        timestamptz requested_at
        timestamptz entry_at
        timestamptz exit_at
    }
```

## Design decisions

| Starting-point table (prompt) | Decision |
| --- | --- |
| `visitors`, `visitor_requests`, `visitor_invitations`, `visitor_movements` | Consolidated into **`visitors`** (one row = one visit; `source` = walk-in or invitation, separate `approval_status` and `movement_status` columns) plus the append-only **`visitor_events`**. An invitation is single-use, so it is the visit row itself. |
| `floors` | Modelled as `flats.floor_number`: floors carry no data of their own in Phase 1. |
| `security_guards` + `guard_assignments` | Kept; per-guard gate permissions in `guard_permissions`; on-duty periods in `guard_duty_logs`. |
| `user_roles` vs society roles | `user_roles` holds **platform** roles only (SUPER_ADMIN). Society roles live in `society_memberships`, with detail rows in `flat_memberships` (residents) and `security_guards`. |
| Extra tables | `society_settings`, `society_delivery_rules` (configurable rules), `society_counters` (ticket numbers), `stored_files`, `delivery_events`, `notification_outbox`, `notification_preferences`, `notice_audience_towers`, `complaint_attachments`, `platform_settings`. |

## Integrity rules enforced by the database

* UUID primary keys (generated by the application).
* **Tenant-consistent foreign keys**: e.g. `visitors (flat_id, society_id) → flats (id, society_id)`,
  `visitors (gate_id, society_id) → society_gates (id, society_id)`, `flats (tower_id, society_id) → towers (id, society_id)`,
  `flats (wing_id, tower_id) → wings (id, tower_id)`. A record can never point to a flat or gate of another society.
* Unique: society code; tower code per society; flat number per tower (or wing, `COALESCE` expression index);
  gate name per society; staff mobile and pass number per society; complaint ticket per society; device token;
  user `(country_code, mobile)`; one guard profile per (society, user); one membership per (society, user, role).
* **Partial unique indexes as business rules**: one open flat membership per (flat, user); one active assignment per
  guard; one open duty period per guard; **one open attendance (check-in without check-out) per staff member**;
  one usable invitation per pass code per society.
* CHECK constraints: status enums, invitation must have a pass code and a valid window, a visitor can only be
  inside/exited when approved and with entry time, exit ≥ entry, counts within limits.
* `@Version` optimistic locking on mutable aggregates, plus row locks for state transitions.
* `BEFORE UPDATE` triggers make `visitor_events`, `delivery_events`, `complaint_status_history`, `parcel_events` (V26), `complaint_comments`
  (V24), `maintenance_bill_receipts` (V23) and `audit_logs` append-only, among others.
* Timestamps are `timestamptz` (UTC); "today" is computed in the society's `time_zone`.
* **RBAC scope triggers (V13)**: `role_permissions` refuses a platform permission on a non-platform role and a
  resident-app / guard-app permission on any other role type; `society_memberships` refuses a platform role and a
  custom role of another society.

## Roles and permissions (V13)

Role codes are data; permission codes are fixed in `com.mygateapp.security.Permission` and checked by the services
(`AccessService.require`). Grants are read from `role_permissions` into `RolePermissionRegistry`.

| Column | Meaning |
| --- | --- |
| `roles.base_type` | How the role behaves in code: `PLATFORM` (SUPER_ADMIN, held in `user_roles`), `ADMIN` (dashboard staff), `GUARD` (needs a `security_guards` row), `RESIDENT` (needs a `flat_memberships` row; owner / tenant is `occupancy_type`) |
| `roles.society_id` | `NULL` = global template managed by the platform; set = custom role of that society (always `ADMIN`, never `is_system`) |
| `roles.is_system` | Predefined role: cannot be deleted. Templates are edited by the platform; the four built-in roles (`SUPER_ADMIN`, `SOCIETY_ADMIN`, `RESIDENT`, `GUARD`) are not editable through the API |
| `roles.id` | Surrogate uuid (V14) so audit entries (`audit_logs.entity_id`) can point at a role; `code` stays the key |
| `permissions.module_code`, `action` | Cell of the role-permission matrix: module (row) × `VIEW`/`CREATE`/`EDIT`/`DELETE`/`APPROVE`/`EXPORT`/`ASSIGN`/`MANAGE` (column); one permission per cell |
| `permissions.scope` | `PLATFORM`, `SOCIETY`, or `RESIDENT_APP` / `GUARD_APP` (action `USE`, listed outside the matrix) |

Predefined roles: Super Admin, Society Admin, Community Admin, Society Manager, President / Chairman, Secretary,
Treasurer, Accountant, Auditor, Society Security Admin, Security Manager, Helpdesk Manager, Facility Manager,
Utility Manager, Read-Only Admin, Security Guard, Resident (Owner / Tenant). Family members, domestic help, vendors
and service providers have no login, so they have no role. Since V15 each module has one permission per operation
(view, create, edit, delete, approve, export, assign, manage), so templates and custom roles can separate, for example,
recording payments (`BILL_PAYMENT_RECORD`) from approving write-offs (`BILL_WAIVE`).

Society Admins hold every `SOCIETY` permission (checked by `RbacCatalogIT`), because a role can only be handed out by
someone holding all of its permissions; that is why V14 moved `EMERGENCY_RESPOND` (usable only in the guard app) out of
the staff templates. Roles are managed through the API in `docs/api-contracts.md` ("Roles and permissions").

## Soft deletion

Used only for **notices** (`deleted_at`): notifications and audit entries keep pointing at them. Everything else uses
statuses (`ACTIVE/INACTIVE`, membership `ENDED`) so that history stays queryable.

## Personal data and retention

| Data | Who can read it | Retention |
| --- | --- | --- |
| Visitor name, mobile, vehicle, photo | Residents of the visited flat, guards and admins of the society | Removed after `society_settings.visitor_retention_days` (default 365); the visit row and its history remain without personal data (`anonymized_at` set) |
| Delivery agent name / mobile | Same as visitors | Same retention |
| Parcel description and the name of who collected it | Residents of the flat, guards and the office of the society (the collection code only the flat's residents) | Removed `visitor_retention_days` after the parcel was collected or returned; the parcel and its history remain (`anonymized_at` set) |
| Notifications | The recipient | Deleted after 180 days |
| Refresh sessions | Nobody (hashes only) | Deleted 7 days after expiry |
| Invitation pass codes | Flat residents and admins; guards see `******` except when verifying | Unusable after the window; removed with retention |
| Audit log | Society admins (own society), super admins | Kept (no automatic deletion) |
