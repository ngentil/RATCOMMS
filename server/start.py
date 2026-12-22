#!/usr/bin/env python3
"""Starts the RatGW server. One command, nothing to install but Python 3.9 or newer and openssl (every Linux has both):

    python3 server/start.py

The first start makes your password and shows it once. Everything is kept in one file, server/data/ratgw.db."""
import argparse, os, secrets, sys, threading, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ratgw import cert, dc09, web
from ratgw.db import Db


def main():
    p = argparse.ArgumentParser(description="The RatGW server")
    here = os.path.dirname(os.path.abspath(__file__))
    e = os.environ.get
    p.add_argument("--data", default=e("RATGW_DATA", os.path.join(here, "data", "ratgw.db")), help="the one data file")
    p.add_argument("--port", type=int, default=int(e("RATGW_PORT", "8443")))
    p.add_argument("--alarm-port", type=int, default=int(e("RATGW_ALARM_PORT", "8444")), help="for SIA DC-09 alarm messages, 0 = off")
    p.add_argument("--bind", default=e("RATGW_BIND", "0.0.0.0"))
    p.add_argument("--web-address", default=e("RATGW_WEB_ADDRESS", ""), help="on a rented server: its name, like logs.example.com")
    p.add_argument("--cert", default=e("RATGW_CERT"), help="...and its certificate (Let's Encrypt's fullchain.pem)")
    p.add_argument("--key", default=e("RATGW_KEY"), help="...and that certificate's key (privkey.pem)")
    p.add_argument("--new-password", action="store_true", help="forgot it? This makes a new one")
    a = p.parse_args()
    if bool(a.cert) != bool(a.key) or (a.web_address and not a.cert):
        p.error("a web address needs its certificate too: --cert and --key")
    os.makedirs(os.path.dirname(os.path.abspath(a.data)), mode=0o700, exist_ok=True)
    db = Db(a.data)
    first = not db.one("SELECT name FROM users WHERE site IS NULL")
    if first or a.new_password:
        pw = "-".join(secrets.token_hex(2) for _ in range(4))
        db.add_user("owner", pw)
        print("\n  Your login\n    Name:      owner\n    Password:  %s\n  Write it down: it isn't shown again.\n" % pw)
    fp = None
    if a.cert:
        tls = cert.context(cert_file=a.cert, key_file=a.key)
    else:
        c, k = cert.own(db)
        tls, fp = cert.context(c, k), cert.fingerprint(c)
    port = "" if a.port == 443 else ":%d" % a.port
    urls = ["https://" + a.web_address + port] if a.web_address else ["https://%s%s" % (i, port) for i in cert.my_ips()]
    s = web.Server((a.bind, a.port), db, tls, fp=fp, where=urls[0])
    for name in ("mcp", "control"):          # asking and controlling by AI, when they're here
        try:
            mod = __import__("ratgw." + name, fromlist=["x"])
        except ImportError:
            continue
        setattr(s, name, mod.make(s))
    if a.alarm_port:
        threading.Thread(target=dc09.Receiver((a.bind, a.alarm_port), db).serve_forever, daemon=True).start()

    def chores():
        n = 0
        stamp = os.path.getmtime(a.cert) if a.cert else 0
        while True:
            if n % 60 == 0:
                db.prune()
            n += 1
            time.sleep(60)
            if a.cert and os.path.getmtime(a.cert) != stamp:   # a renewed certificate, without a restart
                stamp = os.path.getmtime(a.cert)
                try:
                    tls.load_cert_chain(a.cert, a.key)
                except OSError:
                    pass
    threading.Thread(target=chores, daemon=True).start()
    print("  Open this in a browser:  " + "\n                           ".join(urls))
    if fp:
        print("\n  The browser warns you the first time, because this server made its own certificate. That's expected.\n  Its fingerprint, which the app shows too:\n    " + fp)
    print("\n  Ctrl+C stops it.\n", flush=True)
    try:
        s.serve_forever()
    except KeyboardInterrupt:
        print("\n  Stopped.")


if __name__ == "__main__":
    main()
