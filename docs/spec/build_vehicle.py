#!/usr/bin/env python3
"""Builds the vehicle (Ratwire) spec PDF.  Usage: python3 build.py brand.json out.pdf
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
FW = "0.21.0"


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
    c.drawString(18 * mm, h - 62 * mm, BR["VEH"])
    c.setFont("Helvetica", 16)
    c.drawString(18 * mm, h - 76 * mm, "Vehicle specification and roadmap")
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
    c.drawString(18 * mm, h - 11.5 * mm, f"{BR['VEH']}  ·  Vehicle specification and roadmap")
    c.drawRightString(w - 18 * mm, h - 11.5 * mm, DATE)
    c.drawString(18 * mm, 10 * mm, "Licensed under the GNU AGPL, version 3 or later. No warranty.")
    c.drawRightString(w - 18 * mm, 10 * mm, f"Page {d.page}")
    c.restoreState()


doc = roadmap.Doc(OUT, pagesize=A4, title=f"{BR['VEH']} vehicle specification",
                      author=BR["B"], leftMargin=18 * mm, rightMargin=18 * mm,
                      topMargin=20 * mm, bottomMargin=18 * mm)
fr_cover = Frame(18 * mm, 18 * mm, 174 * mm, A4[1] - 140 * mm, id="c")
fr = Frame(18 * mm, 18 * mm, 174 * mm, A4[1] - 38 * mm, id="n")
doc.addPageTemplates([PageTemplate("cover", [fr_cover], onPage=cover),
                      PageTemplate("normal", [fr], onPage=later)])

st = [NextPageTemplate("normal")]

# ---------------------------------------------------------------- cover
st += [Spacer(1, 6), P("<font size='12.5'>Vehicle wiring for motorcycles, cars, utes, trailers and trucks: switches in, "
                       "lights and accessories out, set up from a phone. Part of the {B} family.</font>"), Spacer(1, 10)]
st += box("{VEH} turns a {B} board into a vehicle controller. Tick the features you want, the app picks the pins and "
          "writes the rules, and the board does the rest: indicators with self-cancel, brake flashes, push-button start "
          "with interlocks, heated grips and more. Riders pair their phone with {VEH} Ride.")
st += [P("<b>In this document:</b> a summary, the roadmap and the open decisions come first. The specification follows.")]
st += [PageBreak()]
st += roadmap.front(os.path.join(os.path.dirname(os.path.abspath(__file__)), "roadmap_vehicle.json"), globals())

# ---------------------------------------------------------------- 1 at a glance
st += [h1("1. Setting up a vehicle")]
st += bullets([
    "Plug the board into the {B} app (USB or Bluetooth) and choose the <b>Vehicle</b> role.",
    "Pick the vehicle type and tick features. Add custom ones if needed.",
    "Check the pins the app picked (it warns if the board runs out of pins, inputs, outputs or rules).",
    "Choose the group (several boards on one vehicle share one: cab, rear, tray).",
    "Build the <b>pairing combo</b> under Switch combos. The board page warns until there is one.",
    "Hand the vehicle back. The rider pairs with {VEH} Ride.",
])
st += [h2("Limits per board")]
st += [P("16 inputs, 16 outputs and 40 rules. A rule can have up to 16 \"only when\" conditions. Inputs are "
        "switches to ground (through a 12 V input module); outputs go through relays or MOSFET modules until the "
        "{VEH} board exists.")]

# ---------------------------------------------------------------- 2 features
st += [h1("2. Vehicle features", "BUILT")]
st += [P("Every feature is optional, in any mix. M = motorcycle, C = car / ute, Tr = trailer / caravan, T = truck.")]
st += table(["Feature", "On", "What it does"], [
    ["Indicators", "M C T", "Proper flash rate (60-120 a minute). Press on, press again or the other side to stop, with self-cancel; or a latching stalk."],
    ["Hazard lights", "M C T", "One press flashes both sides."],
    ["Headlight, DRLs, tail light", "M C T", "On with the ignition."],
    ["High beam, flash-to-pass", "M C T", "High beam with its switch, or while the pass button is held."],
    ["Brake light", "M C T", "Solid, or a few quick flashes first (check it's legal where you ride). The brake switch has priority: sent before everything else, three copies about 5 ms apart, then 20 times a second while held. If the link drops while braking, the light stays on."],
    ["Aux / spot lights", "M C T", "Press on, press off."],
    ["Fog lights, light bar", "C T", "Press on, press off."],
    ["Follow-me-home", "M C T", "On with the ignition, stays on a while after."],
    ["Reverse lights, reverse camera", "C T", "On in reverse."],
    ["Interior light", "C T Tr", "On with the door, off a while after it shuts."],
    ["Horn", "M C T", "While the button is held."],
    ["Ignition / main power relay", "M C T", "Main power with the key; respects the kill switch and side-stand cut-out."],
    ["Push-button start", "M C T", "Starter while held. The board only switches the solenoid or starter relay coil."],
    ["Start only with clutch in or in neutral", "M", "Interlock on the starter."],
    ["Kill switch, side-stand cut-out", "M", "Cut the starter and ignition relay."],
    ["Hidden kill switch", "M C T", "A secret number of quick presses arms or disarms a cut-off relay."],
    ["Heated grips, heated seat", "M (C T)", "Each press steps up a level, then off."],
    ["USB / accessory power", "M C T", "On with the ignition."],
    ["Central locking, welcome lights, boot release", "C (T)", "Short pulses to the actuators; puddle lights on unlock."],
    ["Power window", "C T", "Up and down never run together."],
    ["Camp lights, camp mode", "C Tr", "Camp mode also switches the fridge and inverter."],
    ["Winch, air compressor, diff lock", "C", "Winch in and out never together."],
    ["Trailer lights, reverse lights", "Tr", "Takes the car's light feeds and drives the trailer lamps."],
    ["Breakaway alarm", "Tr", "Siren while the breakaway switch is pulled."],
    ["Beacons, work lights", "T", "Press on, press off."],
    ["Reverse alarm", "T", "Beeps in reverse."],
    ["Air horn", "T", "While the button is held."],
    ["Exhaust brake, PTO", "T", "On while their switches are on."],
    ["Headboard light bar", "T", "Press on, press off."],
], [0.32, 0.12, 0.56])
st += [h2("Settings shared by the features")]
st += [P("Indicator style (push buttons or stalk), flash rate, self-cancel time, brake flashes, hidden-kill presses, "
        "heater levels, interior light time, follow-me-home time.")]
st += [h2("Custom features", "BUILT")]
st += bullets([
    "Name it (Spotlight, Siren, Rear camera...), pick what it does: on while the switch is on, press on / press off, "
    "on for a set time, flashes, or stays on a while after.",
    "Each one uses one input and one output. Add as many as the board has free pins for; the app stops you when it's full.",
    "Saved with the vehicle setup, so changing the setup later keeps them.",
])

# ---------------------------------------------------------------- 3 combos
st += [h1("3. Switch combos", "BUILT")]
st += [P("A combo is done on the vehicle's own switches. There is no built-in combo: the installer builds each one per "
        "board, and nothing is copied from any other product.")]
st += table(["Combo", "What it does"], [
    ["Pairing", "Opens phone pairing for 3 minutes, for one phone."],
    ["Reset", "Clears every paired phone. Wiring and settings stay, so the vehicle still works."],
], [0.2, 0.8])
st += bullets([
    "<b>While</b>: conditions held the whole time (like ignition on, clutch in).",
    "<b>Steps</b>: done in order, each a number of presses or a hold in seconds.",
    "3 rows of each to start; add more up to the number of inputs (16 at most).",
    "Up to 1.5 s between presses and 4 s between steps, or it starts again. Each step starts from the switch released.",
    "Inputs can be on this board or on another board in the same group.",
])

# ---------------------------------------------------------------- 4 ride
st += [h2("Ghost Start", "BUILT")]
st += [P("The starter output stays dead until the rider does a secret sequence on the bike's own switches, say left "
         "indicator twice then horn once within 10 seconds, with the ignition on. Right sequence: the starter is "
         "unlocked for 60 seconds. Wrong sequence: nothing happens and nothing says why. The rider records the "
         "sequence in the app; it is checked on the receiver, never shown again once saved. Works on any output, "
         "not only the starter.")]
st += bullets([
    "<b>Off by default.</b> Its own Ghost Start page in the app: switch it on, then build the sequence step by step.",
    "<b>Each step:</b> pick an input (indicator, horn, brake, clutch, any switch) and what to do with it: press it a "
    "number of times, hold it for a set time (e.g. hold left indicator 3 s), release it, or keep it held while the next "
    "steps happen. Set the time allowed between steps and for the whole sequence. As many steps as wanted, as "
    "fine-grained as possible.",
    "<b>Ignition:</b> if the board runs off the ignition, switching it off and on restarts the board, so ignition "
    "cycles can't be a step. To think through: counting switches to accessory while the ignition stays on, or a board "
    "on permanent power that sees the ignition as an input. More step types later.",
    "<b>Pairing too:</b> adding or replacing a board needs a sequence built the same way before pairing mode opens. "
    "It can be made to need two people, e.g. brake held by one while another presses the horn twice.",
    "<b>Setup order:</b> 1. flash the firmware; 2. pick the board ({TX} or {RX}) and vehicle profile; 3. set up its "
    "inputs or outputs; 4. pair it with its partner; 5. optionally lock pairing with a sequence (off by default, so "
    "bench work needs none). Adding or replacing a board later jumps straight to step 4.",
    "<b>PDF:</b> the saved pairing sequence can be exported as a tidy one-page PDF (steps drawn as pictures, board "
    "names, date). Keep it somewhere safe: it is a key to adding boards. Optional password; can be sent as an email "
    "through the phone's share sheet (say the password out loud or text it, never in the same email).",
])

st += [h1("4. {VEH} Ride", "PARTLY")]
st += [P("The rider's own Android app, separate from the installer's {B} app. Bluetooth only.")]
st += table(["Part", "Status", "Details"], [
    ["Pairing", "[BUILT]", "Tap the vehicle in the app, do the pairing combo on the vehicle, name it. Up to 5 phones per vehicle."],
    ["Live status", "[BUILT]", "Lights and outputs, switches, paired phones, partner board faults."],
    ["Hand-over", "[BUILT]", "\"Hand over to a new owner\" removes this phone and opens pairing for 3 minutes, so the buyer pairs on the spot."],
    ["Installer fallback", "[BUILT]", "If every phone and the combo are lost: the installer plugs in the {B} app, clears phones and sets a new combo."],
    ["Phone reset", "[BUILT]", "The reset combo clears all paired phones."],
    ["Timings", "[BUILT]", "Indicator flash speed and self-cancel, brake flashes, heater levels, on-times and stay-on times, several-press counts. Range-checked, and applied without switching anything off while riding. Which switch drives what can't be changed here."],
    ["Alarm settings", "[PLANNED]", "There's no alarm feature in {VEH} yet; settings come with it."],
    ["Firmware updates", "[PROPOSED]", "Needs signed firmware first, so a paired phone can only install your own builds. Decision pending (see Decisions and risks)."],
], [0.2, 0.13, 0.67])
st += [h2("Security")]
st += bullets([
    "Every connection starts a fresh encrypted session (ECDH P-256, AES-256-GCM both ways).",
    "Pairing only works while the pairing combo has opened it: someone has to be at the vehicle with access to its switches.",
    "Each phone gets its own secret. Logging in proves it with a code tied to that session, so a relay in the middle can't reuse it.",
    "Secrets are sealed on the phone with an Android Keystore key and never leave it.",
    "Riders can only read status and hand over. Wiring and settings changes stay with the installer.",
    "Known limit: while pairing is open, someone else nearby could pair first. Pairing closes after one phone or 3 minutes.",
])

# ---------------------------------------------------------------- 5 links
st += [h1("5. Links between boards", "PARTLY")]
st += table(["Link", "Status", "Notes"], [
    ["Short-range radio (ESP-NOW)", "[BUILT]", "No wires. Labelled Testing only in setup: safety controls (lights, brake, indicators, start) are meant to be wired once the Ratwire boards are ready. Keep the original brake light wiring connected while testing."],
    ["Long-range radio (LoRa)", "[BUILT]", "On LoRa boards."],
    ["Cable (UART / RS232)", "[BUILT]", "Two pins; MAX3232 modules for longer runs."],
    ["Single wire", "[BUILT]", "One data wire plus ground. Bench testing only: too fragile for ignition noise."],
    ["LIN", "[PLANNED]", "Main vehicle link: one wire with a LIN chip (TLIN2029-Q1, for 12 and 24 V) at each end. No firmware until there are boards."],
    ["CAN", "[PLANNED]", "An option between {TX} and {RX}, and later for existing vehicle systems. Two wires twisted together (CAN H and CAN L), with a CAN chip at each board (TJA1051T/3, for 12 and 24 V). The two boards at the ends of the cable each have their 120 ohm jumper closed. The chip is on the output boards; firmware to come."],
    ["Bluetooth", "[BUILT]", "Phones only (installer app and {VEH} Ride), not board to board."],
], [0.25, 0.13, 0.62])

# ---------------------------------------------------------------- 6 board
st += [h1("6. {VEH} output boards", "PLANNED")]
st += [P("Draft schematics and parts lists are in the repo under <b>hardware</b>. Nothing is built or tested yet. The "
        "2-output board comes first, to prove the circuit cheaply; the bigger boards repeat the same output circuit.")]
st += table(["Item", "Decision"], [
    ["Role", "Outputs only ({RX}). Switches go to a separate {TX} board."],
    ["Sizes", "2, 4, 8, 12 and 16 outputs. First prototype: 2 outputs, tested with real loads on a 12 V vehicle."],
    ["Power", "9 to 36 V in, for 12 V and 24 V vehicles, with reverse-polarity and spike protection. A main fuse at the battery."],
    ["Power-up", "An ignition wire turns the board on. A jumper allows always on."],
    ["Outputs", "Smart high-side switches (Infineon BTH50030-1LUA), 15 to 20 A each, with a blade fuse per output. The whole "
                "board has its own limit: 40 A for 2 outputs, 80 A for 8 (draft figures)."],
    ["Terminals", "Outputs: Phoenix Contact push-in blocks (SPT 5, 41 A, wire up to 6 mm2). Crimp a ferrule on every wire. Battery positive: "
                  "one M8 stud. Ground: two M6 studs that also mount the board. Different sizes, so the battery lugs can't be fully swapped."],
    ["Layout", "Compact, in the style of the moto32: output terminals down one edge, a status light and printed label beside each, the switches "
               "in a row next to them, ground studs top and bottom, battery positive in a corner."],
    ["Status lights", "One RGB light per output: off, green = on, amber = warning, flashing red = retrying, red = locked off."],
    ["Temperature", "One sensor between the output switches, on every {RX} board. Always on GPIO 3."],
    ["Links", "CAN and LIN on the board, plus the ESP32's radio and Bluetooth."],
    ["ESP32", "Prototype: sockets for the ESP32-S3 DevKitC N16R8. Production: an ESP32-S3-WROOM-1U module soldered on, with an outside "
              "antenna, potted in heat-conducting compound with the switches on metal."],
    ["Starting up", "Every board must start by itself after a power cut. A resistor holds the BOOT pin high and a capacitor holds the chip in reset until the supply "
                    "is steady (on the draft drawings). A watchdog chip then restarts the board after about 12 seconds if the firmware ever stops or fails to start (drawn, not built). "
                    "The same goes on the {TX} board."],
    ["Starters", "The board only switches the solenoid or relay coil. On heavy vehicles it drives a small starter relay, which drives the solenoid."],
    ["Check", "Someone experienced with automotive power electronics reviews the circuit and layout before ordering."],
], [0.18, 0.82])
st += [h2("Current limits and faults", "PLANNED")]
st += bullets([
    "Each output has its own current limit, set in the app. The firmware measures the current and switches off above the limit.",
    "After a fault the board retries a few times. If it keeps faulting, that output locks off and the app shows <b>Output faulty</b>. "
    "The other outputs keep working.",
    "A locked output gets one fresh try each time the vehicle starts.",
    "The starter never retries by itself: it locks on the first fault until start is pressed again.",
])
st += [h2("Heat protection", "PLANNED")]
st += [P("Two things work together. The <b>sensor</b> says how hot the board is now, including sun and engine heat. The <b>current "
        "maths</b> says how much heat each output is making, so the board can see trouble coming before the sensor feels it.")]
st += table(["Stage", "What the board does"], [
    ["1. Warm", "<b>Thermal derating.</b> Auxiliary outputs that can be turned down, such as heated grips, are eased back. Lights of the outputs making the heat go amber, and the app warns."],
    ["2. Hot", "<b>Load shedding.</b> Starts switching off auxiliary functions, to reduce power draw and heat soak. One at a time, in the order set in the app."],
    ["3. Too hot", "All auxiliary functions are off. <b>Essential</b> outputs stay on, with an urgent warning in the app."],
    ["Last resort", "The switch chip's own overheat cut-out. It works without the firmware, and is the only thing that can turn an essential output off for heat."],
], [0.18, 0.82])
st += bullets([
    "<b>Essential:</b> headlight, ignition, brake lights, indicators and anything the engine needs to run, such as a fuel pump. "
    "<b>Auxiliary:</b> everything else, such as light bars, heated grips and accessory power.",
    "The app fills this in from the feature, and asks for custom outputs. It can be changed per output.",
    "This is about heat only. Current limits still apply to essential outputs, because a short circuit can start a fire.",
    "Whenever it happens, the app shows <b>Load shedding: switching off auxiliary functions</b> and the reason (heat soak), with which ones are off and the board temperature. "
    "It stays in the app's history afterwards, so it isn't missed if nobody was looking.",
    "Auxiliary outputs switched off for heat come back once the board has cooled properly, not the moment it dips under the limit. The starter never comes back by itself.",
    "If the sensor fails or comes loose, the app says so and the board falls back to the current maths with lower limits.",
])
st += [h2("Learning each output", "PLANNED")]
st += bullets([
    "The board learns how fast each output heats up and cools down, and what each load normally draws, on that vehicle.",
    "<b>Learning can only make the board act earlier, never later.</b> The fixed limits always apply.",
    "Unusual current gives a warning, such as \"Horn drawing more than usual, check the wiring\". It doesn't switch anything off by itself.",
    "It needs several normal runs before it warns, and it doesn't learn from faults.",
    "One sensor covers the whole board, so each output's temperature is an estimate. It's learned best when an output runs on its own.",
    "What it has learned is saved sparingly, to look after the memory. It can be cleared per output after changing a load.",
])
st += [h2("In the app: output health", "PLANNED")]
st += [P("A card for each output: on or off, current now, what it normally draws, its limit, estimated temperature, and any warning or "
        "fault in plain words. The board's measured temperature sits at the top. Also here: current limits, which outputs are auxiliary and the order they switch off, "
        "clear a locked output, and forget what's been learned.")]
st += [P("The app should know each {VEH} board by name (2-output, 8-output), so its output, current and temperature pins are already "
        "filled in and nobody has to pick them.")]

# ---------------------------------------------------------------- 7 input board
st += [h1("7. {VEH} input board ({TX})", "PLANNED")]
st += [P("A small sealed board, about the size of a matchbox, in or near the headlight. It only reads switches and sensors and sends messages. Wires come "
         "straight out of the potting to be spliced into the loom. Not drawn yet.")]
st += table(["Item", "Decision"], [
    ["Inputs", "20 on a motorcycle: 12 dry switches, 2 fast pulse inputs, 5 gauge inputs that can also be plain switches, and 1 spare switch."],
    ["Power", "9 to 36 V, with every input protected to 36 V plus spikes. It must keep running while a 12 V battery dips during cranking."],
    ["Links", "Bluetooth for phones, LIN and CAN to the other boards. On a newer bike the CAN port only listens to the bike, and the boards use LIN."],
    ["Starting up", "The same watchdog chip, BOOT resistor and reset delay as the output boards, from the first drawing. If either board fails to start, it restarts itself. "
                    "All 20 inputs still fit."],
    ["Trucks", "Their own input board later, with more inputs and proper terminals, on the same circuit."],
], [0.18, 0.82])
st += [h2("Input types and wiring rules", "PLANNED")]
st += [P("<b>Dry switch inputs:</b> every switch input is marked <b>\"Dry switch: connects to ground, no voltage\"</b> wherever the app "
         "shows how to wire it, with a warning not to connect 12 V or 24 V. A switch that feeds voltage has to have that wire taken off first. Same wording on the "
         "product label and wiring guide.")]
st += [P("Every other kind of input gets its own rule, shown in the app as soon as it's chosen, and on the label and wiring guide:")]
st += table(["Input", "Rule shown"], [
    ["Dry switch", "Connects to ground, no voltage. Never connect 12 V or 24 V."],
    ["Fine gauge (2 inputs: gear, 1 spare)", "0 to 5 V sensor wire, about seven times finer detail. Anything higher just reads as full."],
    ["Wide gauge (3 inputs: temperature, fuel, 1 spare)", "Signal or sensor wire on a 12 V or 24 V vehicle. Never more than 36 V. Not for powering anything."],
    ["Wheel speed", "Wheel sensor signal wire only. Power the sensor from the {TX}'s own sensor wire."],
    ["Engine revs", "Tacho wire or the low-voltage side of the ignition coil only. <b>Never the spark plug lead.</b>"],
], [0.3, 0.7])
st += bullets([
    "Changing an input's use changes its rule, and the app asks for a tick to say it's been read before saving.",
    "<b>One {TX} input design for 12 V and 24 V vehicles</b>: 9-36 V supply, three gauge inputs that read 0-36 V, two that read 0-5 V in finer detail, and every input protected to 36 V plus vehicle spikes. Switch inputs are still wired dry; the protection is for mistakes.",
    "For a gauge the app also asks how it's wired, then calibrates it (click through each gear, or read empty and full). <b>Reads a voltage:</b> can share the wire with the bike's "
    "own gauge, so that gauge keeps working. <b>Sensor on its own</b> (resistance to ground): the old gauge has to come off.",
    "<b>The app says what each input is for.</b> Every input shows its type (switch only, fast pulses, fine gauge or wide gauge), its range and what it suits. Gauge inputs have a "
    "\"Use as\" drop-down: gauge or plain switch. If a fine input sits at its maximum, the app suggests moving that wire to a wide one.",
    "<b>Find a wire [PLANNED]:</b> power the {TX}, open Find a wire, and touch any loose input wire to ground. The app shows which input it is, its colour, its range and what it can be "
    "used for, with a button to set it up there and then. Only for loose input wires: never a wire already joined to the vehicle, which could be live. Power, ground, "
    "sensor power and the link wires are told apart by colour, not by touching.",
    "The app can export a list of what each input was set up as, with its wire colour, to keep with the vehicle.",
    "<b>Bluetooth antenna [PLANNED]:</b> a tiny whip, about 31 mm, sticking out of the potted {TX}. It has to stand clear of metal and stay out of the taped loom.",
    "Final limits go on the label only once the circuit is designed and tested.",
])
st += [h2("Wire colours, motorcycle", "PLANNED")]
st += [P("Every wire has its own. Solid colours are power, ground and the links; inputs are striped "
         "(main colour / stripe), with a shared main colour for similar jobs. No input uses red or black as its main colour. "
         "The exact colours are a proposal until the wire is chosen.")]
st += table(['Solid wire', 'Colour', 'Solid wire', 'Colour'], [
    ['12 V power, main and Ratlock', 'Red', 'CAN L', 'Green'],
    ['Ground, main and Ratlock', 'Black', 'LIN, main and Ratlock', 'Blue'],
    ['CAN H', 'Yellow', 'Wheel sensor power', 'Pink'],
], [0.3, 0.2, 0.3, 0.2])
st += table(['Input', 'Colour', 'Input', 'Colour'], [
    ['1. Left indicator', 'Green / black', '11. Side stand', 'Grey / white'],
    ['2. Right indicator', 'Green / white', '12. Oil pressure', 'Grey / blue'],
    ['3. Horn', 'Purple / white', '13. Wheel speed', 'Pink / black'],
    ['4. Headlight', 'Yellow / black', '14. Engine revs', 'Pink / white'],
    ['5. High beam', 'Blue / white', '15. Gear position', 'White / black'],
    ['6. Brake', 'Brown / white', '16. Engine temperature', 'White / red'],
    ['7. Start', 'Purple / black', '17. Fuel level', 'White / blue'],
    ['8. Heated grips', 'Purple / yellow', '18. Spare (fine gauge)', 'Orange / black'],
    ['9. Clutch', 'Grey / black', '19. Spare (wide gauge)', 'Orange / white'],
    ['10. Neutral', 'Grey / green', '20. Spare (switch only)', 'Orange / blue'],
], [0.3, 0.2, 0.3, 0.2])

# ---------------------------------------------------------------- 8 open
st += [h1("8. Unlock to start, and Ratlock", "PROPOSED")]
st += [P("Being worked out, <b>not to be built yet</b>. The ignition powers the boards up as normal, but the start button does "
         "nothing until the rider unlocks it. Then press start.")]
st += [h2("Ways to unlock", "PROPOSED")]
st += table(["Step", "What the rider does"], [
    ["Secret sequence", "The bike's own switches, built the same way as Ghost Start."],
    ["NFC card", "Taps a secure card or tag on the Ratlock reader."],
    ["Phone and thumbprint", "Opens {VEH} Ride and uses their thumbprint. Needs Bluetooth, which is off until an earlier step turns it on."],
    ["Phone as a card", "Option: taps the phone on Ratlock like a card. Key kept in the phone's secure chip, thumbprint before every tap, "
                        "fresh challenge each time. Android; iPhone to be checked."],
], [0.24, 0.76])
st += bullets([
    "<b>One chain, set by the owner.</b> Pick one step, or stack several in order. The last one unlocks the starter. For example: "
    "card only; sequence, then thumbprint; or sequence, then card, then thumbprint.",
    "<b>A step can just turn Bluetooth on</b>, ready for the thumbprint. Until then nobody can see the bike over Bluetooth.",
    "<b>Every step has a time limit.</b> If it runs out, it goes back to locked and starts again from step one. No penalty and no lockout.",
    "<b>Backup:</b> for a flat phone or lost card, a second, longer secret sequence on the bike's switches unlocks the starter by itself.",
])
st += [h2("Ratlock: the NFC reader", "PROPOSED")]
st += [P("A tiny sealed module of our own, separate from the {TX}. Inside: the NFC reader and its antenna, a small microcontroller and "
         "a LIN chip. Three wires to the {TX}: power, ground and LIN, with a sealed plug or bare wires to solder. Paired with the "
         "{TX} like any other board. It uses secure cards (MIFARE DESFire type), never just a card's ID number, because those can be copied. "
         "The board is <b>still to be designed</b>: notes are in <i>hardware/ratlock</i>.")]
st += [h2("To decide", "PROPOSED")]
st += bullets([
    "<b>While riding:</b> suggested rule: unlocking only ever controls the starter. Nothing here can stop a running engine, and a "
    "stall must restart without unlocking again.",
    "<b>When it locks again:</b> ignition off, or some time after.",
    "<b>Where the secret part happens:</b> suggested in the {TX}, with Ratlock only passing messages, so there are no keys in the module on the outside of the bike.",
    "<b>Cards:</b> how they're added and removed, how many, and what happens when one is lost.",
    "<b>The {TX} board</b> comes first: Ratlock needs a LIN port with power on it.",
])

# ---------------------------------------------------------------- 9 speed
st += [h1("9. Speed sensor and calibration", "PLANNED")]
st += [P("The {TX} reads a wheel sensor as one of its inputs, works out the speed and sends it to the other boards, ready for a "
         "dash later. Not built yet.")]
st += bullets([
    "<b>Sensor:</b> a small pulse sensor by the wheel that sees a magnet or the steel brake disc bolts go past, or the bike's own "
    "electronic speed sensor. Three wires: power, ground and signal.",
    "<b>The sensor does the speed, not GPS.</b> GPS lags, drops out in tunnels, and would need the phone connected on every ride.",
])
st += [h2("Calibration, under Tools in the app", "PLANNED")]
st += bullets([
    "<b>{VEH} only.</b> Calibration shows under Tools when the connected board is a vehicle board, and never on any other {B} board.",
    "<b>Tools, then Calibration.</b> Tap Start, put the phone away, and ride normally for about a minute. The phone sends its GPS speed to "
    "the {TX} over Bluetooth, and the {TX} works out how far the bike goes per pulse. No measuring the tyre or counting bolts.",
    "<b>Hands off while riding.</b> It finishes by itself and buzzes. The result is shown once stopped, to save or throw away.",
    "<b>Only good readings count:</b> steady speed, a strong GPS fix, no hard braking or accelerating. Not enough of them: it says so and "
    "keeps the old setting.",
    "<b>By hand too:</b> type in the tyre size and pulses per turn.",
    "<b>Do it again</b> after changing tyres, wheels or the sensor.",
])
st += [h2("To work out", "PROPOSED")]
st += bullets([
    "The sensor input has to count fast pulses, so it can't use the same slow filtering as a switch. Plan for it, and a power feed for the sensor, when the {TX} is designed.",
    "Bluetooth is normally off while riding: it has to stay on just for the calibration run.",
    "Check the road rules on speedo accuracy (reading low is generally not allowed) before this is used as a bike's main speedo.",
])

# ---------------------------------------------------------------- 10 tilt tray
st += [h1("10. {VEH} Tilt Tray", "PLANNED")]
st += [P("A tilt tray can need 16 inputs on its own, so it gets its own profile on its own board in the truck's group, "
        "set up from the same app. Later.")]

# ---------------------------------------------------------------- 11 display
st += [h1("11. Display", "FUTURE")]
st += [P("A very small instrument display for the handlebar, run by the {TX}. A long-term idea: nothing is designed, and nothing is committed.")]
st += bullets([
    "<b>One cable, few wires.</b> The {TX} already reads the speed sensor, engine speed, gear, indicators and warning switches, so the display "
    "needs no sensor wiring of its own. Power, ground and LIN.",
    "<b>LIN carries numbers, not pictures.</b> LIN is slow (about 20 kbit/s, 8 bytes a message), so a small microcontroller in the display "
    "draws everything and the {TX} only sends the values. Aim for about 20 updates a second.",
    "<b>LED dot matrix first.</b> A grid of bright LEDs and a driver chip is simple, and readable in full sun. About 250 LEDs "
    "in a housing around 60 x 22 x 13 mm is a proven size for this kind of instrument. A round LCD with a backlight is the alternative, for a larger classic dial.",
    "<b>What it shows:</b> speed, engine speed, gear, indicators, high beam, neutral, oil pressure, and faults from the boards.",
])
st += [h2("To work out", "FUTURE")]
st += bullets([
    "Sealing, vibration, and dimming at night.",
    "What it shows if the link drops: clearly no reading, never an old speed.",
    "Road rules for a main speedo and for warning lights, as in section 9.",
    "Whether the {TX} has room on its LIN port for the output boards, Ratlock and a display together.",
])

merged = []
for f in st:
    if isinstance(f, Paragraph) and f.style.name in ("h1", "h2"):
        merged.append(CondPageBreak((60 if f.style.name == "h1" else 40) * mm))
    merged.append(f)
doc.multiBuild(merged)
print("wrote", OUT)
