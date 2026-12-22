"""A pretend gateway: made-up boards on a made-up site, talking to the server exactly as a real one does. For trying the server before the board arrives."""
import hashlib, json, os, random, secrets, socket, ssl, threading, time, urllib.parse
from . import ws


def fingerprint_of(host, port):
    x = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    x.check_hostname, x.verify_mode = False, ssl.CERT_NONE   # only to read the certificate: nothing is sent to it
    with socket.create_connection((host, port), 10) as s, x.wrap_socket(s, server_hostname=host) as t:
        return hashlib.sha256(t.getpeercert(True)).hexdigest()


def connect(host, port, fp):
    """fp: the server's own certificate must be exactly this one. None: it needs a normal one for its web address. Never neither."""
    if fp:
        x = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        x.check_hostname, x.verify_mode = False, ssl.CERT_NONE
    else:
        x = ssl.create_default_context()
    x.minimum_version = ssl.TLSVersion.TLSv1_2
    t = x.wrap_socket(socket.create_connection((host, port), 10), server_hostname=host)
    if fp and not secrets.compare_digest(hashlib.sha256(t.getpeercert(True)).hexdigest(), fp):
        t.close()
        raise ssl.SSLError("That isn't the server this gateway was set up with: its fingerprint is different.")
    return t


def iso(t):
    s = time.strftime("%Y-%m-%dT%H:%M:%S%z", time.localtime(t))
    return s[:-2] + ":" + s[-2:]


class Pretend:
    """The site: a gate, a workshop and an alarm. Names and records are in the real gateway's format (firmware/src/siteview.cpp)."""
    KEEP = 5000

    def __init__(self, path=None, site="Pretend site"):
        self.path, self.site, self.lock = path, site, threading.RLock()
        self.boards = [
            {"no": 1, "name": "Office TX", "in": ["Open button", "Panic button"], "out": [], "alarm": ["Panic button"]},
            {"no": 2, "name": "Gate RX", "in": [], "out": ["Gate motor"], "alarm": []},
            {"no": 3, "name": "Workshop RX", "in": [], "out": ["Lights", "Fan"], "alarm": []}]
        self.on, self.up, self.heard = set(), {1: True, 2: True, 3: True}, {}
        self.d = {"log": secrets.token_hex(8), "next": 1, "recs": []}
        if path and os.path.exists(path):
            self.d = json.load(open(path))
        self.changes = 0
        self.rec("gateway_start", 0, text="The gateway started: the power came on")

    def save(self):
        if self.path:
            os.makedirs(os.path.dirname(self.path), mode=0o700, exist_ok=True)
            with open(self.path + ".new", "w") as f:
                json.dump(self.d, f)
            os.replace(self.path + ".new", self.path)

    def board(self, no):
        return next((b for b in self.boards if b["no"] == no), None)

    def rec(self, kind, no, name=None, on=None, text="", **more):
        with self.lock:
            t, b = int(time.time()), self.board(no)
            r = {"v": 1, "n": self.d["next"], "time": iso(t), "utc": t, "site": self.site, "kind": kind, "board": b["name"] if b else "Gateway", "board_no": no}
            if name is not None:
                r.update(name=name, on=bool(on))
            r.update(more, text=text)
            self.d["next"] += 1
            self.d["recs"] = (self.d["recs"] + [r])[-self.KEEP:]
            self.changes += 1
            self.save()

    def press(self, no, name, on):
        with self.lock:
            b = self.board(no)
            out = name in b["out"]
            (self.on.add if on else self.on.discard)((no, name))
            if name in b["alarm"]:
                self.rec("alarm", no, name, on, ("ALARM: " if on else "Alarm over: ") + "%s (%s)" % (name, b["name"]))
            else:
                self.rec("output" if out else "input", no, name, on, "%s %s (%s)" % (name, ("switched " if out else "") + ("on" if on else "off"), b["name"]))

    def drop(self, no, up):
        with self.lock:
            if self.up[no] == up:
                return
            self.up[no] = up
            if up:
                away = int(time.time() - self.heard.get(no, time.time()))
                self.rec("back", no, text="%s is back after %d seconds" % (self.board(no)["name"], away), away_s=away)
            else:
                self.heard[no] = time.time()
                self.rec("lost", no, text=self.board(no)["name"] + " stopped answering")

    def status(self):
        with self.lock:
            t = int(time.time())
            gone = [b["name"] for b in self.boards if not self.up[b["no"]]]
            al = [(n, self.board(no)["name"]) for no, n in sorted(self.on) if n in self.board(no)["alarm"]]
            head = "Alarm: %s at %s." % al[0] if al else gone[0] + " isn't answering. Check it has power, then its antenna." if gone else "All good."
            io = lambda b, l: [dict({"no": i + 1, "name": n, "on": (b["no"], n) in self.on}, **({"alarm": True} if n in b["alarm"] else {})) for i, n in enumerate(l)]
            return {"v": 1, "site": self.site, "time": iso(t), "utc": t, "headline": head, "ok": not al and not gone,
                    "boards": [{"no": b["no"], "name": b["name"], "alive": self.up[b["no"]], "heard_s": 1 if self.up[b["no"]] else int(t - self.heard[b["no"]]),
                                "inputs": io(b, b["in"]), "outputs": io(b, b["out"]), "readings": [{"name": "Battery", "value": 12.62, "unit": "V"}] if b["no"] == 1 else []} for b in self.boards],
                    "faults": [n + " isn't answering" for n in gone]}

    # ---------- control: the same rules as the real gateway (firmware/src/gwctl.cpp) ----------
    control_on, last_n, ask_now = False, 0, None
    allowed = {(2, 1): True, (3, 1): False}        # (board, output): needs the owner's yes. The fan isn't on the list, to show what happens
    phones = ()                                    # the owner's phones: their public keys and token hashes

    def control_json(self):
        nm = lambda b, o: self.board(b)["out"][o - 1]
        return {"on": self.control_on, "outputs": [{"board": b, "output": o, "board_name": self.board(b)["name"], "name": nm(b, o), "ask": a} for (b, o), a in self.allowed.items()] if self.control_on else []}

    def on_message(self, o, send):
        """The only thing it listens to is somebody asking for an output, and only when control is on."""
        from .control import line, sign
        if o["t"] == "yes":
            return self.answer(o, send)
        if o["t"] != "cmd":
            return
        names = (self.board(o["board"]) or {"name": "", "out": []})
        out = names["out"][o["output"] - 1] if 0 < o["output"] <= len(names["out"]) else ""
        item = self.allowed.get((o["board"], o["output"]))
        now = time.time()
        if not self.control_on:
            why = "refused: control is turned off at the site"
        elif not secrets.compare_digest(sign(hashlib.sha256(self.key.encode()).hexdigest(), o), o.get("mac", "")):
            why = "refused: it wasn't signed by the server"
        elif o["n"] <= self.last_n:
            why = "refused: an old request, sent again"
        else:
            self.last_n, why = o["n"], None
            if now > o["exp"] + 1 or o["exp"] > now + 15:
                why = "refused: it came too late"
            elif item is None or (names["name"], out) != (o["board_name"], o["name"]):
                why = "refused: it isn't on the site's list"
            elif item and not self.phones:
                why = "refused: it needs the owner's yes, and no phone is set up for that"
            elif item and self.ask_now and now - self.ask_now["at"] < 60:
                why = "refused: another request is still being dealt with"
        if why:
            return self.refuse(o, why, send)
        if not item:
            return self.act(o, send)
        self.ask_now = {"at": now, "cmd": o, "nonce": secrets.token_hex(16)}
        self.note(o, "waiting for the owner")
        send({"t": "ask", "id": o["id"], "ask": {"id": o["id"], "gateway": self.gateway, "nonce": self.ask_now["nonce"], "board": names["name"], "name": out, "on": o["on"], "who": line(o["who"]), "site": self.site, "seconds": 60}})

    gateway = "0000c001"
    key = ""

    def note(self, o, how):
        self.rec("control", o["board"] if self.allowed.get((o["board"], o["output"])) is not None else 0, o["name"] or None, o["on"], "%s asked for %s: %s" % (o["who"], "%s %s (%s)" % (o["name"], "on" if o["on"] else "off", o["board_name"]) if o["name"] else "an output", how))

    def refuse(self, o, why, send):
        self.note(o, why)
        send({"t": "result", "id": o["id"], "ok": False, "text": why})

    def act(self, o, send):
        self.press(o["board"], o["name"], o["on"])
        self.note(o, "done")
        send({"t": "result", "id": o["id"], "ok": True, "text": "done"})

    def answer(self, o, send):
        q = self.ask_now
        if not q or q["cmd"]["id"] != o["id"]:
            return
        if time.time() - q["at"] >= 60:
            self.ask_now = None
            return self.refuse(q["cmd"], "refused: the owner didn't answer in time", send)
        if o["yes"] is not True:
            self.ask_now = None
            return self.refuse(q["cmd"], "refused: the owner said no", send)
        c = q["cmd"]
        if not any(p.check(yes_canon(self.gateway, q["nonce"], c["board_name"], c["name"], c["on"], c["who"]), o.get("sig", "")) for p in self.phones):
            return self.note(c, "refused: that yes wasn't from the owner's phone")
        self.ask_now = None
        self.act(c, send)

    # ---------- the connection ----------
    def run_once(self, host, port, key, fp, stop, say=lambda s: None):
        t = connect(host, port, fp)
        try:
            f = t.makefile("rb")
            t.sendall(("GET /gw/v1 HTTP/1.1\r\nHost: %s:%d\r\nAuthorization: Bearer %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                       "Sec-WebSocket-Key: %s\r\n\r\n" % (host, port, key, __import__("base64").b64encode(os.urandom(16)).decode())).encode())
            line = f.readline().decode()
            while f.readline() not in (b"\r\n", b""):
                pass
            if " 101 " not in line:
                raise PermissionError("The server refused the key." if " 401 " in line else "The server said: " + line.strip())
            w, lock, st = ws.Ws(f, t, client=True), threading.Lock(), {"have": None, "gone": False}
            def send(o):
                with lock:
                    w.send(json.dumps(o, ensure_ascii=False))
            def read():
                try:
                    while True:
                        m = w.recv()
                        if m is None:
                            continue
                        o = json.loads(m)
                        if o["t"] == "welcome":
                            st["have"] = o["have"]
                        elif o["t"] == "got":
                            st["have"] = max(st["have"] or 0, o["n"])
                        else:
                            self.on_message(o, send)
                except (ws.Closed, OSError, ValueError):
                    st["gone"] = True
            t.settimeout(None)
            threading.Thread(target=read, daemon=True).start()
            self.key, self.ask_now = key, None                # nothing asked over an earlier connection is left to run
            send({"t": "hello", "v": 1, "log": self.d["log"], "site": self.site})
            sent, told, ping, last, owners = 0, None, time.time(), 0, None
            while not stop.is_set() and not st["gone"]:
                if st["have"] is not None:
                    if last == 0:
                        say("Connected.")
                    last = 1
                    with self.lock:
                        rs = [r for r in self.d["recs"] if r["n"] > max(st["have"], sent)][:25]
                        ch = self.changes
                    if rs:
                        send({"t": "recs", "recs": rs})
                        sent = rs[-1]["n"]
                    if owners != (self.control_on, len(self.phones)):
                        owners = (self.control_on, len(self.phones))
                        send({"t": "owners", "tokens": [p.token_hash for p in self.phones] if self.control_on else []})
                    if self.ask_now and time.time() - self.ask_now["at"] >= 60:
                        c, self.ask_now = self.ask_now["cmd"], None
                        self.refuse(c, "refused: the owner didn't answer in time", send)
                    if told is None or told[0] != ch or time.time() - told[1] > 120:
                        send({"t": "status", "status": dict(self.status(), control=self.control_json())})
                        told = (ch, time.time())
                if time.time() - ping > 25:
                    ping = time.time()
                    with lock:
                        w.send(b"", 9)
                stop.wait(0.2)
        finally:
            try:
                t.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            t.close()

    def life(self, stop, every=12):
        """Something happens now and then: presses, lights, an alarm, a board dropping out."""
        while not stop.wait(random.uniform(every * 0.5, every * 1.5)):
            x = random.random()
            if x < 0.45:
                self.press(1, "Open button", True)
                self.press(2, "Gate motor", True)
                stop.wait(1.5)
                self.press(1, "Open button", False)
                self.press(2, "Gate motor", False)
            elif x < 0.8:
                n = random.choice(["Lights", "Fan"])
                self.press(3, n, (3, n) not in self.on)
            elif x < 0.9:
                self.press(1, "Panic button", True)
                stop.wait(8)
                self.press(1, "Panic button", False)
            else:
                self.drop(3, False)
                stop.wait(20)
                self.drop(3, True)


def yes_canon(gateway, nonce, board, name, on, who):
    from .control import line
    return "RatGW yes v1\n%s\n%s\n%s\n%s\n%s\n%s\n" % (line(gateway), line(nonce), line(board), line(name), "on" if on else "off", line(who))


class Phone:
    """A pretend owner's phone: a key of its own that never leaves it, like the app's. It answers through the server, the way the app does."""
    def __init__(self):
        from .cert import openssl
        self.pem = openssl("genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:prime256v1")
        self.pub = openssl("pkey", "-pubout", data=self.pem)
        self.point = openssl("pkey", "-pubout", "-outform", "DER", data=self.pem)[-65:].hex()
        self.token = secrets.token_urlsafe(24)
        self.token_hash = hashlib.sha256(self.token.encode()).hexdigest()

    def _run(self, a, text, *files):
        import subprocess, tempfile
        with tempfile.TemporaryDirectory() as d:
            for i, f in enumerate(files):
                with os.fdopen(os.open(d + "/f%d" % i, os.O_CREAT | os.O_WRONLY, 0o600), "wb") as o:
                    o.write(f)
            return subprocess.run(["openssl", "dgst", "-sha256"] + [x.replace("@", d + "/f") for x in a], input=text.encode(), capture_output=True)

    def sign(self, text):
        return self._run(["-sign", "@0"], text, self.pem).stdout.hex()

    def check(self, text, sig):
        try:
            s = bytes.fromhex(sig)
        except ValueError:
            return False
        return bool(s) and self._run(["-verify", "@0", "-signature", "@1"], text, self.pub, s).returncode == 0

    def ask(self, host, port, fp, path, body=None):
        """One question to the server, over a checked connection."""
        t = connect(host, port, fp)
        try:
            b = json.dumps(body).encode() if body is not None else b""
            t.sendall(("%s %s HTTP/1.1\r\nHost: %s:%d\r\nAuthorization: Bearer %s\r\nConnection: close\r\n%s\r\n" % ("POST" if body is not None else "GET", path, host, port, self.token,
                       "Content-Length: %d\r\n" % len(b) if body is not None else "")).encode() + b)
            f = t.makefile("rb")
            code, n = int(f.readline().split()[1]), 0
            while True:
                l = f.readline().strip().lower()
                if not l:
                    break
                if l.startswith(b"content-length:"):
                    n = int(l[15:])
            return code, json.loads(f.read(n) or b"null")
        finally:
            t.close()

    def answer(self, host, port, fp, q, yes):
        sig = self.sign(yes_canon(q["gateway"], q["nonce"], q["board"], q["name"], q["on"], q["who"])) if yes else ""
        return self.ask(host, port, fp, "/owner/answer", {"id": q["id"], "yes": yes, "sig": sig})


def address(s):
    s = s.strip()
    u = urllib.parse.urlsplit(s if "//" in s else "https://" + s)
    if u.scheme != "https" or not u.hostname:
        raise ValueError("The address must start with https://")
    return u.hostname, u.port or 443
