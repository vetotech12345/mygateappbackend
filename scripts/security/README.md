# Authorization attack tests

Black-box checks against a **running dev backend** (dev profile, demo data, OTP `123456`). They create data, so never
point them at production.

```bash
curl -s localhost:8080/v3/api-docs > /tmp/openapi.json
python3 scripts/security/tenant_attack.py /tmp/openapi.json   # society B users vs society A ids — expect 0 leaks
python3 scripts/security/intra_attack.py  /tmp/openapi.json   # another resident / a guard vs Aarav's and admin ids
```

`tenant_attack.py` creates a second society (admin, tower, flat, gate, guard, resident) and replays **every operation
with an `{id}` path** from the OpenAPI spec as each of its users, using ids from the demo society, plus
`X-Society-Id` / `societyId` switching. Request bodies are generated from the schemas so validation does not mask a
missing access check; anything still answered with 400 is listed as *inconclusive* for a manual retest.

`intra_attack.py` prints every 2xx a different resident or a guard gets on the demo resident's resources; each must be
explainable (society-wide data such as notices, or a guard's gate duties).

Skipped on purpose: `/auth/`, `/files/` (signed links) and the Add Home lists
`/onboarding/societies/{id}/buildings` and `/onboarding/buildings/{id}/flats`. Every signed-in user, even one with no
society yet, may read any active society's building names and flat numbers to pick a home (no residents or contacts).

Run both after adding endpoints. Result on 2026-11-18: 330 cross-society requests, 0 leaks; intra-society 2xx only
on society-wide data and guard gate operations.
