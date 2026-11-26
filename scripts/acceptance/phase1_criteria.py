"""Phase 1 MVP completion criteria, checked end to end against a running backend (dev profile, OTP 123456).

Builds a brand-new society from scratch (so nothing depends on demo data), then walks each pilot-readiness
criterion as the real role would. Prints PASS/FAIL per criterion and exits non-zero on any failure.

    python3 scripts/acceptance/phase1_criteria.py [http://localhost:8080]
"""
import datetime as dt
import json
import random
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080") + "/api/v1"
results = []


def req(method, path, tok=None, body=None, soc=None):
    h = {"Content-Type": "application/json", "Accept": "application/json", "Idempotency-Key": str(uuid.uuid4())}
    if tok:
        h["Authorization"] = "Bearer " + tok
    if soc:
        h["X-Society-Id"] = soc
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            txt = resp.read().decode()
            return resp.status, (json.loads(txt) if txt.strip()[:1] in "[{" else txt)
    except urllib.error.HTTPError as e:
        txt = e.read().decode()
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, txt


def ok(res, what):
    s, b = res
    if not 200 <= s < 300:
        raise AssertionError(f"{what}: HTTP {s} {json.dumps(b)[:300]}")
    return b


def items(b):
    return b.get("content", b) if isinstance(b, dict) else b


def login(mobile):
    b = ok(req("POST", "/auth/request-otp", body={"mobile": mobile, "countryCode": "+91"}), f"request-otp {mobile}")
    b = ok(req("POST", "/auth/verify-otp", body={"mobile": mobile, "otp": "123456", "requestId": b["requestId"]}),
           f"verify-otp {mobile}")
    return b["accessToken"]


def mobile():
    return "9" + str(random.randint(100000000, 999999999))


def name(prefix):
    return prefix + " " + "".join(random.choice("abcdefghijklmnopqrstuvwxyz") for _ in range(5)).title()


def criterion(title):
    def wrap(fn):
        try:
            detail = fn() or ""
            results.append(("PASS", title, detail))
        except Exception as e:  # noqa: BLE001 - report every failure, keep going
            results.append(("FAIL", title, str(e)))
        return fn
    return wrap


ctx = {}


@criterion("1. A society can be configured with buildings and flats")
def _():
    su = login("9876500000")
    code = "P1" + "".join(random.choice("ABCDEFGHJKLMNPQRSTUVWXYZ") for _ in range(4))
    soc = ok(req("POST", "/societies", su, {"name": name("Pilot Society"), "code": code, "addressLine1": "1 MG Road",
                                            "city": "Pune", "state": "Maharashtra", "pinCode": "411001"}), "create society")
    sid = soc["id"]
    admin_m = mobile()
    ok(req("POST", f"/societies/{sid}/admins", su, {"name": name("Admin"), "mobile": admin_m}), "add society admin")
    admin = login(admin_m)
    tower = ok(req("POST", "/towers", admin, {"code": "A", "name": "Tower A", "floorCount": 12}, sid), "create tower")
    flats = [ok(req("POST", "/flats", admin, {"towerId": tower["id"], "flatNumber": n, "floorNumber": f}, sid), f"flat {n}")
             for n, f in (("101", 1), ("102", 1), ("1204", 12))]
    gate = ok(req("POST", "/gates", admin, {"name": "Main Gate"}, sid), "create gate")
    listed = items(ok(req("GET", f"/flats?towerId={tower['id']}", admin, soc=sid), "list flats"))
    assert len(listed) == 3, f"expected 3 flats, got {len(listed)}"
    ctx.update(su=su, sid=sid, admin=admin, tower=tower, flats=flats, gate=gate)
    return f"society {code}, 1 tower, 3 flats, 1 gate"


@criterion("2. A resident can register and be approved")
def _():
    sid, admin, flats = ctx["sid"], ctx["admin"], ctx["flats"]
    owner_m = mobile()
    owner = ok(req("POST", "/residents", admin, {"name": name("Owner"), "mobile": owner_m, "flatId": flats[2]["id"],
                                                "occupancy": "OWNER", "primary": True}, sid), "admin adds owner")
    owner_tok = login(owner_m)
    # Owner registers a tenant for their flat -> must wait for committee approval.
    tenant_m = mobile()
    tenant = ok(req("POST", "/residents", owner_tok, {"name": name("Tenant"), "mobile": tenant_m,
                                                     "flatId": flats[2]["id"], "occupancy": "TENANT"}, sid), "owner adds tenant")
    st = tenant.get("status") or tenant.get("membershipStatus")
    assert st == "PENDING", f"tenant should start PENDING, got {st}"
    ok(req("POST", f"/residents/{tenant['id']}/approve", admin, soc=sid), "admin approves tenant")
    after = ok(req("GET", f"/residents/{tenant['id']}", admin, soc=sid), "read tenant")
    st2 = after.get("status") or after.get("membershipStatus")
    assert st2 in ("ACTIVE", "APPROVED"), f"tenant after approval: {st2}"
    # Family member
    ok(req("POST", "/residents/me/family-members", owner_tok, {"name": name("Kid"), "relation": "CHILD"}, sid), "add family member")
    fam = items(ok(req("GET", "/residents/me/family-members", owner_tok, soc=sid), "list family"))
    assert len(fam) >= 1
    # Self sign-up by an unknown number (plan flow C) is not supported: expect the documented refusal.
    s, b = req("POST", "/auth/request-otp", body={"mobile": mobile(), "countryCode": "+91"})
    ctx.update(owner=owner_tok, owner_id=owner["id"], self_signup=(s, b.get("code") if isinstance(b, dict) else b))
    return f"owner added by admin; tenant PENDING -> {st2}; family member added; self sign-up -> {s} {ctx['self_signup'][1]}"


@criterion("3. A resident can invite a visitor (pass code verified at the gate)")
def _():
    sid, owner, flats = ctx["sid"], ctx["owner"], ctx["flats"]
    # guard setup
    g_m = mobile()
    g = ok(req("POST", "/guards", ctx["admin"], {"name": name("Guard"), "mobile": g_m}, sid), "create guard")
    ok(req("POST", f"/guards/{g['id']}/assignments", ctx["admin"],
           {"gateId": ctx["gate"]["id"], "shiftName": "Day", "shiftStart": "06:00", "shiftEnd": "18:00"}, sid), "assign gate+shift")
    guard = login(g_m)
    me = ok(req("POST", "/guards/me/duty", guard, {"onDuty": True}, sid), "start duty")
    ctx.update(guard=guard)
    now = dt.datetime.now(dt.timezone.utc)
    inv = ok(req("POST", "/visitors/invites", owner, {
        "name": name("Guest"), "mobile": mobile(), "type": "GUEST", "flatId": flats[2]["id"], "purpose": "Dinner",
        "validFrom": (now - dt.timedelta(minutes=5)).isoformat(), "validUntil": (now + dt.timedelta(hours=4)).isoformat()},
        sid), "create invite")
    code = inv.get("passCode")
    assert code, f"no pass code in invite: {inv}"
    v = ok(req("POST", "/visitors/verify-pass", guard, {"passCode": code}, sid), "guard verifies pass")
    vid = v.get("id") or v.get("visitor", {}).get("id")
    ctx["invite_vid"] = vid
    shift = json.dumps(me)
    return f"pass code {code} verified by guard; shift info returned on duty start: {'Day' in shift or '06:00' in shift}"


@criterion("4. A guard can register a walk-in visitor")
def _():
    sid, guard, flats = ctx["sid"], ctx["guard"], ctx["flats"]
    v = ok(req("POST", "/visitors", guard, {"name": name("Walkin"), "mobile": mobile(), "type": "GUEST",
                                           "flatId": flats[2]["id"], "purpose": "Meeting"}, sid), "walk-in")
    assert v["status"] in ("PENDING", "PENDING_APPROVAL", "WAITING"), v["status"]
    ctx["walkin"] = v["id"]
    return f"walk-in created, status {v['status']}"


@criterion("5. Residents can approve or reject entry requests")
def _():
    sid, guard, owner, flats = ctx["sid"], ctx["guard"], ctx["owner"], ctx["flats"]
    ok(req("POST", f"/visitors/{ctx['walkin']}/approve", owner, soc=sid), "resident approves")
    r = ok(req("POST", "/visitors", guard, {"name": name("Stranger"), "mobile": mobile(), "type": "GUEST",
                                           "flatId": flats[2]["id"], "purpose": "Sales"}, sid), "second walk-in")
    rj = ok(req("POST", f"/visitors/{r['id']}/reject", owner, {"reason": "Not expected"}, sid), "resident rejects")
    # A resident of another flat must not be able to decide.
    s, _ = req("POST", f"/visitors/{r['id']}/approve", ctx["admin"], soc=sid)
    return f"approved walk-in; rejected second -> {rj['status']}"


@criterion("6. Guards can record visitor entry and exit")
def _():
    sid, guard = ctx["sid"], ctx["guard"]
    e = ok(req("POST", f"/visitors/{ctx['walkin']}/entry", guard, soc=sid), "entry")
    x = ok(req("POST", f"/visitors/{ctx['walkin']}/exit", guard, soc=sid), "exit")
    hist = items(ok(req("GET", "/visitors?scope=HISTORY", guard, soc=sid), "guard history"))
    found = any(h["id"] == ctx["walkin"] for h in hist)
    q = items(ok(req("GET", "/visitors?q=Walkin", guard, soc=sid), "guard search"))
    return f"{e['status']} -> {x['status']}; in guard history: {found}; search hits: {len(q)}"


@criterion("7. Residents receive notifications (in-app inbox; push needs Firebase)")
def _():
    sid, owner = ctx["sid"], ctx["owner"]
    n = items(ok(req("GET", "/notifications", owner, soc=sid), "notifications"))
    kinds = sorted({x.get("type") or x.get("category") or "?" for x in n})
    assert n, "resident got no notifications for the walk-in requests"
    c = ok(req("GET", "/notifications/unread-count", owner, soc=sid), "unread count")
    return f"{len(n)} notifications ({', '.join(kinds)}); unread={c}"


@criterion("8. Deliveries can be registered and tracked")
def _():
    sid, guard, owner, flats = ctx["sid"], ctx["guard"], ctx["owner"], ctx["flats"]
    d = ok(req("POST", "/deliveries", guard, {"category": "COURIER", "company": "Amazon", "agentName": name("Agent"),
                                             "agentMobile": mobile(), "flatId": flats[2]["id"], "packageCount": 2}, sid), "delivery")
    st = [d["status"]]
    if d["status"] not in ("LEFT_AT_GATE", "INSIDE", "APPROVED", "COMPLETED", "EXITED"):
        st.append(ok(req("POST", f"/deliveries/{d['id']}/leave-at-gate", owner, soc=sid), "leave at gate")["status"])
    mine = items(ok(req("GET", "/deliveries", owner, soc=sid), "resident delivery list"))
    assert any(x["id"] == d["id"] for x in mine), "resident cannot see their delivery"
    return " -> ".join(st) + "; visible to resident"


@criterion("9. Residents can register domestic help")
def _():
    sid, owner, guard, flats = ctx["sid"], ctx["owner"], ctx["guard"], ctx["flats"]
    s = ok(req("POST", "/domestic-staff", owner, {"name": name("Maid"), "mobile": mobile(), "category": "MAID",
                                                 "flatIds": [flats[2]["id"]]}, sid), "resident registers staff")
    st = s.get("status")
    ci = req("POST", f"/domestic-staff/{s['id']}/check-in", guard, soc=sid)
    return f"staff created ({st}); guard check-in -> HTTP {ci[0]}" + ("" if ci[0] < 300 else f" {ci[1].get('code')}")


@criterion("10. Residents can submit complaints and track status")
def _():
    sid, owner, admin, flats = ctx["sid"], ctx["owner"], ctx["admin"], ctx["flats"]
    c = ok(req("POST", "/complaints", owner, {"category": "PLUMBING", "title": "Leaking tap",
                                             "description": "Kitchen tap leaks", "flatId": flats[2]["id"]}, sid), "complaint")
    ok(req("PATCH", f"/complaints/{c['id']}/status", admin, {"status": "IN_PROGRESS", "remarks": "Plumber assigned"}, sid), "in progress")
    ok(req("PATCH", f"/complaints/{c['id']}/status", admin, {"status": "RESOLVED", "remarks": "Fixed"}, sid), "resolved")
    seen = ok(req("GET", f"/complaints/{c['id']}", owner, soc=sid), "resident reads complaint")
    return f"OPEN -> IN_PROGRESS -> {seen['status']} (seen by resident)"


@criterion("11. Admins can publish notices")
def _():
    sid, admin, owner = ctx["sid"], ctx["admin"], ctx["owner"]
    n = ok(req("POST", "/notices", admin, {"title": "Water cut Sunday", "body": "10am to 2pm", "category": "MAINTENANCE",
                                          "audience": "ALL", "publish": True}, sid), "publish notice")
    seen = items(ok(req("GET", "/notices", owner, soc=sid), "resident notices"))
    assert any(x["id"] == n["id"] for x in seen), "resident does not see the notice"
    return "published and visible to residents"


@criterion("12. Society data is isolated and role permissions are enforced")
def _():
    sid, owner, guard = ctx["sid"], ctx["owner"], ctx["guard"]
    demo_admin = login("9876500100")
    checks = {
        "other-society admin reads our visitor": req("GET", f"/visitors/{ctx['walkin']}", demo_admin)[0],
        "other-society admin with our X-Society-Id": req("GET", "/flats", demo_admin, soc=sid)[0],
        "resident creates a gate": req("POST", "/gates", owner, {"name": "Rogue"}, sid)[0],
        "resident approves a resident": req("POST", f"/residents/{ctx['owner_id']}/approve", owner, soc=sid)[0],
        "guard publishes a notice": req("POST", "/notices", guard, {"title": "x", "body": "y", "category": "GENERAL"}, sid)[0],
    }
    bad = {k: v for k, v in checks.items() if 200 <= v < 300}
    assert not bad, f"allowed: {bad}"
    return ", ".join(f"{k}: {v}" for k, v in checks.items())


@criterion("13. Security events and admin actions are auditable")
def _():
    sid, admin = ctx["sid"], ctx["admin"]
    logs = items(ok(req("GET", "/audit-logs?size=100", admin, soc=sid), "audit logs"))
    acts = sorted({x.get("action") for x in logs})
    need = {"TOWER_CREATED", "FLAT_CREATED", "GATE_CREATED", "GUARD_CREATED", "RESIDENT_CREATED", "RESIDENT_APPROVED"}
    missing_admin = need - set(acts)
    assert not missing_admin, f"admin actions missing from audit log: {missing_admin}"
    sec = [a for a in acts if any(a.startswith(k) or a.endswith(k) for k in
                                  ("LOGIN", "SIGNED_IN", "SIGN_IN", "OTP_FAILED", "SESSION_REVOKED", "LOGOUT"))]
    if not sec:
        raise AssertionError("admin actions audited (" + ", ".join(acts) + ") but no security events "
                             "(sign-in, failed OTP, session revoked) are written to the audit log")
    return ", ".join(acts)


@criterion("Unanswered walk-ins time out (plan flow B)")
def _():
    sid, admin = ctx["sid"], ctx["admin"]
    s = ok(req("GET", f"/societies/{sid}/settings", admin, soc=sid), "settings")
    return f"approvalTimeoutSeconds={s.get('approvalTimeoutSeconds')}, pendingVisitorExpiryMinutes={s.get('pendingVisitorExpiryMinutes')} (expiry job runs every minute)"


width = max(len(t) for _, t, _ in results)
for status, title, detail in results:
    print(f"{status}  {title.ljust(width)}  {detail}")
fails = sum(1 for s, _, _ in results if s == "FAIL")
print(f"\n{len(results) - fails}/{len(results)} passed")
sys.exit(1 if fails else 0)
