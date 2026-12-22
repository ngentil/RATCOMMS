"""The one data file (SQLite). Passwords and keys are only ever kept as hashes, except the alarm accounts' keys, which both ends need."""
import hashlib, hmac, json, os, secrets, sqlite3, threading, time

KEEP_S = 90 * 86400
MAX_ROWS = 400_000          # a site, whatever its dates say
KINDS = {"input", "output", "lost", "back", "restart", "reading", "health", "gateway_start", "network", "alarm", "control", "setup", "other"}

SCHEMA = """
CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT);
CREATE TABLE IF NOT EXISTS sites(id INTEGER PRIMARY KEY, name TEXT NOT NULL, key TEXT, made INTEGER, seen INTEGER DEFAULT 0, status TEXT, status_at INTEGER DEFAULT 0,
  log TEXT DEFAULT '', have INTEGER DEFAULT 0, acct TEXT, acct_key TEXT, acct_seen INTEGER DEFAULT 0, control TEXT);
CREATE TABLE IF NOT EXISTS recs(site INTEGER, log TEXT, n INTEGER, utc INTEGER, time TEXT, kind TEXT, board TEXT, name TEXT, val TEXT, text TEXT, got INTEGER,
  PRIMARY KEY(site, log, n)) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS recs_time ON recs(site, got);
CREATE TABLE IF NOT EXISTS alarms(id INTEGER PRIMARY KEY, site INTEGER, got INTEGER, code TEXT, zone TEXT, on_ INTEGER, text TEXT);
CREATE TABLE IF NOT EXISTS users(name TEXT PRIMARY KEY, salt TEXT, hash TEXT, site INTEGER);
CREATE TABLE IF NOT EXISTS ais(id INTEGER PRIMARY KEY, name TEXT, key TEXT, site INTEGER, control INTEGER DEFAULT 0, made INTEGER, used INTEGER DEFAULT 0);
"""


def h(token):
    return hashlib.sha256(token.encode()).hexdigest()


def pw_hash(pw, salt):
    return hashlib.scrypt(pw.encode(), salt=bytes.fromhex(salt), n=2**14, r=8, p=1).hex()


def text(v, n=200):
    """Anything from outside: a plain string, no control characters, not too long."""
    s = v if isinstance(v, str) else "" if v is None else str(v)
    return "".join(c for c in s if c.isprintable())[:n]


class Db:
    def __init__(self, path):
        new = not os.path.exists(path)
        self.lock = threading.RLock()
        if new:
            os.close(os.open(path, os.O_CREAT | os.O_RDWR, 0o600))
        self.c = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.c.row_factory = sqlite3.Row
        self.c.execute("PRAGMA journal_mode=WAL")
        self.c.execute("PRAGMA synchronous=NORMAL")
        self.c.executescript(SCHEMA)
        self.path = path

    def q(self, sql, *a):
        with self.lock:
            return self.c.execute(sql, a).fetchall()

    def one(self, sql, *a):
        r = self.q(sql, *a)
        return r[0] if r else None

    def meta(self, k, v=None):
        if v is None:
            r = self.one("SELECT v FROM meta WHERE k=?", k)
            return r["v"] if r else None
        self.q("INSERT INTO meta VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", k, v)

    # ---------- people ----------
    def add_user(self, name, pw, site=None):
        salt = secrets.token_hex(16)
        self.q("INSERT INTO users VALUES(?,?,?,?) ON CONFLICT(name) DO UPDATE SET salt=excluded.salt, hash=excluded.hash, site=excluded.site", name, salt, pw_hash(pw, salt), site)

    def check_user(self, name, pw):
        u = self.one("SELECT * FROM users WHERE name=?", name)
        want = pw_hash(pw[:200], u["salt"] if u else "00" * 16)   # the same work either way
        return u if u and hmac.compare_digest(want, u["hash"]) else None

    # ---------- gateways ----------
    def add_site(self, name):
        key = "gw_" + secrets.token_urlsafe(24)
        with self.lock:
            # A removed site's number is never used again, so nothing left over from it can reach a new one.
            i = max(int(self.meta("site_no") or 0), self.one("SELECT COALESCE(MAX(id),0) m FROM sites")["m"]) + 1
            self.meta("site_no", str(i))
            self.q("INSERT INTO sites(id,name,key,made) VALUES(?,?,?,?)", i, text(name, 60) or "Site", h(key), int(time.time()))
            return i, key

    def new_key(self, site):
        key = "gw_" + secrets.token_urlsafe(24)
        self.q("UPDATE sites SET key=? WHERE id=?", h(key), site)
        return key

    def site_by_key(self, key):
        return self.one("SELECT * FROM sites WHERE key=?", h(key)) if key and len(key) < 200 else None

    def site(self, i):
        return self.one("SELECT * FROM sites WHERE id=?", i)

    # ---------- the log ----------
    def take(self, site, log, recs):
        """Saves records a gateway sent, only ever under its own site. Returns the newest number kept. Sending one again changes nothing."""
        now, rows, have = int(time.time()), [], 0
        for r in recs:
            n, utc = r.get("n"), r.get("utc")
            if type(n) is not int or not 0 < n < 2**32:
                continue
            utc = utc if type(utc) is int and 0 <= utc < 2**32 else 0
            have = max(have, n)
            if utc and utc < now - KEEP_S:
                continue
            kind = r.get("kind") if r.get("kind") in KINDS else "other"
            val = r.get("value")
            if val is None and isinstance(r.get("on"), bool):
                val = "on" if r["on"] else "off"
            rows.append((site, log, n, utc, text(r.get("time"), 32), kind, text(r.get("board"), 80), text(r.get("name"), 80), text(val, 40), text(r.get("text"), 240), now))
        with self.lock:
            self.c.execute("BEGIN")
            self.c.executemany("INSERT OR IGNORE INTO recs VALUES(?,?,?,?,?,?,?,?,?,?,?)", rows)
            self.c.execute("UPDATE sites SET log=?, have=MAX(CASE WHEN log=? THEN have ELSE 0 END, ?), seen=? WHERE id=?", (log, log, have, now, site))
            self.c.execute("COMMIT")
        return have

    def prune(self):
        self.q("DELETE FROM recs WHERE got<?", int(time.time()) - KEEP_S)
        self.q("DELETE FROM alarms WHERE got<?", int(time.time()) - KEEP_S)
        for s in self.q("SELECT id FROM sites"):
            r = self.one("SELECT got FROM recs WHERE site=? ORDER BY got DESC LIMIT 1 OFFSET ?", s["id"], MAX_ROWS)
            if r:
                self.q("DELETE FROM recs WHERE site=? AND got<=?", s["id"], r["got"])

    def status(self, site, st):
        now = int(time.time())
        self.q("UPDATE sites SET status=?, status_at=?, seen=? WHERE id=?", json.dumps(st, ensure_ascii=False), now, now, site)

    def seen(self, site):
        self.q("UPDATE sites SET seen=? WHERE id=?", int(time.time()), site)

    def recent(self, site, limit=50, quiet=True, kinds=None, since=0):
        w = " AND kind NOT IN ('health','reading')" if quiet else ""
        a = [site, since]
        if kinds:
            w += " AND kind IN (%s)" % ",".join("?" * len(kinds))
            a += list(kinds)
        return self.q("SELECT * FROM recs WHERE site=? AND got>=?%s ORDER BY got DESC, log DESC, n DESC LIMIT ?" % w, *a, limit)


def clean_status(st):
    """A gateway's status, rebuilt from only what's expected, so nothing else is ever stored or shown."""
    if not isinstance(st, dict):
        return None
    def flag(v): return v if isinstance(v, bool) else None
    def num(v): return v if isinstance(v, (int, float)) and not isinstance(v, bool) and abs(v) < 1e12 else None
    def lst(v, n): return [x for x in v if isinstance(x, dict)][:n] if isinstance(v, list) else []
    out = {"site": text(st.get("site"), 60), "time": text(st.get("time"), 32), "utc": num(st.get("utc")) or 0, "headline": text(st.get("headline"), 240), "ok": st.get("ok") is True, "boards": []}
    for b in lst(st.get("boards"), 64):
        out["boards"].append({"no": num(b.get("no")), "name": text(b.get("name"), 80), "alive": b.get("alive") is True, "heard_s": num(b.get("heard_s")),
            "inputs": [{"no": num(i.get("no")), "name": text(i.get("name"), 80), "on": flag(i.get("on")), "alarm": i.get("alarm") is True} for i in lst(b.get("inputs"), 16)],
            "outputs": [{"no": num(i.get("no")), "name": text(i.get("name"), 80), "on": flag(i.get("on")), "alarm": i.get("alarm") is True} for i in lst(b.get("outputs"), 16)],
            "readings": [{"name": text(i.get("name"), 80), "value": num(i.get("value")), "unit": text(i.get("unit"), 12)} for i in lst(b.get("readings"), 8)]})
    f = st.get("faults")
    out["faults"] = [text(x, 240) for x in f[:70]] if isinstance(f, list) else []
    c = st.get("control")
    if isinstance(c, dict):
        out["control"] = {"on": c.get("on") is True, "outputs": [{"board": num(o.get("board")), "output": num(o.get("output")), "board_name": text(o.get("board_name"), 80),
            "name": text(o.get("name"), 80), "ask": o.get("ask") is not False} for o in lst(c.get("outputs"), 64)]}
    return out
