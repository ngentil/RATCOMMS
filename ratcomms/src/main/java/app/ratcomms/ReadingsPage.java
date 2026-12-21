package app.ratcomms;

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
 * Readings (item 47, agreed 21 Dec 2026), a row of its own on the board page, only on boards with real analog inputs
 * (KinCony and carrier boards: the board profile lists them). A bare ESP32 pin only safely reads 0 to 3.3 V, so bare
 * boards don't show it. Each reading with its live value; adding one goes a step per screen (type, input, name and
 * unit, scale with the live value to check, levels). Saved with the same {"cmd":"rules"} analog list as before, so
 * readings made on the old Rules page carry over. Levels ("Low below 20 %") stay on this phone with the board's
 * record, for the Rules page to use.
 */
final class ReadingsPage extends LivePage {
    /** A level set on a reading: "Low" at or below 20 %, back off at or above 30 % (the gap stops chattering). */
    static final class Level {
        String node, reading, name, unit = "";
        int ch, lo, hi;
        boolean below;

        String words() {
            return (below ? "at or below " : "at or above ") + Rules.level(below ? lo : hi, unit);
        }
    }

    /** Sensors from a list: name, kind, unit, value at the bottom and at the top of its range (hundredths). */
    static final String[][] SENSORS = {
        {"Tank level", "ma", "%", "0", "10000"},
        {"Water pressure", "ma", "bar", "0", "1000"},
        {"Temperature", "ma", "°C", "-2000", "8000"},
        {"Battery voltage", "volt", "V", "0", "1500"},
        {"Solar panel voltage", "volt", "V", "0", "3000"},
    };

    private final String me;
    private JSONArray analog;
    private JSONArray now;          // the latest readings from the board's status
    private Runnable cur = this::list;
    // A reading being added or changed, step by step.
    private JSONObject draft;
    private int draftK = -1;
    private int liveMv = -1;

    ReadingsPage(MainActivity a) {
        super(a);
        me = a.info.optString("node");
        load();
    }

    /** Only on boards whose profile lists real analog inputs. */
    static boolean offered(MainActivity a) {
        return a.info != null && a.info.optJSONObject("config") != null && !Profiles.analog(a.info).isEmpty();
    }

    /** The board page's line under Readings. */
    static String line(MainActivity a) {
        JSONObject cfg = a.info.optJSONObject("config");
        JSONArray an = cfg == null ? null : cfg.optJSONArray("analog");
        int n = an == null ? 0 : an.length();
        return n == 0 ? "Voltage and 4-20 mA sensors on this board's analog inputs" : n + (n == 1 ? " reading" : " readings") + ", live, with their levels";
    }

    /** Every level set on readings in this group (this phone keeps them with each board's record). */
    static List<Level> levels(JSONObject g) {
        List<Level> out = new ArrayList<>();
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            JSONArray an = b.optJSONArray("analog");
            for (int k = 0; an != null && k < an.length(); k++) {
                JSONObject r = an.optJSONObject(k);
                JSONArray lv = r.optJSONArray("levels");
                for (int j = 0; lv != null && j < lv.length(); j++) {
                    JSONObject x = lv.optJSONObject(j);
                    Level l = new Level();
                    l.node = b.optString("node");
                    l.ch = r.optInt("ch");
                    l.reading = r.optString("name", "Reading " + l.ch);
                    l.unit = r.optString("unit");
                    l.name = x.optString("name", "Low");
                    l.below = x.optBoolean("below", true);
                    l.lo = x.optInt("lo");
                    l.hi = x.optInt("hi");
                    out.add(l);
                }
            }
        }
        return out;
    }

    private JSONObject cfg() { return a.info.optJSONObject("config"); }

    private void load() {
        JSONObject cfg = cfg();
        analog = cfg == null || cfg.optJSONArray("analog") == null ? new JSONArray() : cfg.optJSONArray("analog");
        // Levels live on the phone: put them back beside the board's readings.
        JSONObject g = a.store.groupOf(me), rec = g == null ? null : Store.boardIn(g, me);
        JSONArray kept = rec == null ? null : rec.optJSONArray("analog");
        for (int i = 0; kept != null && i < analog.length(); i++) {
            JSONObject x = analog.optJSONObject(i);
            for (int k = 0; k < kept.length(); k++)
                if (kept.optJSONObject(k).optInt("ch") == x.optInt("ch") && kept.optJSONObject(k).has("levels"))
                    try { x.put("levels", kept.optJSONObject(k).optJSONArray("levels")); } catch (Exception ignored) {}
        }
    }

    private boolean fwOk() {
        String fw = a.info.optString("fw");
        return Fw.parse(fw) != null && Fw.compare(fw, Rules.SCHED_FW) >= 0;
    }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        cur.run();
    }

    private void to(Runnable r) { cur = r; show(); }

    // ---------- the list ----------

    private void list() {
        a.title(Screens.READINGS);
        dim(a.page, "Voltage or 4-20 mA sensors on this board's analog inputs, sent to the group as they change. "
                + "Their levels can switch outputs on any board, from its Rules page.");
        if (!fwOk()) {
            TextView t = a.text(a.page, "Update this board's firmware to " + Rules.SCHED_FW + " or newer to add readings on its analog inputs.", 14, true);
            t.setTextColor(MainActivity.AMBER_TEXT);
        }
        String note = Rules.linkNote(a.info.optJSONArray("links"));
        if (note != null) dim(a.page, note);
        LinearLayout l = a.list();
        final List<TextView> lines = new ArrayList<>();
        for (int i = 0; i < analog.length(); i++) {
            final int k = i;
            JSONObject x = analog.optJSONObject(i);
            lines.add(a.row(l, x.optString("name", "Reading " + x.optInt("ch")), liveLine(x), v -> { draftK = k; draft = copy(analog.optJSONObject(k)); to(this::readingMenu); }));
        }
        if (analog.length() == 0) dim(a.page, "No readings yet.");
        if (fwOk() && analog.length() < 8 && Rules.freeReading(analog) > 0 && !freeInputs(-1).isEmpty())
            a.mainButton(a.page, "Add a reading", v -> { draftK = -1; draft = new JSONObject(); to(this::stepType); });
        a.back(() -> a.boardPage());
        work(() -> {
            while (running) {
                try {
                    JSONObject st = a.node.cmd("status", 1500);
                    if (st != null) now = st.optJSONArray("readings");
                    ui.post(() -> {
                        if (a.live != this) return;
                        for (int i = 0; i < lines.size() && i < analog.length(); i++) lines.get(i).setText(liveLine(analog.optJSONObject(i)));
                    });
                } catch (Exception ignored) {}
                for (int i = 0; i < 20 && running; i++) sleep(100);
            }
        });
    }

    private JSONObject latest(int ch) {
        for (int i = 0; now != null && i < now.length(); i++) {
            JSONObject r = now.optJSONObject(i);
            if (r.optString("node").equalsIgnoreCase(me) && r.optInt("ch") == ch) return r;
        }
        return null;
    }

    /** "Tank level: 64 %" style live line, then the input it's on. */
    private String liveLine(JSONObject x) {
        JSONObject r = latest(x.optInt("ch"));
        String v = r == null ? "Waiting for the board…" : "Now " + Rules.level(r.optInt("v"), x.optString("unit"));
        return v + " · " + (x.optString("kind").equals("ma") ? "4-20 mA" : "Voltage") + " on " + inputName(x.optInt("pin"));
    }

    private String inputName(int pin) {
        for (Profiles.Analog p : Profiles.analog(a.info)) if (p.pin == pin) return p.name;
        return (Boards.discreet ? "pin " : "GPIO ") + pin;
    }

    /** The board's analog inputs not used by another reading. */
    private List<Profiles.Analog> freeInputs(int keepPin) {
        Set<Integer> taken = new HashSet<>();
        for (int i = 0; i < analog.length(); i++) if (analog.optJSONObject(i).optInt("pin") != keepPin) taken.add(analog.optJSONObject(i).optInt("pin"));
        List<Profiles.Analog> l = new ArrayList<>();
        for (Profiles.Analog p : Profiles.analog(a.info)) if (!taken.contains(p.pin)) l.add(p);
        return l;
    }

    private static JSONObject copy(JSONObject x) {
        try { return new JSONObject(x.toString()); } catch (Exception e) { return new JSONObject(); }
    }

    // ---------- one reading: change it ----------

    private void readingMenu() {
        a.title(draft.optString("name", "Reading"));
        LinearLayout c = a.card();
        a.text(c, liveLine(draft), 14, false);
        LinearLayout l = a.list();
        a.row(l, "Name and unit", draft.optString("name") + " · " + draft.optString("unit"), v -> to(this::stepName));
        a.row(l, "Scale it", "What the lowest and highest readings mean", v -> to(this::stepScale));
        a.row(l, "Levels", levelsLine(draft), v -> to(this::stepLevels));
        a.button(a.page, "Delete this reading", v -> a.confirm("Delete this reading?", "Rules on any board that use it stop acting on it.", () -> {
            JSONArray next = new JSONArray();
            for (int i = 0; i < analog.length(); i++) if (i != draftK) next.put(analog.opt(i));
            save(next);
        })).setTextColor(0xFFF0A29B);
        a.back(() -> to(this::list));
    }

    private static String levelsLine(JSONObject x) {
        JSONArray lv = x.optJSONArray("levels");
        if (lv == null || lv.length() == 0) return "None set (optional)";
        List<String> s = new ArrayList<>();
        for (int i = 0; i < lv.length(); i++) {
            JSONObject l = lv.optJSONObject(i);
            s.add(l.optString("name") + " " + (l.optBoolean("below", true) ? "below " + Rules.level(l.optInt("lo"), x.optString("unit"))
                    : "above " + Rules.level(l.optInt("hi"), x.optString("unit"))));
        }
        return String.join(", ", s);
    }

    // ---------- adding: one step per screen ----------

    /** Step 1: what kind of sensor. */
    private void stepType() {
        a.title("New reading");
        dim(a.page, "Step 1 of 5: what's connected?");
        LinearLayout l = a.list();
        a.row(l, "Voltage", "A battery, a solar panel or any voltage the input is made for", v -> { kind("volt", "", "V"); to(this::stepInput); });
        a.row(l, "4-20 mA sensor", "Level, pressure, temperature and most other industrial sensors", v -> { kind("ma", "", "%"); to(this::stepInput); });
        for (String[] s : SENSORS) {
            a.row(l, s[0], (s[1].equals("ma") ? "4-20 mA" : "Voltage") + ", " + Rules.level(Integer.parseInt(s[3]), s[2]) + " to "
                    + Rules.level(Integer.parseInt(s[4]), s[2]), v -> {
                kind(s[1], s[0], s[2]);
                try { draft.put("v0", Integer.parseInt(s[3])).put("v1", Integer.parseInt(s[4])); } catch (Exception ignored) {}
                to(this::stepInput);
            });
        }
        a.back(() -> to(this::list));
    }

    private void kind(String k, String name, String unit) {
        try { draft.put("kind", k).put("name", name).put("unit", unit); } catch (Exception ignored) {}
    }

    /** Step 2: which analog input. */
    private void stepInput() {
        a.title("Which input?");
        dim(a.page, "Step 2 of 5: the analog input it's wired to.");
        LinearLayout l = a.list();
        for (Profiles.Analog p : freeInputs(draft.optInt("pin", -1))) {
            a.row(l, p.name, (Boards.discreet ? "Pin " : "GPIO ") + p.pin, v -> {
                try { draft.put("pin", p.pin); } catch (Exception ignored) {}
                to(this::stepName);
            });
        }
        a.back(() -> to(this::stepType));
    }

    /** Step 3: name and unit. */
    private void stepName() {
        a.title("Name it");
        if (draftK < 0) dim(a.page, "Step 3 of 5.");
        LinearLayout c = a.card();
        final EditText name = a.edit(c, draft.optString("name"), "Name, like Tank level");
        final EditText unit = a.edit(c, draft.optString("unit"), "Unit, like %, V, bar or °C");
        a.mainButton(a.page, draftK < 0 ? "Next" : "Save", v -> {
            String n = name.getText().toString().trim(), u = unit.getText().toString().trim();
            if (n.isEmpty()) { a.failed("Give it a name."); return; }
            if (n.length() > 24 || u.length() > 8) { a.failed("Keep the name to 24 letters and the unit to 8."); return; }
            try { draft.put("name", n).put("unit", u); } catch (Exception ignored) {}
            if (draftK < 0) to(this::stepScale); else saveDraft();
        });
        a.back(() -> to(draftK < 0 ? this::stepInput : this::readingMenu));
    }

    /** Step 4: scale it, with the live value from the input to check. */
    private void stepScale() {
        a.title("Scale it");
        if (draftK < 0) dim(a.page, "Step 4 of 5: what the lowest and highest readings mean.");
        boolean ma = draft.optString("kind").equals("ma");
        String u = draft.optString("unit");
        LinearLayout c = a.card();
        final TextView live = a.text(c, "Reading the input…", 15, true);
        dim(c, ma ? "A 4-20 mA sensor: at its lowest it sends 4 mA, at its highest 20 mA. Put what each end means below, "
                : "Put two points: what the input measures and what that means. ");
        dim(c, "Tap \"Use now\" with the sensor at that point to take what the input measures right now.");
        int pin = draft.optInt("pin");
        final EditText mv0 = a.edit(c, draft.has("mv0") ? String.valueOf(draft.optInt("mv0")) : "", "Low point: what the input measures (mV)");
        a.button(c, "Use now (low)", v -> { if (liveMv >= 0) mv0.setText(String.valueOf(liveMv)); });
        final EditText v0 = a.edit(c, draft.has("v0") ? Rules.level(draft.optInt("v0"), "") : "0", "...which means (" + u + ")");
        final EditText mv1 = a.edit(c, draft.has("mv1") ? String.valueOf(draft.optInt("mv1")) : "", "High point: what the input measures (mV)");
        a.button(c, "Use now (high)", v -> { if (liveMv >= 0) mv1.setText(String.valueOf(liveMv)); });
        final EditText v1 = a.edit(c, draft.has("v1") ? Rules.level(draft.optInt("v1"), "") : "100", "...which means (" + u + ")");
        final EditText step = a.edit(c, draft.has("step") ? Rules.level(draft.optInt("step"), "") : "1", "Send it again when it moves this much");
        a.mainButton(a.page, draftK < 0 ? "Next" : "Save", v -> {
            try {
                int a0 = Integer.parseInt(mv0.getText().toString().trim()), a1 = Integer.parseInt(mv1.getText().toString().trim());
                Integer b0 = Rules.parseLevel(v0.getText().toString()), b1 = Rules.parseLevel(v1.getText().toString()),
                        st = Rules.parseLevel(step.getText().toString());
                if (b0 == null || b1 == null || st == null || st < 1) { a.failed("Check the numbers."); return; }
                if (a0 == a1) { a.failed("The two points must measure differently."); return; }
                if (a0 < 0 || a1 < 0 || a0 > 3300 || a1 > 3300) { a.failed("What the input measures is 0 to 3300 mV."); return; }
                draft.put("mv0", a0).put("v0", b0).put("mv1", a1).put("v1", b1).put("step", st);
                if (draftK < 0) to(this::stepLevels); else saveDraft();
            } catch (Exception x) {
                a.failed("Check the numbers: both points need what the input measures, in mV.");
            }
        });
        a.back(() -> to(draftK < 0 ? this::stepName : this::readingMenu));
        work(() -> {
            while (running) {
                try {
                    JSONObject r = a.node.send(new JSONObject().put("cmd", "adc").put("pin", pin), 1500);
                    final String s;
                    if (r != null && r.optBoolean("ok")) {
                        liveMv = r.optInt("mv");
                        String scaled = "";
                        try {
                            int a0 = Integer.parseInt(mv0.getText().toString().trim()), a1 = Integer.parseInt(mv1.getText().toString().trim());
                            Integer b0 = Rules.parseLevel(v0.getText().toString()), b1 = Rules.parseLevel(v1.getText().toString());
                            if (a0 != a1 && b0 != null && b1 != null) scaled = " = " + Rules.level(b0 + (int) Math.round((liveMv - a0) * (double) (b1 - b0) / (a1 - a0)), u);
                        } catch (Exception ignored) {}
                        s = "Now: " + liveMv + " mV" + scaled;
                    } else s = r == null ? "No answer from the board" : r.optString("error", "Couldn't read the input");
                    ui.post(() -> { if (a.live == this) live.setText(s); });
                } catch (Exception ignored) {}
                for (int i = 0; i < 10 && running; i++) sleep(100);
            }
        });
    }

    /** Step 5: levels (optional). */
    private void stepLevels() {
        a.title("Levels");
        if (draftK < 0) dim(a.page, "Step 5 of 5, optional: named levels like Low or High, for the Rules page.");
        final String u = draft.optString("unit");
        final JSONArray lv = draft.optJSONArray("levels") == null ? new JSONArray() : draft.optJSONArray("levels");
        LinearLayout c = a.card();
        for (int i = 0; i < lv.length(); i++) {
            final int k = i;
            JSONObject l = lv.optJSONObject(i);
            a.button(c, l.optString("name") + " " + (l.optBoolean("below", true) ? "at or below " + Rules.level(l.optInt("lo"), u)
                    : "at or above " + Rules.level(l.optInt("hi"), u)) + "   ✕", v -> {
                JSONArray next = new JSONArray();
                for (int j = 0; j < lv.length(); j++) if (j != k) next.put(lv.opt(j));
                try { draft.put("levels", next); } catch (Exception ignored) {}
                show();
            }).setAllCaps(false);
        }
        a.text(c, "Add a level", 13, true);
        final EditText name = a.edit(c, lv.length() == 0 ? "Low" : "High", "Name, like Low or High");
        final Spinner side = a.spinner(c, java.util.Arrays.asList("At or below", "At or above"), lv.length() == 0 ? 0 : 1);
        final EditText at = a.edit(c, "", "Level (" + u + ")");
        final EditText back = a.edit(c, "", "Back to normal at (" + u + ")");
        dim(c, "The gap between the two stops it switching on and off when the reading sits right on the level.");
        a.button(c, "Add this level", v -> {
            Integer x = Rules.parseLevel(at.getText().toString()), y = Rules.parseLevel(back.getText().toString());
            String n = name.getText().toString().trim();
            boolean below = side.getSelectedItemPosition() == 0;
            if (x == null || y == null || n.isEmpty()) { a.failed("Give it a name and both numbers."); return; }
            if (below ? y <= x : y >= x) { a.failed(below ? "Back to normal must be above the level." : "Back to normal must be below the level."); return; }
            try {
                lv.put(new JSONObject().put("name", n).put("below", below).put("lo", below ? x : y).put("hi", below ? y : x));
                draft.put("levels", lv);
            } catch (Exception ignored) {}
            show();
        });
        a.mainButton(a.page, "Save the reading", v -> saveDraft());
        a.back(() -> to(draftK < 0 ? this::stepScale : this::readingMenu));
    }

    // ---------- saving ----------

    private void saveDraft() {
        try {
            int ch = draft.has("ch") ? draft.optInt("ch") : Rules.freeReading(analog);
            if (ch == 0) { a.failed("This board already has 8 readings."); return; }
            JSONObject r = Rules.reading(ch, draft.optInt("pin"), draft.optString("name"), draft.optString("kind", "volt"), draft.optString("unit"),
                    draft.optInt("mv0", 0), draft.optInt("v0", 0), draft.optInt("mv1", 3300), draft.optInt("v1", 330), draft.optInt("step", 100));
            if (draft.has("levels")) r.put("levels", draft.optJSONArray("levels"));
            JSONArray next = new JSONArray(analog.toString());
            if (draftK >= 0) next.put(draftK, r); else next.put(r);
            save(next);
        } catch (Exception e) {
            a.failed(e.getMessage());
        }
    }

    /** Sends the readings (without levels, which the board doesn't keep) and keeps them, levels included, on this phone. */
    private void save(final JSONArray next) {
        a.stopLive();
        a.busy = true;
        a.progressPage("Saving", "Sending to the board…");
        a.bg.execute(() -> {
            String err = null;
            try {
                JSONArray board = new JSONArray();
                for (int i = 0; i < next.length(); i++) {
                    JSONObject x = new JSONObject(next.optJSONObject(i).toString());
                    x.remove("levels");
                    board.put(x);
                }
                JSONObject r = a.node.send(new JSONObject().put("cmd", "rules").put("analog", board), 4000);
                if (r == null) err = "No answer from the board.";
                else if (!r.optBoolean("ok")) err = r.optString("error", "The board said no.");
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
                if (err == null) {
                    JSONObject g = a.store.groupOf(me), rec = g == null ? null : Store.boardIn(g, me);
                    if (rec != null) {
                        rec.put("analog", next);
                        a.store.putBoard(g.optString("id"), rec);
                        a.backupSoon();
                    }
                }
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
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
