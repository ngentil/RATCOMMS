"""Shared front matter for every spec: contents, summary, roadmap, decisions needed, and one set of statuses.
The same file is used in both repos; each spec's words are in its roadmap JSON file."""
import json, re
from reportlab.lib import colors
from reportlab.lib.units import mm
from reportlab.lib.styles import ParagraphStyle
from reportlab.platypus import BaseDocTemplate, Paragraph, Spacer, Table, TableStyle, PageBreak, KeepTogether
from reportlab.platypus.tableofcontents import TableOfContents
from reportlab.graphics.shapes import Drawing, Polygon, String

STATUS = {  # one word per state, used everywhere
    "BUILT": ("#15803d", "In the current app and firmware. The summary says how far each area has been tested."),
    "PARTLY": ("#b45309", "Partly built. What's missing is noted where it applies."),
    "IN PROGRESS": ("#0e7490", "Being worked on now."),
    "PLANNED": ("#1d4ed8", "Decided, not built yet."),
    "PROPOSED": ("#7e22ce", "Still being worked out. Open to change before anything is built."),
    "FUTURE": ("#5b6475", "A long-term idea. No commitment yet."),
}
TAGS = {k: colors.HexColor(v[0]) for k, v in STATUS.items()}

STAGES = [("built", "BUILT", "In place today", "#15803d"), ("now", "NOW", "Short term", "#c2410c"),
          ("next", "NEXT", "Medium term", "#1d4ed8"), ("later", "LATER", "Long term", "#5b6475")]


class Doc(BaseDocTemplate):
    """Fills in the contents page and the PDF's own bookmarks from the h1 headings."""
    def afterFlowable(self, f):
        if isinstance(f, Paragraph) and f.style.name == "h1":
            text = re.sub(r"\s+(%s)$" % "|".join(STATUS), "", f.getPlainText().strip())
            key = re.sub(r"\W+", "-", text.lower())
            self.canv.bookmarkPage(key)
            self.canv.addOutlineEntry(text, key, 0, 0)
            self.notify("TOCEntry", (0, text, self.page, key))


def together(parts):
    """Keeps a heading with its table. Unwraps the ones already kept together, because nesting them leaves blank pages."""
    flat = []
    for x in parts:
        flat += list(x._content) if isinstance(x, KeepTogether) else [x]
    return KeepTogether(flat)


def status(s):
    """Turns a free-text decision outcome into one of the statuses, keeping any useful detail."""
    low, note = s.lower(), ""
    m = re.match(r"built \((.*)\)(.*)", s, re.I)
    if m:
        note = (m.group(1).replace("fw ", "firmware ") + m.group(2)).strip()
        return "[BUILT]" + (f"<br/>{note}" if note else "")
    for start, tag in (("built", "BUILT"), ("spec only", "PLANNED"), ("next build", "PLANNED"), ("planned", "PLANNED"), ("partly", "PARTLY"), ("pairing, status", "PARTLY"), ("on the draft", "PLANNED"),
                      
                       ("undecided", "PROPOSED"), ("to decide", "PROPOSED"), ("proposed", "PROPOSED"), ("needs more thought", "PROPOSED"),
                       ("long shot", "FUTURE"), ("future", "FUTURE")):
        if low.startswith(start):
            rest = s[len(start):].strip(" ,:")
            if start in ("pairing, status", "on the draft"):
                rest = s
            if start in ("undecided", "to decide", "needs more thought"):
                rest = "To decide" if start != "needs more thought" else "Detail to settle"
            return f"[{tag}]" + (f"<br/>{rest}" if rest else "")
    return s


def _chevrons(width):
    d, n, h, tip = Drawing(width, 13 * mm), len(STAGES), 13 * mm, 3.2 * mm
    w = width / n
    for i, (_, name, sub, col) in enumerate(STAGES):
        x0, x1 = i * w, (i + 1) * w - 1.2 * mm
        pts = [x0, 0, x1 - tip, 0, x1, h / 2, x1 - tip, h, x0, h] + ([x0 + tip, h / 2] if i else [])
        d.add(Polygon(pts, fillColor=colors.HexColor(col), strokeColor=None))
        tx = x0 + (tip if i else 0) + 2.4 * mm
        d.add(String(tx, h / 2 + 0.6 * mm, name, fontName="Helvetica-Bold", fontSize=11, fillColor=colors.white))
        d.add(String(tx, h / 2 - 3.6 * mm, sub, fontName="Helvetica", fontSize=7.6, fillColor=colors.white))
    return d


def front(path, g):
    """g = the spec's own helpers. Returns the flowables that go between the cover and section 1."""
    R, P, h1, h2, table, box, S, t = json.load(open(path)), g["P"], g["h1"], g["h2"], g["table"], g["box"], g["S"], g["t"]
    W, st = 174 * mm, []
    toc = TableOfContents()
    toc.levelStyles = [ParagraphStyle("toc", parent=S["body"], fontSize=10.5, leading=19, spaceAfter=0)]
    toc.dotsMinLevel = 0
    st += [Paragraph("Contents", S["h1x"]), toc, PageBreak()]

    st += [h1("Summary")] + box(R["summary"])
    st += [h2("Where it stands")]
    st += table(["Area", "Status", "How far it's been proven"], R["state"], [0.26, 0.14, 0.60])
    if R.get("state_note"):
        st += [P(R["state_note"], "small")]
    st += [h2("What each status means")]
    st += table(["Status", "Meaning"], [[f"[{k}]", v[1]] for k, v in STATUS.items()], [0.18, 0.82], bold_first=False)
    st += [PageBreak()]

    st += [h1("Roadmap"), P(R["direction"]), Spacer(1, 3), _chevrons(W), Spacer(1, 4)]
    cell = ParagraphStyle("rm", parent=S["cell"], fontSize=8.5, leading=11, leftIndent=7, bulletIndent=0, spaceAfter=4.5)
    cols = []
    for key, *_ in STAGES:
        items = R["built"] if key == "built" else [i.get("short") or i["name"] for i in R[key]]
        cols.append([Paragraph(t(i), cell, bulletText="•") for i in items])
    grid = Table([cols], colWidths=[W / 4] * 4)
    grid.setStyle(TableStyle([("VALIGN", (0, 0), (-1, -1), "TOP"), ("BACKGROUND", (0, 0), (-1, -1), g["SOFT"]),
                              ("LINEAFTER", (0, 0), (2, 0), 3, colors.white), ("LEFTPADDING", (0, 0), (-1, -1), 6),
                              ("RIGHTPADDING", (0, 0), (-1, -1), 6), ("TOPPADDING", (0, 0), (-1, -1), 7), ("BOTTOMPADDING", (0, 0), (-1, -1), 5)]))
    st += [grid, Spacer(1, 8)]
    st += [P("The stages show order, not dates. Work moves from right to left as it's decided, designed and proven.", "small")]
    if R.get("needs"):
        st += [h2("What moves work from one stage to the next")]
        st += table(["From", "What has to happen"], R["needs"], [0.22, 0.78])
    st += [PageBreak()]

    st += [h1("Roadmap in detail")]
    for key, name, sub, col in STAGES[1:]:
        part = [h2(f"<font color='{col}'>{name.title()}</font>: {sub.lower()}"), P(R[key + "_intro"])]
        part += table(["Item", "Status", "What it delivers", "Depends on"],
                    [[i["name"], f"[{i['status']}]", i["what"], i.get("needs", "Nothing")] for i in R[key]], [0.21, 0.13, 0.42, 0.24])
        st += [together(part)] if key == "later" else part
    st += [PageBreak()]

    st += [h1("Decisions and risks")]
    st += [h2("Decisions still to make"), *table(["Decision", "Why it matters", "Needed before"], R["decisions"], [0.34, 0.42, 0.24])]
    st += [h2("Main risks"), *table(["Risk", "What's being done about it"], R["risks"], [0.36, 0.64])]
    st += [PageBreak()]
    return st
