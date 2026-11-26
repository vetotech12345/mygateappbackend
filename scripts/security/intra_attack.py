import json,sys,re
src=open(sys.argv[0].replace('intra_attack','tenant_attack')).read()
head,loop=src.split("# ------------------------------------------------------------------ society B setup")
exec(head)
loop_body=loop.split("SKIP = re.compile")[0].split("# ------------------------------------------------------------------ society A ids")[1]
superadmin=None
adminA=login("9876500100"); residentA=login("9876543210"); guardA=login("9876500001"); residentA2=login("9876500004")
exec(loop_body.replace('first(tok, path)','first(tok, path)'))
# Prefer ids OWNED by Aarav (residentA) where the resident can list them
for name,path in {"visitors":"/api/v1/visitors","vehicles":"/api/v1/vehicles","complaints":"/api/v1/complaints",
                  "notifications":"/api/v1/notifications","requests":"/api/v1/parking/requests","family-members":"/api/v1/residents/me/family-members",
                  "deliveries":"/api/v1/deliveries","payments":"/api/v1/parking/payments","visitor-requests":"/api/v1/parking/visitor-requests"}.items():
    v=first(residentA,path)
    if v: ids[name]=v
s,me=req("GET","/api/v1/residents/me",residentA); r0=me["residencies"][0]; ids["flats"]=r0.get("flatId") or r0["flat"]["id"]
print("Aarav-owned ids:", {k:ids[k][:8] for k in ("visitors","vehicles","complaints","notifications","requests","flats") if k in ids})
SKIP = re.compile(r"^/api/v1/(auth/|files/)")
res=[]
for path,item in spec["paths"].items():
    if "{" not in path or SKIP.match(path): continue
    for method,op in item.items():
        if method not in ("get","post","put","patch","delete"): continue
        segs=path.split("/"); concrete=path; miss=False
        for p in re.findall(r"\{(\w+)\}",path):
            i=segs.index("{"+p+"}"); v=ids.get(segs[i-1])
            if v is None: miss=True;break
            concrete=concrete.replace("{"+p+"}",v,1)
        if miss: continue
        body=body_for(op)
        for who,tok in {"nehaResident":residentA2,"guard":guardA}.items():
            s,b=req(method.upper(),concrete,tok,body)
            if 200<=s<300: res.append((who,method.upper(),path,s))
print(f"\n2xx responses for another resident / guard on Aarav's or admin resources: {len(res)}")
for r in res: print("  ",*r)
