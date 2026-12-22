# Makes firmware/src/roots.h: the certificate authorities a gateway trusts for GitHub and for a server with a normal web certificate
# (Let's Encrypt and the other big ones). From the "certifi" package (Mozilla's list). Run: pip install certifi && python3 firmware/roots.py
import certifi, re, ssl, subprocess
WANT = ["ISRG Root X1", "ISRG Root X2", "USERTrust ECC Certification Authority", "USERTrust RSA Certification Authority",
        "Sectigo Public Server Authentication Root E46", "Sectigo Public Server Authentication Root R46", 
       
        "DigiCert Global Root G2", "DigiCert Global Root G3", "DigiCert TLS ECC P384 Root G5", "DigiCert TLS RSA4096 Root G5",
        "GTS Root R1", "GTS Root R4", "GlobalSign", "Amazon Root CA 1", "Amazon Root CA 3", "SSL.com TLS ECC Root CA 2022", "SSL.com TLS RSA Root CA 2022"]
out, seen, total = [], [], 0
for pem in re.findall(r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", open(certifi.where()).read(), re.S):
    s = subprocess.run(["openssl", "x509", "-noout", "-subject", "-nameopt", "multiline"], input=pem, capture_output=True, text=True).stdout
    m = re.search(r"commonName\s*=\s*(.*)", s)
    if not m or m[1].strip() not in WANT: continue
    d = ssl.PEM_cert_to_DER_cert(pem)
    seen.append(m[1].strip()); total += len(d)
    out.append("// %s\nstatic const uint8_t ROOT_%d[] = {%s};" % (m[1].strip(), len(out), ",".join(map(str, d))))
missing = [w for w in WANT if w not in seen]
assert not missing, missing
open(__file__.replace("roots.py", "src/roots.h"), "w").write(
    "// Made by firmware/roots.py: don't edit. Certificate authorities a gateway trusts (only in builds with a network port).\n#pragma once\n#include <stddef.h>\n#include <stdint.h>\n"
    + "\n".join(out) + "\nstatic const struct { const uint8_t* d; size_t n; } ROOTS[] = {" + ", ".join("{ROOT_%d, sizeof ROOT_%d}" % (i, i) for i in range(len(out))) + "};\n")
print(len(out), "roots,", total, "bytes")
