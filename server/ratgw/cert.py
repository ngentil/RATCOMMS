"""The certificate. With no web address the server makes its own once, and the gateway is told its fingerprint."""
import hashlib, os, socket, ssl, subprocess, tempfile


def openssl(*a, data=None):
    r = subprocess.run(["openssl", *a], input=data, capture_output=True)
    if r.returncode:
        raise RuntimeError("openssl: " + r.stderr.decode(errors="replace")[:300])
    return r.stdout


def my_ips():
    out = []
    for target in ("192.0.2.1", "8.8.8.8"):   # nothing is sent: it only asks which address would be used
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.connect((target, 9))
                if s.getsockname()[0] not in out:
                    out.append(s.getsockname()[0])
        except OSError:
            pass
    return out or ["127.0.0.1"]


def own(db):
    """Our own certificate and key (PEM), kept in the data file so they never change."""
    c, k = db.meta("cert"), db.meta("cert_key")
    if not c:
        with tempfile.TemporaryDirectory() as d:
            kp, cp = os.path.join(d, "k"), os.path.join(d, "c")
            openssl("req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "7300", "-subj", "/CN=RatGW server",
                    "-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1", "-keyout", kp, "-out", cp)
            c, k = open(cp).read(), open(kp).read()
        db.meta("cert", c)
        db.meta("cert_key", k)
    return c, k


def fingerprint(pem):
    d = hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem[pem.index("-----BEGIN CERT"):])).hexdigest().upper()
    return ":".join(d[i:i + 2] for i in range(0, 64, 2))


def context(cert_pem=None, key_pem=None, cert_file=None, key_file=None):
    x = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    x.minimum_version = ssl.TLSVersion.TLSv1_2
    if cert_file:
        x.load_cert_chain(cert_file, key_file)
        return x
    with tempfile.TemporaryDirectory() as d:   # only for the moment it takes to load
        kp, cp = os.path.join(d, "k"), os.path.join(d, "c")
        for p, t in ((kp, key_pem), (cp, cert_pem)):
            with os.fdopen(os.open(p, os.O_CREAT | os.O_WRONLY, 0o600), "w") as f:
                f.write(t)
        x.load_cert_chain(cp, kp)
    return x
