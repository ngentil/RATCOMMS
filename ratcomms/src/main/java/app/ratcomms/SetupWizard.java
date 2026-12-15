package app.ratcomms;

import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;

/**
 * Step-by-step board setup: probe → role → inputs → outputs → link, group & security →
 * wiring → review & save. Each step is one screen with Back / Next.
 */
class SetupWizard {
    private static final int ROLE_SENDER = 0, ROLE_RECEIVER = 1, ROLE_BOTH = 2, ROLE_VEHICLE = 3;
    private static final String[] ROLE_NAMES = {"Sender", "Receiver", "Transceiver", "Vehicle"};   // stored: keep
    /** What people see for each role. */
    static final String[] ROLE_SHOWN = {"RatTX", "RatRX", "RatTRX", "Ratwire"};
    static final String[] ROLE_TAGS = {"TX", "RX", "TRX", "RW"};

    /** The name to show for a stored role ("Sender" -> "RatTX"); unknown roles pass through. */
    static String shownRole(String stored) {
        for (int i = 0; i < ROLE_NAMES.length; i++) if (ROLE_NAMES[i].equals(stored)) return ROLE_SHOWN[i];
        return stored;
    }
    private static final String[] IN_KINDS = {"Not used", "Push button / switch to GND", "Voltage in (3.3 V)", "No pull (has its own resistor)"};
    private static final String[] OUT_KINDS = {"Not used", "Relay, switches on HIGH", "Relay, switches on LOW (most cheap modules)"};
    private static final String[] MODES = {"Follow (on while the input is on)", "Pulse (on for a set time)", "Toggle (each press flips it)"};

    private final MainActivity a;
    private final Boards.Board bd;
    private final String nodeId;

    private JSONObject probe;                      // reply to "probe"
    private int role = ROLE_SENDER;
    private final Map<Integer, Integer> inKind = new LinkedHashMap<>();   // pin -> IN_KINDS index
    private final Map<Integer, Integer> outKind = new LinkedHashMap<>();  // pin -> OUT_KINDS index
    private final Map<Integer, String> pinName = new LinkedHashMap<>();
    private int groupSel = -1;                     // index in store groups, or -1 = new group
    private String newGroupName = "";
    private boolean encrypt = true;
    private String boardName = "";
    /** Per output pin: {src node, src ch, mode, ms, invert(0/1)} or null. */
    private final Map<Integer, String[]> wiring = new LinkedHashMap<>();
    private int step;
    // card reader / keypad (Wiegand)
    private boolean wgOn;
    private int wgD0 = -1, wgD1 = -1, wgMs = 1000;
    // wired link (UART / RS232 through MAX3232 modules), per board
    private boolean wiredOn, wiredOnly;
    private int wiredTx = 17, wiredRx = 18, wiredBaud = 115200;
    private static final int[] BAUDS = {9600, 19200, 38400, 57600, 115200};
    private String wgCodes = "";   // comma separated; "" = keep what the board has
    // vehicle profile (Vehicle.BRAND)
    private int vType;
    private final Set<String> vOn = new LinkedHashSet<>();
    private final Vehicle.Settings vs = new Vehicle.Settings();
    private final Map<String, Integer> vInPin = new LinkedHashMap<>(), vOutPin = new LinkedHashMap<>();
    private final Map<String, Boolean> vOutLow = new LinkedHashMap<>();
    private final List<Vehicle.Custom> vCustom = new ArrayList<>();

    SetupWizard(MainActivity a) {
        this.a = a;
        Boards.Board b = Boards.byId(a.info.optString("board"));
        bd = b != null ? b : Boards.ALL[0];
        nodeId = a.info.optString("node");
        prefill();
        Vehicle.setCustom(vCustom);
    }

    void start() { runProbe(); }

    // ================= state from what the board / phone already has =================

    private void prefill() {
        JSONObject g = a.store.groupOf(nodeId);
        JSONObject st = g == null ? null : Store.boardIn(g, nodeId);
        JSONObject cur = a.info.optJSONObject("config");
        JSONArray gs = a.store.groups();
        for (int i = 0; i < gs.length(); i++)
            if (g != null && g.optString("id").equals(gs.optJSONObject(i).optString("id"))) groupSel = i;
        if (groupSel < 0 && gs.length() > 0) groupSel = 0;
        if (st != null) boardName = st.optString("name");
        else if (cur != null) boardName = cur.optString("name");
        JSONArray ins = cur == null ? null : cur.optJSONArray("inputs");
        JSONArray outs = cur == null ? null : cur.optJSONArray("outputs");
        JSONArray map = cur == null ? null : cur.optJSONArray("map");
        boolean hasIn = ins != null && ins.length() > 0, hasOut = outs != null && outs.length() > 0;
        String r = st != null ? st.optString("role") : "";
        JSONObject veh = st == null ? null : st.optJSONObject("vehicle");
        if (r.equals("Vehicle") && veh != null) {
            role = ROLE_VEHICLE;
            vType = veh.optInt("type");
            JSONArray fs = veh.optJSONArray("features");
            for (int i = 0; fs != null && i < fs.length(); i++) vOn.add(fs.optString(i));
            vs.read(veh.optJSONObject("settings"));
            JSONArray cu = veh.optJSONArray("custom");
            for (int i = 0; cu != null && i < cu.length(); i++) vCustom.add(Vehicle.Custom.from(cu.optJSONObject(i)));
            JSONObject ip = veh.optJSONObject("in_pins"), op = veh.optJSONObject("out_pins"), ol = veh.optJSONObject("out_low");
            for (java.util.Iterator<String> it = ip == null ? null : ip.keys(); it != null && it.hasNext(); ) { String k = it.next(); vInPin.put(k, ip.optInt(k)); }
            for (java.util.Iterator<String> it = op == null ? null : op.keys(); it != null && it.hasNext(); ) { String k = it.next(); vOutPin.put(k, op.optInt(k)); }
            for (java.util.Iterator<String> it = ol == null ? null : ol.keys(); it != null && it.hasNext(); ) { String k = it.next(); vOutLow.put(k, ol.optBoolean(k)); }
        } else if (r.equals("Receiver") || r.equals("Output")) role = ROLE_RECEIVER;
        else if (r.equals("Transceiver") || r.equals("Both")) role = ROLE_BOTH;
        else if (hasIn && hasOut) role = ROLE_BOTH;
        else if (hasOut) role = ROLE_RECEIVER;
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            String pull = x.optString("pull", "up");
            inKind.put(x.optInt("pin"), pull.equals("down") ? 2 : pull.equals("none") ? 3 : 1);
            pinName.put(x.optInt("pin"), x.optString("name"));
        }
        for (int i = 0; outs != null && i < outs.length(); i++) {
            JSONObject x = outs.optJSONObject(i);
            int pin = x.optInt("pin");
            outKind.put(pin, x.optBoolean("active_low") ? 2 : 1);
            pinName.put(pin, x.optString("name"));
            for (int k = 0; map != null && k < map.length(); k++) {
                JSONObject m = map.optJSONObject(k);
                if (m.optInt("out") != x.optInt("ch")) continue;
                String md = m.optString("mode");
                wiring.put(pin, new String[]{m.optString("src"), String.valueOf(m.optInt("in")),
                        String.valueOf(md.equals("pulse") ? 1 : md.equals("toggle") ? 2 : 0),
                        String.valueOf(m.optInt("ms", 1000)), m.optBoolean("invert") ? "1" : "0"});
                break;
            }
        }
        if (cur != null && cur.has("encrypt")) encrypt = cur.optBoolean("encrypt", true);
        JSONObject w = cur == null ? null : cur.optJSONObject("wiegand");
        if (w != null) { wgOn = true; wgD0 = w.optInt("d0"); wgD1 = w.optInt("d1"); wgMs = w.optInt("ms", 1000); }
        JSONObject wr = cur == null ? null : cur.optJSONObject("wired");
        if (wr != null && wr.optInt("tx", -1) >= 0) {
            wiredOn = true;
            wiredTx = wr.optInt("tx");
            wiredRx = wr.optInt("rx");
            wiredBaud = wr.optInt("baud", 115200);
            wiredOnly = "none".equals(cur.optString("link"));
        }
    }

    private boolean wantsInputs() { return role != ROLE_RECEIVER; }
    private boolean wantsOutputs() { return role != ROLE_SENDER; }

    // ================= steps =================

    private static final int S_FOUND = 0, S_ROLE = 1, S_IN = 2, S_OUT = 3, S_WG = 4, S_LINK = 5, S_WIRE = 6, S_SAVE = 7;

    private void show(int s) {
        // skip steps that don't apply to this role, in the direction we're going
        int dir = s >= step ? 1 : -1;
        while (((s == S_IN || s == S_WG) && !wantsInputs()) || ((s == S_OUT || s == S_WIRE) && !wantsOutputs())
                || (role == ROLE_VEHICLE && (s == S_WG || s == S_WIRE))) s += dir;
        step = s;
        a.page.removeAllViews();
        if (role == ROLE_VEHICLE && s == S_IN) { vehicleFeatures(); return; }
        if (role == ROLE_VEHICLE && s == S_OUT) { vehiclePins(); return; }
        switch (s) {
            case S_FOUND: found(); break;
            case S_ROLE: role(); break;
            case S_IN: inputs(); break;
            case S_OUT: outputs(); break;
            case S_WG: reader(); break;
            case S_LINK: link(); break;
            case S_WIRE: wire(); break;
            default: review(); break;
        }
    }

    private void nav(String next, Runnable beforeNext) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        a.page.addView(row, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout l = new LinearLayout(a), r = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        r.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1);
        half.setMargins(0, 0, 4 * a.dp, 0);
        row.addView(l, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, -2, 1);
        half2.setMargins(4 * a.dp, 0, 0, 0);
        row.addView(r, half2);
        a.button(l, step == S_FOUND ? "Cancel" : "Back", v -> {
            if (beforeNext != null) beforeNext.run();
            if (step == S_FOUND) a.boardPage(); else show(step - 1);
        }).setAlpha(0.7f);
        a.button(r, next, v -> {
            if (beforeNext != null) beforeNext.run();
            show(step + 1);
        });
    }

    private void header(String t, String sub) {
        TextView st = a.text(a.page, "Step " + (step + 1) + " of 8", 12, false);
        st.setAlpha(0.6f);
        a.title(t);
        if (sub != null) a.text(a.page, sub, 14, false);
    }

    // ---------- 0: probe ----------

    private void runProbe() {
        a.progressPage("Checking the board", "Looking at its pins and radios…");
        a.busy = true;
        a.bg.execute(() -> {
            JSONObject r = null;
            try { r = a.node.cmd("probe", 2500); } catch (Exception ignored) {}
            final JSONObject fr = r;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (a.node == null) { a.home(); return; }
                probe = fr != null && fr.optBoolean("ok") ? fr : new JSONObject();
                step = S_FOUND;
                show(S_FOUND);
                if (fr == null) a.toastPage("This board's firmware is too old to check its pins. Update the firmware for the full check.");
            });
        });
    }

    private String state(int pin) {
        JSONArray ps = probe.optJSONArray("pins");
        for (int i = 0; ps != null && i < ps.length(); i++)
            if (ps.optJSONObject(i).optInt("pin") == pin) return ps.optJSONObject(i).optString("state");
        return "";
    }

    private static String stateText(String s) {
        switch (s) {
            case "low": return "something holds it LOW (closed switch to GND?)";
            case "high": return "something holds it HIGH (a module's input or a signal?)";
            case "odd": return "unusual reading";
            default: return "";
        }
    }

    private void found() {
        header("What this board has", null);
        LinearLayout c = a.card();
        JSONObject i = a.info;
        a.text(c, bd.shown(), 17, true);
        if (!Boards.discreet) {
            a.text(c, i.optString("chip") + " · " + (i.optLong("flash") >> 20) + " MB flash · "
                    + (i.optLong("psram") > 0 ? (i.optLong("psram") >> 20) + " MB PSRAM" : "no PSRAM"), 14, false);
            a.text(c, a.port != null ? "USB: " + a.port.chipName() : "Connected over Bluetooth", 14, false);
        } else {
            a.text(c, a.port != null ? "Connected by cable" : "Connected over Bluetooth", 14, false);
        }
        if (!Boards.discreet) a.text(c, bd.ledPin < 0 ? "Status light: not used on this board"
                : "Status light: GPIO " + bd.ledPin + (bd.ledType.equals("rgb") ? " (colour)" : ""), 14, false);
        String lora = probe.optString("lora", a.info.optString("lora", ""));
        a.text(c, lora.isEmpty() ? "Long-range radio: none" : "Long-range radio: " + (Boards.discreet ? "present" : lora.toUpperCase() + " found"), 14, !lora.isEmpty());
        a.text(c, "Free pins: " + bd.pins.length, 14, false);

        List<String> wired = new ArrayList<>();
        for (int p : bd.pins) {
            String s = stateText(state(p));
            if (!s.isEmpty()) wired.add(bd.label(p) + ": " + s);
        }
        LinearLayout w = a.card();
        if (probe.length() == 0) a.text(w, "Pin check not available on this firmware.", 14, false);
        else if (wired.isEmpty()) a.text(w, "Nothing seems wired to the free pins yet.", 14, false);
        else {
            a.text(w, "Looks wired:", 15, true);
            for (String s : wired) a.text(w, "• " + s, 14, false);
        }
        nav("Next", null);
    }

    // ---------- 1: role ----------

    private void role() {
        header("What does this board do?", null);
        LinearLayout c = a.card();
        final RadioGroup rg = new RadioGroup(a);
        String[] desc = {
                "RatTX (sender): reads buttons, switches and sensors, and sends them",
                "RatRX (receiver): drives relays from what other boards send",
                "RatTRX (both): sends and receives; its own inputs can drive its own outputs too",
                "Vehicle (" + Vehicle.BRAND + "): motorbike, car or trailer: pick the features you want"};
        for (int k = 0; k < 4; k++) {
            RadioButton rb = new RadioButton(a);
            rb.setText(desc[k]);
            rb.setId(200 + k);
            rb.setTextColor(a.getColor(R.color.text));
            rb.setPadding(0, 8 * a.dp, 0, 8 * a.dp);
            rg.addView(rb);
        }
        rg.check(200 + role);
        c.addView(rg);
        nav("Next", () -> role = rg.getCheckedRadioButtonId() - 200);
    }

    // ---------- 2 / 3: pins ----------

    private void inputs() {
        if (inKind.isEmpty()) for (int p : bd.suggestIn) if (!outKind.containsKey(p)) inKind.put(p, 1);
        header("Inputs", "Suggested: push buttons on " + list(inKind.keySet()) + ". Change any pin below.");
        final List<Spinner> sp = new ArrayList<>();
        final List<EditText> names = new ArrayList<>();
        final List<Integer> pins = new ArrayList<>();
        LinearLayout c = a.card();
        int n = 0;
        for (int p : bd.pins) {
            if (outKind.containsKey(p) && wantsOutputs()) continue;
            pins.add(p);
            Integer k = inKind.get(p);
            if (k != null && k > 0) n++;
            pinRow(c, p, Arrays.asList(IN_KINDS), k == null ? 0 : k, k != null && k > 0 ? "IN" + n : "", sp, names);
        }
        nav("Next", () -> {
            inKind.clear();
            for (int j = 0; j < pins.size(); j++) {
                int k = sp.get(j).getSelectedItemPosition();
                if (k > 0) {
                    inKind.put(pins.get(j), k);
                    pinName.put(pins.get(j), names.get(j).getText().toString().trim());
                }
            }
        });
    }

    private void outputs() {
        if (outKind.isEmpty() && !a.foundRelays.isEmpty()) {   // from the relay finder
            for (Map.Entry<Integer, Integer> e : a.foundRelays.entrySet())
                if (!inKind.containsKey(e.getKey()) || !wantsInputs()) outKind.put(e.getKey(), e.getValue());
        }
        if (outKind.isEmpty()) for (int p : bd.suggestOut) if (!inKind.containsKey(p) || !wantsInputs()) outKind.put(p, 2);
        header("Outputs", "Suggested: relays on " + list(outKind.keySet())
                + ". Most cheap relay modules switch on LOW. Change any pin below.");
        final List<Spinner> sp = new ArrayList<>();
        final List<EditText> names = new ArrayList<>();
        final List<Integer> pins = new ArrayList<>();
        LinearLayout c = a.card();
        int n = 0;
        for (int p : bd.pins) {
            if (inKind.containsKey(p) && wantsInputs()) continue;
            pins.add(p);
            Integer k = outKind.get(p);
            if (k != null && k > 0) n++;
            pinRow(c, p, Arrays.asList(OUT_KINDS), k == null ? 0 : k, k != null && k > 0 ? "OUT" + n : "", sp, names);
        }
        nav("Next", () -> {
            outKind.clear();
            for (int j = 0; j < pins.size(); j++) {
                int k = sp.get(j).getSelectedItemPosition();
                if (k > 0) {
                    outKind.put(pins.get(j), k);
                    pinName.put(pins.get(j), names.get(j).getText().toString().trim());
                }
            }
        });
    }

    private void pinRow(LinearLayout c, int pin, List<String> kinds, int sel, String label,
                        List<Spinner> sp, List<EditText> names) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, 6 * a.dp, 0, 6 * a.dp);
        c.addView(row);
        String ex = bd.extras(pin), st = stateText(state(pin));
        a.text(row, bd.label(pin) + (label.isEmpty() ? "" : "  →  " + label), 15, true);
        if (!ex.isEmpty() || !st.isEmpty())
            a.text(row, (ex.isEmpty() ? "" : "can also do " + ex) + (!ex.isEmpty() && !st.isEmpty() ? " · " : "") + st, 12, false).setAlpha(0.7f);
        Spinner s = a.spinner(row, kinds, sel);
        String nm = pinName.get(pin);
        EditText e = a.edit(row, nm == null ? "" : nm, "Name (optional), e.g. Gate button");
        e.setVisibility(sel > 0 ? View.VISIBLE : View.GONE);
        s.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> av, View v, int pos, long id) {
                e.setVisibility(pos > 0 ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> av) {}
        });
        sp.add(s);
        names.add(e);
    }

    private String list(Iterable<Integer> pins) {
        StringBuilder s = new StringBuilder();
        for (int p : pins) s.append(s.length() > 0 ? ", " : "").append(bd.label(p));
        return s.length() == 0 ? "no pins" : s.toString();
    }

    // ---------- card reader / keypad ----------

    private void reader() {
        header("Card reader or keypad?", "Optional. A Wiegand reader or keypad wired to two pins. An allowed card or PIN "
                + "works like pressing input IN" + (inKind.size() + 1) + ", so receivers can open a gate or lock with it.");
        LinearLayout c = a.card();
        final CheckBox on = a.check(c, "This board has a card reader / keypad", wgOn);
        final List<Integer> pins = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int p : bd.pins) if (p < 100 && !inKind.containsKey(p) && !outKind.containsKey(p)) { pins.add(p); names.add(bd.label(p)); }
        final LinearLayout opts = new LinearLayout(a);
        opts.setOrientation(LinearLayout.VERTICAL);
        c.addView(opts);
        if (pins.size() < 2) {
            a.text(opts, "Not enough free direct pins left for a reader on this board.", 14, false);
            on.setChecked(false);
            on.setEnabled(false);
        }
        a.text(opts, "D0 (green wire)", 13, true);
        final Spinner d0 = a.spinner(opts, names, Math.max(0, pins.indexOf(wgD0)));
        a.text(opts, "D1 (white wire)", 13, true);
        final Spinner d1 = a.spinner(opts, names, pins.indexOf(wgD1) >= 0 ? pins.indexOf(wgD1) : Math.min(1, names.size() - 1));
        a.text(opts, "Most readers send 5 V: use a level shifter on D0/D1 (the pins take 3.3 V).", 12, false).setAlpha(0.7f);
        a.text(opts, "How long each allowed card counts as \"pressed\" (ms)", 13, true);
        final EditText ms = a.edit(opts, String.valueOf(wgMs), "1000");
        ms.setInputType(InputType.TYPE_CLASS_NUMBER);
        JSONObject cur = a.info.optJSONObject("config");
        int had = cur == null ? 0 : cur.optInt("codes_count");
        a.text(opts, "PIN codes (comma separated, end with # on the keypad)", 13, true);
        final EditText codes = a.edit(opts, wgCodes, had > 0 ? "leave empty to keep the " + had + " saved" : "e.g. 1234, 908070");
        codes.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        codes.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789, "));
        JSONObject g = groupSel >= 0 && groupSel < a.store.groups().length() ? a.store.groups().optJSONObject(groupSel) : null;
        int nCards = g == null ? 0 : a.store.cards(g.optString("id")).length();
        a.text(opts, nCards > 0 ? nCards + " cards from this group's list will be loaded." : "Add cards under the group's \"Access cards\" on the home screen.", 12, false).setAlpha(0.7f);
        opts.setVisibility(on.isChecked() ? View.VISIBLE : View.GONE);
        on.setOnCheckedChangeListener((b, v) -> opts.setVisibility(v ? View.VISIBLE : View.GONE));
        nav("Next", () -> {
            wgOn = on.isChecked() && pins.size() >= 2;
            if (wgOn) {
                wgD0 = pins.get(d0.getSelectedItemPosition());
                wgD1 = pins.get(d1.getSelectedItemPosition());
                if (wgD0 == wgD1) { wgOn = false; a.toastPage("D0 and D1 need different pins: reader left off."); }
            }
            try { wgMs = Math.max(100, Math.min(600000, Integer.parseInt(ms.getText().toString().trim()))); } catch (Exception ignored) {}
            wgCodes = codes.getText().toString().trim();
        });
    }

    // ---------- 4: link, group, security ----------

    private void link() {
        header("Link, group and security", null);
        final boolean hasLora = !probe.optString("lora", a.info.optString("lora", "")).isEmpty();

        LinearLayout g = a.card();
        a.text(g, "Group", 15, true);
        a.text(g, "Modules in the same group talk to each other, over the same link.", 13, false).setAlpha(0.7f);
        final JSONArray gs = a.store.groups();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < gs.length(); i++) {
            JSONObject x = gs.optJSONObject(i);
            names.add(x.optString("name") + "  ·  " + linkName(x.optString("link", "espnow"))
                    + (x.optBoolean("encrypt", true) ? "" : "  ·  unencrypted"));
        }
        names.add("New group…");
        final Spinner gsp = a.spinner(g, names, groupSel < 0 ? gs.length() : groupSel);
        final EditText gname = a.edit(g, newGroupName.isEmpty() ? "Group " + (gs.length() + 1) : newGroupName, "Group name, e.g. Front gate");

        // how the group talks (chosen once, when the group is made)
        final LinearLayout how = new LinearLayout(a);
        how.setOrientation(LinearLayout.VERTICAL);
        g.addView(how);
        a.text(how, "How it talks", 13, true);
        List<String> links = new ArrayList<>();
        links.add(direct());
        if (hasLora) { links.add("Long range (LoRa)"); links.add("Both (short and long range)"); }
        final Spinner lk = a.spinner(how, links, hasLora ? linkSel : 0);
        final LinearLayout lr = new LinearLayout(a);
        lr.setOrientation(LinearLayout.VERTICAL);
        how.addView(lr);
        a.text(lr, "Region", 13, true);
        final Spinner reg = a.spinner(lr, Arrays.asList(REGIONS), region);
        a.text(lr, "Range", 13, true);
        final Spinner rng = a.spinner(lr, Arrays.asList("Normal", "Longer (slower)", "Longest (slowest)", "Shorter (faster)"), rangeSel);
        final CheckBox full = a.check(lr, "Full power (22 dBm)", fullPower);
        a.text(lr, "Every module in the group uses these settings. Full power and custom frequencies are your "
                + "responsibility: check the radio rules where you install.", 12, false).setAlpha(0.7f);
        final TextView fixed = a.text(g, "", 13, false);
        fixed.setAlpha(0.8f);

        final CheckBox enc = a.check(g, "Encrypt everything this group sends (recommended)", encrypt);
        final TextView warn = a.text(g, "⚠ Without encryption anyone nearby can read and fake this group's signals. "
                + "Use it only for testing or non-security jobs. The module's light blinks amber instead of green.", 13, false);
        final Runnable upd = () -> {
            boolean isNew = gsp.getSelectedItemPosition() >= gs.length();
            gname.setVisibility(isNew ? View.VISIBLE : View.GONE);
            how.setVisibility(isNew ? View.VISIBLE : View.GONE);
            lr.setVisibility(isNew && lk.getSelectedItemPosition() > 0 ? View.VISIBLE : View.GONE);
            enc.setEnabled(isNew);
            if (!isNew) {
                JSONObject x = gs.optJSONObject(gsp.getSelectedItemPosition());
                enc.setChecked(x.optBoolean("encrypt", true));
                String l = x.optString("link", "espnow");
                fixed.setText("Talks over: " + linkName(l)
                        + (!l.equals("espnow") && !hasLora ? "\n⚠ This module has no long-range radio, so it can't join this group." : ""));
                fixed.setVisibility(View.VISIBLE);
            } else fixed.setVisibility(View.GONE);
            warn.setVisibility(enc.isChecked() ? View.GONE : View.VISIBLE);
        };
        android.widget.AdapterView.OnItemSelectedListener l = new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> av, View v, int pos, long id) { upd.run(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> av) {}
        };
        enc.setOnCheckedChangeListener((b, on) -> warn.setVisibility(on ? View.GONE : View.VISIBLE));
        gsp.setOnItemSelectedListener(l);
        lk.setOnItemSelectedListener(l);
        upd.run();

        // wired link: this board's own pins
        LinearLayout wc = a.card();
        a.text(wc, "Cable link (optional)", 15, true);
        final CheckBox won = a.check(wc, "Also talk to another module over a cable", wiredOn);
        final LinearLayout wo = new LinearLayout(a);
        wo.setOrientation(LinearLayout.VERTICAL);
        wc.addView(wo);
        final List<Integer> wp = new ArrayList<>();
        List<String> wn = new ArrayList<>();
        for (int p : bd.pins)
            if (p < 100 && !inKind.containsKey(p) && !outKind.containsKey(p) && !(wgOn && (p == wgD0 || p == wgD1))
                    && !(role == ROLE_VEHICLE && (vInPin.containsValue(p) || vOutPin.containsValue(p)))) { wp.add(p); wn.add(bd.label(p)); }
        if (wp.size() < 2) {
            a.text(wo, "Not enough free pins left for a cable link on this board.", 14, false);
            won.setChecked(false);
            won.setEnabled(false);
        }
        a.text(wo, "TX (sends: goes to the other module's RX)", 13, true);
        final Spinner wtx = a.spinner(wo, wn, Math.max(0, wp.indexOf(wiredTx)));
        a.text(wo, "RX (receives: from the other module's TX)", 13, true);
        final Spinner wrx = a.spinner(wo, wn, wp.indexOf(wiredRx) >= 0 ? wp.indexOf(wiredRx) : Math.min(1, wn.size() - 1));
        a.text(wo, "Speed", 13, true);
        List<String> bn0 = new ArrayList<>();
        int bsel = 4;
        for (int i = 0; i < BAUDS.length; i++) { bn0.add(BAUDS[i] + " baud" + (BAUDS[i] == 115200 ? " (short runs)" : BAUDS[i] == 9600 ? " (longest runs)" : "")); if (BAUDS[i] == wiredBaud) bsel = i; }
        final Spinner wbd = a.spinner(wo, bn0, bsel);
        final CheckBox wonly = a.check(wo, "Cable only (radio off)", wiredOnly);
        a.text(wo, "Join GND to GND as well. Pin to pin works up to about 1-2 m. For RS232 put a MAX3232 module "
                + "at each end: about 15 m, more at slow speeds. Both ends need the same speed.", 12, false).setAlpha(0.7f);
        wo.setVisibility(won.isChecked() ? View.VISIBLE : View.GONE);
        won.setOnCheckedChangeListener((b, v) -> wo.setVisibility(v ? View.VISIBLE : View.GONE));

        LinearLayout n = a.card();
        a.text(n, "Module name", 15, true);
        final EditText bn = a.edit(n, boardName.isEmpty() ? ROLE_SHOWN[role] + " " + nodeId.substring(4) : boardName, "e.g. Gate keypad");

        nav("Next", () -> {
            int sel = gsp.getSelectedItemPosition();
            groupSel = sel >= gs.length() ? -1 : sel;
            newGroupName = gname.getText().toString().trim();
            encrypt = enc.isChecked();
            boardName = bn.getText().toString().trim();
            linkSel = lk.getSelectedItemPosition();
            region = reg.getSelectedItemPosition();
            rangeSel = rng.getSelectedItemPosition();
            fullPower = full.isChecked();
            wiredOn = won.isChecked() && wp.size() >= 2;
            if (wiredOn) {
                wiredTx = wp.get(wtx.getSelectedItemPosition());
                wiredRx = wp.get(wrx.getSelectedItemPosition());
                wiredBaud = BAUDS[wbd.getSelectedItemPosition()];
                wiredOnly = wonly.isChecked();
                if (wiredTx == wiredRx) { wiredOn = false; a.toastPage("TX and RX need different pins: cable link left off."); }
            } else wiredOnly = false;
        });
    }

    // LoRa group settings (only for a new group)
    static final String[] REGIONS = {"Australia / NZ · 917.0 MHz", "Europe · 869.525 MHz", "USA / Canada · 915.0 MHz"};
    private static final float[] REGION_MHZ = {917.0f, 869.525f, 915.0f};
    private int linkSel, region, rangeSel;
    private boolean fullPower;

    static String linkName(String l) {
        return l.equals("lora") ? "long range" : l.equals("both") ? "short + long range" : "short range";
    }

    /** The link settings a new group gets from this wizard. */
    /** LoRa settings for a region (REGIONS) and range: 0 normal, 1 longer, 2 longest. */
    static JSONObject loraSettings(int region, int range) throws Exception {
        return new JSONObject().put("freq", REGION_MHZ[region]).put("power", region == 1 ? 14 : 17).put("sf", range == 1 ? 10 : range == 2 ? 12 : 9);
    }

    private JSONObject newLink() throws Exception {
        String l = linkSel == 1 ? "lora" : linkSel == 2 ? "both" : "espnow";
        JSONObject o = new JSONObject().put("link", l);
        if (!l.equals("espnow")) {
            int sf = rangeSel == 1 ? 10 : rangeSel == 2 ? 12 : rangeSel == 3 ? 7 : 9;
            int power = fullPower ? 22 : region == 1 ? 14 : 17;
            o.put("lora", new JSONObject().put("freq", REGION_MHZ[region]).put("power", power).put("sf", sf));
        }
        return o;
    }

    private static String direct() { return Boards.discreet ? "Direct link (no router)" : "ESP-NOW (direct, no router)"; }

    // ---------- 5: wiring ----------

    /** Inputs this board's outputs can follow: {node, ch, label}. */
    private List<String[]> sources() {
        List<String[]> l = new ArrayList<>();
        JSONArray gs = a.store.groups();
        if (groupSel >= 0 && groupSel < gs.length()) {
            JSONArray b = gs.optJSONObject(groupSel).optJSONArray("boards");
            for (int k = 0; b != null && k < b.length(); k++) {
                JSONObject x = b.optJSONObject(k);
                if (x.optString("node").equals(nodeId)) continue;
                JSONArray xi = x.optJSONArray("inputs");
                for (int j = 0; xi != null && j < xi.length(); j++) {
                    JSONObject in = xi.optJSONObject(j);
                    l.add(new String[]{x.optString("node"), String.valueOf(in.optInt("ch")),
                            x.optString("name") + ": " + in.optString("name", "IN" + in.optInt("ch"))});
                }
            }
        }
        if (role == ROLE_BOTH) {
            int n = 0;
            for (int p : inKind.keySet()) {
                n++;
                String nm = pinName.get(p);
                l.add(new String[]{nodeId, String.valueOf(n), "This board: " + (nm == null || nm.isEmpty() ? "IN" + n : nm)});
            }
        }
        return l;
    }

    private void wire() {
        header("What drives each output?", null);
        final List<String[]> src = sources();
        if (src.isEmpty()) {
            LinearLayout c = a.card();
            a.text(c, "No senders in this group yet. Set up the sender board first, then come back to this one. "
                    + "You can still save now; the outputs just stay off.", 14, false);
        }
        List<String> labels = new ArrayList<>();
        labels.add("Nothing yet");
        for (String[] s : src) labels.add(s[2]);

        final List<Integer> outs = new ArrayList<>(outKind.keySet());
        final List<Spinner> sSrc = new ArrayList<>(), sMode = new ArrayList<>();
        final List<EditText> sMs = new ArrayList<>();
        final List<CheckBox> sInv = new ArrayList<>();
        // Default: OUTn follows the n-th input of the first sender (a straight wire replacement).
        for (int i = 0; i < outs.size(); i++) {
            int pin = outs.get(i);
            String[] w = wiring.get(pin);
            int sel = 0;
            if (w != null) {
                for (int k = 0; k < src.size(); k++) if (src.get(k)[0].equals(w[0]) && src.get(k)[1].equals(w[1])) sel = k + 1;
            } else if (i < src.size() && !src.isEmpty()) {
                String first = src.get(0)[0];
                int count = 0;
                for (int k = 0; k < src.size(); k++) {
                    if (!src.get(k)[0].equals(first)) continue;
                    if (count == i) { sel = k + 1; break; }
                    count++;
                }
            }
            LinearLayout c = a.card();
            String nm = pinName.get(pin);
            a.text(c, "OUT" + (i + 1) + (nm == null || nm.isEmpty() ? "" : " · " + nm) + "  (" + bd.label(pin) + ")", 15, true);
            a.text(c, "Driven by", 12, false);
            sSrc.add(a.spinner(c, labels, sel));
            sMode.add(a.spinner(c, Arrays.asList(MODES), w == null ? 0 : Integer.parseInt(w[2])));
            EditText ms = a.edit(c, w == null ? "1000" : w[3], "Pulse length (ms)");
            ms.setInputType(InputType.TYPE_CLASS_NUMBER);
            sMs.add(ms);
            sInv.add(a.check(c, "Invert (act when the input turns off)", w != null && w[4].equals("1")));
        }
        nav("Next", () -> {
            wiring.clear();
            for (int i = 0; i < outs.size(); i++) {
                int s = sSrc.get(i).getSelectedItemPosition();
                if (s <= 0 || s > src.size()) continue;
                String ms = sMs.get(i).getText().toString().trim();
                wiring.put(outs.get(i), new String[]{src.get(s - 1)[0], src.get(s - 1)[1],
                        String.valueOf(sMode.get(i).getSelectedItemPosition()), ms.isEmpty() ? "1000" : ms,
                        sInv.get(i).isChecked() ? "1" : "0"});
            }
        });
    }

    // ---------- 6: review & save ----------

    private void review() {
        header("Check and save", null);
        LinearLayout c = a.card();
        a.text(c, boardName + "  ·  " + ROLE_SHOWN[role], 17, true);
        JSONArray gs = a.store.groups();
        String gn = groupSel >= 0 && groupSel < gs.length() ? gs.optJSONObject(groupSel).optString("name") : newGroupName + " (new)";
        a.text(c, "Group: " + gn + (encrypt ? " · encrypted" : " · NOT encrypted"), 14, false);
        JSONArray gsr = a.store.groups();
        String linkNow = groupSel >= 0 && groupSel < gsr.length() ? gsr.optJSONObject(groupSel).optString("link", "espnow")
                : linkSel == 1 ? "lora" : linkSel == 2 ? "both" : "espnow";
        a.text(c, "Link: " + (wiredOn && wiredOnly ? "cable only" : linkName(linkNow) + (wiredOn ? " + cable" : "")), 14, false);
        if (wiredOn) a.text(c, "Cable: TX " + bd.label(wiredTx) + ", RX " + bd.label(wiredRx) + " at " + wiredBaud + " baud", 14, false);
        if (role == ROLE_VEHICLE) {
            a.text(c, Vehicle.BRAND + " · " + Vehicle.TYPES[vType] + " · " + vOn.size() + " features", 14, true);
            for (String id : Vehicle.needed(vOn, true)) a.text(c, "IN  " + bd.label(vInPin.get(id)) + " = " + Vehicle.IN.get(id).name, 13, false);
            for (String id : Vehicle.needed(vOn, false)) a.text(c, "OUT " + bd.label(vOutPin.get(id)) + " = " + Vehicle.OUT.get(id).name, 13, false);
            a.button(a.page, "Save to board", v -> save());
            a.button(a.page, "Back", v -> show(step - 1)).setAlpha(0.7f);
            return;
        }
        if (wantsInputs()) {
            int n = 0;
            for (Map.Entry<Integer, Integer> e : inKind.entrySet()) {
                n++;
                a.text(c, "IN" + n + " = " + bd.label(e.getKey()) + ", " + IN_KINDS[e.getValue()].toLowerCase() + label(e.getKey()), 14, false);
            }
        }
        if (wantsOutputs()) {
            int n = 0;
            List<String[]> src = sources();
            for (Map.Entry<Integer, Integer> e : outKind.entrySet()) {
                n++;
                String[] w = wiring.get(e.getKey());
                String by = "nothing yet";
                if (w != null) for (String[] s : src) if (s[0].equals(w[0]) && s[1].equals(w[1])) by = s[2];
                a.text(c, "OUT" + n + " = " + bd.label(e.getKey()) + label(e.getKey()) + " ← " + by, 14, false);
            }
        }
        a.button(a.page, "Save to board", v -> save());
        a.button(a.page, "Back", v -> show(step - 1)).setAlpha(0.7f);
    }

    // ---------- the cinematic link sequence (every step is real) ----------

    private void link(JSONObject conf, JSONObject board, JSONObject existing, String newName, boolean reader) {
        a.stopLive();
        a.busy = true;
        final boolean ble = a.viaBle() && !a.node.claiming();   // signed service mode: no group changes
        final Sequence sq = new Sequence(a, reader ? "Arming" : "Linking");
        a.bg.execute(() -> {
            String err = null;
            JSONObject grp = existing;
            String partner = null;
            boolean encOn = true;
            try {
                // 1. the key
                if (ble) {
                    sq.step("Signing with the group key", 8);
                    sq.done("changes signed for this module only");
                } else if (grp == null) {
                    sq.step("Generating encryption key", 6);
                    grp = a.store.newGroup(newName, encrypt);
                    JSONObject nl = newLink();
                    grp.put("link", nl.getString("link"));
                    if (nl.has("lora")) grp.put("lora", nl.getJSONObject("lora"));
                    a.store.putGroup(grp);
                    sq.done("256-bit key generated");
                    sq.step("Securing key on this device", 14);
                    sq.done("key sealed in the phone's hardware keystore");
                } else {
                    sq.step("Unlocking group key", 10);
                    a.store.key(grp);
                    sq.done("key unlocked from the phone's keystore");
                }
                encOn = grp.optBoolean("encrypt", true);
                if (!ble) {
                    conf.put("group", grp.getString("id"));
                    conf.put("key", a.store.key(grp));
                }
                conf.put("channel", grp.optInt("channel", 1));
                conf.put("encrypt", encOn);
                String gl = grp.optString("link", "espnow");
                conf.put("link", wiredOn && wiredOnly ? "none" : gl);
                if (!gl.equals("espnow")) {
                    JSONObject lo = grp.optJSONObject("lora");
                    if (lo == null) lo = new JSONObject().put("freq", 917.0).put("power", 17).put("sf", 9);
                    conf.put("lora", lo);
                }

                // 2. the module takes it
                sq.step("Transferring configuration", 25);
                JSONObject r = a.node.send(new JSONObject().put("cmd", "config").put("config", conf), 4000);
                if (r == null) throw new Exception("The module didn't answer.");
                if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The module refused the settings."));
                sq.done("configuration stored on the module");
                if (conf.has("wired")) {
                    JSONObject w = conf.getJSONObject("wired");
                    sq.step("Opening cable link", 30);
                    sq.done("cable on TX " + bd.label(w.optInt("tx")) + " / RX " + bd.label(w.optInt("rx")) + " at " + w.optInt("baud") + " baud");
                }
                String cl = conf.optString("link");
                if (cl.equals("lora") || cl.equals("both")) {
                    JSONObject lo = conf.getJSONObject("lora");
                    sq.step("Tuning long-range radio", 32);
                    sq.done(String.format(java.util.Locale.ROOT, "long range on %.3f MHz", lo.optDouble("freq")));
                }
                if (encOn) {
                    sq.step("Enabling encryption · AES-256", 40);
                    sq.done("encryption active");
                } else {
                    sq.step("Encryption off", 40);
                    sq.note("test mode: signals are not encrypted");
                }

                // 3. prove it
                sq.step("Running self-test", 55);
                JSONObject t = a.node.send(new JSONObject().put("cmd", "selftest"), 3000);
                if (t == null || !t.optBoolean("ok")) {
                    sq.note("self-test not available on this firmware (update it)");
                } else {
                    if (t.optBoolean("roundtrip")) sq.done(encOn ? "encryption verified" : "messaging verified");
                    else sq.note("ENCRYPTION CHECK FAILED");
                    if (encOn) {
                        if (t.optBoolean("tamper") && t.optBoolean("wrong_key") && t.optBoolean("other_group"))
                            sq.done("tamper protection verified");
                        else sq.note("TAMPER CHECK FAILED");
                    }
                    if (t.optBoolean("replay")) sq.done("replay protection verified");
                    else sq.note("REPLAY CHECK FAILED");
                }

                // 4. card reader
                if (reader) {
                    sq.step("Arming card reader", 66);
                    sq.done("card reader armed");
                    int n = t == null ? conf.optJSONArray("cards") == null ? 0 : conf.optJSONArray("cards").length() : t.optInt("cards");
                    sq.step("Loading access credentials", 74);
                    sq.done(n + " credential" + (n == 1 ? "" : "s") + " loaded");
                }

                // 5. hear a partner (only if this group has other modules)
                String gid = grp.getString("id");
                JSONArray others = grp.optJSONArray("boards");
                boolean anyOther = false;
                for (int i = 0; others != null && i < others.length(); i++)
                    if (!nodeId.equals(others.optJSONObject(i).optString("node"))) anyOther = true;
                if (anyOther) {
                    sq.step("Listening for partner", 82);
                    a.node.send(new JSONObject().put("cmd", "survey").put("on", true).put("clear", true), 2000);
                    long end = System.currentTimeMillis() + 14000;
                    while (partner == null && System.currentTimeMillis() < end) {
                        Thread.sleep(800);
                        JSONObject p = a.node.cmd("peers", ble ? 4000 : 1500);
                        JSONArray h = p == null ? null : p.optJSONArray("heard");
                        for (int i = 0; h != null && i < h.length(); i++) {
                            JSONObject x = h.getJSONObject(i);
                            if (!gid.equals(x.optString("group")) || nodeId.equals(x.optString("node")) || x.optDouble("age", 99) > 8) continue;
                            JSONObject ob = Store.boardIn(grp, x.optString("node"));
                            String nm = ob != null ? ob.optString("name") : "Module " + x.optString("node");
                            String q = SurveyPage.quality(x.optInt("avg", x.optInt("rssi")));
                            partner = nm;
                            sq.done(nm + " found · signal " + q + (encOn ? " · encrypted" : ""));
                            break;
                        }
                    }
                    a.node.send(new JSONObject().put("cmd", "survey").put("on", false), 1500);
                    if (partner == null) sq.note("partner not heard yet (is it powered?)");
                }
                sq.step("Complete", 100);
                a.store.putBoard(gid, board);
                a.backupSoon();
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fe = err;
            final String fp = partner;
            final boolean fenc = encOn;
            final String gname = grp == null ? newName : grp.optString("name");
            if (fe != null) sq.note(fe);
            sq.finish(() -> {
                a.busy = false;
                a.boardPage();
                if (fe != null) { a.toastPage("Didn't finish: " + fe); return; }
                String detail = fp != null ? fp + "  →  " + boardName : boardName + "  →  " + gname;
                a.moment(reader ? "ARMED" : "LINKED", detail + (fenc ? "  ·  AES-256" : "  ·  unencrypted"));
            });
        });
    }

    private String label(int pin) {
        String n = pinName.get(pin);
        return n == null || n.isEmpty() ? "" : " (" + n + ")";
    }

    private void save() {
        try {
            JSONArray gs = a.store.groups();
            final JSONObject grp = groupSel < 0 || groupSel >= gs.length() ? null : gs.getJSONObject(groupSel);  // null = new group
            final String newName = newGroupName.isEmpty() ? "Group " + (gs.length() + 1) : newGroupName;
            if (a.viaBle() && !a.node.claiming()) {
                JSONObject now = a.store.groupOf(nodeId);
                if (grp == null || now == null || !now.optString("id").equals(grp.optString("id"))) {
                    a.toastPage("Moving a board to another group needs the USB cable.");
                    return;
                }
            }

            JSONObject conf = new JSONObject();
            conf.put("name", boardName);
            conf.put("role", ROLE_TAGS[role]);   // end of its Bluetooth name
            conf.put("link", "espnow");
            conf.put("led", new JSONObject().put("pin", bd.ledPin).put("type", bd.ledType).put("active_low", bd.ledLow));
            JSONArray ia = new JSONArray(), oa = new JSONArray(), ma = new JSONArray(), sIn = new JSONArray(), sOut = new JSONArray();
            if (role == ROLE_VEHICLE) { saveVehicle(conf, grp, newName); return; }
            if (wantsInputs()) {
                int n = 0;
                for (Map.Entry<Integer, Integer> e : inKind.entrySet()) {
                    n++;
                    int k = e.getValue();
                    String nm = pinName.get(e.getKey());
                    if (nm == null || nm.isEmpty()) nm = "IN" + n;
                    ia.put(new JSONObject().put("ch", n).put("pin", e.getKey())
                            .put("pull", k == 1 ? "up" : k == 2 ? "down" : "none").put("active_low", k == 1 || k == 3).put("name", nm));
                    sIn.put(new JSONObject().put("ch", n).put("name", nm).put("pin", e.getKey()).put("kind", IN_KINDS[k].toLowerCase()));
                }
            }
            if (wantsOutputs()) {
                int n = 0;
                for (Map.Entry<Integer, Integer> e : outKind.entrySet()) {
                    n++;
                    String nm = pinName.get(e.getKey());
                    if (nm == null || nm.isEmpty()) nm = "OUT" + n;
                    oa.put(new JSONObject().put("ch", n).put("pin", e.getKey()).put("active_low", e.getValue() == 2).put("name", nm));
                    JSONObject so = new JSONObject().put("ch", n).put("name", nm).put("pin", e.getKey());
                    String[] wv = wiring.get(e.getKey());
                    if (wv != null) for (String[] src : sources()) if (src[0].equals(wv[0]) && src[1].equals(wv[1])) so.put("driven", src[2]);
                    sOut.put(so);
                    String[] w = wiring.get(e.getKey());
                    if (w == null) continue;
                    int mode = Integer.parseInt(w[2]);
                    int ms = 1000;
                    try { ms = Integer.parseInt(w[3]); } catch (Exception ignored) {}
                    ma.put(new JSONObject().put("src", w[0]).put("in", Integer.parseInt(w[1])).put("out", n)
                            .put("mode", mode == 1 ? "pulse" : mode == 2 ? "toggle" : "follow")
                            .put("ms", Math.max(50, Math.min(ms, 600000))).put("invert", w[4].equals("1")));
                }
            }
            conf.put("inputs", ia).put("outputs", oa).put("map", ma);
            if (wiredOn) conf.put("wired", new JSONObject().put("tx", wiredTx).put("rx", wiredRx).put("baud", wiredBaud));
            JSONObject wgRec = null;
            if (wantsInputs() && wgOn) {
                int ch = ia.length() + 1;
                wgRec = new JSONObject().put("d0", wgD0).put("d1", wgD1).put("ch", ch).put("ms", wgMs);
                conf.put("wiegand", wgRec);
                conf.put("cards", grp == null ? new JSONArray() : Store.cardUids(a.store.cards(grp.getString("id"))));
                if (!wgCodes.isEmpty()) {
                    JSONArray cs = new JSONArray();
                    for (String c : wgCodes.split("[ ,]+")) if (!c.isEmpty()) cs.put(c);
                    conf.put("codes", cs);
                }
                sIn.put(new JSONObject().put("ch", ch).put("name", "Card reader (allowed card or PIN)"));
            }
            final JSONObject board = new JSONObject().put("node", nodeId).put("name", boardName).put("role", ROLE_NAMES[role])
                    .put("board", bd.id).put("inputs", sIn).put("outputs", sOut).put("updated", System.currentTimeMillis());
            if (wgRec != null) board.put("wiegand", wgRec);
            link(conf, board, grp, newName, wgRec != null);
        } catch (Exception e) {
            a.toastPage("Couldn't save: " + e.getMessage());
        }
    }

    // ================= vehicle profiles =================

    private void vehicleFeatures() {
        header(Vehicle.BRAND + " vehicle", "Pick the vehicle, then tick what you want. Everything is optional.");
        LinearLayout t = a.card();
        a.text(t, "Vehicle", 15, true);
        final Spinner ts = a.spinner(t, Arrays.asList(Vehicle.TYPES), vType);
        final LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        a.page.addView(list);
        final Map<String, CheckBox> boxes = new LinkedHashMap<>();
        final Runnable draw = () -> {
            list.removeAllViews();
            boxes.clear();
            String group = null;
            LinearLayout c = null;
            for (Vehicle.Feature f : Vehicle.forType(ts.getSelectedItemPosition())) {
                if (!f.group.equals(group)) {
                    group = f.group;
                    c = new LinearLayout(a);
                    c.setOrientation(LinearLayout.VERTICAL);
                    c.setBackground(Cine.box(Cine.CARD, Cine.LINE, 6 * a.dp, Math.max(1, a.dp / 2 + 1)));
                    c.setPadding(16 * a.dp, 12 * a.dp, 16 * a.dp, 12 * a.dp);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                    lp.bottomMargin = 12 * a.dp;
                    list.addView(c, lp);
                    a.text(c, group, 15, true);
                }
                CheckBox cb = a.check(c, f.name, vOn.contains(f.id));
                boxes.put(f.id, cb);
                if (f.help != null) a.text(c, f.help, 12, false).setAlpha(0.65f);
            }
        };
        ts.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> av, View v, int pos, long id) {
                if (pos != vType) { vType = pos; vOn.clear(); vs.stalk = pos == 1; }
                draw.run();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> av) {}
        });
        draw.run();

        // custom features: as many as the board has free pins for (each takes one input and one output)
        LinearLayout cu = a.card();
        a.text(cu, "Custom features", 15, true);
        a.text(cu, "Your own: a switch and an output, doing what you pick. Each one uses 2 of this board's "
                + bd.pins.length + " free pins.", 12, false).setAlpha(0.7f);
        for (int i = 0; i < vCustom.size(); i++) {
            final int k = i;
            Vehicle.Custom c = vCustom.get(i);
            a.text(cu, (c.name.isEmpty() ? "Custom " + (i + 1) : c.name) + "  ·  " + Vehicle.CUSTOM_ACTIONS[c.action]
                    + (c.timed() ? " (" + c.seconds + " s)" : ""), 14, false);
            a.button(cu, "Remove", v -> { keepTicks(boxes, ts); vCustom.remove(k); Vehicle.setCustom(vCustom); vehicleFeatures(); }).setAlpha(0.7f);
        }
        final EditText cName = a.edit(cu, "", "Name, e.g. Spotlight, Siren, Rear camera");
        final Spinner cAct = a.spinner(cu, Arrays.asList(Vehicle.CUSTOM_ACTIONS), 0);
        final EditText cSec = a.edit(cu, "5", "Seconds (for timed ones)");
        cSec.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        a.button(cu, "+ Add custom feature", v -> {
            int pinsUsed = (Vehicle.needed(vOn, true).size() + Vehicle.needed(vOn, false).size());
            if (pinsUsed + 2 > bd.pins.length) { a.toastPage("This board has no free pins left for another one."); return; }
            if (Vehicle.needed(vOn, true).size() >= 16 || Vehicle.needed(vOn, false).size() >= 16) {
                a.toastPage("A board takes 16 inputs and 16 outputs at most."); return;
            }
            keepTicks(boxes, ts);
            Vehicle.Custom c = new Vehicle.Custom();
            c.name = cName.getText().toString().trim();
            c.action = cAct.getSelectedItemPosition();
            try { c.seconds = Math.max(1, Math.min(3600, Integer.parseInt(cSec.getText().toString().trim()))); } catch (Exception e) { c.seconds = 5; }
            vCustom.add(c);
            Vehicle.setCustom(vCustom);
            vehicleFeatures();
        });

        LinearLayout st = a.card();
        a.text(st, "Settings", 15, true);
        a.text(st, "Indicator switches", 13, true);
        final Spinner sk = a.spinner(st, Arrays.asList("Push buttons (press on, press off)", "Switch / stalk (on while switched)"), vs.stalk ? 1 : 0);
        a.text(st, "Indicator flashes per minute (road rules: 60-120)", 13, true);
        final int[] fl = {60, 75, 90, 105, 120};
        final Spinner sf = a.spinner(st, Arrays.asList("60", "75", "90", "105", "120"), idx(fl, vs.flashPerMin, 2));
        a.text(st, "Indicators turn themselves off after", 13, true);
        final int[] ca = {0, 10, 20, 30, 60};
        final Spinner sc = a.spinner(st, Arrays.asList("Never", "10 s", "20 s", "30 s", "60 s"), idx(ca, vs.cancelS, 2));
        a.text(st, "Brake light quick flashes", 13, true);
        final int[] bf = {2, 3, 4, 6, 8};
        final Spinner sb = a.spinner(st, Arrays.asList("2", "3", "4", "6", "8"), idx(bf, vs.brakeFlashes, 2));
        a.text(st, "Hidden kill code: quick presses", 13, true);
        final int[] kp = {3, 4, 5, 6, 7, 8};
        final Spinner sp = a.spinner(st, Arrays.asList("3", "4", "5", "6", "7", "8"), idx(kp, vs.killPresses, 2));
        a.text(st, "Heater levels", 13, true);
        final int[] lv = {2, 3, 4};
        final Spinner sl = a.spinner(st, Arrays.asList("2", "3", "4"), idx(lv, vs.levels, 1));
        a.text(st, "Interior light stays on for", 13, true);
        final int[] co = {10, 20, 30, 60};
        final Spinner so = a.spinner(st, Arrays.asList("10 s", "20 s", "30 s", "60 s"), idx(co, vs.courtesyS, 1));
        a.text(st, "Follow-me-home light stays on for", 13, true);
        final int[] fm = {15, 30, 60, 120};
        final Spinner sm = a.spinner(st, Arrays.asList("15 s", "30 s", "60 s", "2 min"), idx(fm, vs.followMeS, 1));
        a.text(st, "Inputs from a 12 V vehicle need a 12 V to 3.3 V input module (optocoupler); outputs go through relays "
                + "or automotive MOSFET modules. Nothing here touches brakes or steering.", 12, false).setAlpha(0.7f);

        nav("Next", () -> {
            vType = ts.getSelectedItemPosition();
            vOn.clear();
            for (Map.Entry<String, CheckBox> e : boxes.entrySet()) if (e.getValue().isChecked()) vOn.add(e.getKey());
            for (int i = 0; i < vCustom.size(); i++) vOn.add("custom_" + i);
            vs.stalk = sk.getSelectedItemPosition() == 1;
            vs.flashPerMin = fl[sf.getSelectedItemPosition()];
            vs.cancelS = ca[sc.getSelectedItemPosition()];
            vs.brakeFlashes = bf[sb.getSelectedItemPosition()];
            vs.killPresses = kp[sp.getSelectedItemPosition()];
            vs.levels = lv[sl.getSelectedItemPosition()];
            vs.courtesyS = co[so.getSelectedItemPosition()];
            vs.followMeS = fm[sm.getSelectedItemPosition()];
        });
    }

    /** Keeps the ticks (and custom features) when the page is redrawn. */
    private void keepTicks(Map<String, CheckBox> boxes, Spinner ts) {
        vType = ts.getSelectedItemPosition();
        vOn.clear();
        for (Map.Entry<String, CheckBox> e : boxes.entrySet()) if (e.getValue().isChecked()) vOn.add(e.getKey());
    }

    private static int idx(int[] vals, int v, int dflt) {
        for (int i = 0; i < vals.length; i++) if (vals[i] == v) return i;
        return dflt;
    }

    private void vehiclePins() {
        List<String> ins = Vehicle.needed(vOn, true), outs = Vehicle.needed(vOn, false);
        header("Which pin is which?", ins.size() + " inputs and " + outs.size() + " outputs. Change any pin below.");
        List<String> probs = Vehicle.problems(vOn);
        if (vOn.isEmpty()) probs.add("Nothing ticked yet: go back and pick some features.");
        if (ins.size() + outs.size() > bd.pins.length)
            probs.add("That needs " + (ins.size() + outs.size()) + " pins; this board has " + bd.pins.length + " free.");
        Map<String, Integer> ci = new LinkedHashMap<>(), co = new LinkedHashMap<>();
        for (int i = 0; i < ins.size(); i++) ci.put(ins.get(i), i + 1);
        for (int i = 0; i < outs.size(); i++) co.put(outs.get(i), i + 1);
        int nMap = Vehicle.build(nodeId, vOn, vs, ci, co).length();
        if (nMap > 40) probs.add("That's " + nMap + " links; a board holds 40. Untick a few features.");
        if (!probs.isEmpty()) {
            LinearLayout w = a.card();
            for (String p : probs) a.text(w, "⚠ " + p, 14, false);
        }
        // default pins: keep earlier choices, fill the rest in order
        List<Integer> free = new ArrayList<>();
        for (int p : bd.pins) free.add(p);
        Set<Integer> taken = new LinkedHashSet<>();
        for (String id : ins) if (vInPin.containsKey(id) && free.contains(vInPin.get(id)) && taken.add(vInPin.get(id))) { } else vInPin.remove(id);
        for (String id : outs) if (vOutPin.containsKey(id) && free.contains(vOutPin.get(id)) && taken.add(vOutPin.get(id))) { } else vOutPin.remove(id);
        for (String id : ins) if (!vInPin.containsKey(id)) for (int p : free) if (taken.add(p)) { vInPin.put(id, p); break; }
        for (String id : outs) if (!vOutPin.containsKey(id)) for (int p : free) if (taken.add(p)) { vOutPin.put(id, p); break; }

        List<String> names = new ArrayList<>();
        for (int p : free) names.add(bd.label(p));
        final Map<String, Spinner> si = new LinkedHashMap<>(), so = new LinkedHashMap<>(), sLow = new LinkedHashMap<>();
        if (!ins.isEmpty()) {
            LinearLayout c = a.card();
            a.text(c, "Inputs (switch or button to GND)", 15, true);
            for (String id : ins) {
                a.text(c, Vehicle.IN.get(id).name, 13, true);
                Integer p = vInPin.get(id);
                si.put(id, a.spinner(c, names, p == null ? 0 : Math.max(0, free.indexOf(p))));
            }
        }
        if (!outs.isEmpty()) {
            LinearLayout c = a.card();
            a.text(c, "Outputs", 15, true);
            for (String id : outs) {
                a.text(c, Vehicle.OUT.get(id).name, 13, true);
                Integer p = vOutPin.get(id);
                so.put(id, a.spinner(c, names, p == null ? 0 : Math.max(0, free.indexOf(p))));
                Boolean low = vOutLow.get(id);
                sLow.put(id, a.spinner(c, Arrays.asList("Switches on HIGH (MOSFET module / relay)", "Switches on LOW (most cheap relay boards)"),
                        low != null && low ? 1 : 0));
            }
        }
        nav("Next", () -> {
            for (Map.Entry<String, Spinner> e : si.entrySet()) vInPin.put(e.getKey(), free.get(e.getValue().getSelectedItemPosition()));
            for (Map.Entry<String, Spinner> e : so.entrySet()) vOutPin.put(e.getKey(), free.get(e.getValue().getSelectedItemPosition()));
            for (Map.Entry<String, Spinner> e : sLow.entrySet()) vOutLow.put(e.getKey(), e.getValue().getSelectedItemPosition() == 1);
        });
    }

    private void saveVehicle(JSONObject conf, JSONObject grp, String newName) throws Exception {
        List<String> probs = Vehicle.problems(vOn);
        if (vOn.isEmpty()) probs.add("Nothing is ticked.");
        List<String> ins = Vehicle.needed(vOn, true), outs = Vehicle.needed(vOn, false);
        Set<Integer> used = new LinkedHashSet<>();
        for (String id : ins) if (!used.add(vInPin.get(id))) probs.add(bd.label(vInPin.get(id)) + " is used twice.");
        for (String id : outs) if (!used.add(vOutPin.get(id))) probs.add(bd.label(vOutPin.get(id)) + " is used twice.");
        if (wiredOn && (used.contains(wiredTx) || used.contains(wiredRx))) probs.add("The cable link pins are also used by the vehicle.");
        if (!probs.isEmpty()) { a.toastPage(probs.get(0)); return; }
        Map<String, Integer> ci = new LinkedHashMap<>(), co = new LinkedHashMap<>();
        JSONArray ia = new JSONArray(), oa = new JSONArray(), sIn = new JSONArray(), sOut = new JSONArray();
        for (int i = 0; i < ins.size(); i++) {
            String id = ins.get(i);
            ci.put(id, i + 1);
            String nm = Vehicle.IN.get(id).name;
            ia.put(new JSONObject().put("ch", i + 1).put("pin", vInPin.get(id)).put("pull", "up").put("active_low", true).put("name", nm));
            sIn.put(new JSONObject().put("ch", i + 1).put("name", nm).put("pin", vInPin.get(id)).put("kind", "switch to gnd"));
        }
        for (int i = 0; i < outs.size(); i++) {
            String id = outs.get(i);
            co.put(id, i + 1);
            String nm = Vehicle.OUT.get(id).name;
            boolean low = Boolean.TRUE.equals(vOutLow.get(id));
            oa.put(new JSONObject().put("ch", i + 1).put("pin", vOutPin.get(id)).put("active_low", low).put("name", nm));
            sOut.put(new JSONObject().put("ch", i + 1).put("name", nm).put("pin", vOutPin.get(id)));
        }
        JSONArray ma = Vehicle.build(nodeId, vOn, vs, ci, co);
        conf.put("inputs", ia).put("outputs", oa).put("map", ma);
        if (wiredOn) conf.put("wired", new JSONObject().put("tx", wiredTx).put("rx", wiredRx).put("baud", wiredBaud));
        JSONObject ip = new JSONObject(), op = new JSONObject(), ol = new JSONObject();
        for (String id : ins) ip.put(id, vInPin.get(id));
        for (String id : outs) { op.put(id, vOutPin.get(id)); ol.put(id, Boolean.TRUE.equals(vOutLow.get(id))); }
        JSONArray cuj = new JSONArray();
        for (Vehicle.Custom c : vCustom) cuj.put(c.json());
        JSONObject veh = new JSONObject().put("brand", Vehicle.BRAND).put("type", vType).put("features", new JSONArray(vOn)).put("custom", cuj)
                .put("settings", vs.json()).put("in_pins", ip).put("out_pins", op).put("out_low", ol);
        final JSONObject board = new JSONObject().put("node", nodeId).put("name", boardName).put("role", ROLE_NAMES[role])
                .put("board", bd.id).put("inputs", sIn).put("outputs", sOut).put("vehicle", veh).put("updated", System.currentTimeMillis());
        link(conf, board, grp, newName, false);
    }
}
