# Authorization attack tests

Black-box checks against a **running dev backend** (dev profile, demo data, OTP `123456`). They create data, so never
point them at production.

```bash
curl -s localhost:8080/v3/api-docs > /tmp/openapi.json
python3 scripts/security/tenant_attack.py /tmp/openapi.json   # society B users vs society A ids — expect 0 leaks
python3 scripts/security/intra_attack.py  /tmp/openapi.json   # another resident / a guard vs Aarav's and admin ids
node scripts/security/role_attack.mjs /tmp/openapi.json       # read-only staff and role escalation — expect 0 violations
```

`tenant_attack.py` creates a second society (admin, tower, flat, gate, guard, resident) and replays **every operation
with an `{id}` path** from the OpenAPI spec as each of its users, using ids from the demo society, plus
`X-Society-Id` / `societyId` switching. Request bodies are generated from the schemas so validation does not mask a
missing access check; anything still answered with 400 is listed as *inconclusive* for a manual retest.

`intra_attack.py` prints every 2xx a different resident or a guard gets on the demo resident's resources; each must be
explainable (society-wide data such as notices, or a guard's gate duties).

`role_attack.mjs` (Node 20 or newer, no packages) checks configurable roles (V13–V15) on the server, not only in the
dashboard:

1. Two new staff members get the **Read-Only Admin** and **Auditor** templates and replay **every operation that
   changes data** (`POST`/`PUT`/`PATCH`/`DELETE`), with ids of demo data the script creates first (complaint, vehicle,
   amenity booking, bill, parking area, slot, allocation, permit and request, poll, event, …). Any 2xx is a violation
   unless it is the caller's own account (profile, devices, notifications, notices they read, Add Home requests, app
   feedback); so is any 5xx.
2. A staff member whose custom role manages roles but holds no money permissions tries to escalate: create a role
   with `BILL_WAIVE`, copy the Treasurer template, give someone the Treasurer role, change their own roles, widen the
   role they hold, edit a template or a built-in role. Each attempt must fail with `ROLE_ESCALATION`,
   `ROLE_SELF_CHANGE` or `ROLE_READ_ONLY`.
3. `/users/me` of the Read-Only Admin lists view permissions only (the dashboard builds its buttons from it).

The report also lists *inconclusive* answers (400, 404, 409 or 415 without an access code: the generated body or id
did not reach the access check; retest by hand) and operations *not tested* because the demo data has no id for their
path: resident and guard flows (visitors, deliveries, gate and kid exit passes, emergencies, parking sessions and
payments, family members, pets). The staff side of parking payments is covered by `ParkingPaymentIT`, and
`PermissionMatrixIT` checks 48 guarded dashboard operations one permission at a time. Exit code 1 on any violation
or failed escalation check.

To keep your own dev database clean, run it against a throwaway backend:

```bash
docker run -d --name sg-attack-pg -p 55432:5432 -e POSTGRES_DB=mygateapp -e POSTGRES_USER=mygateapp \
  -e POSTGRES_PASSWORD=mygateapp postgres:17-alpine
docker run -d --name sg-attack-redis -p 56379:6379 redis:7-alpine
./mvnw -q -DskipTests package
SPRING_PROFILES_ACTIVE=dev SERVER_PORT=8099 DB_URL=jdbc:postgresql://localhost:55432/mygateapp REDIS_PORT=56379 \
  APP_OTP_MAXREQUESTSPERMOBILEPERHOUR=1000 APP_OTP_MAXREQUESTSPERIPPERHOUR=10000 APP_OTP_RESENDCOOLDOWN=PT0S \
  RATE_LIMIT_ENABLED=false java -jar target/mygateapp-backend-*.jar &
until curl -sf localhost:8099/actuator/health/readiness; do sleep 2; done
curl -s localhost:8099/v3/api-docs > /tmp/openapi.json
node scripts/security/role_attack.mjs /tmp/openapi.json http://localhost:8099
kill %1; docker rm -f sg-attack-pg sg-attack-redis
```

Skipped on purpose: `/auth/`, `/files/` (signed links) and the Add Home lists
`/onboarding/societies/{id}/buildings` and `/onboarding/buildings/{id}/flats`. Every signed-in user, even one with no
society yet, may read any active society's building names and flat numbers to pick a home (no residents or contacts).

Run all three after adding endpoints or permissions. Results on 2026-11-18: 330 cross-society requests, 0 leaks;
intra-society 2xx only on society-wide data and guard gate operations. Role attack on 2026-12-05 (fresh dev database,
V1–V15): 232 requests by read-only staff, 216 refused with 403, 14 own-account 2xx, 2 own-account 404s, 0 violations,
0 inconclusive, 37 not tested; all 8 escalation and read-only checks passed.
