#!/usr/bin/env python3
"""
NEXA AI BY NATAN — alat bantu Firebase untuk Termux (dipakai setup_firebase.sh, isi_sound.sh, kunci_tiktok.sh).
Hanya memakai pustaka bawaan Python. Konfigurasi di ~/.nexa_firebase/config.json (JANGAN dibagikan).

  python3 tools/firebase_tool.py gservices <file google-services.json>   → cetak API_KEY / PROJECT / WEB_CLIENT
  python3 tools/firebase_tool.py login                                    → masuk akun admin (email + sandi)
  python3 tools/firebase_tool.py set <path> '<json>'                      → tulis dokumen Firestore
  python3 tools/firebase_tool.py get <path>                               → baca dokumen Firestore
"""
import base64, getpass, json, os, sys, time, urllib.error, urllib.parse, urllib.request

HOME = os.path.expanduser("~/.nexa_firebase")
CONF = os.path.join(HOME, "config.json")
PKG = "com.natan.nexa"


def load():
    try:
        with open(CONF) as f:
            return json.load(f)
    except Exception:
        return {}


def store(c):
    os.makedirs(HOME, exist_ok=True)
    old = os.umask(0o077)
    with open(CONF, "w") as f:
        json.dump(c, f, indent=1)
    os.umask(old)


def http(method, url, body=None, headers=None, form=False):
    c = load()
    h = {"X-Android-Package": PKG}
    if c.get("sha1"):
        h["X-Android-Cert"] = c["sha1"].replace(":", "").upper()
    h.update(headers or {})
    data = None
    if body is not None:
        if form:
            data = urllib.parse.urlencode(body).encode()
            h["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            data = json.dumps(body).encode()
            h["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            t = r.read().decode()
            return json.loads(t) if t.strip() else {}
    except urllib.error.HTTPError as e:
        t = e.read().decode(errors="replace")
        try:
            msg = json.loads(t)["error"]["message"]
        except Exception:
            msg = t[:300]
        raise SystemExit(f"FIREBASE_ERROR {e.code}: {msg}")


# ---------------------------------------------------------------- google-services.json
def gservices(path):
    j = json.load(open(path))
    pid = j["project_info"]["project_id"]
    client = None
    for cl in j.get("client", []):
        if cl.get("client_info", {}).get("android_client_info", {}).get("package_name") == PKG:
            client = cl
    if client is None:
        raise SystemExit("PACKAGE_NOT_FOUND")
    key = client["api_key"][0]["current_key"]
    web = ""
    pool = list(client.get("oauth_client", []))
    for s in client.get("services", {}).values():
        if isinstance(s, dict):
            pool += s.get("other_platform_oauth_client", [])
    for o in pool:
        if o.get("client_type") == 3:
            web = o.get("client_id", "")
    print(f"API_KEY={key}\nPROJECT={pid}\nWEB_CLIENT={web}")


def sdkconfig_to_file(json_out, dest):
    """Keluaran `firebase apps:sdkconfig --json` → file google-services.json."""
    raw = open(json_out).read()
    raw = raw[raw.find("{"):]
    r = json.loads(raw).get("result", {})
    content = r.get("fileContents") or r.get("configFileContents") or r.get("sdkConfig") or r
    if isinstance(content, str):
        try:
            content = json.loads(content)
        except Exception:
            content = json.loads(base64.b64decode(content).decode())
    json.dump(content, open(dest, "w"), indent=1)


# ---------------------------------------------------------------- akun admin
AUTH = "https://identitytoolkit.googleapis.com/v1/accounts:"


def keep(c, r):
    c["uid"] = r.get("localId") or r.get("user_id")
    c["id_token"] = r.get("idToken") or r.get("id_token")
    c["refresh"] = r.get("refreshToken") or r.get("refresh_token")
    c["exp"] = time.time() + int(r.get("expiresIn") or r.get("expires_in") or 3600) - 120
    store(c)


def login():
    c = load()
    key = c["api_key"]
    old = c.get("owner_email", "")
    email = input(f"Email admin pembuat aplikasi{' [' + old + ']' if old else ''}: ").strip().lower() or old
    if "@" not in email:
        raise SystemExit("Email tidak valid.")
    pw = getpass.getpass("Kata sandi akun admin (tulisan tidak terlihat): ")
    c["owner_email"] = email
    store(c)
    try:
        r = http("POST", f"{AUTH}signInWithPassword?key={key}", {"email": email, "password": pw, "returnSecureToken": True})
    except SystemExit as e:
        m = str(e)
        if "INVALID_LOGIN_CREDENTIALS" in m or "EMAIL_NOT_FOUND" in m or "INVALID_PASSWORD" in m:
            ans = input("Belum bisa masuk. Buat akun admin baru dengan email & sandi ini? (y/n): ").strip().lower()
            if ans != "y":
                raise SystemExit("Dibatalkan.")
            try:
                r = http("POST", f"{AUTH}signUp?key={key}", {"email": email, "password": pw, "returnSecureToken": True})
            except SystemExit as e2:
                if "EMAIL_EXISTS" in str(e2):
                    http("POST", f"{AUTH}sendOobCode?key={key}", {"requestType": "PASSWORD_RESET", "email": email})
                    raise SystemExit("Email ini sudah terdaftar (mis. lewat Google) tapi sandinya beda.\n"
                                     f"Tautan buat/ganti sandi sudah dikirim ke {email}. Buka email, atur sandi, lalu jalankan skrip ini lagi.")
                raise
        else:
            raise
    keep(c, r)
    print(f"✓ Masuk sebagai admin. UID: {c['uid']}")


def token():
    c = load()
    if c.get("id_token") and time.time() < c.get("exp", 0):
        return c["id_token"]
    if not c.get("refresh"):
        raise SystemExit("Belum login admin. Jalankan: bash tools/setup_firebase.sh")
    r = http("POST", f"https://securetoken.googleapis.com/v1/token?key={c['api_key']}",
             {"grant_type": "refresh_token", "refresh_token": c["refresh"]}, form=True)
    keep(c, r)
    return c["id_token"]


# ---------------------------------------------------------------- Firestore
def enc(v):
    if v is None:
        return {"nullValue": None}
    if isinstance(v, bool):
        return {"booleanValue": v}
    if isinstance(v, int):
        return {"integerValue": str(v)}
    if isinstance(v, float):
        return {"doubleValue": v}
    if isinstance(v, dict):
        return {"mapValue": {"fields": {k: enc(x) for k, x in v.items()}}}
    if isinstance(v, list):
        return {"arrayValue": {"values": [enc(x) for x in v]}}
    return {"stringValue": str(v)}


def db():
    return f"https://firestore.googleapis.com/v1/projects/{load()['project']}/databases/(default)/documents"


def set_doc(path, data):
    mask = "&".join("updateMask.fieldPaths=" + urllib.parse.quote(k) for k in data)
    return http("PATCH", f"{db()}/{path}?{mask}", {"fields": {k: enc(v) for k, v in data.items()}},
                {"Authorization": "Bearer " + token()})


def get_doc(path):
    return http("GET", f"{db()}/{path}", None, {"Authorization": "Bearer " + token()})


def createdb(project, location):
    """Aktifkan Firestore API lalu buat database (default) — pakai login Firebase CLI."""
    c = json.load(open(os.path.expanduser("~/.config/configstore/firebase-tools.json")))
    d = urllib.parse.urlencode({"grant_type": "refresh_token", "refresh_token": c["tokens"]["refresh_token"],
        "client_id": "563584335869-fgrhgmd47bqnekij5i8b5pr03ho849e6.apps.googleusercontent.com",
        "client_secret": "j9iVZfS8kkCEFUPaAeJV0sAi"}).encode()
    tok = json.load(urllib.request.urlopen("https://oauth2.googleapis.com/token", d))["access_token"]

    def call(u, b):
        r = urllib.request.Request(u, data=json.dumps(b).encode(), method="POST",
                                   headers={"Authorization": "Bearer " + tok, "Content-Type": "application/json"})
        try:
            urllib.request.urlopen(r, timeout=60)
            return ""
        except urllib.error.HTTPError as e:
            return e.read().decode(errors="replace")[:300]

    call(f"https://serviceusage.googleapis.com/v1/projects/{project}/services/firestore.googleapis.com:enable", {})
    for i in range(8):
        time.sleep(20)
        err = call(f"https://firestore.googleapis.com/v1/projects/{project}/databases?databaseId=%28default%29",
                   {"locationId": location, "type": "FIRESTORE_NATIVE"})
        if not err or "ALREADY_EXISTS" in err:
            time.sleep(15)
            print("   ✓ database Firestore siap (" + location + ")")
            return
    raise SystemExit("Gagal membuat database: " + err)


if __name__ == "__main__":
    a = sys.argv[1:]
    if not a:
        print(__doc__)
    elif a[0] == "gservices":
        gservices(a[1])
    elif a[0] == "sdkconfig":
        sdkconfig_to_file(a[1], a[2])
    elif a[0] == "login":
        login()
    elif a[0] == "set":
        set_doc(a[1], json.loads(a[2]))
        print("✓ tersimpan:", a[1])
    elif a[0] == "get":
        print(json.dumps(get_doc(a[1]), indent=1))
    elif a[0] == "conf":
        c = load()
        for kv in a[1:]:
            k, v = kv.split("=", 1)
            c[k] = v
        store(c)
    elif a[0] == "createdb":
        createdb(a[1], a[2])
    elif a[0] == "uid":
        print(load().get("uid", ""))
    else:
        print(__doc__)
