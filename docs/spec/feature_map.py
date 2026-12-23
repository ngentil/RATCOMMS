#!/usr/bin/env python3
"""Builds the feature map PDF from features.json, in the same style as the specs.
Usage: python3 docs/spec/feature_map.py docs/spec/features.json docs/Feature-Map.pdf
Page 1: progress, a block per group, what to test next. Then one line per feature."""
import datetime, json, sys
sys.dont_write_bytecode = True
from reportlab.lib.pagesizes import A4
from reportlab.lib import colors
from reportlab.lib.units import mm
from reportlab.lib.styles import ParagraphStyle
from reportlab.platypus import (BaseDocTemplate, PageTemplate, Frame, Paragraph, Spacer, Table, TableStyle,
                                PageBreak, KeepTogether)
from reportlab.graphics.shapes import Drawing, Rect, Circle, String

SRC, OUT = sys.argv[1], sys.argv[2]
D = json.load(open(SRC))
DATE = datetime.date.today().strftime("%-d %B %Y")

INK = colors.HexColor("#1d2330")
MUTED = colors.HexColor("#5b6475")
LINE = colors.HexColor("#d9dde5")
ACCENT = colors.HexColor("#c2410c")
SOFT = colors.HexColor("#f4f5f8")
W = 174 * mm

# status: (word, colour, filled)
ST = {
    "tested": ("Tested", "#15803d", True),
    "changed": ("Changed since tested", "#b45309", True),
    "built": ("Built, not tested", "#b45309", True),
    "failed": ("Didn't work", "#b91c1c", True),
    "planned": ("Planned", "#5b6475", True),
    "idea": ("Idea", "#5b6475", False),
}
ORDER = ["tested", "changed", "built", "failed", "planned", "idea"]

base = dict(fontName="Helvetica", fontSize=9.6, leading=13.6, textColor=INK)
S = {
    "body": ParagraphStyle("body", **base, spaceAfter=5),
    "small": ParagraphStyle("small", **{**base, "fontSize": 8.4, "leading": 11.4, "textColor": MUTED}),
    "cell": ParagraphStyle("cell", **{**base, "fontSize": 8.4, "leading": 11}),
    "cellb": ParagraphStyle("cellb", **{**base, "fontName": "Helvetica-Bold", "fontSize": 8.4, "leading": 11}),
    "head": ParagraphStyle("head", **{**base, "fontName": "Helvetica-Bold", "fontSize": 8.2, "leading": 11, "textColor": colors.white}),
    "h1": ParagraphStyle("h1", **{**base, "fontName": "Helvetica-Bold", "fontSize": 17, "leading": 21, "spaceBefore": 4, "spaceAfter": 8}),
    "h2": ParagraphStyle("h2", **{**base, "fontName": "Helvetica-Bold", "fontSize": 11.5, "leading": 15, "spaceBefore": 9, "spaceAfter": 4}),
    "big": ParagraphStyle("big", **{**base, "fontName": "Helvetica-Bold", "fontSize": 22, "leading": 26}),
}


def esc(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def P(x, st="body"):
    return Paragraph(x, S[st])


def shown(f):
    s = f.get("status", "built")
    if s in ("tested", "failed") and f.get("tested_at") and f.get("tested_at") != f.get("changed"):
        return "changed"
    return s


def testable(f):
    return f.get("status") not in ("planned", "idea")


def dot(s, size=3.0 * mm):
    d = Drawing(size + 1, size + 1)
    word, col, fill = ST[s]
    c = colors.HexColor(col)
    d.add(Circle(size / 2 + 0.5, size / 2 + 0.5, size / 2, fillColor=c if fill else colors.white, strokeColor=c, strokeWidth=1.1))
    return d


def label(s):
    word, col, _ = ST[s]
    return f'<font color="{col}"><b>{word}</b></font>'


F = D["features"]
GROUPS = D["groups"]
counts = {s: 0 for s in ORDER}
for f in F:
    counts[shown(f)] += 1
done = sum(1 for f in F if testable(f) and shown(f) == "tested")
total = sum(1 for f in F if testable(f))


def bar(width, height, parts):
    """A bar split into coloured parts: [(count, status)]."""
    d = Drawing(width, height)
    n = sum(c for c, _ in parts) or 1
    x = 0
    d.add(Rect(0, 0, width, height, fillColor=SOFT, strokeColor=None))
    for c, s in parts:
        if not c:
            continue
        w = width * c / n
        word, col, fill = ST[s]
        cc = colors.HexColor(col)
        d.add(Rect(x, 0, w, height, fillColor=cc if fill else colors.white, strokeColor=cc if not fill else None,
                   strokeWidth=0.8))
        x += w
    return d


def next_up(n=6):
    rank = []
    for i, f in enumerate(F):
        s = shown(f)
        if s not in ("built", "changed"):
            continue
        rank.append(((0 if f.get("safety") else 2) + (0 if s == "changed" else 1), i, f))
    rank.sort(key=lambda x: (x[0], x[1]))
    return [f for _, _, f in rank[:n]]


# ---------------------------------------------------------------- page furniture

def first(c, d):
    w, h = A4
    c.saveState()
    c.setFillColor(INK)
    c.rect(0, h - 52 * mm, w, 52 * mm, fill=1, stroke=0)
    c.setFillColor(ACCENT)
    c.rect(18 * mm, h - 36 * mm, 24 * mm, 2 * mm, fill=1, stroke=0)
    c.setFillColor(colors.white)
    c.setFont("Helvetica-Bold", 30)
    c.drawString(18 * mm, h - 28 * mm, "Feature map")
    c.setFont("Helvetica", 10)
    c.setFillColor(colors.HexColor("#c9cfdb"))
    c.drawString(18 * mm, h - 44 * mm, f"Ratcomms and Ratwire   ·   app and firmware   ·   {DATE}")
    foot(c, d)
    c.restoreState()


def later(c, d):
    w, h = A4
    c.saveState()
    c.setStrokeColor(LINE)
    c.line(18 * mm, h - 14 * mm, w - 18 * mm, h - 14 * mm)
    c.setFont("Helvetica", 7.8)
    c.setFillColor(MUTED)
    c.drawString(18 * mm, h - 11.5 * mm, "Ratcomms  ·  Feature map")
    c.drawRightString(w - 18 * mm, h - 11.5 * mm, DATE)
    foot(c, d)
    c.restoreState()


def foot(c, d):
    w, h = A4
    c.setFont("Helvetica", 7.8)
    c.setFillColor(MUTED)
    c.drawString(18 * mm, 10 * mm, "Licensed under the GNU AGPL, version 3 or later. No warranty.")
    c.drawRightString(w - 18 * mm, 10 * mm, f"Page {d.page}")


doc = BaseDocTemplate(OUT, pagesize=A4, title="Ratcomms feature map", author="Ratcomms",
                      leftMargin=18 * mm, rightMargin=18 * mm, topMargin=20 * mm, bottomMargin=18 * mm)
fr1 = Frame(18 * mm, 18 * mm, W, A4[1] - 76 * mm, id="f")
fr = Frame(18 * mm, 18 * mm, W, A4[1] - 38 * mm, id="n")
doc.addPageTemplates([PageTemplate("first", [fr1], onPage=first), PageTemplate("normal", [fr], onPage=later)])
from reportlab.platypus import NextPageTemplate

st = [NextPageTemplate("normal")]

# ---------------------------------------------------------------- page 1: progress
st += [P(f"{done} of {total} tested", "big"), Spacer(1, 4)]
st += [bar(W, 6 * mm, [(counts[s], s) for s in ORDER if s not in ("planned", "idea")]), Spacer(1, 5)]
legend = []
for s in ORDER:
    if counts[s] or s in ("tested", "built", "failed"):
        legend.append([dot(s), P(f"{label(s)}  {counts[s]}", "cell")])
lt = Table([sum(legend, [])], colWidths=[5 * mm, W / len(legend) - 5 * mm] * len(legend))
lt.setStyle(TableStyle([("VALIGN", (0, 0), (-1, -1), "MIDDLE"), ("LEFTPADDING", (0, 0), (-1, -1), 0),
                        ("RIGHTPADDING", (0, 0), (-1, -1), 2), ("TOPPADDING", (0, 0), (-1, -1), 0), ("BOTTOMPADDING", (0, 0), (-1, -1), 0)]))
st += [lt, Spacer(1, 3)]
st += [P(f"{len(F)} features in all. Planned features and ideas aren't counted in the {total} to test. "
         "Only the owner marks a feature Tested.", "small"), Spacer(1, 6)]

# a coloured block per group, three across
cells, row = [], []
bw = (W - 8 * mm) / 3
for g in GROUPS:
    fs = [f for f in F if f["group"] == g]
    c = {s: sum(1 for f in fs if shown(f) == s) for s in ORDER}
    t = sum(1 for f in fs if testable(f))
    dn = c["tested"]
    inner = [P(f"<b>{esc(g)}</b>", "cell"), Spacer(1, 2), bar(bw - 8 * mm, 3.2 * mm, [(c[s], s) for s in ORDER]), Spacer(1, 2),
             P(f"{dn} of {t} tested" + (f"  ·  {c['planned'] + c['idea']} planned or ideas" if c['planned'] + c['idea'] else ""), "small")]
    row.append(inner)
    if len(row) == 3:
        cells.append(row)
        row = []
if row:
    cells.append(row + [""] * (3 - len(row)))
gt = Table(cells, colWidths=[bw + 8 * mm / 3] * 3)
gt.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, -1), SOFT), ("LINEAFTER", (0, 0), (1, -1), 4, colors.white),
                        ("LINEBELOW", (0, 0), (-1, -2), 4, colors.white), ("VALIGN", (0, 0), (-1, -1), "TOP"),
                        ("LEFTPADDING", (0, 0), (-1, -1), 7), ("RIGHTPADDING", (0, 0), (-1, -1), 7),
                        ("TOPPADDING", (0, 0), (-1, -1), 6), ("BOTTOMPADDING", (0, 0), (-1, -1), 6)]))
st += [gt, Spacer(1, 6)]

st += [P("Test next", "h2"), P("Safety features first. Ones that changed since they were tested come before ones never tested.", "small")]
nx = []
for i, f in enumerate(next_up(), 1):
    steps = " ".join(f"{k}. {esc(x)}" for k, x in enumerate(f["test"], 1))
    nx.append([P(f"<b>{i}</b>", "cell"), P(f"<b>{esc(f['name'])}</b>" + ("  <font color='#b91c1c'>safety</font>" if f.get("safety") else "")
                                             + f"<br/><font color='#5b6475'>{esc(f['where'])}</font>", "cell"), P(steps, "cell")])
if nx:
    t = Table(nx, colWidths=[6 * mm, 58 * mm, W - 64 * mm])
    t.setStyle(TableStyle([("VALIGN", (0, 0), (-1, -1), "TOP"), ("LINEBELOW", (0, 0), (-1, -1), 0.4, LINE),
                           ("LEFTPADDING", (0, 0), (-1, -1), 4), ("RIGHTPADDING", (0, 0), (-1, -1), 4),
                           ("TOPPADDING", (0, 0), (-1, -1), 3), ("BOTTOMPADDING", (0, 0), (-1, -1), 3)]))
    st += [t]
else:
    st += [P("Nothing left to test.")]
st += [PageBreak()]

# ---------------------------------------------------------------- one line per feature
st += [P("Every feature", "h1"),
       P("One line each: the status in words and colour, what it does, where to find it, who it's for, and the app version it last "
         "changed in. A ! marks a safety feature. RW = Ratwire, RC = Ratcomms.", "small")]
for g in GROUPS:
    fs = [f for f in F if f["group"] == g]
    rows = [[P("", "head"), P("Status", "head"), P("Feature", "head"), P("Where", "head"), P("For", "head"), P("Changed", "head")]]
    for f in fs:
        s = shown(f)
        prod = {"both": "RC, RW", "ratcomms": "RC", "ratwire": "RW"}[f.get("product", "both")]
        side = {"both": "", "tx": " · TX", "rx": " · RX"}[f.get("side", "both")]
        nm = f"<b>{esc(f['name'])}</b>" + ("  <font color='#b91c1c'><b>!</b></font>" if f.get("safety") else "")
        rows.append([dot(s), P(label(s), "cell"), P(nm + f"<br/>{esc(f['what'])}", "cell"),
                     P(esc(f["where"]), "cell"), P(prod + side, "cell"), P(esc(f.get("changed") or "-"), "cell")])
    t = Table(rows, colWidths=[6 * mm, 24 * mm, 76 * mm, 36 * mm, 16 * mm, 16 * mm], repeatRows=1)
    t.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, 0), INK), ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, SOFT]),
                           ("LINEBELOW", (0, 0), (-1, -1), 0.4, LINE), ("VALIGN", (0, 0), (-1, -1), "TOP"),
                           ("LEFTPADDING", (0, 0), (-1, -1), 3.5), ("RIGHTPADDING", (0, 0), (-1, -1), 3.5),
                           ("TOPPADDING", (0, 0), (-1, -1), 3), ("BOTTOMPADDING", (0, 0), (-1, -1), 3)]))
    st += [KeepTogether([P(esc(g), "h2"), Spacer(1, 1)]), t]

# ---------------------------------------------------------------- security, spelled out
SEC = D.get("security")
if SEC:
    YES = {"Yes": "#15803d", "Optional": "#b45309", "Planned": "#2f5fb3", "No": "#5b6475"}

    def yn(v):
        return P(f"<font color='{YES.get(v, '#5b6475')}'><b>{esc(v)}</b></font>", "cell")

    st += [PageBreak(), P("Security, spelled out", "h1"), P(esc(SEC.get("intro", "")), "body")]
    for n in SEC.get("notes", []):
        st += [P("<b>" + esc(n) + "</b>", "body")]
    st += [Spacer(1, 3)]
    rows = [[P("Feature", "head"), P("Ratwire", "head"), P("Ratcomms Low-threat", "head"), P("Ratcomms Adversarial", "head")]]
    for x in SEC["items"]:
        rows.append([P(f"<b>{esc(x['name'])}</b>", "cell"), yn(x["ratwire"]), yn(x["low"]), yn(x["adv"])])
    t = Table(rows, colWidths=[74 * mm, 30 * mm, 35 * mm, 35 * mm], repeatRows=1)
    t.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, 0), INK), ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, SOFT]),
                           ("LINEBELOW", (0, 0), (-1, -1), 0.4, LINE), ("VALIGN", (0, 0), (-1, -1), "TOP"),
                           ("LEFTPADDING", (0, 0), (-1, -1), 3.5), ("RIGHTPADDING", (0, 0), (-1, -1), 3.5),
                           ("TOPPADDING", (0, 0), (-1, -1), 3), ("BOTTOMPADDING", (0, 0), (-1, -1), 3)]))
    st += [t, Spacer(1, 3),
           P("Yes: always there.  Optional: there, but you choose to turn it on.  Planned: agreed, not built yet.  No: not offered.", "small")]
    st += [P("What each one stops, and what it doesn't", "h2")]
    rows = [[P("Feature", "head"), P("Stops", "head"), P("Doesn't stop", "head"), P("To start with / where", "head")]]
    for x in SEC["items"]:
        rows.append([P(f"<b>{esc(x['name'])}</b>", "cell"), P(esc(x["stops"]), "cell"), P(esc(x["not_stops"]), "cell"),
                     P(f"<b>{esc(x['default'])}</b><br/>{esc(x['where'])}", "cell")])
    t = Table(rows, colWidths=[30 * mm, 50 * mm, 50 * mm, 44 * mm], repeatRows=1)
    t.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, 0), INK), ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, SOFT]),
                           ("LINEBELOW", (0, 0), (-1, -1), 0.4, LINE), ("VALIGN", (0, 0), (-1, -1), "TOP"),
                           ("LEFTPADDING", (0, 0), (-1, -1), 3.5), ("RIGHTPADDING", (0, 0), (-1, -1), 3.5),
                           ("TOPPADDING", (0, 0), (-1, -1), 3), ("BOTTOMPADDING", (0, 0), (-1, -1), 3)]))
    st += [t]

doc.build(st)
print("wrote", OUT)
