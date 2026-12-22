"""A receiver for SIA DC-09 alarm messages (Contact ID, AES only), beside the web server. Each site has its own account and key."""
import datetime, os, re, secrets, socketserver, time
from .cert import openssl

CODES = {"100": "Medical", "110": "Fire", "120": "Panic", "121": "Duress", "130": "Burglary", "131": "Perimeter", "132": "Interior", "134": "Door or window", "137": "Tamper",
         "150": "24 hour alarm", "301": "Mains power lost", "302": "Low battery", "401": "Opened or closed", "570": "Bypassed", "602": "Test"}


def crc(b):
    c = 0
    for x in b:
        c ^= x
        for _ in range(8):
            c = (c >> 1) ^ 0xA001 if c & 1 else c >> 1
    return c


def aes(key, data, enc):
    return openssl("enc", "-aes-%d-cbc" % (len(key) * 8), "-e" if enc else "-d", "-K", key.hex(), "-iv", "00" * 16, "-nopad", data=data)


def frame(body):
    b = body.encode()
    return b"\n%04X0%03X" % (crc(b), len(b)) + b + b"\r"


def stamp(t=None):
    return datetime.datetime.fromtimestamp(t or time.time(), datetime.timezone.utc).strftime("_%H:%M:%S,%m-%d-%Y")


LINE = re.compile(r'^([0-9A-Fa-f]{4})0([0-9A-Fa-f]{3})("(\*?)(ADM-CID|NULL|SIA-DCS)"(\d{4})(R[0-9A-Fa-f]{1,6})?(L[0-9A-Fa-f]{1,6})#([0-9A-F]{3,16})\[(.*))$', re.S)


def handle(db, line, now=None):
    """One message in, the answer out. Nothing is taken unless it's encrypted with that account's key and recent."""
    now = now or time.time()
    m = LINE.match(line)
    if not m or int(m[1], 16) != crc(m[3].encode()) or int(m[2], 16) != len(m[3]):
        return None                       # damaged: say nothing, it's sent again
    star, kind, seq, r, l, acct, rest = m[4], m[5], m[6], m[7] or "R0", m[8], m[9], m[10]
    site = db.one("SELECT * FROM sites WHERE acct=?", acct)
    duh = frame('"DUH"%s%s%s#%s[]' % (seq, r, l, acct))
    if not site or not star or kind == "SIA-DCS" or len(rest) % 32 or not re.fullmatch(r"[0-9A-Fa-f]+", rest):
        return duh
    key = bytes.fromhex(site["acct_key"])
    try:
        plain = aes(key, bytes.fromhex(rest), False).decode("ascii")
    except (UnicodeDecodeError, RuntimeError):
        return duh                        # the wrong key
    p = re.fullmatch(r"[^|\[\]]*\|(?:#([0-9A-F]+)\|(\d)(\d{3}) (\d\d) (\d{3}))?\](?:\[[^\]]*\])*_(\d\d:\d\d:\d\d,\d\d-\d\d-\d{4})", plain)
    if not p or (kind == "ADM-CID" and p[1] != acct):
        return duh
    t = datetime.datetime.strptime(p[6], "%H:%M:%S,%m-%d-%Y").replace(tzinfo=datetime.timezone.utc).timestamp()
    if not -40 <= t - now <= 20:
        return frame('"NAK"0000%s%sA0[]%s' % (r, l, stamp(now)))   # old or replayed, or its clock is out
    db.q("UPDATE sites SET acct_seen=? WHERE id=?", int(now), site["id"])
    if kind == "ADM-CID":
        on = p[2] == "1"
        what = CODES.get(p[3], "Alarm code " + p[3])
        last = db.one("SELECT * FROM alarms WHERE site=? ORDER BY id DESC LIMIT 1", site["id"])
        same = last and last["got"] > now - 60 and last["text"].endswith("·" + seq + p[6])
        if not same:                      # our answer was lost and it was sent again: one alarm, not two
            db.q("INSERT INTO alarms(site,got,code,zone,on_,text) VALUES(?,?,?,?,?,?)", site["id"], int(now), p[3], p[5], on,
                 "%s, zone %d%s·%s%s" % (what, int(p[5]), "" if on else ": over", seq, p[6]))
    body = "|]" + stamp(now)
    pad = "".join(secrets.choice("ABCDEFGHIJKLMNOPQRSTUVWXYZ") for _ in range(-len(body) % 16))
    return frame('"*ACK"%s%s%s#%s[%s' % (seq, r, l, acct, aes(key, (pad + body).encode(), True).hex().upper()))


class Receiver(socketserver.ThreadingTCPServer):
    allow_reuse_address = daemon_threads = True

    def __init__(self, addr, db):
        self.db = db
        super().__init__(addr, Handler)


class Handler(socketserver.StreamRequestHandler):
    timeout = 60

    def handle(self):
        buf = b""
        try:
            while True:
                x = self.connection.recv(2048)
                if not x:
                    return
                buf += x
                if len(buf) > 8192:
                    return
                while b"\r" in buf:
                    one, buf = buf.split(b"\r", 1)
                    a = handle(self.server.db, one.lstrip(b"\n").decode("latin-1"))
                    if a:
                        self.connection.sendall(a)
        except OSError:
            pass


def new_account(db, site):
    acct = None
    while not acct or db.one("SELECT id FROM sites WHERE acct=?", acct):
        acct = "%04X" % secrets.randbelow(0xFFFF)
    key = os.urandom(16).hex()
    db.q("UPDATE sites SET acct=?, acct_key=? WHERE id=?", acct, key, site)
    return acct, key
