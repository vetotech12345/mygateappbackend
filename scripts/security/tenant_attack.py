"""Cross-society (tenant isolation) attack test against a running SafeGate backend (dev profile, demo data).

Creates society B with its own admin, resident and guard, then has each of them call every operation that takes
an id, using ids that belong to society A (the demo society). Any 2xx is a leak. 400s are re-checked with the
message so validation can't mask a missing authorization check.
"""
import datetime as dt
import json
import random
import re
import sys
import urllib.error
import urllib.request
import uuid

BASE = "http://localhost:8080"
spec = json.load(open(sys.argv[1]))
SC = spec["components"]["schemas"]


def req(method, path, tok=None, body=None, headers=None):
    h = {"Content-Type": "application/json", "Accept": "application/json", "Idempotency-Key": str(uuid.uuid4())}
    if tok:
        h["Authorization"] = "Bearer " + tok
    h.update(headers or {})
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            txt = resp.read().decode()
            return resp.status, (json.loads(txt) if txt and txt.strip()[:1] in "[{" else txt)
    except urllib.error.HTTPError as e:
        txt = e.read().decode()
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, txt


def login(mobile):
    s, b = req("POST", "/api/v1/auth/request-otp", body={"mobile": mobile, "countryCode": "+91"})
    assert s == 200, (mobile, s, b)
    s, b = req("POST", "/api/v1/auth/verify-otp", body={"mobile": mobile, "otp": "123456", "requestId": b["requestId"]})
    assert s == 200, (mobile, s, b)
    return b["accessToken"]


def ok(s, b, what):
    assert 200 <= s < 300, f"{what}: {s} {b}"
    return b


def rand_mobile():
    return "9" + str(random.randint(100000000, 999999999))


def letters(n=5):
    return "".join(random.choice("abcdefghijklmnopqrstuvwxyz") for _ in range(n))


# ------------------------------------------------------------------ society B setup
superadmin = login("9876500000")
adminA = login("9876500100")
residentA = login("9876543210")
guardA = login("9876500001")

code = "SOCB" + letters(3).upper()
socB = ok(*req("POST", "/api/v1/societies", superadmin, {
    "name": "Isolation Test " + letters(), "code": code, "addressLine1": "1 Test Road", "city": "Pune",
    "state": "Maharashtra", "pinCode": "411001"}), "create society B")
socB_id = socB["id"]
adminB_mobile = rand_mobile()
ok(*req("POST", f"/api/v1/societies/{socB_id}/admins", superadmin, {"name": "Admin Bee", "mobile": adminB_mobile}), "add admin B")
adminB = login(adminB_mobile)
tower = ok(*req("POST", "/api/v1/towers", adminB, {"code": "T1", "name": "Tower One"}), "tower B")
flat = ok(*req("POST", "/api/v1/flats", adminB, {"towerId": tower["id"], "flatNumber": "101", "floorNumber": 1}), "flat B")
gate = ok(*req("POST", "/api/v1/gates", adminB, {"name": "Gate Bee"}), "gate B")
guardB_mobile = rand_mobile()
gb = ok(*req("POST", "/api/v1/guards", adminB, {"name": "Guard Bee", "mobile": guardB_mobile}), "guard B")
req("POST", f"/api/v1/guards/{gb['id']}/assignments", adminB, {"gateId": gate["id"]})
residentB_mobile = rand_mobile()
ok(*req("POST", "/api/v1/residents", adminB, {"name": "Resident Bee", "mobile": residentB_mobile, "countryCode": "+91",
                                               "flatId": flat["id"], "occupancy": "OWNER", "primary": True}), "resident B")
residentB = login(residentB_mobile)
guardB = login(guardB_mobile)
req("POST", "/api/v1/guards/me/duty", guardB, {"onDuty": True})
print(f"society B {socB_id} ready (admin {adminB_mobile}, resident {residentB_mobile}, guard {guardB_mobile})")

# ------------------------------------------------------------------ society A ids
socA_id = ok(*req("GET", "/api/v1/users/me", adminA), "me A")["activeSocietyId"]
ids = {}


def first(tok, path, key="id"):
    s, b = req("GET", path, tok)
    if s != 200:
        return None
    items = b.get("content", b) if isinstance(b, dict) else b
    if isinstance(items, list) and items:
        return items[0].get(key)
    return None


collections = {
    "visitors": (adminA, "/api/v1/visitors"), "deliveries": (adminA, "/api/v1/deliveries"),
    "complaints": (adminA, "/api/v1/complaints"), "notices": (adminA, "/api/v1/notices"),
    "domestic-staff": (adminA, "/api/v1/domestic-staff"), "vehicles": (adminA, "/api/v1/vehicles"),
    "flats": (adminA, "/api/v1/flats"), "towers": (adminA, "/api/v1/towers"), "residents": (adminA, "/api/v1/residents"),
    "guards": (adminA, "/api/v1/guards"), "gates": (adminA, "/api/v1/gates"), "users": (adminA, "/api/v1/users"),
    "areas": (adminA, "/api/v1/parking/areas"), "slots": (adminA, "/api/v1/parking/slots"),
    "allocations": (adminA, "/api/v1/parking/allocations"), "permits": (adminA, "/api/v1/parking/permits"),
    "requests": (adminA, "/api/v1/parking/requests"), "sessions": (adminA, "/api/v1/parking/sessions"),
    "payments": (adminA, "/api/v1/parking/payments"), "rates": (adminA, "/api/v1/parking/rates"),
    "visitor-requests": (adminA, "/api/v1/parking/visitor-requests"), "notifications": (residentA, "/api/v1/notifications"),
    "family-members": (residentA, "/api/v1/residents/me/family-members"),
    "rate-plans": (adminA, "/api/v1/parking/rate-plans"), "waivers": (adminA, "/api/v1/parking/waivers"),
    "refunds": (adminA, "/api/v1/parking/refunds"), "quotes": (adminA, "/api/v1/parking/quotes"),
}
for name, (tok, path) in collections.items():
    v = first(tok, path)
    if v:
        ids[name] = v
ids["societies"] = socA_id
print("society A ids found for:", sorted(ids))

FIELD_IDS = {"flatId": "flats", "gateId": "gates", "areaId": "areas", "slotId": "slots", "vehicleId": "vehicles",
             "towerId": "towers", "rateId": "rates", "visitorId": "visitors", "parkingRequestId": "requests",
             "preferredAreaId": "areas", "sessionId": "sessions", "residentId": "residents", "staffId": "domestic-staff",
             "guardId": "guards", "societyId": "societies", "userId": "users", "paymentId": "payments",
             "allocationId": "allocations", "permitId": "permits", "ratePlanId": "rate-plans"}


def sample(schema, name=""):
    if "$ref" in schema:
        schema = SC[schema["$ref"].split("/")[-1]]
    if "allOf" in schema:
        schema = schema["allOf"][0]
    t = schema.get("type")
    if "enum" in schema:
        return schema["enum"][0]
    if t == "object" or "properties" in schema:
        return {k: sample(v, k) for k, v in schema.get("properties", {}).items()}
    if t == "array":
        item = schema.get("items", {})
        if name.endswith("Ids"):
            key = FIELD_IDS.get(name[:-1])
            return [ids[key]] if key in ids else []
        return [sample(item, name)] if "properties" in item or "$ref" in item else []
    if t == "integer":
        return 1
    if t == "number":
        return 10
    if t == "boolean":
        return True
    fmt = schema.get("format")
    if fmt == "uuid" or name.endswith("Id"):
        key = FIELD_IDS.get(name)
        return ids.get(key, str(uuid.uuid4()))
    if fmt == "date-time":
        return (dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=1)).isoformat()
    if fmt == "date":
        return (dt.date.today() + dt.timedelta(days=1)).isoformat()
    if "mobile" in name.lower():
        return rand_mobile()
    if "email" in name.lower():
        return "x@example.com"
    if name.lower().endswith("number") and "vehicle" in name.lower() or name == "registrationNumber":
        return "MH12AB1234"
    return "Test"


def body_for(op):
    for ct, v in op.get("requestBody", {}).get("content", {}).items():
        if "json" in ct:
            return sample(v["schema"])
    return None


# Add Home lists every active society's buildings and flats to any signed-in user (names and numbers only, no
# residents or contacts), so these are public on purpose, not tenant data. Flat requests stay tested.
SKIP = re.compile(r"^/api/v1/(auth/|files/|onboarding/(societies|buildings)/)")
attackers = {"adminB": adminB, "residentB": residentB, "guardB": guardB}
leaks, inconclusive, tested = [], [], 0

for path, item in spec["paths"].items():
    if "{" not in path or SKIP.match(path):
        continue
    for method, op in item.items():
        if method not in ("get", "post", "put", "patch", "delete"):
            continue
        params = re.findall(r"\{(\w+)\}", path)
        segs = path.split("/")
        concrete = path
        missing = False
        for p in params:
            i = segs.index("{" + p + "}")
            coll = segs[i - 1]
            if coll in ("me",):
                coll = segs[i - 2]
            v = ids.get(coll)
            if v is None:
                missing = True
                break
            concrete = concrete.replace("{" + p + "}", v, 1)
        if missing:
            continue
        body = body_for(op)
        for who, tok in attackers.items():
            tested += 1
            s, b = req(method.upper(), concrete, tok, body)
            code = b.get("code") if isinstance(b, dict) else None
            if 200 <= s < 300:
                leaks.append((who, method.upper(), path, s, json.dumps(b)[:200]))
            elif s == 400 and code not in ("SOCIETY_ACCESS_DENIED", "NO_ACTIVE_MEMBERSHIP", "NOT_FLAT_RESIDENT", "NOT_A_GUARD"):
                inconclusive.append((who, method.upper(), path, code, (b.get("message") if isinstance(b, dict) else str(b))[:120]))

# Header / parameter based society switching
for who, tok in attackers.items():
    for path in ("/api/v1/visitors", "/api/v1/residents", "/api/v1/parking/vehicles/search?q=MH", "/api/v1/complaints",
                 "/api/v1/notices", "/api/v1/flats", "/api/v1/vehicles", f"/api/v1/societies/{socA_id}/parking/settings"):
        tested += 1
        s, b = req("GET", path, tok, headers={"X-Society-Id": socA_id})
        if 200 <= s < 300:
            leaks.append((who, "GET+X-Society-Id(A)", path, s, json.dumps(b)[:200]))
    for path in (f"/api/v1/residents?societyId={socA_id}", f"/api/v1/flats?societyId={socA_id}",
                 f"/api/v1/audit-logs?societyId={socA_id}", f"/api/v1/reports/summary?societyId={socA_id}"):
        tested += 1
        s, b = req("GET", path, tok)
        if 200 <= s < 300 and socA_id in json.dumps(b):
            leaks.append((who, "GET ?societyId=A", path, s, json.dumps(b)[:200]))

print(f"\n{tested} attack requests")
print(f"\nLEAKS (2xx with society A data): {len(leaks)}")
for l in leaks:
    print("  ", *l)
print(f"\nINCONCLUSIVE (400 before any access decision): {len(inconclusive)}")
for l in sorted(set(inconclusive)):
    print("  ", *l)

sys.exit(1 if leaks else 0)
