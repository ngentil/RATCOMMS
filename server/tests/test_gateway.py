"""The gateway's real sending code (firmware/src/gwlink.cpp and gwnet.cpp, built for this computer) against the real server and a pretend GitHub.
Run: python3 server/tests/test_gateway.py (needs g++, libmbedtls-dev and ArduinoJson: AJ=<its src folder>)."""
import base64, hashlib, http.server, json, os, ssl, subprocess, sys, tempfile, threading, time, unittest
here = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [here, os.path.dirname(here)]
from test_server import Site, until
from ratgw import cert, dc09
FW = os.path.join(here, "..", "..", "firmware")
tmp = tempfile.TemporaryDirectory()


class GitHub(http.server.ThreadingHTTPServer):
    """The few parts of GitHub's API the gateway uses, with a real tree of commits behind them."""
    daemon_threads = True

    def __init__(self):
        super().__init__(("127.0.0.1", 0), GhHandler)
        d = tmp.name
        run = lambda *a: subprocess.run(["openssl", *a], check=True, capture_output=True)
        run("req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "3650", "-subj", "/CN=Test root", "-addext", "basicConstraints=critical,CA:TRUE", "-keyout", d + "/ca.key", "-out", d + "/ca.pem")
        run("req", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-subj", "/CN=localhost", "-keyout", d + "/gh.key", "-out", d + "/gh.csr")
        open(d + "/ext", "w").write("subjectAltName=DNS:localhost")
        run("x509", "-req", "-in", d + "/gh.csr", "-CA", d + "/ca.pem", "-CAkey", d + "/ca.key", "-CAcreateserial", "-days", "3650", "-extfile", d + "/ext", "-out", d + "/gh.pem")
        x = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        x.load_cert_chain(d + "/gh.pem", d + "/gh.key")
        self.socket = x.wrap_socket(self.socket, server_side=True)
        self.private, self.write, self.key, self.slow, self.broken = True, True, "github_pat_good123", 0, False
        self.files, self.head, self.trees, self.commits, self.moves, self.asked = {}, None, {}, {}, [], []
        threading.Thread(target=self.serve_forever, daemon=True).start()

    def handle_error(self, *a):
        pass


class GhHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def say(self, code, o, **h):
        b = json.dumps(o).encode()
        self.send_response(code)
        for k, v in h.items():
            self.send_header(k.replace("_", "-"), str(v))
        if len(b) % 2:                          # GitHub answers either way
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            self.wfile.write(b"%x\r\n" % len(b) + b + b"\r\n0\r\n\r\n")
        else:
            self.send_header("Content-Length", str(len(b)))
            self.end_headers()
            self.wfile.write(b)

    def any(self):
        g = self.server
        b = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"null")
        p = self.path
        g.asked.append((self.command, p))
        if self.headers["Authorization"] != "Bearer " + g.key:
            return self.say(401, {"message": "Bad credentials"})
        if g.slow:
            return self.say(403, {"message": "You have exceeded a secondary rate limit"}, Retry_After=g.slow)
        if not p.startswith("/repos/me/logs"):
            return self.say(404, {"message": "Not Found"})
        p = p[len("/repos/me/logs"):]
        if self.command == "GET" and p == "":
            return self.say(200, {"id": 1, "private": g.private, "default_branch": "main", "archived": False, "junk": "x" * 20000})
        if self.command != "GET" and not g.write:
            return self.say(403, {"message": "Resource not accessible by personal access token"})
        if g.head is None and not p.startswith("/contents"):
            return self.say(409, {"message": "Git Repository is empty."})
        if g.broken and self.command == "PATCH":
            return self.say(500, {})
        sha = lambda o: hashlib.sha1(json.dumps(o, sort_keys=True).encode()).hexdigest()
        if p == "/git/blobs":
            return self.say(201, {"sha": "b"})
        if p == "/git/ref/heads/main":
            return self.say(200, {"object": {"sha": g.head}})
        if p.startswith("/git/commits/"):
            return self.say(200, {"tree": {"sha": g.commits[p[13:]]["tree"]}})
        if p == "/contents/README.md":
            t = {"README.md": base64.b64decode(b["content"]).decode()}
            g.trees[sha(t)] = t
            g.head = sha([1, t])
            g.commits[g.head] = {"tree": sha(t), "parents": []}
            return self.say(201, {})
        if p == "/git/trees":
            t = dict(g.trees[b["base_tree"]])
            for x in b["tree"]:
                t[x["path"]] = x["content"]
            g.trees[sha(t)] = t
            return self.say(201, {"sha": sha(t), "tree": []})
        if p == "/git/commits":
            c = sha(b)
            g.commits[c] = b
            return self.say(201, {"sha": c})
        if p == "/git/refs/heads/main" and self.command == "PATCH":
            assert g.commits[b["sha"]]["parents"] == [g.head]
            g.head = b["sha"]
            g.moves.append(b["sha"])
            return self.say(200, {})
        self.say(404, {})

    do_GET = do_POST = do_PUT = do_PATCH = any

    def now(self):
        return


def files(g):
    return g.trees[g.commits[g.head]["tree"]]


class Sim:
    exe = None

    @classmethod
    def build(cls, gh):
        d = tmp.name
        der = ssl.PEM_cert_to_DER_cert(open(d + "/ca.pem").read())
        open(d + "/roots.h", "w").write("static const uint8_t R0[]={%s};static const struct{const uint8_t*d;size_t n;}ROOTS[]={{R0,sizeof R0}};" % ",".join(map(str, der)))
        aj = os.environ.get("AJ") or "/opt/esp/aj/src"
        src = ["gwlink", "gwask", "gwctl", "gwnet", "gwsend", "dc09", "sitelog", "siteview"]
        cls.exe = d + "/sim"
        subprocess.run(["g++", "-std=c++17", "-g", "-O1", "-fsanitize=address,undefined", "-DRC_ETH_CS=1", '-DRC_ROOTS_H="%s/roots.h"' % d, '-DRC_GITHUB_API=getenv("GH_API")', "-I" + FW + "/test/gwsim", "-I" + aj, "-I" + FW + "/src",
                        FW + "/test/gwsim/sim.cpp", *[FW + "/src/%s.cpp" % s for s in src], "-lmbedtls", "-lmbedx509", "-lmbedcrypto", "-lpthread", "-o", cls.exe], check=True)

    def __init__(self, gh, flash=None):
        self.flash = flash or tempfile.mkdtemp(dir=tmp.name)
        self.err = open(self.flash + "/err", "w+")
        self.p = subprocess.Popen([self.exe, self.flash], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.err, text=True, bufsize=1, env=dict(os.environ, GH_API="https://localhost:%d" % gh.server_address[1]))

    def __call__(self, s):
        self.p.stdin.write((json.dumps(s) if isinstance(s, dict) else s) + "\n")
        l = self.p.stdout.readline()
        if not l:
            self.err.seek(0)
            raise AssertionError("the gateway's code stopped:\n" + self.err.read()[:3000])
        return json.loads(l)

    def dest(self, i=0):
        d = [x for x in self("status")["dests"] if x["id"] == i]
        return d[0] if d else None

    def kill(self):
        self.p.kill()
        self.p.wait()
        self.p.stdin.close()
        self.p.stdout.close()
        self.err.seek(0)
        e = self.err.read()
        self.err.close()
        if "ERROR: AddressSanitizer" in e or "runtime error" in e:
            raise AssertionError(e[:3000])
        return self.flash


def one_jump(t, ns):
    """Numbers go up one at a time, with one jump at the restart, past any that a server might have and the gateway lost."""
    t.assertEqual([b - a for a, b in zip(ns, ns[1:]) if b != a + 1], [257])


class Both(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.gh = GitHub()
        Sim.build(cls.gh)

    def setUp(self):
        g = self.gh
        g.private, g.write, g.slow, g.broken, g.head = True, True, 0, False, None
        g.trees, g.commits, g.moves, g.asked = {}, {}, [], []

    def add(self, s, key=None, to="https://github.com/me/logs", kind="github", **k):
        return s(dict({"cmd": "gw_dest", "do": "add", "kind": kind, "to": to, "secret": key or self.gh.key}, **k))

    # ---------- GitHub ----------
    def test_github_cap(self):
        g, s = self.gh, Sim(self.gh)
        self.add(s)
        until(lambda: len(g.moves) == 1)          # the first goes at once
        self.assertNotIn(self.gh.key, json.dumps(s("status")))
        f = files(g)
        day = [n for n in f if n.endswith(".txt")][0]
        self.assertRegex(day, r"^logs/test-site/\d{4}-\d\d-\d\d\.txt$")
        # Everything that might want to hurry it: presses, an alarm, Send now, the key again, the cable, a restart.
        for i in range(6):
            s("press 1 %d" % (i % 2 == 0))
        s("press 2 1")
        for _ in range(5):
            s({"cmd": "gw_dest", "do": "send", "id": 0})
        self.add(s)
        s("cable 0"); s("cable 1")
        time.sleep(1.5)
        self.assertEqual(len(g.moves), 1)
        n = s.dest()["next_s"]
        self.assertTrue(880 < n <= 900, n)
        s = Sim(g, s.kill())                      # a power cut
        s("press 1 1")
        s({"cmd": "gw_dest", "do": "send", "id": 0})
        time.sleep(1.5)
        self.assertEqual(len(g.moves), 1)
        s("skip 880")
        time.sleep(1)
        self.assertEqual(len(g.moves), 1)
        s("skip 25")
        until(lambda: len(g.moves) == 2)
        until(lambda: s.dest()["waiting"] == 0)
        f = files(g)
        t = "".join(f[n] for n in sorted(f) if n.endswith(".txt"))
        self.assertIn("ALARM: Panic (Office TX)", t)
        self.assertRegex(t, r"(?m)^\d\d:\d\d Door on \(Office TX\)$")
        j = sum((json.loads(f[n]) for n in sorted(f) if n.endswith(".json")), [])
        one_jump(self, [r["n"] for r in j])
        self.assertEqual(j[0]["site"], 'Test "site"')
        # Quiet for a while: then the first event goes at once again. An hour of presses is four sends.
        s("skip 1000")
        s("press 1 0")
        until(lambda: len(g.moves) == 3)
        for i in range(60):
            s("skip 60")
            s("press 1 %d" % (i % 2))
            time.sleep(0.12)
        time.sleep(1)
        self.assertLessEqual(len(g.moves), 3 + 4)
        self.assertGreaterEqual(len(g.moves), 3 + 3)
        s.kill()

    def test_github_says_no(self):
        g = self.gh
        def says(words, **k):
            s = Sim(g)
            self.add(s, **k)
            until(lambda: s.dest()["state"] == "fault")
            self.assertIn(words, s.dest()["msg"])
            s.kill()
        g.private = False
        says("This repo is public: make it private first")
        g.private, g.write, g.head = True, False, "x"
        says("That key can't write to this repo")
        g.write = True
        says("refused the key", key="github_pat_expired")
        says("can't see this repo", to="me/other")
        self.assertFalse(g.moves)
        s = Sim(g)
        self.assertIn("name/repo", self.add(s, to="nonsense")["error"])
        s.kill()

    def test_github_failed_send_still_waits(self):
        g, s = self.gh, Sim(self.gh)
        self.add(s)
        until(lambda: g.moves)
        s("skip 1000")
        g.broken = True
        s("press 1 1")
        until(lambda: s.dest()["state"] == "fault")
        g.broken = False
        time.sleep(1.5)
        self.assertEqual(len(g.moves), 1)         # the retry waits its 15 minutes like anything else
        s("skip 901")
        until(lambda: len(g.moves) == 2)
        s("skip 1000")
        g.slow = 3600
        s("press 1 0")
        until(lambda: "slow down" in s.dest().get("msg", ""))
        g.slow = 0
        s("skip 1800")
        time.sleep(1)
        self.assertEqual(len(g.moves), 2)
        s("skip 1900")
        until(lambda: len(g.moves) == 3)
        # Made public since: nothing more goes there.
        g.private = False
        s("skip 1000")
        s("press 1 1")
        until(lambda: "public" in s.dest().get("msg", ""))
        self.assertEqual(len(g.moves), 3)
        s.kill()

    # ---------- my own server ----------
    def test_server_live(self):
        x, s = Site(), Sim(self.gh)
        site, key = x.db.add_site("Real")
        to = "https://127.0.0.1:%d" % x.port
        self.add(s, key, to, "server")
        until(lambda: s.dest()["state"] == "confirm")
        self.assertEqual(s.dest()["fp"], x.fp)
        self.assertEqual(x.db.site(site)["seen"], 0)                         # nothing is sent, the key least of all, until it's confirmed
        self.assertIn("changed", s({"cmd": "gw_dest", "do": "confirm", "id": 0, "fp": "00" * 32})["error"])
        s({"cmd": "gw_dest", "do": "confirm", "id": 0, "fp": x.fp})
        until(lambda: x.db.site(site)["status"])
        self.assertEqual(json.loads(x.db.site(site)["status"])["boards"][0]["name"], "Office TX")
        s("press 1 1")
        t = time.time()
        until(lambda: any(r["text"] == "Door on (Office TX)" for r in x.db.recent(site)))
        self.assertLess(time.time() - t, 2)
        l = x.s.hub.get(site)                                                  # one connection, kept open
        for i in range(30):
            s("press 1 %d" % (i % 2))
            time.sleep(0.11)
        self.assertIs(x.s.hub.get(site), l)
        # The connection drops, then the power, while things happen.
        s("cable 0")
        time.sleep(0.5)
        for i in range(80):
            s("press 1 %d" % (i % 2))
        time.sleep(6)                                                          # saved to flash
        s = Sim(self.gh, s.kill())
        last = until(lambda: s("status")["last"])
        until(lambda: x.db.site(site)["have"] >= last)
        ns = [r["n"] for r in x.db.q("SELECT n FROM recs WHERE site=? ORDER BY n", site)]
        one_jump(self, ns)
        self.assertEqual(s.dest()["state"], "ok")
        # The power goes the moment after something happened: the server has it, the gateway hadn't saved it yet. What happens next must still
        # get there, under a number of its own.
        s("press 1 0"); s("press 1 1")
        until(lambda: x.db.site(site)["have"] == s("status")["last"])
        had = x.db.site(site)["have"]
        s = Sim(self.gh, s.kill())
        until(lambda: x.s.hub.get(site) and s.dest()["state"] == "ok")
        s("press 1 1"); s("press 1 0")
        until(lambda: x.db.q("SELECT * FROM recs WHERE site=? AND n>? AND text='Door off (Office TX)'", site, had))
        # The key is cancelled.
        x.db.new_key(site)
        x.s.hub.get(site).close()
        until(lambda: "refused the key" in s.dest().get("msg", ""), 15)
        # CSV, daily.
        s.kill()
        s = Sim(self.gh)
        site, key = x.db.add_site("Daily")
        self.add(s, key, to, "server")
        until(lambda: s.dest()["state"] == "confirm")
        s({"cmd": "gw_dest", "do": "confirm", "id": 0, "fp": x.fp})
        s({"cmd": "gw_dest", "do": "set", "id": 0, "daily": True, "csv": True})
        until(lambda: x.db.site(site)["have"])
        until(lambda: not x.s.hub.get(site))                                   # it doesn't stay connected
        n = x.db.site(site)["have"]
        s("press 1 1")
        time.sleep(4)
        self.assertEqual(x.db.site(site)["have"], n)                          # waits for 3 am
        s("press 2 1")
        until(lambda: x.db.site(site)["have"] == n + 2, 12)                   # but not for an alarm
        s.kill()
        x.end()

    def test_never_the_wrong_server(self):
        x, y, s = Site(), Site(), Sim(self.gh)
        site, key = x.db.add_site("S")
        to = "https://127.0.0.1:%d" % x.port
        self.add(s, key, to, "server")
        until(lambda: s.dest()["state"] == "confirm")
        s({"cmd": "gw_dest", "do": "confirm", "id": 0, "fp": x.fp})
        until(lambda: s.dest()["state"] == "ok")
        port = x.port
        x.s.hub.get(site).close()
        x.s.shutdown()
        x.s.server_close()
        from ratgw import web                                                  # someone else answers at the same address
        fake = web.Server(("127.0.0.1", port), y.db, y.s.tls)
        threading.Thread(target=fake.serve_forever, daemon=True).start()
        until(lambda: "fingerprint has changed" in s.dest().get("msg", ""), 20)
        self.assertIn("https://", self.add(s, key, "http://127.0.0.1:1", "server")["error"])
        self.assertNotIn(key, json.dumps(s("status")))
        s({"cmd": "gw_dest", "do": "remove", "id": 0})
        self.assertIsNone(s.dest())
        self.assertNotIn(key, open(s.kill() + "/prefs").read())
        fake.shutdown()

    def test_alarm(self):
        x, s = Site(), Sim(self.gh)
        site = x.db.add_site("A")[0]
        acct, k = dc09.new_account(x.db, site)
        r = dc09.Receiver(("127.0.0.1", 0), x.db)
        code = [{"node": "000000a1", "dir": "in", "ch": 2, "code": 120, "zone": 7}]
        a = dict(kind="alarm", to="127.0.0.1:%d" % r.server_address[1], acct=acct)
        self.assertIn("32, 48 or 64", self.add(s, "12", codes=code, **a)["error"])
        s("press 2 1"); s("press 2 0")                                         # before it was set up: old news
        time.sleep(0.2)
        self.add(s, k, codes=code, **a)
        until(lambda: s.dest()["state"] == "fault", 15)                       # the receiver isn't answering
        s("press 2 1"); s("press 1 1")
        threading.Thread(target=r.serve_forever, daemon=True).start()
        until(lambda: x.db.q("SELECT * FROM alarms"), 40)                     # repeated until it does
        until(lambda: s.dest()["state"] == "ok", 20)
        s("press 2 0")
        al = until(lambda: (lambda q: q if len(q) == 2 else None)(x.db.q("SELECT * FROM alarms ORDER BY id")))
        self.assertEqual([(q["code"], q["zone"], q["on_"]) for q in al], [("120", "007", 1), ("120", "007", 0)])   # and the door isn't an alarm
        self.assertTrue(x.db.site(site)["acct_seen"])
        s.kill()
        r.shutdown()
        x.end()


if __name__ == "__main__":
    unittest.main(verbosity=1, warnings="ignore")
