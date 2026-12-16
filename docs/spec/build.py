#!/usr/bin/env python3
"""Builds the product spec PDF.  Usage: python3 build.py brand.json out.pdf
All product names come from brand.json, so the same text serves every brand."""
import json, sys
from reportlab.lib.pagesizes import A4
from reportlab.lib import colors
from reportlab.lib.units import mm
from reportlab.lib.styles import ParagraphStyle
from reportlab.lib.enums import TA_LEFT
from reportlab.platypus import (CondPageBreak, BaseDocTemplate, PageTemplate, Frame, Paragraph, Spacer, Table,
                                TableStyle, PageBreak, KeepTogether, NextPageTemplate)

BR = json.load(open(sys.argv[1]))
OUT = sys.argv[2]
DATE = "14 December 2026 (evening)"
FW = "0.15.0"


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
TAGS = {
    "BUILT": colors.HexColor("#15803d"),
    "PARTLY": colors.HexColor("#b45309"),
    "PLANNED": colors.HexColor("#1d4ed8"),
    "PROPOSED": colors.HexColor("#7e22ce"),
}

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
    c.drawString(18 * mm, h - 76 * mm, "Product specification")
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
    c.drawString(18 * mm, h - 11.5 * mm, f"{BR['B']}  ·  Product specification")
    c.drawRightString(w - 18 * mm, h - 11.5 * mm, DATE)
    c.drawString(18 * mm, 10 * mm, "Private and confidential. All rights reserved.")
    c.drawRightString(w - 18 * mm, 10 * mm, f"Page {d.page}")
    c.restoreState()


doc = BaseDocTemplate(OUT, pagesize=A4, title=f"{BR['B']} product specification",
                      author="Nathan", leftMargin=18 * mm, rightMargin=18 * mm,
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
st += [P("<b>How to read this spec.</b> Every section and feature carries a status:")]
st += table(["Status", "Meaning"], [
    ["[BUILT]", "In the current app and firmware and working."],
    ["[PARTLY]", "Some of it is built; the rest is noted where it applies."],
    ["[PLANNED]", "Decided and wanted, not built yet."],
    ["[PROPOSED]", "Being worked out. Open to change before anything is built."],
], [0.2, 0.8], bold_first=False)
st += [P("The built parts are described from the code as it stands on the date above. The planned and "
         "proposed parts come from design decisions made along the way.", "small")]
st += [PageBreak()]

# ---------------------------------------------------------------- 0 decided
st += [h1("Decided on 14 December")]
st += box("Nathan's answers to the 14 Dec list. <b>Build</b> = to be built in the next batch. <b>Spec only</b> = written "
          "down, no code until there are boards to test on. <b>Built</b> = in the app and firmware (stages 1 and 2, 14 Dec, "
          "firmware 0.15.0), not yet tried on a real board.")

def decided(title, rows):
    st.append(h2(title))
    st.extend(table(["#", "Decision", "Next"], rows, [0.06, 0.74, 0.20], bold_first=False))

decided("A. Web setup page", [
    ["A1", "<b>Only when... editor</b> on each rule: shows 3 condition slots by default, add more up to as many "
           "inputs as the board has (firmware limit raised from 3). Each is an input plus on or off; choose "
           "\"all of these\" or \"any of these\".", "Built"],
    ["A2", "<b>Off by default.</b> Switched on only in the app's firmware install step. Off means no hotspot at all.",
           "Built (install step and board page)"],
    ["A3", "<b>Opens with a switch combo</b> you build per board in the app: 3 steps by default, up to the board's "
           "input count (presses, holds, \"while the ignition is on\"). Separate from the pairing combo. No BOOT.",
           "Built"],
    ["A4", "<b>A full copy of the app's setup</b>, for the installer, except <b>joining a group</b> (app only). "
           "Leaving a group is allowed.", "Built (web page edits rules, conditions, combos, wiring)"],
])
decided("B. {VEH} Ride (rider app)", [
    ["B1", "<b>A separate rider app</b>, {VEH} Ride: pair the phone over Bluetooth, change indicator patterns, alarm "
           "settings and timings, firmware updates.", "Pairing, status, hand-over, timings built; firmware updates need a decision"],
    ["B2", "<b>Pairing flow:</b> tap Pairing in the app, do the board's combo on the vehicle, then confirm on the "
           "vehicle.", "Built"],
    ["B3", "<b>Pairing combo built per board</b> in the setup app, same builder as A3 (3 steps by default, up to the "
           "input count). <b>No preset copied from any other product:</b> every board starts with no combo, and setup "
           "can't finish until you build one. No BOOT.", "Built (board page warns until a pairing combo is set)"],
    ["B4", "<b>Reset combo</b> on the vehicle that clears <b>paired phones only</b>. Wiring and settings stay, so the "
           "vehicle still works.", "Built"],
    ["B6", "<b>New owner:</b> (1) <i>Transfer to new owner</i> in {VEH} Ride: the seller's phone is removed and "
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
    ["D3", "<b>CAN</b> for trucks and existing vehicle systems: SN65HVD230 at each end.", "Spec only, later"],
])
decided("E. {VEH} board (designed in Flux)", [
    ["E1", "<b>Power in 9 to 36 V</b>, reverse-polarity and spike protection: bikes, cars and 24 V trucks.", "Spec only"],
    ["E2", "<b>LIN and CAN chips</b> on the board.", "Spec only"],
    ["E3", "<b>Prototype:</b> sockets for one board only, the ESP32-S3 DevKitC N16R8. <b>Production:</b> the same "
           "circuit with an ESP32-S3 module soldered on.", "Spec only"],
    ["E4", "<b>One board design for sender and receiver.</b> Outputs are smart high-side switches (MOSFET with a "
           "self-resetting electronic fuse and fault reporting, e.g. Infineon PROFET), about 15 to 20 A each, with an "
           "LED per output showing on, off or fault. <b>Starters:</b> the board only switches the solenoid or relay "
           "coil; on heavy vehicles it drives a small starter relay, which drives the solenoid.", "Spec only"],
    ["E5", "A person checks the design (power input, high-current tracks) before ordering.", "Spec only"],
])
st += [P("Build order: 1. firmware (done), 2. setup app and web page (done), 3. {VEH} Ride (pairing, status, hand-over and timings done; firmware updates wait on signed firmware). Each stage can stop on its own.", "small"),
       PageBreak()]

# ---------------------------------------------------------------- 0b decided 16 Dec
st += [h1("Decided on 16 December")]
st += box("Nathan's yes/no answers on 16 Dec. <b>One pairing flow for everything:</b> {VEH} is {B} with vehicle "
          "profiles, so every row here applies to both. None of this is built yet.")
decided("F. {TX} to {RX} pairing", [
    ["F1", "<b>The phone does the pairing.</b> When a {TX} is set up, the app saves its identity (public key). Then "
           "the {RX} is plugged in, by USB or Bluetooth, and the app hands it the {TX}'s key. The {TX} can be switched "
           "off in a drawer while this happens. Same flow over any link (ESP-NOW, LoRa, cable).", "Spec only"],
    ["F2", "<b>Pairing code.</b> When the {TX} is set up, the app also gives it a random 64-character hex code "
           "(256 bits), and gives the {RX} the same code. The first time both are powered, the {RX} says \"I'm your "
           "receiver\" and they prove they share the code with challenge and answer (a fresh random number each "
           "time), so the code never goes over the air. The {TX} then saves the {RX}'s key and throws the code away.",
           "Spec only"],
    ["F3", "<b>Two-way acks.</b> The {RX} switches the output first (no delay), then sends back a signed \"done, "
           "output switched\". No reply: the {TX} sends again. Acks live in RAM only and are never written to flash. "
           "ESP-NOW's own radio ack is used as a quick first check; LoRa has none, so the signed ack covers both.",
           "Spec only"],
    ["F4", "<b>No lockout.</b> Boards only accept pairing while in pairing mode. Each wrong attempt makes the "
           "board wait longer before the next (1 s, 2 s, 4 s...). Boards already paired keep working the whole "
           "time, so nobody can switch a vehicle off by spamming bad codes.", "Spec only"],
    ["F5", "<b>Pairing mode light:</b> the status LED cycles red, blue, green while pairing is open. No other "
           "status pattern uses that.", "Spec only"],
    ["F6", "<b>Power loss:</b> keys are kept in flash, so boards never re-pair after a power cut. Every power-up "
           "(every ride) the boards do a quick handshake and make a fresh session key for that run. <b>No secure "
           "boot or flash encryption</b> for now, so people can reflash their own boards.", "Spec only"],
])
decided("G. Alarm retrofit", [
    ["G1", "<b>Read-only tap on an existing wired alarm.</b> A board reads a sensor's contacts, either inside the "
           "PIR (powered from the PIR's own supply) or at the panel (one board, every zone). It reads the "
           "end-of-line resistor values (e.g. 2.2k, 4.4k tamper) on ADC pins to tell normal, triggered, tamper "
           "and cut wire apart. It never loads or changes the alarm's circuit: the alarm keeps working as the "
           "maker intended, and {B} runs its own automations on top.", "Spec only"],
    ["G2", "<b>Arming and disarming:</b> undecided. What's already built stays as it is; nothing new is added. A "
           "main board may handle it later rather than the sensor boards.", "Undecided"],
])
st += [PageBreak()]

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
st += [h2("Service model (decided)")]
st += bullets([
    "Installer-led: the app is the installer's tool. There is no owner app.",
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
    ["Monitor / Gateway", "Planned roles for remote monitoring (section 10)."],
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
    ["LoRa (long-range radio)", "[BUILT]", "SX1262 boards (LilyGO T3-S3, T-Connect Pro). Defaults 917 MHz, SF9, "
                                           "125 kHz, 14 dBm. Can run alone or alongside ESP-NOW. Heltec Wireless "
                                           "Stick Lite V3 is ESP-NOW only for now."],
    ["Cable (UART / RS232)", "[BUILT]", "Any two free pins. 3.3 V pin to pin is good for 1-2 m; a MAX3232 at each "
                                        "end makes real RS232 (about 15 m). Same encryption as radio."],
    ["Bluetooth", "[BUILT]", "Setup and changes from the phone only (section 7), not for board-to-board messages."],
    ["Wi-Fi hotspot", "[PARTLY]", "Web setup page only (section 11), not for board-to-board messages."],
    ["Wi-Fi to a router, Ethernet", "[PLANNED]", "For monitoring and for boards with an Ethernet port "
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
st += table(["Light", "Meaning"], [
    ["Blue, slow blink", "Waiting to be set up"],
    ["Blue, quick double blink", "A phone is connected"],
    ["Check colour, flashing then solid", "Bluetooth setup: flashing = press BOOT, solid = done"],
    ["Green heartbeat", "Running, all good"],
    ["Cyan heartbeat", "Running, Bluetooth open for changes (first 10 minutes after power-up) or web setup page open"],
    ["Amber heartbeat", "Running with encryption off"],
    ["Red, fast blink", "A partner board has gone quiet"],
    ["Red, slow blink", "Hardware fault, for example the radio didn't start"],
    ["White flash", "Message sent or received"],
], [0.35, 0.65])
st += [h2("Builds")]
st += [P(BR["BUILDS"])]

# ---------------------------------------------------------------- 6 vehicle
st += [h1("6. {VEH}: vehicle profiles", "BUILT")]
st += [P("Choose a vehicle type (motorcycle, car / ute, trailer / caravan; truck decided, see C1) and tick the features you want. The app "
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
    "<b>Later changes</b> over Bluetooth during the first 10 minutes after power-up, signed with the group key. "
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
    ["Link encryption", "AES-256-GCM on every frame with the group key. The header (group, sender, counter) is "
                        "authenticated too."],
    ["Replay protection", "Each sender's counter only goes up and survives reboots (reserved in flash in blocks "
                          "of 1024). Older frames are rejected."],
    ["Encryption off", "Allowed per group for non-security jobs. Plain and encrypted frames never mix, and the "
                       "light shows amber."],
    ["Bluetooth setup", "ECDH P-256 then AES-256-GCM, plus a physical BOOT press and a matching check colour."],
    ["Bluetooth changes", "Signed with the group key against a one-time 60 s challenge. Can't change groups."],
    ["Keys on the phone", "Sealed with an Android Keystore key. Never logged; excluded from phone-to-phone "
                          "transfer."],
    ["Backups", "Only ciphertext leaves the phone. The phrase can be split onto 3 cards where any 2 restore "
                "(client, a second place, installer)."],
], [0.22, 0.78])
st += [h2("Known limits")]
st += bullets([
    "Boards in a group share one key, so any member can speak for any other.",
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

# ---------------------------------------------------------------- 10 roadmap
st += [h1("10. Planned features")]
st += table(["Feature", "Status", "Summary"], [
    ["Web setup page", "[PARTLY]", "Written, waiting for a bench test. See section 11."],
    ["Bus drivers as channels", "[PLANNED]", "Modbus RTU first, then RS-232 serial, then CAN: a register or frame "
                                             "becomes an input or output in the wiring map, like a pin. Talk to "
                                             "existing pumps, gate controllers and machines."],
    ["Remote monitoring", "[PLANNED]", "Opt-in, read-only. A board in a Monitor role plugs into a small Linux "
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
    ["ESPHome engine", "[PLANNED]", "Optional, standalone only (no Home Assistant)."],
    ["Bluetooth payload encryption", "[PLANNED]", "Closes the open item in section 8."],
], [0.25, 0.13, 0.62])

# ---------------------------------------------------------------- 11 web page
st += [h1("11. Web setup page", "PARTLY")]
st += box("Written into the app and firmware (0.10.0 on 13 Dec, friendlier page in 0.11.0 on 14 Dec 2026) and "
          "tried against a simulated board, but not yet on a real one. Treat it as built once it has been tried on "
          "the bench. Made for the installer: plain and fast, everything shown.")
st += [h2("How it works")]
st += bullets([
    "<b>Open it:</b> hold the board's BOOT button for 3 seconds while it's running. The board puts up its own Wi-Fi "
    "hotspot with the same name as on Bluetooth (e.g. {BLE}) and the status light shows the cyan heartbeat.",
    "<b>Join it</b> from any phone or laptop. The setup page opens by itself (captive portal). One device at a time.",
    "<b>Password:</b> 12 random characters made by the board and kept in its memory. It is only ever read over the "
    "USB cable, and the app shows it on the board page. It is never sent over Bluetooth or the page itself.",
    "<b>Closes</b> after 10 minutes (2 more while it's being used), or from the page.",
    "The hotspot shares the radio with ESP-NOW, so it sits on the group's channel. LoRa and cable links are "
    "unaffected.",
])
st += [h2("What the page does")]
st += table(["Tab", "What's on it"], [
    ["Use", "A big button for every output, named (Left indicator, Horn): tap for 1 s, or turn on Hold to latch it. "
            "Buttons light up when the output is on. Live switches and sensors, and whether partner boards are online."],
    ["Features", "Every rule in plain words: when this input does this, the output does that. Dropdowns for the "
                 "input, press type (on, short, long, several presses), output and action, and times in seconds: "
                 "flash speed, stops by itself after, which indicator it cancels, brake flashes, heater levels, "
                 "stays on after. Add and delete rules. Interlocks (\"only when the clutch is in\") are shown in "
                 "words and kept."],
    ["Wiring", "Every input and output as a small form: name, pin, pull, switches on low. Add or remove them "
               "(removing one also removes its rules). The card reader pins (Ghostwire). A pin check that shows "
               "which pins are free."],
    ["Board", "Name, radio, channel, LoRa and cable settings, status and minutes left on the hotspot, edit as "
              "text, restart, close the hotspot, leave the group."],
], [0.16, 0.84])
st += [P("Changes are held until Save, with Undo. Changing the radio or channel asks first.")]
st += bullets([
    "<b>Leave the group</b> (factory reset) is allowed because it gives nothing away.",
    "It <b>can't join or change a group</b>. The group key lets anyone read the whole group and send commands as "
    "any board, and a hotspot password is weaker protection than the app's sealed setup. Joining stays with the app.",
])
st += [h2("Limits")]
st += bullets([
    "A board whose BOOT button is wired up as one of its inputs can't open the page (the long press would clash "
    "with the input).",
    "Interlocks and the status light are edited as text (Board, Edit as text).",
    "Removing an input doesn't remove interlocks that mention it; the condition just never comes true.",
    "Anyone with the password and physical access to the board can change its settings during the 10 minutes, the "
    "same as with the USB cable.",
])

# ---------------------------------------------------------------- 12 compliance
st += [h1("12. Compliance boundary (decided)")]
st += [P("Until our own boards can be certified:")]
st += bullets([
    "Boards handle extra-low voltage only (5 / 12 / 24 V DC and dry contacts).",
    "Power from RCM-approved plug packs or DIN-rail supplies.",
    "Anything 240 V goes through relays or contactors already certified to Australian standards, installed by "
    "a licensed electrician.",
    "Connect to the dry-contact or auxiliary inputs of gear that is already certified.",
    "Never sit in series with a fire, egress or life-safety circuit.",
])

# ---------------------------------------------------------------- 13 open questions
st += [h1("13. Open questions")]
st += bullets([
    "Web setup page: test it on a real board, and decide whether clients should ever get the password.",
    "Radio compliance: in Australia the supplier of a radio device carries the compliance responsibility. "
    "Confirm with ACMA or a compliance consultant, including exact LoRa power limits.",
    "Turn on LoRa for the Heltec Wireless Stick Lite V3.",
    "Which board for {DECK} control panels.",
    "Who does an independent security review of the firmware and app before the first paid job, and the cost.",
    "How far to take the business side: a true MVP working first.",
])

# Start a new page rather than leave a heading stranded near the bottom.
merged = []
for f in st:
    if isinstance(f, Paragraph) and f.style.name in ("h1", "h2"):
        merged.append(CondPageBreak((60 if f.style.name == "h1" else 40) * mm))
    merged.append(f)
doc.build(merged)
print("wrote", OUT)
