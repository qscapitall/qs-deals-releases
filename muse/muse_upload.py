#!/usr/bin/env python3
"""
QS Deals - Muse uploader for Fresh leads.

Usage:
    python muse_upload.py leads.csv            upload a CSV file
    python muse_upload.py leads.json           upload a JSON list of objects
    python muse_upload.py leads.csv --dry-run  check the file, upload nothing

Needs Python 3.8+ and nothing else. Reads muse_config.json from the same folder:
    {"email": "...", "password": "...", "team": "..."}
(or the env vars QS_MUSE_EMAIL, QS_MUSE_PASSWORD, QS_TEAM_ID).

Columns (any order, extra columns are ignored; owner_name or address is required):
    owner_name, address, city, state, zip, county, lead_type, source_type, source_name,
    source_url, filed_date, case_number, amount, phones, mailing_address, mailing_city,
    mailing_state, mailing_zip, reason, notes
    reason = one short line: why this owner may want to sell (e.g. "Inherited, lives out of state")
"""
import csv, datetime, hashlib, json, os, re, sys, time, urllib.error, urllib.request

API_KEY = "AIzaSyAjowiYUpmce2WOMzd0Ot7nC0KjpR8o6g0"
PROJECT = "qs-deals"
DB = "projects/%s/databases/(default)" % PROJECT
FS = "https://firestore.googleapis.com/v1/" + DB
CHUNK = 250          # leads per Firestore doc (stays far under the 1 MB doc limit)
KEEP_DAYS = 90       # older fresh-lead docs are removed automatically

TYPES = {"probate": "probate", "estate": "probate", "inheritance": "probate", "deceased": "probate",
         "preforeclosure": "preforeclosure", "pre-foreclosure": "preforeclosure", "pre foreclosure": "preforeclosure",
         "foreclosure": "preforeclosure", "lis pendens": "preforeclosure", "lispendens": "preforeclosure", "nod": "preforeclosure",
         "notice of default": "preforeclosure", "sheriff sale": "preforeclosure", "auction": "preforeclosure",
         "tax": "tax", "tax delinquent": "tax", "tax lien": "tax", "delinquent": "tax", "tax sale": "tax",
         "code": "code", "code violation": "code", "code violations": "code", "violation": "code", "blight": "code", "condemned": "code",
         "eviction": "eviction", "evictions": "eviction", "landlord tenant": "eviction",
         "divorce": "divorce", "dissolution": "divorce", "other": "other"}
SRCS = {"county": "county", "county website": "county", "assessor": "county", "treasurer": "county", "recorder": "county",
        "newspaper": "newspaper", "news": "newspaper", "public notice": "newspaper", "legal notice": "newspaper",
        "court": "court", "court records": "court", "docket": "court", "other": "other"}
STATES = set("AL AK AZ AR CA CO CT DE DC FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY PR".split())
ALIASES = {
    "n": ["owner_name", "owner", "name", "owner name", "full_name", "decedent", "defendant", "respondent"],
    "a": ["address", "property_address", "property address", "street", "site_address", "situs"],
    "c": ["city", "property_city"], "s": ["state", "property_state", "st"], "z": ["zip", "zipcode", "zip_code", "postal"],
    "co": ["county"], "t": ["lead_type", "type", "category", "list"], "src": ["source_type", "source", "source kind"],
    "sn": ["source_name", "site", "website", "publication", "newspaper"], "u": ["source_url", "url", "link", "source_link"],
    "fd": ["filed_date", "filed", "date", "recording_date", "notice_date", "sale_date"], "cs": ["case_number", "case", "case_no", "document_number", "instrument"],
    "amt": ["amount", "balance", "amount_due", "judgment", "debt"], "ph": ["phones", "phone", "phone_numbers"],
    "ma": ["mailing_address", "mail_address"], "mc": ["mailing_city", "mail_city"], "ms": ["mailing_state", "mail_state"], "mz": ["mailing_zip", "mail_zip"],
    "x": ["notes", "note", "details", "description"],
    "r": ["reason", "why", "motivation", "why_selling", "reason_to_sell"],
}


def die(msg):
    print("ERROR: " + msg)
    sys.exit(1)


def http(method, url, body=None, token=None, tries=4):
    data = json.dumps(body).encode() if body is not None else None
    for i in range(tries):
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        if token:
            req.add_header("Authorization", "Bearer " + token)
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                t = r.read().decode()
                return json.loads(t) if t else {}
        except urllib.error.HTTPError as e:
            t = e.read().decode(errors="replace")
            if e.code in (429, 500, 502, 503, 504) and i < tries - 1:
                time.sleep(2 * (i + 1)); continue
            try:
                m = json.loads(t).get("error", {})
                m = m.get("message") if isinstance(m, dict) else m
            except Exception:
                m = t[:300]
            raise RuntimeError("%s %s" % (e.code, m))
        except urllib.error.URLError as e:
            if i < tries - 1:
                time.sleep(2 * (i + 1)); continue
            raise RuntimeError("network: %s" % e.reason)


# ---------- Firestore value encoding ----------
def enc(v):
    if v is None: return {"nullValue": None}
    if isinstance(v, bool): return {"booleanValue": v}
    if isinstance(v, int): return {"integerValue": str(v)}
    if isinstance(v, float): return {"doubleValue": v}
    if isinstance(v, datetime.datetime): return {"timestampValue": v.astimezone(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")}
    if isinstance(v, (list, tuple)): return {"arrayValue": {"values": [enc(x) for x in v]}} if v else {"arrayValue": {}}
    if isinstance(v, dict): return {"mapValue": {"fields": {k: enc(x) for k, x in v.items()}}}
    return {"stringValue": str(v)}


def dec(v):
    k = next(iter(v))
    x = v[k]
    if k == "mapValue": return {a: dec(b) for a, b in x.get("fields", {}).items()}
    if k == "arrayValue": return [dec(a) for a in x.get("values", [])]
    if k == "integerValue": return int(x)
    if k == "nullValue": return None
    return x


# ---------- input ----------
def norm_key(k):
    return re.sub(r"[^a-z0-9]+", "_", str(k or "").strip().lower()).strip("_")


def pick(row, field):
    for a in ALIASES[field]:
        v = row.get(norm_key(a))
        if v not in (None, ""):
            return v
    return ""


def read_rows(path):
    if not os.path.exists(path): die("file not found: " + path)
    if path.lower().endswith(".json"):
        with open(path, encoding="utf-8-sig") as f:
            data = json.load(f)
        if isinstance(data, dict): data = data.get("leads") or data.get("rows") or []
        if not isinstance(data, list): die("the JSON file must be a list of lead objects")
        return [{norm_key(k): v for k, v in (r or {}).items()} for r in data if isinstance(r, dict)]
    with open(path, newline="", encoding="utf-8-sig") as f:
        return [{norm_key(k): v for k, v in r.items()} for r in csv.DictReader(f)]


def clean(s, n=300):
    return re.sub(r"\s+", " ", str(s or "")).strip()[:n]


def to_lead(r, now_ms):
    L = {k: clean(pick(r, k)) for k in ("n", "a", "c", "s", "z", "co", "sn", "u", "cs", "ma", "mc", "ms", "mz")}
    L["x"] = clean(pick(r, "x"), 600)
    L["r"] = clean(pick(r, "r"), 160)
    if not L["n"] and not L["a"]: return None, "no owner_name and no address"
    L["s"] = L["s"].upper()[:2]
    if L["s"] and L["s"] not in STATES: return None, "bad state '%s' (use 2 letters like MI)" % L["s"]
    L["ms"] = L["ms"].upper()[:2]
    z = re.sub(r"[^0-9]", "", L["z"]); L["z"] = z[:5].zfill(5) if 3 <= len(z) <= 5 or len(z) == 9 else ""
    L["co"] = re.sub(r"\s+county$", "", L["co"], flags=re.I).title()
    t = clean(pick(r, "t")).lower(); L["t"] = TYPES.get(t) or next((v for k, v in TYPES.items() if k in t), "other")
    sr = clean(pick(r, "src")).lower(); L["src"] = SRCS.get(sr) or next((v for k, v in SRCS.items() if k in sr), "other")
    if L["u"] and not re.match(r"^https?://", L["u"], re.I): L["u"] = "https://" + L["u"]
    fd = clean(pick(r, "fd"))
    for fmt in ("%Y-%m-%d", "%m/%d/%Y", "%m/%d/%y", "%Y/%m/%d", "%m-%d-%Y", "%b %d, %Y", "%B %d, %Y"):
        try:
            fd = datetime.datetime.strptime(fd, fmt).strftime("%Y-%m-%d"); break
        except ValueError:
            pass
    L["fd"] = fd if re.match(r"^\d{4}-\d{2}-\d{2}$", fd) else ""
    amt = re.sub(r"[^0-9.]", "", str(pick(r, "amt")))
    try: L["amt"] = round(float(amt), 2) if amt else 0
    except ValueError: L["amt"] = 0
    ph = pick(r, "ph"); ph = ph if isinstance(ph, list) else re.split(r"[;,/|]+", str(ph or ""))
    L["ph"] = []
    for p in ph:
        d = re.sub(r"[^0-9]", "", str(p))
        if len(d) == 11 and d.startswith("1"): d = d[1:]
        if len(d) == 10 and d not in L["ph"]: L["ph"].append(d)
    L["ph"] = L["ph"][:5]
    key = "|".join([re.sub(r"[^a-z0-9]", "", L["a"].lower()) or re.sub(r"[^a-z0-9]", "", L["n"].lower()), L["z"] or L["c"].lower(), L["s"], L["t"], L["cs"].lower() or L["fd"]])
    L["id"] = "m" + hashlib.sha1(key.encode()).hexdigest()[:16]
    L["ad"] = now_ms
    return {k: v for k, v in L.items() if v not in ("", 0, [], None) or k in ("id", "ad")}, None


# ---------- main ----------
def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry = "--dry-run" in sys.argv
    if not args: die("give the leads file, like:  python muse_upload.py leads.csv")
    here = os.path.dirname(os.path.abspath(__file__))
    cfg = {}
    cp = os.path.join(here, "muse_config.json")
    if os.path.exists(cp):
        try:
            with open(cp, encoding="utf-8-sig") as f: cfg = json.load(f)
        except Exception as e: die("muse_config.json is not valid JSON: %s" % e)
    email = os.environ.get("QS_MUSE_EMAIL") or cfg.get("email")
    pw = os.environ.get("QS_MUSE_PASSWORD") or cfg.get("password")
    team = os.environ.get("QS_TEAM_ID") or cfg.get("team")
    token = None
    me = cfg.get("uid", "")
    for a in sys.argv:
        if a.startswith("--token="): token = a.split("=", 1)[1]

    now = datetime.datetime.now(datetime.timezone.utc); now_ms = int(now.timestamp() * 1000)
    leads, bad, seen = [], [], set()
    rows = read_rows(args[0])
    for i, r in enumerate(rows):
        L, why = to_lead(r, now_ms)
        if not L: bad.append("row %d: %s" % (i + 2, why)); continue
        if L["id"] in seen: continue
        seen.add(L["id"]); leads.append(L)
    print("File: %d rows, %d good leads, %d skipped" % (len(rows), len(leads), len(bad)))
    for b in bad[:15]: print("  skipped " + b)
    if dry:
        print(json.dumps(leads[:3], indent=1)); print("Dry run: nothing uploaded."); return

    if not team or (not token and (not email or not pw)): die("muse_config.json needs email, password and team")
    if not token:
        try:
            r = http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=" + API_KEY,
                     {"email": email, "password": pw, "returnSecureToken": True})
        except RuntimeError as e:
            die("login failed (%s). Check email/password in muse_config.json, or ask the owner to reconnect Muse." % e)
        token = r["idToken"]
        me = r.get("localId", me)
    parent = "%s/documents/teams/%s" % (FS, team)

    # existing fresh leads (to skip duplicates) and old docs to clean up
    try:
        q = http("POST", parent + ":runQuery", {"structuredQuery": {"from": [{"collectionId": "leadChunks"}],
                 "where": {"fieldFilter": {"field": {"fieldPath": "lb"}, "op": "EQUAL", "value": {"stringValue": me}}}}}, token)
    except RuntimeError as e:
        die("could not read the app (%s). Muse may be disconnected; ask the owner to press Connect Muse again." % e)
    have, old = set(), []
    cutoff = now_ms - KEEP_DAYS * 864e5
    for item in q:
        d = item.get("document")
        if not d: continue
        f = {k: dec(v) for k, v in d.get("fields", {}).items()}
        if f.get("listId") != "__fresh": continue
        fl = f.get("fl") or []
        for x in fl:
            if isinstance(x, dict) and x.get("id"): have.add(x["id"])
        if (f.get("ad") or now_ms) < cutoff: old.append(d["name"])
    new = [L for L in leads if L["id"] not in have]
    dup = len(leads) - len(new)

    stamp = now.strftime("%Y%m%d_%H%M%S")
    writes = []
    for i in range(0, len(new), CHUNK):
        part = new[i:i + CHUNK]
        name = "%s/documents/teams/%s/leadChunks/__fresh_%s_%d" % (DB, team, stamp, i // CHUNK)
        writes.append({"update": {"name": name, "fields": {k: enc(v) for k, v in {
            "listId": "__fresh", "lb": me, "leads": [], "fl": part, "n": len(part), "ad": now_ms,
            "_by": "Muse", "_at": now, "states": sorted({x.get("s", "") for x in part if x.get("s")})}.items()}}})
    states = sorted({x.get("s", "") for x in new if x.get("s")})
    writes.append({"update": {"name": "%s/documents/teams/%s/leadChunks/__freshmeta" % (DB, team), "fields": {k: enc(v) for k, v in {
        "listId": "__freshmeta", "lb": me, "leads": [], "_by": "Muse", "_at": now,
        "last": {"at": now_ms, "n": len(new), "dup": dup, "bad": len(bad), "states": states, "file": os.path.basename(args[0])[:80]}}.items()}}})
    for nm in old[:50]: writes.append({"delete": nm})
    try:
        for i in range(0, len(writes), 20):
            http("POST", "%s/documents:commit" % FS, {"writes": writes[i:i + 20]}, token)
    except RuntimeError as e:
        die("upload failed (%s). Nothing is lost; run the same command again." % e)
    print(json.dumps({"ok": True, "uploaded": len(new), "duplicates": dup, "skipped_rows": len(bad), "states": states,
                      "old_docs_removed": min(len(old), 50)}))
    print("Done. %d new Fresh leads are in QS Deals now." % len(new))


if __name__ == "__main__":
    main()
