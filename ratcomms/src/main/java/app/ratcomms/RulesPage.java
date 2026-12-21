package app.ratcomms;

import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The Rules page (agreed 21 Dec 2026, firmware 0.36.0), in the Board menu: this board's rules in words, changed or
 * added one at a time, and the readings this board takes. It sits beside the setup flow, not in it: "What does the
 * RX switch on?" still writes the rules, and a preset's rules can be changed here afterwards. Not on vehicles.
 * The words and checks are in Rules (tested on the PC).
 */
final class RulesPage extends LivePage {
    /** An input a rule can use: a real input, the input sequence, or a reading. */
    private static final class Src {
        String node, name, unit = "";
        int ch;
        boolean reading;
    }

    private final String me;
    private final List<Src> srcs = new ArrayList<>();
    private final List<Integer> outs = new ArrayList<>();
    private final List<String> outNames = new ArrayList<>();
    private JSONArray map, analog;
    private JSONArray readings;   // the latest from the board's status
    private Runnable cur = this::list;
    private boolean onList = true;

    RulesPage(MainActivity a) {
        super(a);
        me = a.info.optString("node");
        load();
    }

    /** The Rules page is for every job but vehicles: Ratwire stays as it is (Nathan, 21 Dec 2026). */
    static boolean offered(MainActivity a) {
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        JSONObject rec = g == null ? null : Store.boardIn(g, a.info.optString("node"));
        return a.info.optJSONObject("config") != null && !ComboPage.isVehicle(rec);
    }

    private JSONObject cfg() { return a.info.optJSONObject("config"); }

    /** The Board menu's line under Rules. */
    static String line(MainActivity a) {
        JSONObject cfg = a.info.optJSONObject("config");
        JSONArray m = cfg == null ? null : cfg.optJSONArray("map");
        int n = m == null ? 0 : m.length();
        return n == 0 ? "What this board's outputs do, in words" : n + (n == 1 ? " rule" : " rules") + ": see them in words, change or add one";
    }

    private void load() {
        srcs.clear();
        outs.clear();
        outNames.clear();
        JSONObject cfg = cfg();
        map = cfg == null || cfg.optJSONArray("map") == null ? new JSONArray() : cfg.optJSONArray("map");
        analog = cfg == null || cfg.optJSONArray("analog") == null ? new JSONArray() : cfg.optJSONArray("analog");
        addInputs(me, cfg == null ? null : cfg.optJSONArray("inputs"), analog, "");
        JSONObject si = cfg == null ? null : cfg.optJSONObject("seq_in");
        if (si != null && si.optInt("ch") > 0) add(me, si.optInt("ch"), ComboPage.INPUT_SEQ + " sequence", false, "");
        JSONObject g = a.store.groupOf(me);
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String n = b.optString("node");
            if (n.equals(me)) continue;
            addInputs(n, b.optJSONArray("inputs"), b.optJSONArray("analog"), " (" + boardName(n) + ")");
        }
        // Anything the rules already use that this phone doesn't know by name.
        for (int i = 0; i < map.length(); i++) {
            JSONObject e = map.optJSONObject(i);
            if (src(e.optString("src"), e.optInt("in")) == null)
                add(e.optString("src"), e.optInt("in"), (Rules.reading(e.optInt("in")) ? "Reading " : "Input ") + e.optInt("in") + " (" + boardName(e.optString("src")) + ")",
                        Rules.reading(e.optInt("in")), "");
        }
        JSONArray os = cfg == null ? null : cfg.optJSONArray("outputs");
        for (int i = 0; os != null && i < os.length(); i++) {
            JSONObject o = os.optJSONObject(i);
            outs.add(o.optInt("ch"));
            outNames.add(o.optString("name").isEmpty() ? "Output " + o.optInt("ch") : o.optString("name"));
        }
    }

    private void addInputs(String node, JSONArray ins, JSONArray an, String suffix) {
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            add(node, x.optInt("ch"), (x.optString("name").isEmpty() ? "Input " + x.optInt("ch") : x.optString("name")) + suffix, false, "");
        }
        for (int i = 0; an != null && i < an.length(); i++) {
            JSONObject x = an.optJSONObject(i);
            add(node, x.optInt("ch"), (x.optString("name").isEmpty() ? "Reading " + x.optInt("ch") : x.optString("name")) + suffix, true, x.optString("unit"));
        }
    }

    private void add(String node, int ch, String name, boolean reading, String unit) {
        if (src(node, ch) != null) return;
        Src s = new Src();
        s.node = node;
        s.ch = ch;
        s.name = name;
        s.reading = reading;
        s.unit = unit;
        srcs.add(s);
    }

    private Src src(String node, int ch) {
        for (Src s : srcs) if (s.node.equalsIgnoreCase(node) && s.ch == ch) return s;
        return null;
    }

    private String boardName(String node) {
        JSONObject g = a.store.groupOf(me);
        JSONObject b = g == null ? null : Store.boardIn(g, node);
        String n = b == null ? "" : b.optString("name");
        return n.isEmpty() ? "board " + node : n;
    }

    private String outName(int ch) {
        int i = outs.indexOf(ch);
        return i >= 0 ? outNames.get(i) : "Output " + ch;
    }

    private final Rules.Names names = new Rules.Names() {
        public String input(String node, int ch) { Src s = src(node, ch); return s == null ? "Input " + ch : s.name; }
        public String output(int ch) { return outName(ch); }
        public String unit(String node, int ch) { Src s = src(node, ch); return s == null ? "" : s.unit; }
    };

    private boolean fwNew() {
        String fw = a.info.optString("fw");
        return Fw.parse(fw) != null && Fw.compare(fw, Rules.FW) >= 0;
    }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        cur.run();
    }

    private void to(Runnable r) { cur = r; onList = false; show(); }

    // ---------- the list ----------

    private void list() {
        onList = true;
        a.title("Rules");
        dim(a.page, "What this board's outputs do, in words. Change one, or add your own. The setup questions still work as before.");
        if (!fwNew()) {
            TextView t = a.text(a.page, "Update this board's firmware to " + Rules.FW + " or newer for held-for times, time of day, readings "
                    + "and \"while an output is on\". Plain rules can still be changed.", 14, true);
            t.setTextColor(MainActivity.AMBER_TEXT);
        } else {
            dim(a.page, Rules.clockWords(a.info.optJSONObject("time"), a.info.optBoolean("rules_wait_clock")));
        }
        LinearLayout l = a.list();
        if (outs.isEmpty()) dim(a.page, "This board has no outputs, so it has no rules of its own. Its inputs and readings can be used by the boards that switch things.");
        for (int i = 0; i < map.length(); i++) {
            final int k = i;
            a.row(l, "Rule " + (i + 1), Rules.words(map.optJSONObject(i), names), v -> to(() -> edit(k)));
        }
        if (!outs.isEmpty() && map.length() < Rules.MAX) a.mainButton(a.page, "Add a rule", v -> to(() -> edit(-1)));
        dim(a.page, "Running this board's setup again puts the preset's rules back in place of these.");

        JSONArray an = a.info.optJSONObject("terminals") == null ? null : a.info.optJSONObject("terminals").optJSONArray("analog");
        if (fwNew() && ((an != null && an.length() > 0) || analog.length() > 0)) {
            a.sub("Readings");
            dim(a.page, "Voltage or 4-20 mA on this board's analogue pins, sent to the group as they change. Rules on any board can use them.");
            String note = Rules.linkNote(a.info.optJSONArray("links"));
            if (note != null) dim(a.page, note);
            LinearLayout r = a.list();
            for (int i = 0; i < analog.length(); i++) {
                final int k = i;
                JSONObject x = analog.optJSONObject(i);
                a.row(r, x.optString("name", "Reading " + x.optInt("ch")), readingLine(x), v -> to(() -> readingEdit(k)));
            }
            if (analog.length() < 8 && Rules.freeReading(analog) > 0) a.button(a.page, "Add a reading", v -> to(() -> readingEdit(-1)));
            pollReadings();
        }
        a.back(a::boardMenu);
    }

    private String readingLine(JSONObject x) {
        String now = "";
        for (int i = 0; readings != null && i < readings.length(); i++) {
            JSONObject r = readings.optJSONObject(i);
            if (r.optString("node").equalsIgnoreCase(me) && r.optInt("ch") == x.optInt("ch")) now = "Now " + Rules.level(r.optInt("v"), x.optString("unit")) + " · ";
        }
        return now + (x.optString("kind").equals("ma") ? "4-20 mA" : "Voltage") + " on pin " + x.optInt("pin");
    }

    /** The latest readings, once, from the board's status. */
    private void pollReadings() {
        if (readings != null) return;
        work(() -> {
            try {
                JSONObject st = a.node.cmd("status", 1500);
                readings = st == null || st.optJSONArray("readings") == null ? new JSONArray() : st.optJSONArray("readings");
                a.runOnUiThread(() -> { if (a.live == this && onList) show(); });
            } catch (Exception ignored) {}
        });
    }

    // ---------- one rule ----------

    private void edit(final int k) {
        final JSONObject e;
        try { e = k >= 0 ? new JSONObject(map.optJSONObject(k).toString()) : new JSONObject().put("mode", "follow").put("ms", 1000).put("invert", false); }
        catch (Exception x) { a.failed(x.getMessage()); return; }
        a.title(k >= 0 ? "Rule " + (k + 1) : "New rule");
        final boolean neu = fwNew();
        LinearLayout c = a.card();

        a.text(c, "When", 15, true);
        final List<String> srcNames = new ArrayList<>();
        final List<Src> shown = new ArrayList<>();
        for (Src s : srcs) if (neu || !s.reading) { shown.add(s); srcNames.add(s.name + (s.reading ? " (reading)" : "")); }
        if (shown.isEmpty()) { dim(c, "No inputs this board can use yet. Set up the TX first."); a.back(() -> to(this::list)); return; }
        int sel = 0;
        for (int i = 0; i < shown.size(); i++) if (shown.get(i).node.equalsIgnoreCase(e.optString("src")) && shown.get(i).ch == e.optInt("in")) sel = i;
        final Spinner input = a.spinner(c, srcNames, sel);

        final LinearLayout digital = new LinearLayout(a), value = new LinearLayout(a);
        digital.setOrientation(LinearLayout.VERTICAL);
        value.setOrientation(LinearLayout.VERTICAL);
        c.addView(digital);
        c.addView(value);
        String g = e.optString("gesture");
        int st = g.equals("short") ? 1 : g.equals("long") ? 2 : g.equals("multi") ? 3 : 0;
        final Spinner how = a.spinner(digital, java.util.Arrays.asList(Rules.STATE_NAMES), st);
        final EditText presses = a.edit(digital, String.valueOf(e.optInt("presses", 3)), "How many presses (2 to 9)");
        final CheckBox off = a.check(digital, "Use it the other way round (acts when the input is off)", e.optBoolean("invert"));
        final Spinner side = a.spinner(value, java.util.Arrays.asList("At or below a level", "At or above a level"), e.optBoolean("below", true) ? 0 : 1);
        final EditText lo = a.edit(value, e.has("lo") ? Rules.level(e.optInt("lo"), "") : "", "Lower level");
        final EditText hi = a.edit(value, e.has("hi") ? Rules.level(e.optInt("hi"), "") : "", "Upper level");
        dim(value, "Below: on at or below the lower level, off again at or above the upper one. Above: the other way. The gap stops it chattering.");

        final EditText wait = a.edit(c, e.optLong("for_ms") > 0 ? String.valueOf(e.optLong("for_ms") / 1000.0).replaceAll("\\.0$", "") : "",
                "Only once it's been that way this many seconds (empty: at once)");
        final CheckBox timed = a.check(c, "Only between set times", e.has("from"));
        final EditText from = a.edit(c, e.has("from") ? Rules.clock(e.optInt("from")) : "6:00 PM", "From (like 6:00 PM)");
        final EditText until = a.edit(c, e.has("to") ? Rules.clock(e.optInt("to")) : "11:00 PM", "To (like 11:00 PM)");

        // Conditions: kept as they are, one more can be added.
        final JSONArray req = e.optJSONArray("req") == null ? new JSONArray() : e.optJSONArray("req");
        for (int i = 0; i < req.length(); i++) {
            JSONObject x = req.optJSONObject(i);
            String w = x.optInt("out") > 0 ? outName(x.optInt("out")) : names.input(x.optString("src"), x.optInt("in"));
            dim(c, "And " + w + (x.optBoolean("want", true) ? " is on" : " is off"));
        }
        final CheckBox clear = req.length() > 0 ? a.check(c, "Remove these conditions", false) : null;
        final List<String> condNames = new ArrayList<>();
        final List<JSONObject> conds = new ArrayList<>();
        condNames.add("No other condition");
        conds.add(null);
        try {
            if (neu) for (int ch : outs) {
                condNames.add("While " + outName(ch) + " is on");
                conds.add(new JSONObject().put("out", ch).put("want", true));
                condNames.add("While " + outName(ch) + " is off");
                conds.add(new JSONObject().put("out", ch).put("want", false));
            }
            for (Src s : srcs) {
                if (s.reading) continue;
                condNames.add("While " + s.name + " is on");
                conds.add(new JSONObject().put("src", s.node).put("in", s.ch).put("want", true));
                condNames.add("While " + s.name + " is off");
                conds.add(new JSONObject().put("src", s.node).put("in", s.ch).put("want", false));
            }
        } catch (Exception ignored) {}
        final Spinner more = a.spinner(c, condNames, 0);

        a.text(c, "Then", 15, true);
        int os = Math.max(0, outs.indexOf(e.optInt("out")));
        final Spinner out = a.spinner(c, outNames, os);
        int am = java.util.Arrays.asList(Rules.ACTIONS).indexOf(e.optString("mode", "follow"));
        boolean custom = am < 0;   // a preset's own mode (brake, level...): kept unless changed here
        final List<String> actNames = new ArrayList<>(java.util.Arrays.asList(Rules.ACTION_NAMES));
        if (custom) actNames.add(0, "As the preset set it: " + Rules.action(e));
        final Spinner act = a.spinner(c, actNames, 0 + (custom ? 0 : am));
        final EditText ms = a.edit(c, String.valueOf(e.optLong("ms", 1000) / 1000.0).replaceAll("\\.0$", ""), "How long it runs, in seconds");

        Runnable vis = () -> {
            boolean rd = shown.get(input.getSelectedItemPosition()).reading;
            digital.setVisibility(rd ? View.GONE : View.VISIBLE);
            value.setVisibility(rd ? View.VISIBLE : View.GONE);
            presses.setVisibility(!rd && how.getSelectedItemPosition() == 3 ? View.VISIBLE : View.GONE);
            from.setVisibility(timed.isChecked() ? View.VISIBLE : View.GONE);
            until.setVisibility(timed.isChecked() ? View.VISIBLE : View.GONE);
            String m = custom && act.getSelectedItemPosition() == 0 ? "" : Rules.ACTIONS[act.getSelectedItemPosition() - (custom ? 1 : 0)];
            ms.setVisibility(m.equals("pulse") ? View.VISIBLE : View.GONE);
        };
        android.widget.AdapterView.OnItemSelectedListener re = new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { vis.run(); }
            public void onNothingSelected(android.widget.AdapterView<?> p) {}
        };
        input.setOnItemSelectedListener(re);
        how.setOnItemSelectedListener(re);
        act.setOnItemSelectedListener(re);
        timed.setOnCheckedChangeListener((b, x) -> vis.run());
        timed.setEnabled(neu);
        wait.setEnabled(neu);
        vis.run();

        a.mainButton(a.page, "Save this rule", v -> {
            try {
                Src s = shown.get(input.getSelectedItemPosition());
                e.put("src", s.node).put("in", s.ch).put("out", outs.get(out.getSelectedItemPosition()));
                if (s.reading) {
                    Integer l = Rules.parseLevel(lo.getText().toString()), h = Rules.parseLevel(hi.getText().toString());
                    if (l == null || h == null) { a.failed("Give both levels as numbers."); return; }
                    e.put("below", side.getSelectedItemPosition() == 0).put("lo", l).put("hi", h).put("invert", false);
                    e.remove("gesture");
                    e.remove("presses");
                } else {
                    e.remove("below");
                    e.remove("lo");
                    e.remove("hi");
                    e.put("invert", off.isChecked());
                    int hw = how.getSelectedItemPosition();
                    if (hw == 0) { e.remove("gesture"); e.remove("presses"); }
                    else e.put("gesture", Rules.STATES[hw]);
                    if (hw == 3) e.put("presses", Integer.parseInt(presses.getText().toString().trim()));
                    else e.remove("presses");
                }
                String wt = wait.getText().toString().trim();
                if (wt.isEmpty()) e.remove("for_ms");
                else e.put("for_ms", Math.round(Double.parseDouble(wt.replace(',', '.')) * 1000));
                if (timed.isChecked()) {
                    int f = Rules.parseClock(from.getText().toString()), t = Rules.parseClock(until.getText().toString());
                    if (f < 0 || t < 0) { a.failed("Give the times like 6:00 PM."); return; }
                    e.put("from", f).put("to", t);
                } else { e.remove("from"); e.remove("to"); }
                JSONArray rq = clear != null && clear.isChecked() ? new JSONArray() : new JSONArray(req.toString());
                JSONObject add = conds.get(more.getSelectedItemPosition());
                if (add != null) rq.put(add);
                if (rq.length() > 0) e.put("req", rq); else e.remove("req");
                if (!(custom && act.getSelectedItemPosition() == 0)) {
                    String m = Rules.ACTIONS[act.getSelectedItemPosition() - (custom ? 1 : 0)];
                    e.put("mode", m);
                    if (m.equals("pulse")) e.put("ms", Math.max(100, Math.round(Double.parseDouble(ms.getText().toString().trim().replace(',', '.')) * 1000)));
                    if (!m.equals("flash")) e.remove("cancel_ms");
                }
                JSONArray next = new JSONArray(map.toString());
                if (k >= 0) next.put(k, e); else next.put(e);
                save(next);
            } catch (NumberFormatException x) {
                a.failed("Check the numbers: seconds and presses are numbers.");
            } catch (Exception x) {
                a.failed(x.getMessage());
            }
        });
        if (k >= 0) {
            Button del = a.button(a.page, "Delete this rule", v -> a.confirm("Delete this rule?", Rules.words(map.optJSONObject(k), names), () -> {
                JSONArray next = new JSONArray();
                for (int i = 0; i < map.length(); i++) if (i != k) next.put(map.opt(i));
                save(next);
            }));
            del.setTextColor(0xFFF0A29B);
        }
        a.back(() -> to(this::list));
    }

    /** Checks the rules (this board's firmware, and the firmware of any board whose readings they use), then sends them. */
    private void save(JSONArray next) {
        String p = Rules.problem(next);
        if (p == null) p = Rules.tooOld(next, a.info.optString("fw"), "this board");
        if (p == null) {
            JSONObject g = a.store.groupOf(me);
            for (int i = 0; i < next.length() && p == null; i++) {
                JSONObject e = next.optJSONObject(i);
                if (!Rules.reading(e.optInt("in")) || e.optString("src").equalsIgnoreCase(me)) continue;
                JSONObject b = g == null ? null : Store.boardIn(g, e.optString("src"));
                String fw = b == null ? "" : b.optString("fw");
                if (Fw.parse(fw) != null && Fw.compare(fw, Rules.FW) < 0)
                    p = "Update " + boardName(e.optString("src")) + "'s firmware to " + Rules.FW + " or newer first: it sends the reading this rule uses.";
            }
        }
        if (p != null) { a.failed(p); return; }
        final JSONArray send = next;
        send(() -> new JSONObject().put("cmd", "rules").put("map", send), () -> map = send);
    }

    // ---------- readings ----------

    private void readingEdit(final int k) {
        final JSONObject x = k >= 0 ? analog.optJSONObject(k) : null;
        a.title(x != null ? x.optString("name", "Reading") : "New reading");
        LinearLayout c = a.card();
        final EditText name = a.edit(c, x == null ? "" : x.optString("name"), "Name (like Tank level)");
        final Spinner kind = a.spinner(c, java.util.Arrays.asList("Voltage", "4-20 mA sensor"), x != null && x.optString("kind").equals("ma") ? 1 : 0);
        Set<Integer> taken = new HashSet<>();
        for (int i = 0; i < analog.length(); i++) if (i != k) taken.add(analog.optJSONObject(i).optInt("pin"));
        JSONObject cfg = cfg();
        for (String key : new String[]{"inputs", "outputs"}) {
            JSONArray l = cfg == null ? null : cfg.optJSONArray(key);
            for (int i = 0; l != null && i < l.length(); i++) taken.add(l.optJSONObject(i).optInt("pin"));
        }
        final List<Integer> pins = new ArrayList<>();
        final List<String> pinNames = new ArrayList<>();
        JSONArray an = a.info.optJSONObject("terminals") == null ? null : a.info.optJSONObject("terminals").optJSONArray("analog");
        for (int i = 0; an != null && i < an.length(); i++) {
            int p = an.optInt(i);
            if (taken.contains(p)) continue;
            pins.add(p);
            pinNames.add((Boards.discreet ? "Pin " : "GPIO ") + p);
        }
        if (pins.isEmpty()) { dim(c, "No free analogue pin on this board."); a.back(() -> to(this::list)); return; }
        int ps = x == null ? 0 : Math.max(0, pins.indexOf(x.optInt("pin")));
        final Spinner pin = a.spinner(c, pinNames, ps);
        final EditText unit = a.edit(c, x == null ? "" : x.optString("unit"), "Unit (like %, V, bar). Empty: volts or %");
        dim(c, "Voltage: what the pin sees is multiplied by the divider (a 4:1 divider reads up to 13 V). 4-20 mA: the sensor's current across a resistor; "
                + "say what the sensor means at 4 mA and at 20 mA.");
        final EditText ratio = a.edit(c, "1", "Voltage: divider ratio (1 = straight to the pin, at most 3.3 V)");
        final EditText ohms = a.edit(c, "150", "4-20 mA: resistor in ohms (150 keeps 20 mA under 3.3 V)");
        final EditText at4 = a.edit(c, "0", "4-20 mA: reading at 4 mA");
        final EditText at20 = a.edit(c, "100", "4-20 mA: reading at 20 mA");
        final EditText step = a.edit(c, x == null ? "" : Rules.level(x.optInt("step"), ""), "Send again when it moves this much (empty: 1)");
        a.mainButton(a.page, "Save this reading", v -> {
            try {
                boolean ma = kind.getSelectedItemPosition() == 1;
                String u = unit.getText().toString().trim();
                if (u.isEmpty()) u = ma ? "%" : "V";
                int mv0, v0, mv1, v1;
                if (ma) {
                    int[] mv = Rules.shunt(Integer.parseInt(ohms.getText().toString().trim()));
                    Integer l = Rules.parseLevel(at4.getText().toString()), h = Rules.parseLevel(at20.getText().toString());
                    if (l == null || h == null || mv[1] > 3300 || mv[0] <= 0) { a.failed("Check the resistor (20 mA across it must stay under 3.3 V) and the two readings."); return; }
                    mv0 = mv[0]; v0 = l; mv1 = mv[1]; v1 = h;
                } else {
                    double r = Double.parseDouble(ratio.getText().toString().trim().replace(',', '.'));
                    if (r < 1 || r > 100) { a.failed("The divider ratio is 1 to 100."); return; }
                    mv0 = 0; v0 = 0; mv1 = 3300; v1 = (int) Math.round(330 * r);
                }
                Integer st = step.getText().toString().trim().isEmpty() ? Integer.valueOf(100) : Rules.parseLevel(step.getText().toString());
                if (st == null || st < 1) { a.failed("The step is a number above 0."); return; }
                String nm = name.getText().toString().trim();
                if (nm.isEmpty()) nm = ma ? "Sensor" : "Voltage";
                int ch = x != null ? x.optInt("ch") : Rules.freeReading(analog);
                JSONObject r = Rules.reading(ch, pins.get(pin.getSelectedItemPosition()), nm, ma ? "ma" : "volt", u, mv0, v0, mv1, v1, st);
                JSONArray next = new JSONArray(analog.toString());
                if (k >= 0) next.put(k, r); else next.put(r);
                saveReadings(next);
            } catch (NumberFormatException e) {
                a.failed("Check the numbers.");
            } catch (Exception e) {
                a.failed(e.getMessage());
            }
        });
        if (k >= 0) a.button(a.page, "Delete this reading", v -> a.confirm("Delete this reading?",
                "Rules on any board that use it stop acting on it.", () -> {
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < analog.length(); i++) if (i != k) next.put(analog.opt(i));
                    saveReadings(next);
                })).setTextColor(0xFFF0A29B);
        a.back(() -> to(this::list));
    }

    private void saveReadings(JSONArray next) {
        send(() -> new JSONObject().put("cmd", "rules").put("analog", next), () -> {
            analog = next;
            // This phone keeps the readings with the board, so rules on other boards can name them.
            try {
                JSONObject g = a.store.groupOf(me), rec = g == null ? null : Store.boardIn(g, me);
                if (rec != null) {
                    rec.put("analog", next);
                    a.store.putBoard(g.optString("id"), rec);
                    a.backupSoon();
                }
            } catch (Exception ignored) {}
        });
    }

    // ---------- sending ----------

    private interface Make { JSONObject make() throws Exception; }

    private void send(Make q, Runnable done) {
        a.stopLive();
        a.busy = true;
        a.progressPage("Saving", "Sending to the board…");
        a.bg.execute(() -> {
            String err = null;
            try {
                JSONObject r = a.node.send(q.make(), 4000);
                if (r == null) err = "No answer from the board.";
                else if (!r.optBoolean("ok")) err = r.optString("error", "The board said no.");
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe == null) done.run();
                readings = null;
                load();
                cur = this::list;
                show();
                if (fe != null) a.failed("Didn't save: " + fe);
            });
        });
    }

    private void dim(LinearLayout p, String t) {
        TextView v = a.text(p, t, 13, false);
        v.setTextColor(Cine.DIM);
        v.setPadding(0, 0, 0, 6 * a.dp);
    }
}
