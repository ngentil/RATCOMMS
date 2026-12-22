"""The server, against the pretend gateway and the real firmware's own output. Run: python3 server/tests/test_server.py (needs g++ for the firmware part)."""
import http.client, json, os, re, socket, ssl, subprocess, sys, tempfile, threading, time, unittest, urllib.parse
here = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(here))
from ratgw import cert, db as dbm, dc09, pretend, web, ws


class Site:
    """A server on this computer, for one test class."""
    def __init__(self):
        self.dir = tempfile.TemporaryDirectory()
        self.db = dbm.Db(os.path.join(self.dir.name, "t.db"))
        self.db.add_user("owner", "correct horse battery")
        c, k = cert.own(self.db)
        self.fp = cert.fingerprint(c).replace(":", "").lower()
        self.s = web.Server(("127.0.0.1", 0), self.db, cert.context(c, k), fp=self.fp)
        for n in ("mcp", "control"):
            try:
                setattr(self.s, n, __import__("ratgw." + n, fromlist=["x"]).make(self.s))
            except ImportError:
                pass
        self.port = self.s.server_address[1]
        threading.Thread(target=self.s.serve_forever, daemon=True).start()
        self.stop = threading.Event()

    def ask(self, method, path, body=None, cookie=None, **h):
        c = http.client.HTTPSConnection("127.0.0.1", self.port, context=ssl._create_unverified_context(), timeout=10)
        if isinstance(body, dict):
            body = urllib.parse.urlencode(body)
            h.setdefault("Content-Type", "application/x-www-form-urlencoded")
        if cookie:
            h["Cookie"] = cookie
        c.request(method, path, body, {k.replace("_", "-"): v for k, v in h.items()})
        r = c.getresponse()
        r.text = r.read().decode()
        c.close()
        return r

    def login(self, name="owner", pw="correct horse battery"):
        r = self.ask("POST", "/login", {"name": name, "pw": pw})
        ck = (r.getheader("Set-Cookie") or "").split(";")[0]
        return ck, r

    def csrf(self, ck):
        return re.search(r'name="csrf" value="([^"]+)"', self.ask("GET", "/out", cookie=ck).text)[1]

    def gateway(self, key, g=None):
        g = g or pretend.Pretend()
        err = []
        def go():
            try:
                g.run_once("127.0.0.1", self.port, key, self.fp, self.stop)
            except Exception as e:
                err.append(e)
        t = threading.Thread(target=go, daemon=True)
        t.start()
        return g, t, err

    def end(self):
        self.stop.set()
        self.s.shutdown()
        time.sleep(0.3)
        self.dir.cleanup()


def until(f, s=8):
    end = time.time() + s
    while time.time() < end:
        v = f()
        if v:
            return v
        time.sleep(0.05)
    raise AssertionError("waited too long for " + repr(f))


class Base(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.x = Site()

    @classmethod
    def tearDownClass(cls):
        cls.x.end()


class Gateways(Base):
    def test_live_log(self):
        x = self.x
        site, key = x.db.add_site("Gate <b>site</b>")
        g, t, err = x.gateway(key)
        until(lambda: x.db.site(site)["status"])
        g.press(1, "Open button", True)
        t0 = time.time()
        until(lambda: any("Open button on" in r["text"] for r in x.db.recent(site)))
        self.assertLess(time.time() - t0, 2)                     # live means within a couple of seconds
        ck, _ = x.login()
        p = x.ask("GET", "/site/%d" % site, cookie=ck).text
        self.assertIn("Open button on (Office TX)", p)
        self.assertIn("&lt;b&gt;site", p)
        self.assertNotIn("<b>site</b>", p)
        # Cut off, things happen, back again: nothing lost, nothing twice, the real times.
        x.s.hub.get(site).close()
        t.join(5)
        for i in range(60):
            g.press(3, "Lights", i % 2 == 0)
        x.gateway(key, g)
        until(lambda: x.db.site(site)["have"] == g.d["next"] - 1)
        ns = [r["n"] for r in x.db.q("SELECT n FROM recs WHERE site=? ORDER BY n", site)]
        self.assertEqual(ns, list(range(1, g.d["next"])))
        # A quiet gateway is the loudest thing on the page.
        x.db.q("UPDATE sites SET seen=seen-1000, status_at=status_at-1000 WHERE id=?", site)
        p = x.ask("GET", "/site/%d" % site, cookie=ck).text
        self.assertLess(p.index("The gateway has gone quiet"), p.index("Open button"))
        self.assertIn("This is how it was 16 minutes ago", p)
        # Downloads.
        c = x.ask("GET", "/site/%d/log.csv" % site, cookie=ck)
        self.assertTrue(c.text.startswith("number,time,site,kind"))
        self.assertEqual(len(json.loads(x.ask("GET", "/site/%d/log.json" % site, cookie=ck).text)), len(ns))

    def test_only_its_own_site(self):
        x = self.x
        a, ka = x.db.add_site("A")
        b, kb = x.db.add_site("B")
        g, t, err = x.gateway(ka)
        until(lambda: x.db.site(a)["have"])
        self.assertEqual(x.db.site(b)["have"], 0)
        self.assertFalse(x.db.recent(b))
        # Its key is cancelled: the connection goes, and it can't come back.
        x.db.new_key(a)
        x.s.hub.get(a).close()
        t.join(5)
        _, t, err = x.gateway(ka, g)
        t.join(5)
        self.assertIsInstance(err[0], PermissionError)

    def test_wrong_server(self):
        with self.assertRaises(ssl.SSLError):
            pretend.connect("127.0.0.1", self.x.port, "00" * 32)   # another fingerprint
        with self.assertRaises(ssl.SSLError):
            pretend.connect("127.0.0.1", self.x.port, None)        # no fingerprint: only a normal certificate will do

    def raw(self, key):
        t = pretend.connect("127.0.0.1", self.x.port, self.x.fp)
        f = t.makefile("rb")
        t.sendall(("GET /gw/v1 HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer %s\r\nUpgrade: websocket\r\nSec-WebSocket-Key: AAAAAAAAAAAAAAAAAAAAAA==\r\n\r\n" % key).encode())
        while f.readline() != b"\r\n":
            pass
        return ws.Ws(f, t, client=True)

    def test_junk(self):
        x = self.x
        site, key = x.db.add_site("Junk")
        w = self.raw(key)
        w.send(json.dumps({"t": "hello", "v": 1, "log": "ab" * 8}))
        self.assertEqual(json.loads(w.recv())["have"], 0)
        w.send(json.dumps({"t": "recs", "recs": [{"n": "x"}, {"n": -1}, 7, {"n": 5, "utc": "now", "kind": "<script>", "board": {"a": 1}, "text": "a\x00\n" + "z" * 9999, "site": "Other", "on": True}]}))
        self.assertEqual(json.loads(w.recv())["n"], 5)
        r = x.db.recent(site, quiet=False)
        self.assertEqual((len(r), r[0]["kind"], len(r[0]["text"])), (1, "other", 240))
        w.send(json.dumps({"t": "status", "status": {"boards": [{"name": 5, "inputs": "no"}], "ok": "yes", "extra": "x"}}))
        st = json.loads(until(lambda: x.db.site(site)["status"]))
        self.assertNotIn("extra", st)
        self.assertFalse(st["ok"])
        for bad in ('{"t":"hello","v":2,"log":"' + "ab" * 8 + '"}', "[1]", "not json", "[" * 50000, "x" * 300000):   # each ends the connection, never the server
            w = self.raw(key)
            try:
                w.send(bad)
                with self.assertRaises((ws.Closed, OSError)):
                    while True:
                        w.recv()
            except OSError:
                pass
        self.assertEqual(x.ask("GET", "/hello").status, 200)

    def test_csv(self):
        x = self.x
        site, key = x.db.add_site("Csv")
        w = self.raw(key)
        w.send(json.dumps({"t": "hello", "v": 1, "log": "cd" * 8}))
        w.recv()
        w.send(json.dumps({"t": "recs", "csv": '1,9,%s,"S, x",input,TX,Door,on,"Door on (TX)"\r\n' % pretend.iso(time.time())}))
        self.assertEqual(json.loads(w.recv())["n"], 9)
        r = x.db.recent(site)[0]
        self.assertEqual((r["name"], r["val"], r["text"]), ("Door", "on", "Door on (TX)"))
        self.assertTrue(r["utc"])


class People(Base):
    def test_sign_in(self):
        x = self.x
        for p in ("/", "/setup", "/site/1", "/site/1/log.csv"):
            t = x.ask("GET", p).text
            self.assertIn("Sign in", t)
            self.assertNotIn("Set up", t)
        for _ in range(6):
            x.login(pw="wrong")
            r = x.login(pw="wrong")[1]
        self.assertEqual(r.status, 429)
        self.assertEqual(x.login()[1].status, 429)               # even the right one waits
        x.s.throttle.t.clear()
        ck, r = x.login()
        for f in ("Secure", "HttpOnly", "SameSite=Strict"):
            self.assertIn(f, r.getheader("Set-Cookie"))
        self.assertIn("Add a gateway", x.ask("GET", "/setup", cookie=ck).text)
        # Another page can't make this one do things.
        self.assertEqual(x.ask("POST", "/setup", {"do": "site", "name": "X"}, ck).status, 403)
        self.assertEqual(x.ask("POST", "/setup", {"do": "site", "name": "X", "csrf": x.csrf(ck)}, ck, Origin="https://evil.example").status, 403)
        self.assertFalse(x.db.q("SELECT * FROM sites WHERE name='X'"))

    def test_setup_and_viewer(self):
        x = self.x
        x.s.throttle.t.clear()
        ck, _ = x.login()
        t = x.csrf(ck)
        p = x.ask("POST", "/setup", {"do": "site", "name": "One", "csrf": t}, ck).text
        key = re.search(r"gw_[\w-]{20,}", p)[0]
        self.assertIn(x.fp, p.lower().replace(":", ""))
        x.ask("POST", "/setup", {"do": "site", "name": "Two", "csrf": t}, ck)
        one, two = (x.db.one("SELECT id FROM sites WHERE name=?", n)["id"] for n in ("One", "Two"))
        self.assertEqual(x.ask("GET", "/gw/v1", Authorization="Bearer " + key).text, '{"site": "One"}')     # what Save checks in the app
        self.assertEqual(x.ask("GET", "/gw/v1", Authorization="Bearer nope").status, 401)
        self.assertNotIn(key, open(x.db.path, "rb").read().decode("latin-1"))                               # only its hash is kept
        p = x.ask("POST", "/setup", {"do": "user", "site": one, "name": "Sam", "csrf": t}, ck).text
        pw = re.search(r"(?:[0-9a-f]{4}-){3}[0-9a-f]{4}", p)[0]
        ck2, _ = x.login("sam", pw)
        self.assertEqual(x.ask("GET", "/site/%d" % one, cookie=ck2).status, 200)
        for bad in ("/site/%d" % two, "/site/%d/log.csv" % two, "/setup"):
            self.assertEqual(x.ask("GET", bad, cookie=ck2).status, 404)
        self.assertEqual(x.ask("POST", "/setup", {"do": "key", "site": one, "csrf": x.csrf(ck2)}, ck2).status, 404)
        x.ask("POST", "/setup", {"do": "user_del", "name": "sam", "csrf": t}, ck)
        self.assertIn("Sign in", x.ask("GET", "/site/%d" % one, cookie=ck2).text)
        x.ask("POST", "/setup", {"do": "del", "site": two, "csrf": t}, ck)
        self.assertTrue(x.db.site(two))                          # not without the tick
        pw = re.search(r"(?:[0-9a-f]{4}-){3}[0-9a-f]{4}", x.ask("POST", "/setup", {"do": "user", "site": two, "name": "Jo", "csrf": t}, ck).text)[0]
        ck3, _ = x.login("jo", pw)
        self.assertEqual(x.ask("GET", "/site/%d" % two, cookie=ck3).status, 200)
        x.ask("POST", "/setup", {"do": "del", "site": two, "sure": 1, "csrf": t}, ck)
        self.assertFalse(x.db.site(two))
        self.assertIn("Sign in", x.ask("GET", "/", cookie=ck3).text)                                         # signed out with it
        self.assertGreater(x.db.add_site("Three")[0], two)                                                   # and its number isn't used again


FW = os.path.join(here, "..", "..", "firmware", "test")


class Firmware(Base):
    """What the board itself writes, checked against what the server takes."""
    def build(self, src, *more):
        exe = os.path.join(self.x.dir.name, src[:-4])
        if not os.path.exists(exe):
            subprocess.run(["g++", "-std=c++17", "-I../src", src, *["../src/%s.cpp" % m for m in more], "-lmbedcrypto", "-o", exe], cwd=FW, check=True)
        return exe

    def test_json_csv_status(self):
        exe = self.build("sample_records.cpp", "sitelog", "siteview")
        o = json.loads(subprocess.run([exe, str(int(time.time()))], capture_output=True, check=True).stdout)
        sj, sc = self.x.db.add_site("J")[0], self.x.db.add_site("C")[0]
        n = len(o["recs"])
        self.assertGreater(n, 10)
        self.assertEqual({r["kind"] for r in o["recs"]} - dbm.KINDS, set())
        self.assertEqual(self.x.db.take(sj, "aa" * 8, o["recs"]), n)
        self.assertEqual(self.x.db.take(sc, "bb" * 8, web.from_csv("".join(o["csv"]))), n)
        f = lambda s: [(r["n"], r["utc"], r["kind"], r["board"], r["name"], r["text"]) for r in self.x.db.q("SELECT * FROM recs WHERE site=? ORDER BY n", s)]
        self.assertEqual(len(f(sj)), n)
        self.assertEqual(f(sj), f(sc))                           # both formats say the same thing
        st = dbm.clean_status(o["status"])
        for k in ("headline", "ok", "faults"):
            self.assertEqual(st[k], o["status"][k])
        self.assertEqual([b["name"] for b in st["boards"]], [b["name"] for b in o["status"]["boards"]])
        self.assertEqual(set(o["status"]), set(pretend.Pretend().status()))          # the pretend one has the same shape
        self.assertEqual(set(o["recs"][0]) - {"name", "on"}, set(pretend.Pretend().d["recs"][0]) - {"name", "on"})

    def test_dc09(self):
        x, now = self.x, int(time.time())
        site = x.db.add_site("Alarm")[0]
        x.db.q("UPDATE sites SET acct='1234', acct_key=? WHERE id=?", (b"A" * 16).hex(), site)
        exe = self.build("test_gwsend.cpp", "gwsend", "dc09", "sitelog", "siteview")
        raw = subprocess.run([exe, "dc09", str(now)], capture_output=True, check=True).stdout
        r = dc09.Receiver(("127.0.0.1", 0), x.db)
        threading.Thread(target=r.serve_forever, daemon=True).start()
        with socket.create_connection(r.server_address, 5) as s:
            s.sendall(raw)
            got = b""
            while got.count(b"\r") < 3:
                got += s.recv(4096)
        for i, a in enumerate(got.split(b"\r")[:3]):
            self.assertEqual(subprocess.run([exe, "reply", (a + b"\r").hex(), str(i + 1)], capture_output=True, text=True).stdout, "1\n")   # DC_ACK
        al = x.db.q("SELECT * FROM alarms WHERE site=? ORDER BY id", site)
        self.assertEqual([(a["code"], a["zone"], a["on_"]) for a in al], [("130", "003", 1), ("130", "003", 0)])
        one = raw.split(b"\r")[1].lstrip(b"\n").decode()
        dc09.handle(x.db, one)                                   # our answer was lost, so it came again: still one
        self.assertEqual(len(x.db.q("SELECT * FROM alarms WHERE site=?", site)), 2)
        self.assertIn(b'"NAK"', dc09.handle(x.db, one, now + 300))   # recorded and played back later
        self.assertIsNone(dc09.handle(x.db, one[:-2] + "00"))        # damaged
        x.db.q("UPDATE sites SET acct_key=? WHERE id=?", (b"B" * 16).hex(), site)
        self.assertIn(b'"DUH"', dc09.handle(x.db, one))              # the wrong key
        plain = '"ADM-CID"0001L0#1234[#1234|1130 00 003]' + dc09.stamp()
        self.assertIn(b'"DUH"', dc09.handle(x.db, dc09.frame(plain).decode().strip()))   # not encrypted
        r.shutdown()


if __name__ == "__main__":
    unittest.main(verbosity=1, warnings="ignore")
