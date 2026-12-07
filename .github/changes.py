#!/usr/bin/env python3
"""
Release notes for one app, read by Store: every change the app has had, in plain English, each
labelled with the version it arrived in. Printed to stdout as:

    ## 2.28 · 9 Nov 2026
    - Shows what changed in each update.

    ## 2.10 · 8 Nov 2026
    - ...

Where the text comes from: <app>/CHANGES.txt, newest first. A block of lines separated by blank
lines is one update. A block starting with "@ 2.10 · 8 Nov 2026" is pinned to that version.
A block without that line gets the version it first shipped in: this script finds it in the
app's previous release notes, and a block it can't find there is new, so it gets this version.
If nothing is new (the app was rebuilt and came out different, e.g. after a build tool update),
this version gets one "minor" line that is dropped again at the next release.

Usage: changes.py <app folder> <version>      (uses gh and GITHUB_REPOSITORY)
"""
import datetime, json, os, re, subprocess, sys
from zoneinfo import ZoneInfo

app, version = sys.argv[1], sys.argv[2]
today = datetime.datetime.now(ZoneInfo("Australia/Melbourne"))
stamp = f"{today.day} {today:%b %Y}"
MINOR = "Rebuilt with updated build settings. Nothing you'd notice."


def vkey(v):
    return tuple(int(x) for x in re.findall(r"\d+", v))


def previous_notes():
    """Body of this app's newest release before this one ("" if none)."""
    try:
        out = subprocess.run(
            ["gh", "api", "--paginate", f"repos/{os.environ['GITHUB_REPOSITORY']}/releases?per_page=100",
             "--jq", ".[] | [.tag_name, (.body // \"\")] | @json"],
            capture_output=True, text=True, check=True).stdout
    except Exception as e:
        print("previous notes unavailable:", e, file=sys.stderr)
        return ""
    best = None
    for line in out.splitlines():
        tag, body = json.loads(line)
        m = re.match(rf"^{re.escape(app)}-v(\d[\d.]*)$", tag)
        if m and m.group(1) != version and (best is None or vkey(m.group(1)) > best[0]):
            best = (vkey(m.group(1)), body)
    return best[1] if best else ""


def sections(text):
    """Release notes -> [[header, [lines]]]."""
    out = []
    for raw in text.splitlines():
        line = raw.strip()
        if line.startswith("## "):
            out.append([line[3:].strip(), []])
        elif out and re.match(r"^[-*•] ", line):
            out[-1][1].append(line[2:].strip())
    return out


def blocks(path):
    """CHANGES.txt -> [[pinned header or None, [lines]]]."""
    out, cur = [], None
    for raw in open(path, encoding="utf-8"):
        line = raw.strip()
        if line.startswith("#"):
            continue
        if not line:
            cur = None
            continue
        if cur is None:
            cur = [None, []]
            out.append(cur)
            if line.startswith("@"):
                cur[0] = line[1:].strip()
                continue
        cur[1].append(re.sub(r"^[-*•]\s+", "", line))
    return [b for b in out if b[1]]


path = os.path.join(app, "CHANGES.txt")
if not os.path.exists(path):
    subject = subprocess.run(["git", "log", "-1", "--pretty=%s"], capture_output=True, text=True).stdout.strip()
    print(f"## {version} · {stamp}\n- {subject}")
    sys.exit(0)

known = {}
for header, lines in sections(previous_notes()):
    if not header.endswith("minor"):
        for line in lines:
            known.setdefault(line, header)

new, older = [], []
for header, lines in blocks(path):
    header = header or known.get(lines[0])
    if header is None:
        new += lines
    elif older and older[-1][0] == header:
        older[-1][1] += lines
    else:
        older.append([header, lines])

top = [f"{version} · {stamp}", new] if new else [f"{version} · {stamp} · minor", [MINOR]]
print("\n\n".join(f"## {h}\n" + "\n".join("- " + line for line in lines) for h, lines in [top] + older))
