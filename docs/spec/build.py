#!/usr/bin/env python3
"""Builds the product spec PDF.  Usage: python3 build.py brand.json out.pdf
All product names come from brand.json, so the same text serves every brand."""
import json, os, sys
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import roadmap
from reportlab.lib.pagesizes import A4
from reportlab.lib import colors
from reportlab.lib.units import mm
from reportlab.lib.styles import ParagraphStyle
from reportlab.lib.enums import TA_LEFT
from reportlab.platypus import (CondPageBreak, BaseDocTemplate, PageTemplate, Frame, Paragraph, Spacer, Table,
                                TableStyle, PageBreak, KeepTogether, NextPageTemplate)

BR = json.load(open(sys.argv[1]))
OUT = sys.argv[2]
DATE = "18 December 2026"
FW = "0.31.0"


def t(s):
    for k, v in BR.items():
        if isinstance(v, str):
            s = s.replace("{" + k + "}", v)
    for k in TAGS:
        s = s.replace(f"[{k}]", tag(k))
    return s


INK = colors.HexColor("#1d2330")
MUTED = colors.HexColor("#5b6475")
LINE = colors.HexColor("#d9dde5")
ACCENT = colors.HexColor("#c2410c")
SOFT = colors.HexColor("#f4f5f8")
TAGS = roadmap.TAGS

base = dict(fontName="Helvetica", fontSize=9.6, leading=13.6, textColor=INK)
S = {
    "body": ParagraphStyle("body", **base, spaceAfter=5),
    "small": ParagraphStyle("small", **{**base, "fontSize": 8.4, "leading": 11.4, "textColor": MUTED}),
    "cell": ParagraphStyle("cell", **{**base, "fontSize": 8.6, "leading": 11.6}),
    "cellb": ParagraphStyle("cellb", **{**base, "fontName": "Helvetica-Bold", "fontSize": 8.6, "leading": 11.6}),
    "head": ParagraphStyle("head", **{**base, "fontName": "Helvetica-Bold", "fontSize": 8.4, "leading": 11,
                                      "textColor": colors.white}),
    "h1": ParagraphStyle("h1", **{**base, "fontName": "Helvetica-Bold", "fontSize": 17, "leading": 21,
                                  "spaceBefore": 4, "spaceAfter": 8}),
    "h1x": ParagraphStyle("h1x", **{**base, "fontName": "Helvetica-Bold", "fontSize": 17, "leading": 21, "spaceAfter": 8}),
    "h2": ParagraphStyle("h2", **{**base, "fontName": "Helvetica-Bold", "fontSize": 11.5, "leading": 15,
                                  "spaceBefore": 9, "spaceAfter": 4}),
    "bullet": ParagraphStyle("bullet", **base, leftIndent=11, bulletIndent=1, spaceAfter=2.5),
    "code": ParagraphStyle("code", **{**base, "fontName": "Courier", "fontSize": 8.2, "leading": 11}),
}


def P(x, st="body"):
    return Paragraph(t(x), S[st])


def tag(name):
    return f'<font color="{TAGS[name].hexval()}"><b>{name}</b></font>'


def h1(x, status=None):
    s = t(x) + (f'  <font size="9">{tag(status)}</font>' if status else "")
    return Paragraph(s, S["h1"])


def h2(x, status=None):
    s = t(x) + (f'  <font size="8.5">{tag(status)}</font>' if status else "")
    return Paragraph(s, S["h2"])


def bullets(items):
    return [Paragraph(t(i), S["bullet"], bulletText="•") for i in items]


def table(head, rows, widths, bold_first=True):
    W = 174 * mm
    cw = [W * w for w in widths]
    data = [[Paragraph(t(h), S["head"]) for h in head]]
    for r in rows:
        cells = []
        for i, c in enumerate(r):
            c = t(c)
            for k in TAGS:
                c = c.replace(f"[{k}]", tag(k))
            cells.append(Paragraph(c, S["cellb" if (i == 0 and bold_first) else "cell"]))
        data.append(cells)
    tb = Table(data, colWidths=cw, repeatRows=1)
    tb.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), INK),
        ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, SOFT]),
        ("LINEBELOW", (0, 0), (-1, -1), 0.4, LINE),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("LEFTPADDING", (0, 0), (-1, -1), 5), ("RIGHTPADDING", (0, 0), (-1, -1), 5),
        ("TOPPADDING", (0, 0), (-1, -1), 3.5), ("BOTTOMPADDING", (0, 0), (-1, -1), 3.5),
    ]))
    if len(rows) <= 5:
        return [KeepTogether([tb, Spacer(1, 7)])]
    return [tb, Spacer(1, 7)]


def box(x):
    tb = Table([[Paragraph(t(x), S["body"])]], colWidths=[174 * mm])
    tb.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, -1), SOFT),
                            ("LINEBEFORE", (0, 0), (0, -1), 2.5, ACCENT),
                            ("LEFTPADDING", (0, 0), (-1, -1), 9), ("RIGHTPADDING", (0, 0), (-1, -1), 9),
                            ("TOPPADDING", (0, 0), (-1, -1), 7), ("BOTTOMPADDING", (0, 0), (-1, -1), 4)]))
    return [tb, Spacer(1, 8)]


# ---------------------------------------------------------------- status light pictures
from reportlab.graphics.shapes import Drawing, Rect, Circle, Ellipse, String, Line

SPAN = 4000  # ms shown on each strip
G, B, A, R, Wh = "#22c55e", "#3b82f6", "#f59e0b", "#ef4444", "#f8fafc"
FAMILY = {  # colour -> (heading, what that colour always means)
    G: ("Green", "healthy"), B: ("Blue", "phone or Bluetooth"), A: ("Amber", "warning"),
    R: ("Red", "fault"), Wh: ("White", "traffic"), "SETUP": ("Setup only", "while you are setting up"),
}


def _hex(c, op=1):
    col = colors.HexColor(c)
    return colors.Color(col.red, col.green, col.blue, alpha=op)


def lamp(d, cx, cy, c, r=3.4 * mm):
    """An LED: soft glow, coloured body, glassy highlight."""
    for k, op in ((1.95, 0.07), (1.6, 0.12), (1.3, 0.2)):
        d.add(Circle(cx, cy, r * k, fillColor=_hex(c, op), strokeColor=None))
    d.add(Circle(cx, cy, r, fillColor=_hex(c), strokeColor=_hex("#475569" if c == Wh else "#0f172a", 0.6 if c == Wh else 0.35), strokeWidth=0.6))
    d.add(Circle(cx, cy, r * 0.62, fillColor=_hex("#ffffff", 0.18), strokeColor=None))
    d.add(Ellipse(cx - r * 0.32, cy + r * 0.38, r * 0.36, r * 0.22, fillColor=_hex("#ffffff", 0.75), strokeColor=None))


def led_strip(segs, lamp_col, width=80 * mm, height=15 * mm):
    d = Drawing(width, height)
    cy = height / 2 + 0.6 * mm
    lamp(d, 7.5 * mm, cy, lamp_col)
    x0, w, h = 16 * mm, width - 17 * mm, 4.6 * mm
    y = cy - h / 2
    d.add(Rect(x0, y, w, h, rx=h / 2, ry=h / 2, fillColor=_hex("#0f172a"), strokeColor=None))
    for sec in range(1, 4):  # faint second marks inside the track
        xs = x0 + w * sec / 4
        d.add(Line(xs, y + 0.8, xs, y + h - 0.8, strokeColor=_hex("#ffffff", 0.12), strokeWidth=0.5))
    for a, b_, c in segs:
        sx, sw = x0 + w * a / SPAN, max(w * (b_ - a) / SPAN, 1.2)
        sx, sw = max(sx, x0 + 0.6), min(sw, x0 + w - 0.6 - max(sx, x0 + 0.6))
        gr, ir = min(h / 2 + 0.8, sw / 2 + 0.8), min((h - 1.4) / 2, sw / 2)
        d.add(Rect(sx - 0.8, y - 0.8, sw + 1.6, h + 1.6, rx=gr, ry=gr, fillColor=_hex(c, 0.3), strokeColor=None))
        d.add(Rect(sx, y + 0.7, sw, h - 1.4, rx=ir, ry=ir, fillColor=_hex(c), strokeColor=None))
    for sec in (0, 2, 4):
        d.add(String(x0 + w * sec / 4, y - 2.9 * mm, f"{sec} s", fontName="Helvetica", fontSize=5.6,
                     fillColor=_hex("#94a3b8"), textAnchor="middle" if 0 < sec < 4 else ("start" if sec == 0 else "end")))
    return d


def repeat(period, ons, col, span=SPAN):
    out = []
    for k in range(0, span, period):
        for a, b_ in ons:
            if k + a < span:
                out.append((k + a, min(k + b_, span), col))
    return out


def led_table(rows):
    """rows: (family key, lamp colour, segs, name, meaning, what to do), grouped by family."""
    hd = ParagraphStyle("lh", **{**base, "fontName": "Helvetica-Bold", "fontSize": 8.4, "leading": 11, "textColor": colors.white})
    data = [[Paragraph("The light", hd), Paragraph("Pattern", hd), Paragraph("Means", hd), Paragraph("What to do", hd)]]
    style = [("BACKGROUND", (0, 0), (-1, 0), INK),
             ("VALIGN", (0, 0), (-1, -1), "MIDDLE"),
             ("LEFTPADDING", (0, 0), (-1, -1), 5), ("RIGHTPADDING", (0, 0), (-1, -1), 5),
             ("TOPPADDING", (0, 0), (-1, -1), 1), ("BOTTOMPADDING", (0, 0), (-1, -1), 1), ("LEFTPADDING", (0, 1), (0, -1), 2)]
    last = None
    for fam, lc, segs, name, mean, do in rows:
        if fam != last:
            title, sub = FAMILY[fam]
            dot = "#94a3b8" if fam in ("SETUP", Wh) else fam
            data.append([Paragraph(f'<font color="{dot}">●</font>  <b>{title}</b>  <font color="#5b6475">means {sub}</font>',
                                   S["cell"]), "", "", ""])
            r_ = len(data) - 1
            style += [("SPAN", (0, r_), (-1, r_)), ("BACKGROUND", (0, r_), (-1, r_), SOFT),
                      ("TOPPADDING", (0, r_), (-1, r_), 4), ("BOTTOMPADDING", (0, r_), (-1, r_), 3),
                      ("LINEABOVE", (0, r_), (-1, r_), 0.6, LINE)]
            last = fam
        data.append([led_strip(segs, lc), Paragraph(t(name), S["cellb"]), Paragraph(t(mean), S["cell"]),
                     Paragraph(t(do), S["cell"])])
        style += [("LINEBELOW", (0, len(data) - 1), (-1, len(data) - 1), 0.3, LINE)]
    W = 174 * mm
    tb = Table(data, colWidths=[84 * mm, 24 * mm, 32 * mm, W - 140 * mm], repeatRows=1)
    tb.setStyle(TableStyle(style))
    return [tb, Spacer(1, 7)]


HB = [(0, 120), (240, 360)]  # heartbeat: two quick flashes every 2 s
LED_ROWS = [
    (G, G, repeat(2000, HB, G), "Heartbeat", "All good, running normally.", "Nothing."),
    (B, B, repeat(2000, [(1000, 2000)], B), "Slow blink", "Not set up yet.", "Set it up in the app."),
    (B, B, repeat(2000, HB, B), "Heartbeat", "Running, Bluetooth open or a phone connected.", "Nothing; it goes back to green by itself."),
    (A, A, repeat(2000, HB, A), "Heartbeat", "Running with encryption off.", "Turn encryption on unless it's a bench test."),
    (R, R, [(0, SPAN, R)], "Solid", "Something on the board failed (e.g. the radio).", "Restart it. Still red: check wiring, reflash."),
    (R, R, repeat(300, [(0, 150)], R), "Fast blink", "A partner board has gone quiet.", "Check the other board's power and range."),
    (A, A, repeat(2000, [(0, 120), (240, 360), (480, 600)], A), "Three flashes", "A partner hasn't come back for the group's time (15 min unless changed), "
     "usually after a power cut. An {RX} that lost its {TX} shows fast red instead.", "Switch that board off and on, or plug it in by USB. Clears by itself."),
    (Wh, Wh, [(1300, 1450, Wh)] + repeat(2000, HB, G)[2:], "Quick flash", "A message just came through (over any colour).", "Nothing."),
    ("SETUP", R, [(i * 400, i * 400 + 400, [R, B, G][i % 3]) for i in range(10)], "Red, blue, green", "Pairing is open.", "Finish pairing in the app."),
]


# ---------------------------------------------------------------- page furniture

def cover(c, d):
    w, h = A4
    c.saveState()
    c.setFillColor(INK)
    c.rect(0, h - 120 * mm, w, 120 * mm, fill=1, stroke=0)
    c.setFillColor(ACCENT)
    c.rect(18 * mm, h - 84 * mm, 24 * mm, 2 * mm, fill=1, stroke=0)
    c.setFillColor(colors.white)
    c.setFont("Helvetica-Bold", 40)
    c.drawString(18 * mm, h - 62 * mm, BR["B"])
    c.setFont("Helvetica", 16)
    c.drawString(18 * mm, h - 76 * mm, "Product specification and roadmap")
    c.setFont("Helvetica", 10)
    c.setFillColor(colors.HexColor("#c9cfdb"))
    c.drawString(18 * mm, h - 100 * mm, f"{DATE}   ·   firmware {FW}   ·   app 3.x")
    c.restoreState()


def later(c, d):
    w, h = A4
    c.saveState()
    c.setStrokeColor(LINE)
    c.line(18 * mm, h - 14 * mm, w - 18 * mm, h - 14 * mm)
    c.setFont("Helvetica", 7.8)
    c.setFillColor(MUTED)
    c.drawString(18 * mm, h - 11.5 * mm, f"{BR['B']}  ·  Product specification and roadmap")
    c.drawRightString(w - 18 * mm, h - 11.5 * mm, DATE)
    c.drawString(18 * mm, 10 * mm, "Licensed under the GNU AGPL, version 3 or later. No warranty.")
    c.drawRightString(w - 18 * mm, 10 * mm, f"Page {d.page}")
    c.restoreState()


doc = roadmap.Doc(OUT, pagesize=A4, title=f"{BR['B']} product specification",
                      author=BR["B"], leftMargin=18 * mm, rightMargin=18 * mm,
                      topMargin=20 * mm, bottomMargin=18 * mm)
fr_cover = Frame(18 * mm, 18 * mm, 174 * mm, A4[1] - 140 * mm, id="c")
fr = Frame(18 * mm, 18 * mm, 174 * mm, A4[1] - 38 * mm, id="n")
doc.addPageTemplates([PageTemplate("cover", [fr_cover], onPage=cover),
                      PageTemplate("normal", [fr], onPage=later)])

st = [NextPageTemplate("normal")]

# ---------------------------------------------------------------- cover page body
st += [Spacer(1, 6), P(f"<font size='12.5'>{BR['TAGLINE']}</font>"), Spacer(1, 10)]
st += box("{B} links small boards so that a button, switch, sensor or reader on one board drives a light, "
          "relay or siren on another, over radio or cable, with every message encrypted. No hub, no cloud, "
          "no subscription and no open ports. Boards are set up from a phone, over a USB cable or Bluetooth, "
          "and what each board does is configuration, not firmware.")
st += [P("<b>In this document:</b> a summary, the roadmap and the open decisions come first. The specification follows. Every design decision "
         "is recorded in Appendix A, and planned features are described in full in Appendix B.")]
st += [P("The built parts are described from the code as it stands on the date above.", "small")]
st += [PageBreak()]
st += roadmap.front(os.path.join(os.path.dirname(os.path.abspath(__file__)), "roadmap.json"), globals())
front, st = st, []

# ---------------------------------------------------------------- 0 decided
st += [h1("Appendix A. Design decisions")]
st += [P("Every decision made so far, with its reason and where it stands. Newer decisions replace older ones where noted.")]

def decided(title, rows):
    part = [h2(title)] + table(["#", "Decision", "Status"], [[*x[:2], roadmap.status(x[2])] for x in rows], [0.07, 0.75, 0.18], bold_first=False)
    st.extend([roadmap.together(part)] if len(rows) <= 5 else part)

decided("A. Rules editor", [
    ["A1", "<b>Only when... editor</b> on each rule: shows 3 condition slots by default, add more up to as many "
           "inputs as the board has (firmware limit raised from 3). Each is an input plus on or off; choose "
           "\"all of these\" or \"any of these\".", "Built"],
])
decided("B. {VEH}, the rider's side", [
    ["B1", "<b>The rider's side of the {VEH} app</b>: pair the phone over Bluetooth, change indicator patterns, alarm "
           "settings and timings, firmware updates.", "Pairing, status, hand-over, timings built; firmware updates need a decision"],
    ["B2", "<b>Pairing flow:</b> tap Pairing in the app, do the board's combo on the vehicle, then confirm on the "
           "vehicle.", "Built"],
    ["B3", "<b>Pairing combo built per board</b> in the setup app, same builder as A3 (3 steps by default, up to the "
           "input count). <b>No preset copied from any other product:</b> every board starts with no combo, and setup "
           "can't finish until you build one. No BOOT.", "Built (board page warns until a pairing combo is set)"],
    ["B4", "<b>Reset combo</b> on the vehicle that clears <b>paired phones only</b>. Wiring and settings stay, so the "
           "vehicle still works.", "Built"],
    ["B6", "<b>New owner:</b> (1) <i>Hand over</i> in the {VEH} app: the seller's phone is removed and "
           "pairing opens for a few minutes. (2) <i>Installer fallback</i>: plug in the setup app by USB, clear phones, "
           "set a new combo. No handover card.", "Built"],
    ["B5", "Keep competitors' names, logos and app look out. Patent check before selling.", "Note"],
])
decided("C. {VEH} features", [
    ["C1", "<b>Truck</b> vehicle type: beacons, work lights, reverse alarm, air horn, exhaust brake, PTO, headboard "
           "light bar. <b>No tray or tilt controls</b> here.", "Built"],
    ["C4", "<b>{VEH} Tilt Tray</b>: its own profile on its own board in the truck's group (a tilt tray can need 16 "
           "inputs).", "Spec only, later"],
    ["C2", "<b>Custom features</b> on every vehicle type, as many as the board has free inputs and outputs.", "Built"],
    ["C3", "<b>Groups stay in {VEH}</b> (several boards on one vehicle).", "Keep"],
])
decided("D. Links between boards", [
    ["D0", "ESP-NOW and Bluetooth stay as they are. Bluetooth is for phones only.", "No change"],
    ["D1", "<b>Single-wire link</b>: one 3.3 V data wire plus ground. For bench testing; too fragile for ignition "
           "noise.", "Built"],
    ["D2", "<b>LIN</b> as the main vehicle link: one 12 V wire, a LIN chip (TJA1021 or MCP2004) at each end.",
           "Spec only"],
    ["D3", "<b>CAN</b> for trucks and existing vehicle systems: TJA1051T/3 on our own boards.", "On the draft {VEH} output boards; firmware to come"],
])
decided("E. {VEH} boards, first outline", [
    ["E1", "<b>Power in 9 to 36 V</b>, reverse-polarity and spike protection: bikes, cars and 24 V trucks.", "Spec only"],
    ["E2", "<b>LIN and CAN chips</b> on the board.", "Spec only"],
    ["E3", "<b>Prototype:</b> sockets for one board only, the ESP32-S3 DevKitC N16R8. <b>Production:</b> the same "
           "circuit with an ESP32-S3 module soldered on.", "Spec only"],
    ["E4", "<b>Replaced on 17 December:</b> output boards are outputs only, with a separate {TX} board for inputs. Still true: outputs are smart high-side switches (MOSFET with a "
           "self-resetting electronic fuse and fault reporting, e.g. Infineon PROFET), about 15 to 20 A each, with an "
           "LED per output showing on, off or fault. <b>Starters:</b> the board only switches the solenoid or relay "
           "coil; on heavy vehicles it drives a small starter relay, which drives the solenoid.", "Spec only"],
    ["E5", "A person checks the design (power input, high-current tracks) before ordering.", "Spec only"],
])

# ---------------------------------------------------------------- 0b decided 16 Dec
decided("F. {TX} to {RX} pairing", [
    ["F1", "<b>The phone does the pairing.</b> When a {TX} is set up, the app saves its identity (public key). Then "
           "the {RX} is plugged in, by USB or Bluetooth, and the app hands it the {TX}'s key. The {TX} can be switched "
           "off in a drawer while this happens. Same flow over any link (ESP-NOW, LoRa, cable).", "Built (fw 0.17.0)"],
    ["F2", "<b>Pairing code.</b> The site's 256-bit group key (64 hex characters, made by the app) does this job: the app "
           "gives it to the {TX} and to the {RX}. The first time both are powered, the {RX} says \"I'm your "
           "receiver\" and they prove they share the code with challenge and answer (a fresh random number each "
           "time), so the code never goes over the air. The {TX} then saves the {RX}'s key and throws the code away.",
           "Built (fw 0.17.0)"],
    ["F3", "<b>Two-way acks.</b> The {RX} switches the output first (no delay), then sends back a signed \"done, "
           "output switched\". No reply: the {TX} sends again. Acks live in RAM only and are never written to flash. "
           "ESP-NOW's own radio ack is used as a quick first check; LoRa has none, so the signed ack covers both.",
           "Built (fw 0.17.0)"],
    ["F4", "<b>No lockout.</b> Boards only accept pairing while in pairing mode. Each wrong attempt makes the "
           "board wait longer before the next (1 s, 2 s, 4 s...). Boards already paired keep working the whole "
           "time, so nobody can switch a vehicle off by spamming bad codes.", "Built (fw 0.17.0)"],
    ["F5", "<b>Pairing mode light:</b> the status LED cycles red, blue, green while pairing is open. No other "
           "status pattern uses that.", "Built (fw 0.17.0)"],
    ["F6", "<b>Power loss:</b> keys are kept in flash, so boards never re-pair after a power cut. Every power-up "
           "the boards do a quick handshake: each picks a random number and only trusts a partner once it has answered "
           "with a fresh message, so anything recorded earlier can't be played back. <b>No secure "
           "boot or flash encryption</b> for now, so people can reflash their own boards.", "Built (fw 0.17.0)"],
    ["F7", "<b>Bluetooth or USB, either one, any board.</b> On the bench, a new board is flashed, set up and paired "
           "down the same USB cable in one flow. In the field, the board's switch combo opens pairing mode (light "
           "cycles red, blue, green), the app finds it over Bluetooth, the check colour on the board must match the "
           "phone, then the app hands over the key and code. USB is always the fallback.", "Built (fw 0.17.0)"],
    ["F8", "<b>Any board can bring back the whole job (18 Dec 2026).</b> Every board, {TX} or {RX}, keeps a sealed copy of the job: every board's setup, the "
           "pairings and the keys. An installer with a fresh app and no records plugs into any working board and picks <b>Replace a dead board</b>; the client "
           "enters their PIN; the app shows the boards and which have gone quiet; the new board gets the dead one's setup and takes its place. Works for a "
           "{TX} or an {RX}, and the other boards aren't touched. The firmware comes from the app, not the board.", "Spec only"],
    ["F8a", "<b>The PIN.</b> One per job, the same for every board: 12 random digits made up by the app at the end of the job, shown in groups of four. Belongs to the client. <b>Wrong PINs lock it like a "
           "phone:</b> 5 wrong tries = 10 minutes, then longer each time. The count goes up before the PIN is checked and survives a power cut; the wait only runs "
           "while the board has power. Only job recovery locks: the boards keep working as normal and nothing is ever wiped.", "Spec only"],
    ["F8f", "<b>PIN on Adversarial jobs only (18 Dec 2026).</b> A Low-threat job has no PIN: unless it has a pairing sequence, anyone with the app and a cable can bring back a dead board from a working one, {TX} or {RX}. "
           "That hands over the pairing keys as well, so they could also make a board the job accepts. The app says so when Low-threat is picked. Wherever F8 to F8e mention the PIN, they mean Adversarial jobs. <b>Vehicle jobs use the pairing sequence instead of a PIN,</b> done on the vehicle's own switches or picked out step by step in the app. "
           "The app way works on a surviving {RX} too, so a dead {TX} can be replaced. The surviving board checks it, with the same wait after wrong tries as a PIN. <b>Other Low-threat jobs work the same way</b> when they have a pairing sequence. With no sequence set, a vehicle board is set up again the normal way, and other Low-threat jobs need only the app and a cable.", "Built for Low-threat (fw 0.28.0)"],
    ["F8g", "<b>How the Low-threat swap is built (18 Dec 2026).</b> USB only for now. Each board's setup comes from the phone's records, not from a copy on the boards. "
           "Every pair of boards has its own key, so the app visits each partner of the dead board in turn: the partner checks the pairing sequence (on its {TX}'s switches, or picked out in the app), "
           "5 wrong tries = 10 minutes, then double each time up to a day, kept through a power cut. The partner then forgets the dead board's key and takes a fresh one. "
           "The new board takes the dead one's place, setup and message counter, so the old board is ignored if it comes back. The board checks the sequence; the app only keeps a salted hash, never the steps. "
           "A vehicle with no sequence can't be swapped and is set up again. Not built yet: the job sheet, the job file, the Adversarial PIN, and doing it over Bluetooth.", "Built (fw 0.28.0)"],
    ["F8b", "<b>Job sheet (PDF) at the end of a job:</b> the boards and where they are, a wiring diagram (what's wired to each {TX} input, which {RX} outputs it sets off, "
           "pins or wire colours, and how the boards are linked), and the PIN on a page of its own. Shared like the pairing sequence PDF, but <b>always "
           "locked with a password</b> the app makes up: long and random, because a short PDF password can be cracked quickly. It has to be passed on separately from the file. <b>The PIN and the PDF are then deleted from the phone,</b> after asking \"Have you saved or sent it?\". The app can't show that PIN again, but a phone "
           "that still has the job can make a new one. Changing the job later offers a new sheet.", "Spec only"],
    ["F8d", "<b>Proposed: how the copy is sealed.</b> The wait alone only stops guessing through the app: boards have no secure boot, so a thief could copy the memory or load their own "
           "firmware. So each try also has to run about a second of work through a secret locked inside the chip (the S3 can keep one that nothing can read out). That "
           "ties guessing to that one board at about one a second, which is thousands of years for 12 digits. Recovery over USB, or Bluetooth only after a button press.", "Proposed"],
    ["F8e", "<b>Job file.</b> As well as the PDF, export the whole job (every board's setup, pairings and keys) as one encrypted file, locked with the same password as the job "
           "sheet. The app can open it on another phone to take over the job or replace a board, even if every board is dead. Meant to be kept in a password manager "
           "such as Bitwarden, as an attachment beside the PIN. There's no standard file all password managers share, so it's our own format.", "Spec only"],
    ["F8c", "<b>To work out:</b> sending the newest copy round all the boards when a job changes; a new {TX} taking over the old one's identity and message "
           "counter, so the {RX} boards accept it; stopping the old board if it comes back; a forgotten PIN (a phone that has the job can set a new one, otherwise "
           "set up from scratch); and checking the job fits on the smallest board.", "Needs more thought"],
    ["F9", "<b>Adding or replacing a board uses a Ghost Start sequence</b> when the pairing lock is on (F10). Pairing mode then only opens after a secret "
           "sequence built in the same Ghost Start builder (same steps, timings and options). It can be set up to need "
           "<b>two people</b>: e.g. flick switch A three times, and within 3 seconds flick switch B at the other end of "
           "the building. Adding a new {RX} and replacing a dead one are the same flow: sequence, the new board "
           "shows up, confirm. The owner's app lists every paired board, so an extra one can't hide.", "Built (fw 0.17.0)"],
    ["F10", "<b>Setup order, one step after another:</b> 1. flash the firmware; 2. pick what the board is ({TX} or "
           "{RX}) and its profile; 3. set up its inputs or outputs; 4. pair it with its partner board; 5. last, "
           "<b>optionally</b> lock pairing with a sequence (the Ghost Start builder). <b>The lock is off by default</b>, so "
           "bench testing and tinkering need no sequence. With it off, a new board can only be paired from the phone "
           "that holds the pairing code (or over USB). With it on, pairing mode in the field only opens after the "
           "sequence. Adding or replacing a board later jumps straight to step 4.", "Built (fw 0.17.0)"],
    ["F11", "<b>Pairing sequence as a PDF.</b> Once the sequence is saved, the app can export a tidy one-page PDF: "
           "the steps drawn as pictures (which switch, how many presses, how long to hold, the time limits), the "
           "board names and the date, in the app's look. Made with Android's own PDF maker, so no extra library and "
           "the app stays small. The PDF is a key to adding boards: the app warns to print it and keep it somewhere "
           "safe. <b>Optional password</b> (AES-256, off by default), done with as little added code as possible. "
           "<b>Send as email:</b> a Send button opens the phone's own share sheet, so any email app works and the app "
           "itself never needs internet. When emailing, the app suggests turning the password on and sending the "
           "password a different way: say it out loud, or text it.", "Built (fw 0.17.0)"],
])
decided("G. Web setup page dropped", [
    ["G1", "<b>No web setup page in {B} or {VEH}.</b> Setup and changes are Bluetooth and USB only: no Wi-Fi "
           "hotspot on the board, one less way in, and nothing to keep in step with the app.", "Built (fw 0.17.0)"],
])
decided("H. Alarm retrofit", [
    ["H1", "<b>Read-only tap on an existing wired alarm.</b> A board reads a sensor's contacts, either inside the "
           "PIR (powered from the PIR's own supply) or at the panel (one board, every zone). It reads the "
           "end-of-line resistor values (e.g. 2.2k, 4.4k tamper) on ADC pins to tell normal, triggered, tamper "
           "and cut wire apart. It never loads or changes the alarm's circuit: the alarm keeps working as the "
           "maker intended, and {B} runs its own automations on top.", "Spec only"],
    ["H2", "<b>Arming and disarming:</b> undecided. What's already built stays as it is; nothing new is added. A "
           "main board may handle it later rather than the sensor boards.", "Undecided"],
])
decided("I. Status light", [
    ["I1", "<b>One colour means one thing, always.</b> The pattern only says how urgent: slow is calm, fast is "
           "\"look now\". <b>Green</b> = healthy (slow heartbeat: all good). <b>Blue</b> = phone or Bluetooth (slow "
           "blink: not set up; heartbeat: Bluetooth open or a phone connected, one pattern for "
           "both). "
           "<b>Amber</b> = warning (heartbeat: encryption off). <b>Red</b> = fault (solid: something on the board "
           "failed, e.g. the radio; fast blink: a partner board went quiet). <b>White</b> = traffic (quick flash: "
           "message). <b>Setup only:</b> red, blue, green cycle = pairing open; the Bluetooth setup check colour "
           "stays random because it has to match the phone.", "Built (fw 0.17.0)"],
    ["I2", "<b>LED guide in the app:</b> a <b>Troubleshooting</b> menu on the connected board's page opens a \"What the light means\" page with every pattern animated "
           "exactly as the board shows it, what it means and what to do. Same page in every brand's app.",
           "Built (fw 0.17.0)"],
])
decided("J. Ghost Start", [
    ["J0", "<b>Two names, one feature:</b> <b>Ghost Start</b> on vehicles, <b>Ghost Switch</b> on everything else. The app picks the name from the board's profile.", "Built (app)"],
    ["J1", "<b>Ghost Start:</b> any output can be locked behind a secret input sequence the owner records "
           "(presses and holds, in order, within a time limit). Right sequence: the output is unlocked for a set "
           "time (default 60 s). Wrong sequence: nothing happens, no light, no clue why. On a vehicle, the starter stays dead until the rider does, say, left indicator twice then horn once within 10 seconds. In a building, a gate, door strike or roller door stays locked until the right sequence on the wall switches or keypad.", "Built (fw 0.17.0)"],
    ["J2", "The sequence is recorded per board in the app, like the other switch combos, and is never shown "
           "again once saved. It is checked on the {RX}, so a stolen {TX} alone can't unlock it.", "Built (fw 0.17.0)"],
    ["J3", "<b>Off by default.</b> Its own <b>Ghost Start</b> page in the app: switch it on, then build the "
           "sequence step by step. Each step picks an input and what to do with it: press it a number of times, hold it "
           "for a set time (in 0.5 s steps), release it, or keep it held while the next steps happen; plus the time "
           "allowed between steps and for the whole sequence. As many steps as wanted, made as fine-grained as "
           "possible, and choose which outputs it locks.", "Built (fw 0.17.0)"],
    ["J4", "<b>Ignition and power:</b> if the board is powered from the ignition, switching the ignition on and "
           "off restarts the board, so that can't be a step. Ideas to think through: count switches to an accessory "
           "position while the ignition stays on; a board kept on permanent power that can see the ignition as an "
           "input. More step types can be added later.", "Needs more thought"],
])
decided("K. Setup screens and switch sequences", [
    ["K1", "<b>Symbols, not dots.</b> On the input test screens each input shows its own dashboard-style symbol "
           "(indicator arrows, headlight, high beam, brake, horn, start, gate, pump, sensor...), lit in its test colour "
           "when on (flashing where it flashes) and grey when off, doing exactly what the board's light does. Custom "
           "inputs keep the round dot for now.", "Built (fw 0.18.0)"],
    ["K2", "<b>Removing inputs:</b> tapping remove takes that one out without redrawing the page or jumping "
           "back to the top, so several can be removed in a row.", "Built (fw 0.18.0)"],
    ["K3", "<b>Ghost Start on the {TX}.</b> It locks inputs (e.g. the start button): the {TX} doesn't send them "
           "until the sequence is done. Set up entirely on the {TX}; no more \"goes on the board with the outputs\".",
           "Built (fw 0.18.0)"],
    ["K4", "<b>Skip testing.</b> After \"Wire it up\", next to Next / Press anything / Back, a <b>Skip testing</b> "
           "button goes straight to saving.", "Built (fw 0.18.0)"],
    ["K5", "<b>Ghost Start records the order only</b> by default: which inputs, in which order, how many presses, "
           "not how long each is held. An option <b>Also match how long each is held</b> adds the durations, with a "
           "warning when ticked that it makes the sequence much harder to do reliably.", "Built (fw 0.18.0)"],
    ["K6", "<b>Healthy debounce on Ghost Start sequences:</b> a press only counts once the switch has been steady for "
           "about 80 ms, and taps shorter than that are ignored, so contact bounce, a flickering wire or a bumped "
           "switch never adds a press and spoils the sequence. <b>Hold times get extra slack</b> (when that option is "
           "on): a hold counts if it's within about half a second or 25% of the recorded time (whichever is more), "
           "and a held switch dropping out for under 150 ms doesn't break the hold.", "Built (fw 0.18.0)"],
])
decided("L. Timing, link testing and board health", [
    ["L1", "<b>Timing belongs to the {TX}.</b> Each input's timing (flash rate, turns off by itself after, runs for) is set "
           "once, on the {TX}'s screen for that input (e.g. left indicator button flashes 90 a minute and cancels after 20 s). The {RX} output screen has no timing section any more; "
           "it just says where its timing comes from.", "Built (fw 0.19.0)"],
    ["L2", "<b>The {RX} still runs the timer itself.</b> When you save, the app copies the {TX}'s timings into every "
           "{RX} that uses that input. Each press is sent once and the {RX} flashes on its own, so a lost radio message "
           "can't make it stutter, and it still knows what to do if the link drops.", "Built (fw 0.19.0)"],
    ["L3", "<b>Flashing in step.</b> Each press carries a time stamp, so front and rear indicators flash exactly together instead of "
           "drifting apart.", "Built (fw 0.19.0)"],
    ["L4", "<b>What sets it off is matched for you.</b> The {RX} output screen shows \"Set off by: Left indicator button\" (matched by "
           "name, e.g. Left indicators) with a Change button. The full tick list only opens for unusual setups.", "Built (fw 0.19.0)"],
    ["L5", "<b>No spare inputs in lists.</b> Inputs with nothing wired (spares like \"Input 2\") aren't offered "
           "anywhere.", "Built (fw 0.19.0)"],
    ["L6", "<b>Back to the list in one tap.</b> While wiring and testing the {TX}'s inputs, as well as Next and Back, a "
           "button goes straight back to \"What's wired to the {TX}?\" without stepping back through every input. "
           "The same for the {RX}'s outputs.", "Built (fw 0.19.0)"],
    ["L7", "<b>Link test screen</b> (on the {TX}'s board page). For checking the link on the bench with nothing wired: "
           "power both boards from anything, connect the phone to the {TX} (USB or Bluetooth) and tap any of its inputs on "
           "screen. The {TX} sends it exactly like a real switch, and each {RX}'s ack comes back as a tick with the time it "
           "took, per {RX} and per press (sent, resent, answered, or no answer). <b>Outputs stay off by default</b> (the "
           "{RX} acks but doesn't switch anything); a tick box lets them switch for real. Also a \"Send 20\" button that "
           "fires a burst and shows how many came back and the average time.", "Built (fw 0.19.0)"],
    ["L8", "<b>Link test extras.</b> (a) <b>Signal strength</b> per ack, as bars and a number. (b) <b>Which link</b> "
           "answered (ESP-NOW, LoRa or cable), and each link can be tested on its own. (c) The {RX}'s light gives a quick "
           "<b>white blink</b> on every test message, so someone at the {RX} can see them arrive. (d) <b>Better numbers:</b> "
           "fastest, average and slowest time, how many were lost and how many needed a resend. (e) <b>Save or share</b> "
           "the result as a short report (date, boards, signal, losses, times).", "Built (fw 0.19.0)"],
    ["L9", "<b>Walk test.</b> Pings once a second; the phone beeps or buzzes on every ack and goes quiet when it's lost, "
           "so you can find the edge of range and good mounting spots without looking at the screen.", "Built (fw 0.19.0)"],
    ["L10", "<b>Range test</b> (its own screen). Walk away from the {RX}: it records signal strength along the way and "
           "the furthest point where acks still came back.", "Built (fw 0.19.0)"],
    ["L11", "<b>Heat map</b> (its own screen). Every ping is stamped with where you were and drawn as a dot: green "
           "strong, amber weak, red lost. <b>Outdoors:</b> the phone's GPS on a plain offline map. <b>Indoors:</b> a photo "
           "of a floor plan, tapping where you're standing as you walk. Saved per job and shareable.", "Built (fw 0.19.0)"],
    ["L13", "<b>More than one {RX}.</b> Link test: one row per {RX} (ticks, signal, times, losses); test all at once "
           "or pick one, and only the {RX}s being tested blink white. Range test: a result per {RX}. Heat map: a layer per "
           "{RX} plus a <b>Weakest</b> view (the worst {RX} at each spot). Walk test, three options: beep only when "
           "<b>every</b> {RX} answered (default, silence = something dropped); a <b>different beep per {RX}</b>; or "
           "<b>one {RX} at a time</b>.", "Built (fw 0.19.0)"],
    ["L14", "<b>A colour per {RX}.</b> Each {RX} gets its own colour in the app (changeable), used for its row in "
           "the link test, its heat map layer and its marks everywhere, next to its name and short ID. A <b>Blink</b> button "
           "flashes just that board's light so you can find it.", "Built (fw 0.19.0)"],
    ["L15", "<b>Board stats</b> card on each board's page (refresh button; also a short line per {RX} in the link "
           "test). <b>Health:</b> uptime, chip temperature (reads warmer than the air), power-up count, last restart reason "
           "(power loss, brownout, crash, update), free memory now and lowest, supply voltage if a voltage input is wired. "
           "<b>Link:</b> signal from each partner (now and weakest), last heard, messages sent / received / resent / lost "
           "and ack success rate, link in use (LoRa signal quality). <b>Board:</b> firmware, board type, ID, config saves, "
           "Bluetooth connections, when settings last changed. Counters can be reset for a fresh test. Shown as "
           "<b>since power-up</b> and <b>lifetime</b>.", "Built (fw 0.19.0)"],
    ["L16", "<b>Stored without wearing the flash.</b> Once per power-up: power-up count, the last 20 restart reasons "
           "with how long each run lasted, lifetime hours. Every 10 minutes: lifetime counters and the hottest temperature "
           "seen (at most 10 minutes lost on a power cut). Crash-surviving memory: live uptime, signal, lowest free memory. "
           "Long history (weeks, months) isn't kept on the board: the phone keeps a copy each time it connects.", "Built (fw 0.19.0)"],
    ["L12", "All of this is in the app. The boards only add: answer test pings, report the signal strength they heard, "
           "and blink white.", "Built (fw 0.19.0)"],
    ["L17", "<b>Every {RX} gets every press.</b> Real switch changes are resent until <b>each</b> {RX} that uses that "
           "input has answered, not just the first one (with the same resends as now). The {TX} keeps a list per input of which "
           "{RX}s answer it: given by the app when each {RX} is set up, and learned from their answers. A {RX} that "
           "misses all the tries counts as lost in Board stats.", "Next build"],
    ["L18", "<b>Link test, tidied.</b> Even buttons with short names, a toggle for switching outputs for real, \"Send 20\" and \"Send 100\", and results as figures: answered, resent, lost, fastest, average and slowest, and the signal <b>both ways</b>. Reports save straight to Downloads on the phone, or share to another app.", "Built (fw 0.20.0)"],
    ["L19", "<b>Long test.</b> 5 minutes to 24 hours, one message a second (every 10 s on long range only), run by the {TX} itself so the phone can leave. Nothing switches and real inputs keep working. One line a minute per {RX}, plus every dropout. Saved every 10 minutes and after a dropout, and it carries on after a power cut. Bluetooth stays open on the {TX} until the log is collected (a day at most; not with the pairing lock on). Exports a summary, a minute-by-minute spreadsheet file and a dropouts file.", "Built (fw 0.20.0)"],
    ["L20", "<b>Dropouts are timed.</b> How long a board was away, whether it lost power or only signal, and how long it took from power-up to linked again. A {TX} that lost power is told by the {RX}s that timed it. Timed to about a quarter second while the app is watching or a long test runs (boards check in 4 times a second), otherwise to a few seconds. The last 20 are in Board stats.", "Built (fw 0.20.0)"],
    ["L21", "<b>Faster resends.</b> No answer in 30 ms (was 150): sent again, up to 9 times over about 0.6 s, easing off after the fourth. Long range only stays at 1.5 s, 3 times.", "Built (fw 0.20.0)"],
    ["L22", "<b>Blink answers.</b> The {RX} confirms it, it flashes for 30 s, tapping again stops it, and the app says if there was no answer.", "Built (fw 0.20.0)"],
    ["L23", "<b>Bluetooth timers.</b> Every check-in carries how long that board's Bluetooth stays open, so the app shows it for the whole group, over USB too. <b>Keep open for 1 hour</b> reaches every board, even ones already closed. Only in encrypted groups, and boards with the pairing lock on ignore it.", "Built (fw 0.20.0)"],
    ["L24", "<b>A shorter board page.</b> Who's there and their timers, one main button and a short list; the rest is under Tools and Board. In installer mode the terminal button sits beside every page title, with a link on error messages.", "Built (fw 0.20.0)"],
    ["L25", "<b>Permissions page</b> on first open and in Settings: location, Bluetooth, camera and microphone, each with its reason, all skippable.", "Built (fw 0.20.0)"],
    ["L26", "<b>Approximate range.</b> The {TX} measures how far away each {RX} is by timing the radio signal (Wi-Fi fine timing), not from signal strength. <b>Get range</b> on the Range page: three readings, the middle one shown as \"about 20 m\", never finer. The walk test measures every few seconds and keeps the furthest distance each {RX} still answered from. Walls make it read long. No reading is shown as no reading, never a guess. ESP-NOW groups only. While it is measured a {RX} runs a hidden access point with a random password for a few seconds, which nobody can join.", "Built (fw 0.21.0), to be proved on real boards"],
    ["L27", "<b>Long test: everything in one file.</b> Result, setup and firmware versions, notes, results per {RX}, everything that happened in order to the second (dropouts, missed messages, restarts and why, Bluetooth, real switches and outputs, faults, range every 10 minutes), then the link and both boards' temperature, memory and uptime for every minute. Replaces the three separate files in L19. Never contains keys, pairing codes or secret sequences.", "Built (fw 0.21.0)"],
    ["L28", "<b>Turn Bluetooth off from the app</b>, on one board or all of them, over the link between boards. Off until the next power-up, until it's opened again from the app, or until the pairing sequence. Shown as off only once that board says so. Greyed out for the board the phone is on by Bluetooth: use USB. Encrypted groups only.", "Built (fw 0.21.0)"],
    ["L29", "<b>One Back bar.</b> Full width, fixed at the bottom of every page except the first. The phone's own back button does the same thing and no longer closes the app. Greyed out while flashing; asks before stopping a test.", "Built (app)"],
    ["L30", "<b>What the light means, reworded.</b> Sorted into all good, setting up, and needs a look, each saying what you see. The board reports its own light, so the live one is boxed and marked <b>(currently in this mode)</b>, with what it goes to once Bluetooth closes.", "Built (fw 0.21.0)"],
    ["L31", "<b>Clear results</b> is a proper button and asks first if they haven't been saved. The board page says whether the phone is on USB or Bluetooth. Pairing Lock and Ghost Start or Ghost Switch show an ON or OFF box beside their titles.", "Built (app)"],
    ["L32", "<b>Start screen and board page.</b> With no board connected the app shows only <b>Connect a board</b>, with <b>Scan OTG USB interface</b> and <b>Scan Bluetooth interface</b> "
            "(how-to behind <b>Need help connecting?</b>). A board that isn't running {B} yet gets Try again, Restart the board and Install {B}. A connected board's page has a link to its own group, "
            "<b>Board stats</b> (with what's on right now, which was Live status), Security, Tools, a <b>Board</b> menu (firmware, details, copy setup, Feature map, Backup, Settings, wipe), "
            "a <b>Troubleshooting</b> menu, and every group at the bottom. Restoring a backup on a new phone needs a board connected first. Bus adapters still open their own tools.", "Built (app)"],
    ["L33", "<b>Bluetooth really on.</b> Closing shuts a board's Bluetooth radio down completely, to save power and radio time. "
            "Each board's check-in says whether its Bluetooth is really broadcasting, and after <b>Keep open for 1 hour</b> the app names every board "
            "once it says so, or after about 20 s that it didn't answer (boards with the pairing lock are listed as staying shut). A timer running without broadcasting shows "
            "as a fault, and the board starts broadcasting again by itself after 3 s, then restarts its Bluetooth if that didn't work, counted in Board stats. A board that can't hear any partner keeps broadcasting at full speed. "
            "Looking for boards runs for 30 s, says how it went, and waits rather than start a look the phone would quietly ignore.", "Built (fw 0.32.2)"],
    ["L34", "<b>Radio menu.</b> Everything radio for the connected board and every board it talks to, on its own page: each board's Bluetooth "
            "(timer, keep open for an hour, turn off, all boards at once), its signal, the group's normal wireless channel and long range mode, and its LoRa settings on boards that have LoRa. "
            "The board page keeps only a few words about each board's Bluetooth. Encryption and the pairing lock stay under Security. "
            "<b>Channel and long range for the whole group at once:</b> the connected board asks every partner it hears, each one answers, and all of them switch together about 8 s later. "
            "If none answers, nothing changes. A channel change needs the firmware for it on every board. "
            "<b>A board left behind finds its group:</b> once it can't hear the board its outputs follow, or any partner, for 45 s, it says hello on each other channel and moves where more of its partners answer than at home, "
            "then tries again after 2, 5, 10 and every 15 minutes. Boards that moved on purpose don't look for 10 minutes, and a board stays home while one of its switches is pressed. "
            "<b>Keep open past the pairing lock:</b> Keep open from the app opens a locked board's Bluetooth too, until its time runs out (fw 0.34.1). The lock still keeps the 10 minutes after power-up shut. "
            "<b>TX and RX apart, a time for each:</b> the menu has a card for the {TX} and one for the {RX}s, each board with its own Bluetooth on and off. On is for a time picked from 1 minute to 24 hours, "
            "30 minutes to start with (fw 0.35.0; older firmware stops at an hour). The board page's list only shows how each board is doing; restarting any board it can reach is in the Board menu.", "Built (fw 0.35.0)"],
    ["L35", "<b>Radio menu says what's true.</b> Bluetooth on and off buttons are greyed out to match what the board itself says, and wait while it answers. <b>Keep on 30 min</b> next to the countdown "
            "tops the time back up. A board that crashed says so when it comes back, not that it lost power, and keeps a crash report for the log. Firmware 0.40.0 also fixes a crash when Bluetooth was turned off.",
            "Built (fw 0.40.0)"],
    ["L36", "<b>Find quietest channel.</b> The connected board and then each partner it hears listen on channels 1 to 13, in bursts of 60 ms so the group keeps working, one board at a time. Each channel is scored on "
            "the networks heard, how strong they are, overlap from neighbouring channels and how much of the time something was on the air, and ranked by its worst end. It suggests a move only when that's clearly better, "
            "and never moves by itself. Using a switch stops the check at once. It's a snapshot, and can't reliably hear Bluetooth, microwave ovens or other radios. ESP-NOW only, not LoRa.", "Built (fw 0.41.0)"],
    ["L37", "<b>Cancel a security upgrade.</b> Opening the upgrade changes nothing; it counts as started once a board is about to get its own key. A half-done one can be cancelled from the group's page with nothing plugged in: "
            "no key is taken away, every board still understands the others on the shared key, and it can be started again later.", "Built"],
    ["L38", "<b>Several {TX} boards on one {RX}.</b> A {TX} can join a job that already has one, for example a second door. An {RX} lists the inputs of every {TX} under its name, and any mix can set off an output: any of them turns it on, and it goes off when none wants it. One {TX} going quiet only drops what it alone was holding on, and a hold-to-run button has its own short time limit whoever else is talking. Starters keep to one {TX}, an alarm has one arm key, and a board works with up to 16 others. A button waits for an answer from every {RX} that uses it, up to 16. Jobs with one {TX} are unchanged.", "Built (fw 0.42.0)"],
])
decided("M. {GW}: the internet gateway", [
    ["M1", "<b>The {GW} is a third kind of board.</b> It pairs like an {RX} but has no outputs. It hears its {TX} boards (switch changes, "
           "boards alive or missing) and passes that on to a server. It answers with its own ack type, ACK-GW, which the {TX} logs but never counts as "
           "a receiver getting it, so it can't hide a dead {RX}.", "Built (fw 0.43.0), not tested"],
    ["M2", "<b>Internet over a cable.</b> Wired Ethernet, with power over the same cable (PoE) where the site has it. The radio then stays free for ESP-NOW on "
           "the group's own channel. Wi-Fi is an option for small sites, only if the router stays on one fixed channel and the group uses that channel. Wi-Fi isn't built.", "Built (fw 0.43.0), not tested"],
    ["M3", "<b>First job: the site's log.</b> It sends what happens as it happens, usually within seconds, or once a day if that's chosen. If the internet is down it keeps the log, with times, and sends "
           "it later. It only connects outwards, and in this version nothing on the internet can switch an output (control comes later, M15). If the {GW} fails, the boards carry on as normal.", "Built (fw 0.44.0), not tested"],
    ["M4", "<b>Later: live dashboard and control.</b> Server on site, self-hosted or hosted (maybe all three). In-house first, then clients. The client app talks "
           "only to the server, never to the boards. Control comes after watching works, under the rules in M15.", "Planned"],
    ["M5", "<b>To think through:</b> where the logs go and who can read them; how it gets the right time; that it gets its own key for each {TX}, not one "
           "that opens the whole group; what groups on LoRa need; proper logins before any control.", "To decide"],
    ["M6", "<b>First version (MVP).</b> One site, one group on ESP-NOW, internet over Ethernet. It pairs like an {RX}, keeps the "
           "site's log for 90 days and shows it on its own status page, with the log to download as JSON or CSV. No server is needed for that. <b>Second step, straight "
           "after:</b> sending to a server (tried first on a computer on the same network, then on a rented one), the alarm format, and the same page from anywhere. No control, live dashboard, LoRa or Bluetooth collection in either. <b>In the app:</b> a {GW} joins a {TX} that's already set up, "
           "from \"Add a gateway\" in that board's Board menu, with the same steps as adding an {RX}. It then has its own Gateway page: status page on or off, its address and its password.", "Built (fw 0.44.0), not tested"],
    ["M7", "<b>First version's board: LilyGO T-ETH-ELite, ESP32-S3 (H744).</b> The same chip as the everyday boards, with 16 MB of storage, Ethernet (W5500), a memory "
           "card slot and USB-C on one 67 x 50 mm board. Power by USB-C, or over the network cable (802.3af) with nothing to add. The normal firmware carries over: it "
           "needs a board profile, the gateway role and the Ethernet side. On cable power its OTG switch stays off.", "Built (fw 0.43.0), not tested"],
    ["M8", "<b>LoRa later.</b> The board takes stacking shields. The LoRa shield comes with an SX1262, the radio the firmware already drives. The larger SX1302 gateway "
           "module listens on several channels at once, for bigger sites, and needs new firmware.", "Future"],
    ["M9", "<b>The site's data in any format.</b> The {GW} can send everything it hears from its {TX} boards: every input change, readings, boards alive or missing, faults, "
           "board health and test logs. Inside, there's one format; the {GW} translates on the way out. Pick the format for each server: JSON, CSV or the alarm industry's "
           "format, with more than one server allowed. JSON or CSV alone carries everything, alarm events included, so a custom server needs nothing else. Each "
           "server is set to live or daily; alarm events always go at once. A new format is one more translator, with no change to the other boards. Downloads come first, sending in the second step. "
           "<b>A private GitHub repository can be a destination too</b>, with no server to run: the log goes there at most once every 15 minutes, a fixed limit. For records, not for alarms that someone must act on. The server that comes with it runs on a laptop with one command, and moves to a rented one with no change.", "Built (fw 0.44.0), not tested"],
    ["M10", "<b>Alarm format: SIA DC-09. Optional, off unless chosen.</b> The open standard for sending alarms over the internet, carrying Contact ID codes. It suits a self-hosted receiver or a "
           "professional monitoring centre, with encryption on. It only has room for an event, a zone and an account, so readings, health and logs go by JSON or CSV. "
           "Each input needs an alarm code and zone number, set in the app. Alarm events go out as they happen, not once a day.", "Built (fw 0.44.0), not tested"],
    ["M11", "<b>Status page on the {GW}.</b> A small web page anyone at the site can open in a browser on the same network and read out over the phone. Plain words, not "
           "codes: \"Front gate: all good, heard 2 minutes ago\", what's wrong and what to do about it, then recent events. Read-only: it can't switch an output or "
           "change a setting. Behind a password set in the app, on the site's own network only, and off until turned on.", "Built (fw 0.43.0), not tested"],
    ["M12", "<b>The same page from anywhere.</b> The {GW} sends its status to the server every few minutes, and the server shows the same page to the installer. No way "
           "in is opened at the site: no port forwarding and no remote login. The page always says how old its information is.", "Built (fw 0.44.0), not tested"],
    ["M13", "<b>Last resort, where there's no network cable:</b> the {GW} collects the log from the {TX} over Bluetooth and sends it out over the site's Wi-Fi. The {TX} opens "
           "Bluetooth for a few minutes once a day at a quiet time, because Bluetooth shares its radio with ESP-NOW. Needs an S3 board at both ends, within Bluetooth range. "
           "Daily logs only: no live dashboard or alerts this way.", "Planned"],
    ["M14", "<b>To work out for the last resort:</b> the {TX} has to keep its own log until it's collected, and know the time after a power cut (the {GW} can pass it on); and "
           "what happens when a collection is missed.", "To decide"],
    ["M15", "<b>Asking and controlling by AI (MCP).</b> The server offers the site to AI assistants through MCP, an open standard, so an owner can use whichever assistant they like. "
            "Asking comes first: what's on, what's open, faults and recent events. Control follows as a separate step, off unless turned on at the site. The {GW} keeps its own list of "
            "outputs that may be controlled, which the server can't change. Lights can switch straight away; gates, doors, locks and disarming need the owner's yes on their phone each time, "
            "checked by the {GW} itself. Commands expire quickly, are never repeated after a dropout, and are all logged. No connection into the site is opened. An alarm can't be disarmed this way: its arm key is a switch at the site. Starters, hold-to-run outputs, flashers and sirens can't be controlled either.", "Built (fw 0.45.0), not tested"],
    ["M16", "<b>Starting values for control, to confirm.</b> The {GW} asks the {TX}, so an {RX} still only obeys its {TX}. A yes covers one action and lasts 60 seconds; no answer means no. The latest request wins, from a switch or an assistant, and rules, interlocks and fail behaviour always apply. Never on vehicle jobs.", "Built (fw 0.45.0), not tested"],
])
decided("N. Client protection", [
    ["N1", "<b>Client lock.</b> In board tools: the owner plugs their phone in, taps <b>Lock</b> and confirms with their fingerprint. From then on, updating the firmware or "
           "exporting the job through the app needs the owner's phone and fingerprint first. <b>Client unlock</b> undoes it. The fingerprint never leaves the phone; the "
           "board only remembers that phone's key. Lost phone: the job's 12 digit PIN unlocks it.", "Future"],
    ["N2", "<b>Tamper switch</b> on the cabinet or box door that sends an alert or sets off a siren when it's opened. {RX} boards have no inputs, so it goes to a nearby {TX} "
           "for now; consider one tamper input on our own {RX} board.", "Future"],
    ["N3", "<b>Wiped or missing board alert.</b> If a board goes quiet or comes back blank, the others notice and flag it. The fault warning part is built "
           "for every job as the missing partner alert (section 3); the security version, which can't be quietened, stays with Adversarial mode.", "Future"],
    ["N4", "<b>Security gap to settle with N1:</b> the lock only works through the app. Boards don't encrypt their memory, so someone with a cable and free tools could still copy "
           "it, pairing keys included, and fake commands. N5 is the proposed answer.", "To decide"],
    ["N5", "<b>Seal this board.</b> An optional last step of a client job that turns on the chip's own memory encryption, so a copy is useless. Off by default: bench and hobby "
           "boards stay easy to reflash. <b>It can't be undone,</b> and the board can no longer be flashed the normal way over USB, so the app says so and asks first.", "Proposed"],
    ["N6", "<b>Safe updates, needed before N5.</b> A new firmware goes into a spare slot and runs on trial. If it doesn't start properly, or its USB, radio and Bluetooth don't come up, the board goes back "
           "to the old one by itself. A damaged download is never switched to. Boards with 8 or 16 MB of memory already have two slots; the 4 MB boards have one, so they can't be sealed "
           "safely. Today every update is flashed over USB, so updating through the running firmware has to be built first.", "Proposed"],
])
decided("O. Software-defined platform", [
    ["O1", "<b>Software-defined, without changing the setup flow.</b> Rules, presets, links, sensor values and board types move from fixed code into "
           "data and settings. The existing setup screens stay as they are; new pages sit beside them. Nothing that works now may break: existing "
           "boards and groups keep working, and older firmware works beside newer.", "Built (fw 0.36.0)"],
    ["O2", "<b>Rules page.</b> Each board's rules shown and edited as \"When [input] [state] and [conditions], then [output] [action] for [time]\". "
           "Presets are ready-made rules. New conditions: held for a time, while an output is on, and a switch sequence switching an output. "
           "No nesting, variables or scripting.", "Built (fw 0.36.0)"],
    ["O3", "<b>Link drivers.</b> Every link (normal wireless, LoRa, cable, then Bluetooth) behind one interface that states its speed, frame size and "
           "delay; timing comes from the link. Frames, keys and safety timings unchanged.", "Built (fw 0.36.0)"],
    ["O4", "<b>Sensor values.</b> Voltage and 4-20 mA readings sent as a new message type, with thresholds and hysteresis in rules. The 16-input "
           "limit is lifted without changing existing messages: readings have their own channels (17 to 48); more than 16 switch inputs and outputs is still to do.", "Partly built (fw 0.36.0)"],
    ["O5", "<b>Board profiles and presets as data.</b> A board's pins come from a profile picked at install (build settings as fallback); the job "
           "catalogue becomes a data file.", "Built (fw 0.36.0)"],
    ["O6", "<b>Order:</b> the Rules page first, then link drivers with the Bluetooth link, then sensor values, board profiles and presets as data.", "Built (fw 0.36.0)"],
    ["O7", "<b>Presets are editable</b> once picked: they fill in ready-made rules that can then be changed.", "Built (fw 0.36.0)"],
    ["O8", "<b>Time of day rules</b> use a clock the phone sets each time it connects; a board with no time set waits (those rules don't run) and the Rules page says so. "
           "Only one board needs the time: it passes it, sealed, to any board in its group that lost it. An on-site time server is a later idea.", "Built (fw 0.36.0)"],
    ["O9", "<b>{VEH} jobs keep their current setup</b> and get no Rules page for now. They may move to it later if it proves easier to use.", "Built (fw 0.36.0)"],
])
st += [PageBreak()]
appendix, st = st, []

# ---------------------------------------------------------------- 1 overview
st += [h1("1. Overview")]
st += [h2("The family")]
st += table(["Product", "What it is"], BR["FAMILY"], [0.25, 0.75])
st += [h2("Who it's for")]
st += bullets([
    "<b>Retrofit jobs</b>: a cable to a gate, shed or pump has died or was never run, and trenching under "
    "concrete costs more than two boards. A pair of boards replaces the cable.",
    "<b>Security and access</b>: keypads, card readers, gates, strikes and alarm outputs linked without a "
    "vendor cloud.",
    "<b>Vehicles</b>: switch, light and accessory wiring for bikes, cars, utes and trailers ({VEH}).",
    "<b>Installers and electricians</b>: carry a stack of cheap boards and set each one up on site from a phone.",
])
st += [h2("Service model")]
st += bullets([
    "Installer-led: the app is the installer's tool. Building clients have no app of their own; vehicle owners have the {VEH} app.",
    "The installer holds the keys and settings, encrypted on the phone and backed up. A client who wants to "
    "own their keys can have the recovery phrase.",
    "Changes and servicing are done on site, by cable or Bluetooth. Electricians do basic wiring on clearly "
    "labelled terminals.",
    "Hardware stays discreet: the app hides make and model by default, and production units are planned to be "
    "potted with a USB lead for access.",
])
st += [h2("Design principles")]
st += table(["Principle", "What it means"], [
    ["Add, never replace", "If our gear fails, the site is exactly as safe as before we installed it."],
    ["No cloud, no open ports", "Nothing listens on the internet and no account is needed to run a site."],
    ["Config, not firmware", "One firmware per board family. Role, pins, links and wiring are set from the app "
                             "and can be changed without reflashing."],
    ["Fail safe", "Outputs start off at power-up and go back to off when the board driving them goes quiet."],
    ["Client picks the security level", "Encryption is on by default and can be turned off for non-security "
                                        "jobs. A site can be upgraded later."],
    ["Honest claims", "Never \"unhackable\". The known limits are written down (section 8)."],
    ["Simple and modular", "Building blocks of \"here's an input, here's an output\". Keep the spec "
                           "as uncomplicated as possible."],
], [0.3, 0.7])

# ---------------------------------------------------------------- 2 terms
st += [h1("2. Terms")]
st += [P("One word for each thing.")]
st += table(["Term", "Meaning"], [
    ["Board", "Any {B} unit: an ESP32-S3 board running {B} firmware."],
    ["{TX}", "A board with inputs only (buttons, switches, sensors, readers). Sends events."],
    ["{RX}", "A board with outputs only (relays, lights, sirens). Acts on events."],
    ["{TRX}", "A board with both inputs and outputs."],
    ["{VEH}", "A board set up from the vehicle catalogue (section 6)."],
    ["Group", "Boards that share one key and talk to each other. One input can drive outputs on many boards."],
    ["Wiring map", "Each board's own list of rules: when board X's input n is on, do this to my output m."],
    ["Link", "The path a message takes: short-range radio (ESP-NOW), long-range radio (LoRa) or cable."],
    ["Site", "One client's location. It can hold several groups."],
    ["{GW}", "Built, not tested on its real board yet: a gateway board with no outputs. Links a site's boards to the internet over Ethernet (Appendix A, M1)."],
    ["Monitor", "Planned role for remote monitoring through a small Linux box (Appendix B)."],
], [0.22, 0.78])

# ---------------------------------------------------------------- 3 how a group works
st += [h1("3. How a group works", "BUILT")]
st += bullets([
    "Each board has up to 16 inputs and 16 outputs, each with a channel number, and up to 40 wiring map entries.",
    "An input change goes out as an <b>event</b>: 3 copies over radio, deduplicated by event number. Every board "
    "also sends a <b>heartbeat</b> with all its input states: every 5 s on ESP-NOW, every 60 s on LoRa.",
    "Each board's <b>wiring map</b> says what its outputs do when another board's input changes. Basic modes: "
    "<i>follow</i>, <i>pulse</i> (for a set time) and <i>toggle</i>, and any entry can be inverted.",
    "<b>Supervision</b>: if a source board is silent for 15 s (about 200 s on LoRa), outputs it drives go back to "
    "off and the status light blinks red.",
    "<b>Missing partner alert</b> (firmware 0.29.0): every board watches the boards it works with. One that never answered since "
    "this board powered up, or went quiet, for longer than the group's time (15 minutes by default, 1 minute to 2 hours or off; off on "
    "vehicles unless turned on) gives three amber flashes on the light, and the app names it on the board's page and the group's page. "
    "It clears itself when the partner answers and never switches an output. A board that is wiped tells its partners it left, and one "
    "about to be updated tells them it will be quiet, so neither sets it off.",
    "Every board in the group gets every event and decides for itself. There is no hub; two boards replacing a "
    "dead cable is just a group of two.",
])
st += [P("Example:", "body")]
st += table(["Board", "Role", "Wiring"], [
    ["Door switch", "{TX}", "Sends \"door open\" when the reed switch opens."],
    ["Workshop panel", "{TRX}", "Buzzer follows the door; its button pulses the siren."],
    ["Siren box", "{RX}", "Siren pulses for 30 s on the panel button. Cable link to a relay board."],
], [0.25, 0.15, 0.6])

# ---------------------------------------------------------------- 4 links
st += [h1("4. Links", "PARTLY")]
st += [P("A board can use radio and cable side by side, or cable only. The app only offers the links the board "
         "actually has.")]
st += table(["Link", "Status", "Notes"], [
    ["ESP-NOW (short-range radio)", "[BUILT]", "Direct board-to-board radio on a set Wi-Fi channel. No router. "
                                               "Our encryption is used, not ESP-NOW's own."],
    ["ESP-NOW long range mode", "[BUILT]", "Firmware 0.31.0, per group, off by default. ESP-NOW sent in Espressif's long range mode (250 kbit): "
                                         "about 4 dB more sensitive, 2 to 4 times slower. Every board hears both modes, so boards change one at a time. "
                                         "Only when every board has the firmware; never on vehicles or boards with a starter, hold-to-run output or brake."],
    ["LoRa (long-range radio)", "[BUILT]", "SX1262 boards (LilyGO T3-S3, T-Connect Pro). Defaults 917 MHz, SF9, "
                                           "125 kHz, 14 dBm. Can run alone or alongside ESP-NOW. Heltec Wireless "
                                           "Stick Lite V3 is ESP-NOW only for now."],
    ["Cable (UART / RS232)", "[BUILT]", "Any two free pins. 3.3 V pin to pin is good for 1-2 m; a MAX3232 at each "
                                        "end makes real RS232 (about 15 m). Same encryption as radio."],
    ["Bluetooth", "[BUILT]", "Setup and changes from the phone only (section 7), not for board-to-board messages."],
    ["Bluetooth between boards", "[PLANNED]", "Bluetooth 5 long range (Coded PHY) carrying the same sealed frames by extended advertising, as a trial "
                                             "beside ESP-NOW, LoRa and cable. A two-board test build measures delay, loss and the weakest signal first; "
                                             "phone Bluetooth is off on boards that use it. Not for starters or brakes."],
    ["Ethernet between boards", "[PLANNED]", "An ordinary network cable from a {TX} to a {RX}, up to 100 m, or both through a network switch. Same sealed messages as every "
                                            "other link. For buildings, on boards with an Ethernet port. The usual chip (W5500) sorts out speed by itself but not crossed "
                                            "wires: through a switch any cable works; straight from board to board needs a crossover cable. Our own boards should avoid "
                                            "that, with a chip that does it by itself or the {RX}'s socket wired crossed."],
    ["Wi-Fi to a router, Ethernet", "[PLANNED]", "Ethernet is how the {GW} gateway reaches the internet, with Wi-Fi as an option. Also for boards with an Ethernet port "
                                                 "(KinCony, T-Connect Pro)."],
    ["Reticulum", "[PLANNED]", "An optional profile for mesh routing and per-device identities on PSRAM boards, "
                               "not required for every setup."],
    ["Relaying (mesh)", "[PLANNED]", "Boards repeat for each other to extend range, with a small added delay."],
], [0.27, 0.13, 0.6])
st += [h2("Radio regions", "PLANNED")]
st += [P("Country presets for frequency and power (Australia: the 915-928 MHz licence-free band). An unlocked "
         "mode allows any frequency the chip supports at full power, after a warning that the user is "
         "responsible. Encryption is not allowed on amateur bands.")]

# ---------------------------------------------------------------- 5 boards & firmware
st += [h1("5. Boards and firmware", "BUILT")]
st += [P("One firmware per board family (PlatformIO, Arduino on ESP32-S3), current version " + FW +
         ". The app carries the latest firmware for every board.")]
st += table(["Board", "Notes"], [
    ["ESP32-S3 DevKitC (N16R8)", "The everyday board. RGB status LED. The app only recognises it on the "
                                 "left-hand USB port; flashing works on either."],
    ["Seeed XIAO ESP32S3", "Thumbnail-sized. Pins named D0-D10 as printed on the board."],
    ["LilyGO T3-S3 (SX1262)", "LoRa. Screen and SD slot pins reserved."],
    ["LilyGO T-Connect Pro (SX1262)", "LoRa, DIN rail, 12-24 V, built-in 10 A relay. CAN, RS-485, RS-232 and "
                                      "Ethernet reserved for later."],
    ["Heltec Wireless Stick Lite V3", "LoRa hardware; ESP-NOW only for now."],
    ["M5Stack AtomS3 Lite / AtomS3R", "Compact and enclosed. Button usable as an input."],
    ["KinCony KC868-A6 / A8 / A16 (v3)", "Relay controllers for panels and cabinets, through I2C expanders."],
], [0.32, 0.68])
st += [h2("Status light")]
st += [P("One colour, one meaning. Each strip shows 4 seconds of the light.")]
st += led_table(LED_ROWS)
st += [P("During Bluetooth setup the light also flashes a check colour that must match the colour on the phone. It is picked at random each time.", "small")]
st += [h2("Builds")]
st += [P(BR["BUILDS"])]

# ---------------------------------------------------------------- 6 vehicle
st += [h1("6. {VEH}: vehicle profiles", "BUILT")]
st += [P("Choose a vehicle type (motorcycle, car / ute, trailer / caravan or truck) and tick the features you want. The app "
         "picks the pins and builds the wiring map. Every feature is optional, in any mix.")]
st += table(["Area", "Features"], [
    ["Lights", "Indicators with self-cancel, hazards, headlight with ignition, high beam, flash-to-pass, DRLs, "
               "tail, brake (optional attention flashes), aux / spot, fog, light bar, follow-me-home, reverse "
               "lights and camera, interior light"],
    ["Controls", "Horn, ignition / main power relay, push-button start, start only with clutch in or in neutral, "
                 "kill switch, side-stand cut-out"],
    ["Body and comfort", "Central locking, welcome lights, boot release, power window, heated grips and seat, "
                         "accessory power with ignition"],
    ["4WD, camping, trailer", "Camp lights and camp mode, winch, compressor, diff lock, trailer and reverse lights, "
                              "breakaway alarm"],
    ["Security", "Hidden kill switch with a secret code"],
], [0.22, 0.78])
st += [P("Firmware modes behind it: flash, flash while held, brake strobe, stepped levels (heaters), delayed off, "
         "one-button gestures (short, long, multi-press) and interlocks such as \"start only when the clutch is "
         "in\". Custom vehicle boards are expected later.")]

# ---------------------------------------------------------------- 7 app
st += [h1("7. The phone app", "BUILT")]
st += [P("Android 8 or later, plain framework Java. It flashes and sets up boards over USB OTG or Bluetooth, "
         "with no laptop needed.")]
st += [h2("Setting up a board")]
st += bullets([
    "<b>Plug in.</b> The app reads the chip, flash and PSRAM, offers to install the firmware (its own ESP "
    "flasher, compressed writes with an MD5 check), then <b>probes</b> every free pin to list what's there "
    "and whether a LoRa radio is fitted. Outputs, reserved and boot pins are never touched.",
    "<b>Wizard:</b> role ({TX}, {RX}, {TRX} or vehicle), pins (it suggests button inputs and relay outputs to "
    "confirm), link (only those the board has), encryption on or off, extras like a Wiegand reader, then group.",
    "<b>Group:</b> create one (the app makes the key) or join an existing one. Repeat for the next board.",
    "<b>No cable needed:</b> a brand-new board can be claimed over Bluetooth. The phone and board agree a key "
    "(ECDH P-256), everything after is sealed with AES-256-GCM, and the board only obeys after its BOOT button "
    "is pressed while a check colour shows on both the board and the phone. Confirmed working on the "
    "ESP32-S3 N16R8.",
    "<b>Later changes</b> over Bluetooth during the first 10 minutes after power-up, signed with the board's own key (the group key on older jobs). "
    "Bluetooth can't move a board to another group; that needs the cable.",
])
st += [h2("Tools")]
st += table(["Tool", "What it does"], [
    ["Site survey", "Listens to every radio frame on the channel: who is out there and how strong."],
    ["Relay finder", "Clicks each free pin briefly so you can work out which pin drives which relay."],
    ["Wiegand tester", "Listens to a card reader or keypad on two pins without opening anything."],
    ["Terminal", "Raw console to a board for fault-finding."],
    ["Bus tools", "Modbus RTU and CAN (candleLight / slcan adapters): scan and listen. Listen-only unless "
                  "the user confirms a write."],
    ["NFC", "Box tags so a phone tap identifies a board, and per-group access cards."],
    ["Backup", "Groups and keys encrypted on the phone (AES-256-GCM, key from a 12-word recovery phrase, "
               "PBKDF2-SHA256 210,000 rounds) and saved to a private GitHub repo."],
    ["Discreet mode", "On by default: hides the board's make and model on screen."],
], [0.22, 0.78])

# ---------------------------------------------------------------- 8 security
st += [h1("8. Security model", "BUILT")]
st += table(["Area", "How it works"], [
    ["Link encryption", "AES-256-GCM on every frame. From 0.28.0 each {TX}-{RX} pair has its own key, made from a job secret the phone keeps, "
                        "so a key read off one {RX} can't open or fake messages for another. Older jobs use one group key until moved. "
                        "The header (group, sender, counter) is authenticated too."],
    ["Replay protection", "Each sender's counter only goes up and survives reboots (reserved in flash in blocks "
                          "of 1024). Older frames are rejected."],
    ["Encryption off", "Allowed per group for non-security jobs. Plain and encrypted frames never mix, and the "
                       "light shows amber."],
    ["Bluetooth setup", "ECDH P-256 then AES-256-GCM, plus a physical BOOT press and a matching check colour."],
    ["Bluetooth changes", "Signed with the board's own key (group key on older jobs) against a one-time 60 s challenge; from 0.27.0 the next challenge comes with each signed reply, still single use. Can't change groups."],
    ["Keys on the phone", "Sealed with an Android Keystore key. Never logged; excluded from phone-to-phone "
                          "transfer."],
    ["Backups", "Only ciphertext leaves the phone. The phrase can be split onto 3 cards where any 2 restore "
                "(client, a second place, installer)."],
], [0.22, 0.78])
st += [h2("Known limits")]
st += bullets([
    "On jobs not yet moved to separate keys, boards in a group share one key, so any member can speak for any other.",
    "The USB port has no password: physical access means control. Mount boards inside enclosures.",
    "Bluetooth commands are signed but not encrypted, and the board's replies aren't signed. Card numbers and "
    "PINs sent over Bluetooth could be overheard nearby during the 10-minute window. Fix planned: encrypt "
    "Bluetooth payloads with the group key and sign replies.",
    "On boards without a colour LED, someone relaying Bluetooth at the exact moment BOOT is pressed could read "
    "the group key. Use the cable where that matters.",
    "After a receiver reboots, heartbeats can be replayed for a short window. They can't move outputs, only "
    "delay a \"board lost\" fault.",
])

# ---------------------------------------------------------------- 9 access
st += [h1("9. Ghostwire: wireless Wiegand", "PARTLY")]
st += [P("Everything Wiegand is its own product, <b>Ghostwire</b>, part of the {B} family. The name is ours; "
         "\"Wiegand\" is only used to describe what it works with.")]
st += bullets([
    "[BUILT] A Wiegand reader or keypad on two pins. An allowed card or PIN turns an input on for a set time, so "
    "it acts like a button in the wiring map (for example, open the gate for 1 s).",
    "[BUILT] Up to 200 cards (NFC IDs read by the phone) and PIN codes ending in #, stored on the board and kept "
    "when other settings change.",
    "[PLANNED] Wireless Wiegand / OSDP: a reader at the door, its controller somewhere else, joined by a pair "
    "of boards with the timing re-created at the far end.",
    "[BUILT] Wiegand tester in the app: listens to a reader on two pins without opening anything.",
])
st += [h2("Other access ideas", "PLANNED")]
st += bullets([
    "Camera sensors using printed fiducial markers (for example HaloTag), such as garage door open or closed.",
])

# ---------------------------------------------------------------- 12 compliance
st += [h1("10. Compliance boundary")]
st += [P("Until our own boards can be certified:")]
st += bullets([
    "Boards handle extra-low voltage only (5 / 12 / 24 V DC and dry contacts).",
    "Power from RCM-approved plug packs or DIN-rail supplies.",
    "Anything 240 V goes through relays or contactors already certified to Australian standards, installed by "
    "a licensed electrician.",
    "Connect to the dry-contact or auxiliary inputs of gear that is already certified.",
    "Never sit in series with a fire, egress or life-safety circuit.",
])

body, st = st, []

# ---------------------------------------------------------------- 10 roadmap
st += [h1("Appendix B. Planned features in detail")]
st += table(["Feature", "Status", "Summary"], [
    ["Bus drivers as channels", "[PLANNED]", "Modbus RTU first, then RS-232 serial, then CAN: a register or frame "
                                             "becomes an input or output in the wiring map, like a pin. Talk to "
                                             "existing pumps, gate controllers and machines."],
    ["Remote monitoring", "[PLANNED]", "Opt-in, read-only. The main way is the {GW} gateway sending the site's log every 24 hours (Appendix A, M3). "
                                       "The earlier plan stays as an option: a board in a Monitor role plugs into a small Linux "
                                       "gateway (OpenStick, Pi or Orange Pi; one install script) that sends a "
                                       "daily digest to the installer's server over Tailscale. Claude reviews the "
                                       "digests daily and flags problems. Every monitor also keeps a black-box "
                                       "log readable on a service visit."],
    ["Voice calls", "[PLANNED]", "Flash two boards, pair them, and talk between just the two: clear speech over "
                                 "about 1 km on LoRa, with the Opus codec. More boards in the group relay to extend "
                                 "range."],
    ["Mesh relaying, Reticulum", "[PLANNED]", "See section 4."],
    ["{DECK} control panels", "[PLANNED]", "Banks of switches and indicators for generators, pumps and benches. "
                                           "Board not chosen yet."],
    ["Own boards", "[PLANNED]", "Clearly labelled inputs, outputs, power in and power out, so electricians can do "
                                "basic work. Potted units with a USB lead. Until then, dev boards sit on labelled "
                                "terminal boards."],
    ["Separate input and output boards", "[PLANNED]", "Agreed 18 Dec 2026: our own boards are either a {TX} (inputs only) or a {RX} (outputs only), never both, to keep "
                           "the price down. A combined board only if a special job ever needs one."],
    ["Set up in software", "[PLANNED]", "Agreed 18 Dec 2026: our own {TX} has the hardware for every input type already on it, and the app chooses what each "
                           "terminal does. No jumpers to move and no parts to add. Every input can be a switch or a voltage input; two of them can "
                           "also be 4-20 mA loop inputs. The app shows only the choices that terminal can do, with its wiring rule."],
    ["Starting up every time", "[PLANNED]", "Agreed 19 Dec 2026: development boards occasionally power up in install mode or don't start. Our own boards get a pull-up on the "
                               "BOOT pin, a short reset delay, and a watchdog chip that restarts the board if its firmware never starts or stops. "
                               "Until then, the firmware times how quickly pin 0 rises at each power-up (0.30.0) and the app shows it as a hint, "
                               "so boards at risk can be found; a warning level is set once there are readings from boards that did and didn't get stuck."],
    ["Smart watchdog", "[FUTURE]", "Future upgrade, on both the {TX} and the {RX}. A tiny programmable chip (CH32V003 or similar) beside or instead of the basic watchdog above. It could count failed starts, "
                          "hold the outputs in a set state while the board restarts, and remember why it restarted so the app can say. The main chip carries the "
                          "watchdog's firmware and updates it over one wire, so one install does both. Suggested for the first boards: keep a basic watchdog chip "
                          "watching the small one, and drop it once the small one is proven. To prove on the bench: updating over that wire, and an update cut off halfway."],
    ["Inputs on our own boards", "[PLANNED]", "Agreed 18 Dec 2026: 9-36 V supply, covering 12 V and 24 V gear. Switch inputs are wired dry (to ground, no "
                                 "voltage); voltage inputs read 0-36 V. Every input is protected to 36 V plus spikes."],
    ["Ratloop", "[PLANNED]", "4-20 mA loop sensors (tank level, pressure, flow), built into our own {B} boards for now instead of a separate board. They send a "
                        "current, not a voltage, so only the two terminals marked for it can be switched to loop in the app. They are "
                        "protected the same way as the rest. The {RX} can recreate the same current at the panel, as an option fitted only when needed."],
    ["Several {TX} boards in a group", "[PLANNED]", "More than one {TX} working the same {RX}, such as a button at the front door and one at the back for one siren. The app adds a {TX} to an "
                           "existing job, and the {RX} picks from the inputs of all of them. A board works with up to 16 others. The firmware's rules already allow it; "
                           "the app's normal setup allows one {TX} per {RX} today."],
    ["Every tool on every board", "[PLANNED]", "Rule agreed 18 Dec 2026: each tool works on every board as far as the hardware allows. Where a board can't do it "
                                "fully, the tool stays in the menu and gives the next best thing, or says in plain words what's missing and what to do. Never a "
                                "tool that just disappears. To bring into line: Link test only shows on the {TX} (on a {RX}, say to connect to the {TX}); "
                                "Get range needs ESP-NOW (on LoRa only, fall back to a rough guess); boards with no status light (show the light in the app "
                                "instead). New tools are checked against this before release."],
    ["More boards: older ESP32 chips", "[PROPOSED]", "Not started. Extra memory (PSRAM) stops being a rule for every board: that dates from when Reticulum was the "
                                "core. Basic inputs, outputs, ESP-NOW and pairing don't use it; only Reticulum and voice calls would need it, and "
                                "the app would hide those on boards without it. The original ESP32 needs its own firmware build and testing on real boards. "
                                "It can't time the radio signal (FTM), so if either board is one of these, Get range still works but guesses from signal strength, shows a "
                                "wide spread such as \"roughly 10 to 40 m\", and says: \"This board can't measure range properly, so take this with a grain of "
                                "salt.\" It would open up cheaper boards, like older KinCony controllers and their input-only module."],
    ["ESPHome engine", "[PLANNED]", "Optional, standalone only (no Home Assistant)."],
    ["Bluetooth payload encryption", "[PLANNED]", "Closes the open item in section 8."],
], [0.25, 0.13, 0.62])

st = front + body + [PageBreak()] + appendix + st

# Start a new page rather than leave a heading stranded near the bottom.
merged = []
for f in st:
    if isinstance(f, Paragraph) and f.style.name in ("h1", "h2"):
        merged.append(CondPageBreak((60 if f.style.name == "h1" else 40) * mm))
    merged.append(f)
doc.multiBuild(merged)
print("wrote", OUT)
