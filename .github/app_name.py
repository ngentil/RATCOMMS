"""Prints an app folder's display name (its android:label), for naming the APK and release."""
import glob
import re
import sys

d = sys.argv[1]
m = open(f'{d}/src/main/AndroidManifest.xml').read()
a = re.search(r'<application[^>]*?android:label="([^"]+)"', m, re.S)
n = a.group(1) if a else ''
if n.startswith('@string/'):
    key, n = n[8:], ''
    for f in glob.glob(f'{d}/src/main/res/values/*.xml'):
        s = re.search(r'<string name="%s"[^>]*>([^<]*)</string>' % re.escape(key), open(f).read())
        if s:
            n = s.group(1)
            break
print(n.strip() or d)
