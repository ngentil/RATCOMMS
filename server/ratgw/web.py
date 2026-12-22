"""The web server: the pages people read, and the connection gateways open. Everything from a gateway is untrusted: checked, cut to size, shown as text."""
import html, http.server, json, os, re, secrets, socket, socketserver, ssl, threading, time, urllib.parse
from . import VERSION, dc09, ws
from .db import clean_status, text

QUIET_S = 300     # a gateway sends its status every 2 minutes: longer than this and it's gone quiet
E = lambda s: html.escape(str(s), quote=True)


def ago(s):
    s = int(max(0, s))
    for n, w in ((86400 * 2, "day"), (7200, "hour"), (120, "minute")):
        if s >= n:
            k = s // {"day": 86400, "hour": 3600, "minute": 60}[w]
            return "%d %ss ago" % (k, w)
    return "just now" if s < 5 else "%d seconds ago" % s


def lasted(s):
    return ago(s).replace(" ago", "").replace("just now", "a moment")


class Throttle:
    """Waits longer after each wrong try, by address and by name."""
    def __init__(self):
        self.t, self.lock = {}, threading.Lock()

    def wait(self, *ks):
        now = time.time()
        with self.lock:
            return max([self.t.get(k, (0, 0))[1] - now for k in ks] + [0])

    def wrong(self, *ks):
        with self.lock:
            if len(self.t) > 5000:
                self.t = {k: v for k, v in self.t.items() if v[1] > time.time()}
            for k in ks:
                n = self.t.get(k, (0, 0))[0] + 1
                self.t[k] = (n, time.time() + min(300, 2 ** max(0, n - 3)))

    def right(self, *ks):
        with self.lock:
            for k in ks:
                self.t.pop(k, None)


class Hub:
    """The gateways connected now."""
    def __init__(self):
        self.live, self.lock = {}, threading.Lock()

    def on(self, site, link):
        with self.lock:
            old = self.live.get(site)
            self.live[site] = link
        if old:
            old.close()

    def off(self, site, link):
        with self.lock:
            if self.live.get(site) is link:
                del self.live[site]

    def get(self, site):
        with self.lock:
            return self.live.get(site)


CSS = """:root{color-scheme:light dark}*{box-sizing:border-box}body{font:18px/1.5 system-ui,sans-serif;margin:0 auto;max-width:820px;padding:18px;background:#f4f5f3;color:#1c211d}
h1{font-size:24px;margin:0 0 14px}h2{font-size:20px;margin:0 0 6px}p{margin:0 0 10px}a{color:#1e6b3c}ul{list-style:none;margin:0;padding:0}
.top{font-size:27px;font-weight:700;line-height:1.25;padding:20px;border-radius:12px;background:#1e6b3c;color:#fff;margin:0 0 6px}.top.bad{background:#a3271c}
.gone{font-size:32px;font-weight:800;line-height:1.2;padding:26px 20px;border-radius:12px;background:#a3271c;color:#fff;margin:0 0 14px}.gone small{display:block;font-size:18px;font-weight:400;margin-top:8px}
.age{color:#5a635c;margin:0 0 16px}.b{background:#fff;border:1px solid #d5d9d3;border-radius:12px;padding:14px 16px;margin:0 0 12px}.b.bad{border:3px solid #a3271c}
.e li{padding:8px 0;border-top:1px solid #d5d9d3}.e small,.dim{display:block;color:#5a635c;font-size:15px}code{word-break:break-all;font-size:16px;background:#8882;padding:2px 5px;border-radius:5px}
input,select,button{font:inherit;width:100%;padding:11px;border-radius:9px;border:1px solid #8b948d;margin:0 0 10px}button{background:#1e6b3c;color:#fff;border:0;font-weight:600}button.red{background:#a3271c}
label.t{display:block;margin:0 0 10px}label.t input{width:auto;margin-right:8px}
@media(prefers-color-scheme:dark){body{background:#151816;color:#e9ece8}.b{background:#1f2421;border-color:#3a413c}.e li{border-color:#3a413c}.age,.e small,.dim{color:#a5ada6}a{color:#7fcf9c}input,select{background:#1f2421;color:inherit}}"""


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    request_queue_size = 64

    def __init__(self, addr, db, tls, own_cert=None, fp=None, where=""):
        super().__init__(addr, Handler)
        self.db, self.tls, self.fp, self.where = db, tls, fp, where
        self.hub, self.throttle, self.sessions, self.slock = Hub(), Throttle(), {}, threading.Lock()
        self.slots = threading.BoundedSemaphore(200)
        self.mcp = self.control = None

    def get_request(self):
        s, a = super().get_request()
        s.settimeout(20)
        return self.tls.wrap_socket(s, server_side=True, do_handshake_on_connect=False), a

    def process_request(self, r, a):
        if not self.slots.acquire(blocking=False):
            return self.shutdown_request(r)
        super().process_request(r, a)

    def process_request_thread(self, r, a):
        try:
            r.do_handshake()          # here, in its own thread, so a slow one holds nobody else up
            super().process_request_thread(r, a)
        except (OSError, ssl.SSLError):
            self.shutdown_request(r)
        finally:
            self.slots.release()

    def handle_error(self, r, a):
        if os.environ.get("RATGW_DEBUG"):
            super().handle_error(r, a)   # else: a dropped connection or a browser that doesn't like our own certificate: nothing to do

    # ---------- who's signed in ----------
    def session(self, sid):
        with self.slock:
            s = self.sessions.get(sid)
            if not s or time.time() - s["last"] > 12 * 3600 or time.time() - s["start"] > 7 * 86400:
                self.sessions.pop(sid, None)
                return None
            s["last"] = time.time()
            return s

    def sign_in(self, u):
        sid = secrets.token_urlsafe(24)
        with self.slock:
            if len(self.sessions) > 1000:
                self.sessions.clear()
            self.sessions[sid] = {"user": u["name"], "site": u["site"], "csrf": secrets.token_urlsafe(18), "start": time.time(), "last": time.time()}
        return sid


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "RatGW"
    sys_version = ""
    timeout = 20

    def log_message(self, *a):
        pass

    # ---------- answers ----------
    def out(self, code, body, kind="text/html; charset=utf-8", more=()):
        b = body.encode() if isinstance(body, str) else body
        self.send_response(code)
        for k, v in (("Content-Type", kind), ("Content-Length", str(len(b))), ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff"), ("Referrer-Policy", "no-referrer"),
                     ("Strict-Transport-Security", "max-age=31536000"),
                     ("Content-Security-Policy", "default-src 'none'; style-src 'self'; script-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")) + tuple(more):
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(b)

    def go(self, where, more=()):
        self.out(303, "", more=(("Location", where),) + tuple(more))

    def page(self, title, body, refresh=0, code=200):
        r = '<meta http-equiv="refresh" content="%d">' % refresh if refresh else ""
        nav = '<p><a href="/">All sites</a>%s · <a href="/out">Sign out</a></p>' % (' · <a href="/setup">Set up</a>' if self.me and self.me["site"] is None else "") if self.me else ""
        self.out(code, '<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">%s<link rel="stylesheet" href="/s.css"><title>%s</title></head><body>%s%s</body></html>' % (r, E(title), nav, body))

    def body(self, cap):
        try:
            n = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            n = -1
        if n < 0 or n > cap or self.headers.get("Transfer-Encoding"):
            self.close_connection = True
            return None
        return self.rfile.read(n)

    me = None

    def who(self):
        m = re.search(r"(?:^|;\s*)rg=([\w-]{20,60})", self.headers.get("Cookie") or "")
        self.me = self.server.session(m[1]) if m else None
        self.sid = m[1] if m else None
        return self.me

    def may(self, site):
        return self.me and (self.me["site"] is None or self.me["site"] == site)

    # ---------- what's asked ----------
    def do_GET(self):
        p = urllib.parse.urlsplit(self.path).path
        if p == "/s.css":
            return self.out(200, CSS, "text/css")
        if p == "/gw/v1":
            return self.gateway()
        if p == "/hello":      # what the app and the pretend gateway look for
            return self.out(200, json.dumps({"ratgw": VERSION}), "application/json")
        if p == "/mcp" and self.server.mcp:
            return self.out(405, "{}", "application/json", (("Allow", "POST"),))
        if self.server.control and p.startswith("/owner/"):
            return self.server.control.http(self, p, None)
        self.who()
        if p == "/login" or not self.me:
            return self.page("Sign in", '<h1>Site status</h1><form method="post" action="/login"><input name="name" placeholder="Name" autocomplete="username" aria-label="Name" required>'
                             '<input name="pw" type="password" placeholder="Password" autocomplete="current-password" aria-label="Password" required><button>Sign in</button></form>', code=200 if p in ("/", "/login") else 403)
        if p == "/":
            return self.home()
        if p == "/out":
            return self.page("Sign out", '<h1>Sign out?</h1>' + self.form("/out", "Sign out"))
        if p == "/setup" and self.me["site"] is None:
            return self.setup_page()
        m = re.fullmatch(r"/site/(\d{1,9})(/log\.csv|/log\.json)?", p)
        if m and self.may(int(m[1])):
            s = self.server.db.site(int(m[1]))
            if s:
                return self.save_log(s, m[2]) if m[2] else self.site_page(s)
        self.page("Not here", "<h1>There's nothing here.</h1>", code=404)

    do_HEAD = do_GET

    def do_POST(self):
        p = urllib.parse.urlsplit(self.path).path
        if p == "/mcp" and self.server.mcp:
            b = self.body(256 * 1024)
            return self.server.mcp.http(self, b) if b is not None else self.out(413, "{}", "application/json")
        if self.server.control and p.startswith("/owner/"):
            b = self.body(8192)
            return self.server.control.http(self, p, b) if b is not None else self.out(413, "{}", "application/json")
        b = self.body(16384)
        o = self.headers.get("Origin")
        if b is None or (o and urllib.parse.urlsplit(o).netloc != self.headers.get("Host")):
            self.close_connection = True
            return self.out(403, "No.")
        f = {k: v[0] for k, v in urllib.parse.parse_qs(b.decode("utf-8", "replace"), max_num_fields=60).items()}
        if p == "/login":
            return self.login(f)
        if not self.who() or not secrets.compare_digest(f.get("csrf", ""), self.me["csrf"]):
            return self.out(403, "Sign in again.")
        if p == "/out":
            self.server.sessions.pop(self.sid, None)
            return self.go("/")
        if p == "/setup" and self.me["site"] is None:
            return self.setup_do(f)
        self.out(404, "Not here.")

    def form(self, action, button, inner="", red=False):
        return '<form method="post" action="%s"><input type="hidden" name="csrf" value="%s">%s<button%s>%s</button></form>' % (action, E(self.me["csrf"]), inner, ' class="red"' if red else "", E(button))

    def login(self, f):
        t, ks = self.server.throttle, ("a" + self.client_address[0], "n" + f.get("name", "")[:60].lower())
        w = t.wait(*ks)
        if w > 0:
            return self.page("Wait", "<h1>Too many wrong tries.</h1><p>Wait %d seconds, then <a href=\"/login\">try again</a>.</p>" % (w + 1), code=429)
        u = self.server.db.check_user(f.get("name", "")[:60].lower(), f.get("pw", ""))
        if not u:
            t.wrong(*ks)
            return self.page("Sign in", "<h1>That name and password don't match.</h1><p><a href=\"/login\">Try again</a></p>", code=403)
        t.right(*ks)
        self.go("/", (("Set-Cookie", "rg=%s; Path=/; Secure; HttpOnly; SameSite=Strict" % self.server.sign_in(u)),))

    # ---------- pages ----------
    def state(self, s):
        """How a site is, and how old that is. A quiet gateway beats everything else: the rest may be wrong by now."""
        now, st = time.time(), json.loads(s["status"]) if s["status"] else None
        if not s["seen"]:
            return "new", "Waiting for the gateway to connect", 0, st
        if now - s["seen"] > QUIET_S:
            return "gone", "The gateway has gone quiet", now - s["seen"], st
        return ("ok" if st and st["ok"] else "bad"), st["headline"] if st else "Connected, waiting for its status", now - s["status_at"] if s["status_at"] else 0, st

    def home(self):
        ss = [s for s in self.server.db.q("SELECT * FROM sites ORDER BY name") if self.may(s["id"])]
        order = {"gone": 0, "bad": 1, "new": 2, "ok": 3}
        o = "<h1>Sites</h1>"
        for s in sorted(ss, key=lambda s: order[self.state(s)[0]]):
            k, head, old, _ = self.state(s)
            o += '<div class="b%s"><h2><a href="/site/%d">%s</a></h2><p%s>%s</p><p class="dim">%s</p></div>' % (" bad" if k in ("gone", "bad") else "", s["id"], E(s["name"]),
                ' class="gone"' if k == "gone" else "", E(head), "Nothing heard yet" if k == "new" else "Last heard " + ago(time.time() - s["seen"]))
        if not ss:
            o += '<p>No sites yet. <a href="/setup">Add a gateway</a> to start.</p>'
        self.page("Sites", o, 20)

    def site_page(self, s):
        k, head, old, st = self.state(s)
        o = "<h1>%s</h1>" % E(s["name"])
        if k == "gone":
            o += '<div class="gone">The gateway has gone quiet<small>Nothing has arrived for %s. Everything below is old. Check the gateway has power and its network cable, then the internet there.</small></div>' % E(lasted(old))
        else:
            o += '<div class="top%s">%s</div>' % ("" if k == "ok" else " bad", E(head))
        if s["status_at"]:
            o += '<p class="age">This is how it was %s.</p>' % E(ago(time.time() - s["status_at"]))
        for b in (st or {}).get("boards", []):
            o += '<div class="b%s"><h2>%s</h2><p>%s</p><ul>' % ("" if b["alive"] else " bad", E(b["name"]), "Working" if b["alive"] else "Not answering")
            for i in b["inputs"] + b["outputs"]:
                o += "<li>%s: <b>%s</b></li>" % (E(i["name"]), {True: "on", False: "off"}.get(i["on"], "not known"))
            for i in b["readings"]:
                o += "<li>%s: <b>%s %s</b></li>" % (E(i["name"]), E(i["value"]), E(i["unit"]))
            o += "</ul></div>"
        al = self.server.db.q("SELECT * FROM alarms WHERE site=? ORDER BY id DESC LIMIT 10", s["id"])
        if al:
            o += '<div class="b"><h2>Alarm messages</h2><ul class="e">' + "".join("<li>%s<small>%s</small></li>" % (E(a["text"].split("·")[0]), E(ago(time.time() - a["got"]))) for a in al) + "</ul></div>"
        o += '<div class="b"><h2>What happened lately</h2><ul class="e">'
        rs = self.server.db.recent(s["id"], 60)
        for r in rs:
            o += "<li>%s<small>%s</small></li>" % (E(r["text"]), E(r["time"][:10] + " at " + r["time"][11:19]) if r["time"] else "time not known")
        o += ("" if rs else "<li>Nothing yet.</li>") + "</ul></div>"
        o += '<div class="b"><h2>Save the log</h2><p><a href="/site/%d/log.csv">For a spreadsheet (CSV)</a></p><p><a href="/site/%d/log.json">For a program (JSON)</a></p></div>' % (s["id"], s["id"])
        self.page(s["name"], o, 10)

    def save_log(self, s, kind):
        rs = reversed(self.server.db.recent(s["id"], 200000, quiet=False))
        if kind.endswith("json"):
            b, ct = json.dumps([{"n": r["n"], "time": r["time"] or None, "utc": r["utc"], "site": s["name"], "kind": r["kind"], "board": r["board"], "name": r["name"], "value": r["val"], "text": r["text"]} for r in rs], ensure_ascii=False, indent=0), "application/json"
        else:
            def c(v):
                v = str(v)
                v = "'" + v if v[:1] in ("=", "+", "-", "@") and not re.fullmatch(r"-?\d+(\.\d+)?", v) else v
                return '"' + v.replace('"', '""') + '"' if re.search(r'[",\r\n]', v) else v
            b, ct = "number,time,site,kind,board,name,value,text\r\n" + "".join(",".join(c(v) for v in (r["n"], r["time"], s["name"], r["kind"], r["board"], r["name"], r["val"], r["text"])) + "\r\n" for r in rs), "text/csv; charset=utf-8"
        self.out(200, b, ct, (("Content-Disposition", "attachment; filename=site-log" + kind[-5:].replace("g.csv", ".csv")),))

    # ---------- setting up ----------
    def setup_page(self, said=""):
        db, o = self.server.db, "<h1>Set up</h1>" + said
        o += '<div class="b"><h2>Add a gateway</h2><p>You get an address and a key to put in the app, on the gateway\'s page, under Where the log goes.</p>' + \
             self.form("/setup", "Add a gateway", '<input type="hidden" name="do" value="site"><input name="name" placeholder="Site name" aria-label="Site name" maxlength="60" required>') + "</div>"
        sites = db.q("SELECT * FROM sites ORDER BY name")
        for s in sites:
            hid = '<input type="hidden" name="site" value="%d">' % s["id"]
            o += '<div class="b"><h2>%s</h2><p class="dim">%s</p>' % (E(s["name"]), "Last heard " + ago(time.time() - s["seen"]) if s["seen"] else "Not connected yet")
            o += self.form("/setup", "Make a new key (the old one stops working)", hid + '<input type="hidden" name="do" value="key">')
            o += self.form("/setup", "Alarm account (SIA DC-09)" if not s["acct"] else "New alarm account (now %s)" % s["acct"], hid + '<input type="hidden" name="do" value="acct">')
            o += self.form("/setup", "Remove this site and its log", hid + '<input type="hidden" name="do" value="del"><label class="t"><input type="checkbox" name="sure" value="1" required>Yes, delete it for good</label>', True) + "</div>"
        pick = '<select name="site" aria-label="Site">' + "".join('<option value="%d">%s</option>' % (s["id"], E(s["name"])) for s in sites) + "</select>"
        if sites:
            o += '<div class="b"><h2>Let someone look at one site</h2><p>They can read it. They can\'t set anything up.</p>'
            for u in db.q("SELECT * FROM users WHERE site IS NOT NULL ORDER BY name"):
                o += "<p>%s</p>" % E(u["name"]) + self.form("/setup", "Remove " + u["name"], '<input type="hidden" name="do" value="user_del"><input type="hidden" name="name" value="%s">' % E(u["name"]), True)
            o += self.form("/setup", "Add them", pick + '<input type="hidden" name="do" value="user"><input name="name" placeholder="Name" aria-label="Name" maxlength="40" required>') + "</div>"
            if self.server.mcp:
                o += '<div class="b"><h2>AI assistants</h2><p>Each one gets its own login, for one site. Cancel it here any time.</p>'
                for a in db.q("SELECT ais.*, sites.name sn FROM ais JOIN sites ON sites.id=ais.site ORDER BY ais.name"):
                    o += "<p><b>%s</b> can %s %s. %s</p>" % (E(a["name"]), "ask about and control" if a["control"] else "ask about", E(a["sn"]), "Last used " + ago(time.time() - a["used"]) if a["used"] else "Not used yet")
                    o += self.form("/setup", "Cancel " + a["name"], '<input type="hidden" name="do" value="ai_del"><input type="hidden" name="id" value="%d">' % a["id"], True)
                ctl = '<label class="t"><input type="checkbox" name="control" value="1">It may also ask the gateway to switch the outputs allowed at the site</label>' if self.server.control else ""
                o += self.form("/setup", "Add a login for an AI", pick + '<input type="hidden" name="do" value="ai"><input name="name" placeholder="Name, like Claude on my laptop" aria-label="Name" maxlength="40" required>' + ctl) + "</div>"
        o += '<div class="b"><h2>Your password</h2>' + self.form("/setup", "Change it", '<input type="hidden" name="do" value="pw"><input name="pw" type="password" minlength="10" placeholder="At least 10 characters" aria-label="New password" autocomplete="new-password" required>') + "</div>"
        self.page("Set up", o)

    def setup_do(self, f):
        db, do = self.server.db, f.get("do")
        site = db.site(int(f["site"])) if f.get("site", "").isdigit() and len(f["site"]) < 10 else None
        card = lambda t, rows, note: '<div class="b"><h2>%s</h2>%s<p>%s</p></div>' % (E(t), "".join("<p>%s<br><code>%s</code></p>" % (E(a), E(b)) for a, b in rows), E(note))
        said = "<p>That didn't work. Try again.</p>"
        where = [("Address", self.server.where or "https://" + (self.headers.get("Host") or ""))]
        fp = [("Fingerprint: the app shows the same one", self.server.fp)] if self.server.fp else []
        if do == "site":
            _, key = db.add_site(f.get("name", ""))
            said = card(text(f.get("name"), 60) + " is ready", where + [("Key", key)] + fp, "Copy the key now: it's only shown this once.")
        elif do == "key" and site:
            key = db.new_key(site["id"])
            l = self.server.hub.get(site["id"])
            if l:
                l.close()
            said = card("A new key for " + site["name"], where + [("Key", key)] + fp, "Copy it now: it's only shown this once. The old key has stopped working.")
        elif do == "acct" and site:
            a, k = dc09.new_account(db, site["id"])
            said = card("Alarm account for " + site["name"], [("Account number", a), ("Encryption key (AES, hex)", k)], "Put these in the app, or in any DC-09 sender.")
        elif do == "del" and site and f.get("sure"):
            l = self.server.hub.get(site["id"])
            for t in ("recs", "alarms", "users", "ais"):
                db.q("DELETE FROM %s WHERE site=?" % t, site["id"])
            db.q("DELETE FROM sites WHERE id=?", site["id"])
            with self.server.slock:       # people who could only look at that site are signed out
                self.server.sessions = {k: v for k, v in self.server.sessions.items() if v["site"] != site["id"]}
            if l:
                l.close()
            said = "<p>%s is gone.</p>" % E(site["name"])
        elif do == "user" and site:
            n, pw = text(f.get("name"), 40).strip().lower(), "-".join(secrets.token_hex(2) for _ in range(4))
            if n and not db.one("SELECT name FROM users WHERE name=?", n):
                db.add_user(n, pw, site["id"])
                said = card(n + " can look at " + site["name"], [("Name", n), ("Password", pw)], "Copy the password now: it's only shown this once.")
            else:
                said = "<p>That name is taken.</p>"
        elif do == "user_del":
            db.q("DELETE FROM users WHERE name=? AND site IS NOT NULL", f.get("name", ""))
            with self.server.slock:
                self.server.sessions = {k: v for k, v in self.server.sessions.items() if v["user"] != f.get("name")}
            said = "<p>Removed.</p>"
        elif do == "pw" and len(f.get("pw", "")) >= 10:
            db.add_user(self.me["user"], f["pw"][:200])
            with self.server.slock:
                self.server.sessions = {k: v for k, v in self.server.sessions.items() if v["user"] != self.me["user"] or k == self.sid}
            said = "<p>Password changed. Everywhere else is signed out.</p>"
        elif do in ("ai", "ai_del") and self.server.mcp:
            said = self.server.mcp.setup_do(self, f, site, card)
        self.setup_page(said)

    # ---------- a gateway's connection ----------
    def gateway(self):
        a, key = self.headers.get("Authorization") or "", self.headers.get("Sec-WebSocket-Key") or ""
        self.close_connection = True
        s = self.server.db.site_by_key(a[7:]) if a.startswith("Bearer ") else None
        if not s:
            return self.out(401, "That key isn't one of ours, or it was cancelled.", "text/plain")
        if (self.headers.get("Upgrade") or "").lower() != "websocket" or not re.fullmatch(r"[A-Za-z0-9+/=]{20,30}", key):
            return self.out(200, json.dumps({"site": s["name"]}), "application/json")   # the app's check: the key works
        self.wfile.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n\r\n" % ws.accept(key)).encode())
        Link(self.server, s, ws.Ws(self.rfile, self.connection), self.connection).run()


class Link:
    """One gateway's open connection. It can only ever write to its own site."""
    def __init__(self, server, s, w, sock):
        self.server, self.site, self.w, self.sock = server, s["id"], w, sock
        self.key, self.lock, self.closed = s["key"], threading.Lock(), False

    def send(self, o):
        with self.lock:
            self.w.send(json.dumps(o, ensure_ascii=False))

    def close(self):
        self.closed = True
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass

    def run(self):
        db, log, budget, at = self.server.db, None, 400.0, time.monotonic()
        self.sock.settimeout(90)         # it pings every 25 s
        self.server.hub.on(self.site, self)
        try:
            while not self.closed:
                m = self.w.recv()
                now = time.monotonic()   # an honest gateway never comes near this: 50 messages a second, for good
                budget = min(400.0, budget + (now - at) * 50) - 1
                at = now
                if budget < 0:
                    return
                if m is None:
                    db.seen(self.site)
                    continue
                o = json.loads(m)
                if not isinstance(o, dict):
                    return
                t = o.get("t")
                if t == "hello":
                    log = o.get("log")
                    if o.get("v") != 1 or not isinstance(log, str) or not re.fullmatch(r"[0-9a-f]{8,32}", log):
                        return self.send({"t": "no", "why": "This server is older or newer than the gateway. Update it."})
                    s = db.site(self.site)
                    db.seen(self.site)
                    self.send({"t": "welcome", "v": 1, "have": s["have"] if s["log"] == log else 0, "utc": int(time.time())})
                elif t == "recs" and log:
                    rs = o.get("recs")
                    if rs is None and isinstance(o.get("csv"), str):
                        rs = from_csv(o["csv"])
                    if not isinstance(rs, list) or len(rs) > 200:
                        return
                    self.send({"t": "got", "n": db.take(self.site, log, [r for r in rs if isinstance(r, dict)])})
                elif t == "status":
                    st = clean_status(o.get("status"))
                    if st:
                        db.status(self.site, st)
                elif t == "owners" and self.server.control:
                    self.server.control.set_owners(self.site, o.get("tokens"))
                elif t in ("result", "ask") and self.server.control:
                    self.server.control.from_gateway(self, o)
        except (ws.Closed, OSError, ValueError, RecursionError):
            pass
        finally:
            self.server.hub.off(self.site, self)
            if self.server.control:
                self.server.control.gone(self)


def from_csv(s):
    import csv, datetime, io
    out = []
    for r in csv.reader(io.StringIO(s)):
        if len(r) != 9 or r[0] != "1" or not r[1].isdigit():
            continue
        try:
            utc = int(datetime.datetime.fromisoformat(r[2]).timestamp()) if r[2] else 0
        except ValueError:
            utc = 0
        out.append({"n": int(r[1]), "utc": utc, "time": r[2], "kind": r[4], "board": r[5], "name": r[6], "value": r[7] or None, "text": r[8]})
    return out
