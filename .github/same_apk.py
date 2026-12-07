#!/usr/bin/env python3
"""
Exit 0 if two APKs hold the same app, ignoring what changes on every build anyway:
the version number, the signature and build metadata (META-INF), and Vault's decoy text,
which is picked at random at build time. Exit 1 if anything else differs or can't be checked.

Used to skip releasing apps that were rebuilt only because shared build files changed.
Usage: same_apk.py old.apk new.apk
"""
import glob, os, re, subprocess, sys, tempfile, zipfile

IGNORE = re.compile(r"^(META-INF/|assets/decoytext/)")


def entries(path):
    with zipfile.ZipFile(path) as z:
        return {i.filename: (i.CRC, i.file_size) for i in z.infolist()
                if not i.is_dir() and not IGNORE.match(i.filename)}


def aapt2():
    roots = [os.environ.get("ANDROID_HOME", ""), os.environ.get("ANDROID_SDK_ROOT", "")]
    found = [p for r in roots if r for p in glob.glob(os.path.join(r, "build-tools", "*", "aapt2"))]
    found += glob.glob(os.path.expanduser("~/.gradle/caches/**/aapt2"), recursive=True)
    return sorted(found)[-1] if found else None


def manifest(tool, apk):
    """The manifest as text, without versionCode/versionName."""
    out = subprocess.run([tool, "dump", "xmltree", "--file", "AndroidManifest.xml", apk],
                         capture_output=True, text=True, check=True).stdout
    return [l for l in out.splitlines() if not re.search(r"versionCode|versionName", l)]


def main(old, new):
    a, b = entries(old), entries(new)
    diff = sorted(k for k in a.keys() | b.keys() if k != "AndroidManifest.xml" and a.get(k) != b.get(k))
    if diff:
        print(f"  differs in {len(diff)} file(s), e.g. {diff[:5]}")
        return 1
    tool = aapt2()
    if not tool:
        print("  can't compare manifests (no aapt2), treating as changed")
        return 1
    if manifest(tool, old) != manifest(tool, new):
        print("  manifest differs")
        return 1
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1], sys.argv[2]))
    except Exception as e:
        print("  compare failed:", e)
        sys.exit(1)
