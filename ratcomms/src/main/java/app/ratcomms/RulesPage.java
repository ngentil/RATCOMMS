package app.ratcomms;

import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The Rules page, made simpler (item 46, agreed 21 Dec 2026), in the Board menu: a list of this board's outputs with
 * a short line under each saying its rules, and a tap on one to change them. Four things per output, nothing else:
 * - only between set times (time limits),
 * - on and off at set times by itself, on chosen days (schedules, firmware 0.37.0),
 * - only after the input has been on for a while (wait time),
 * - only while another output is on or off.
 * Plus, where the group has readings with levels (the Readings menu, item 47), "when a reading is low or high".
 * Setup still writes what each input does; this only adds the conditions to it. Not on vehicles. The logic is in
 * Rules (tested on the PC).
 */
final class RulesPage extends LivePage {
    private final String me;
    private final List<Integer> outs = new ArrayList<>();
    private final List<String> outNames = new ArrayList<>();
    private JSONArray map, sched;
    private Runnable cur = this::list;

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
        JSONArray o = cfg == null ? null : cfg.optJSONArray("outputs");
        int n = o == null ? 0 : o.length();
        return n == 0 ? "This board has no outputs" : "Time limits, schedules, wait times and \"while\" for each output";
    }

    private void load() {
        outs.clear();
        outNames.clear();
        JSONObject cfg = cfg();
        map = cfg == null || cfg.optJSONArray("map") == null ? new JSONArray() : cfg.optJSONArray("map");
        sched = cfg == null || cfg.optJSONArray("sched") == null ? new JSONArray() : cfg.optJSONArray("sched");
        JSONArray os = cfg == null ? null : cfg.optJSONArray("outputs");
        for (int i = 0; os != null && i < os.length(); i++) {
            JSONObject o = os.optJSONObject(i);
            outs.add(o.optInt("ch"));
            outNames.add(o.optString("name").isEmpty() ? "Output " + o.optInt("ch") : o.optString("name"));
        }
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

    /** A reading of any board in the group, by its name, for the words. */
    private String readingName(String node, int ch) {
        for (ReadingsPage.Level l : levels()) if (l.node.equalsIgnoreCase(node) && l.ch == ch) return l.reading;
        return "Reading " + ch;
    }

    private final Rules.Names names = new Rules.Names() {
        public String input(String node, int ch) { return Rules.reading(ch) ? readingName(node, ch) : "Input " + ch; }
        public String output(int ch) { return outName(ch); }
        public String unit(String node, int ch) { return ""; }
    };

    private boolean fwAtLeast(String v) {
        String fw = a.info.optString("fw");
        return Fw.parse(fw) != null && Fw.compare(fw, v) >= 0;
    }

    /** Levels set on readings anywhere in the group (the Readings menu keeps them on this phone). */
    private List<ReadingsPage.Level> levels() { return ReadingsPage.levels(a.store.groupOf(me)); }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        cur.run();
    }

    private void to(Runnable r) { cur = r; show(); }

    // ---------- the list: one row per output ----------

    private void list() {
        a.title("Rules");
        dim(a.page, "Tap an output to set when it may work: set times, a schedule, a wait, or only while another output is on. "
                + "What each button does stays as setup made it.");
        if (!fwAtLeast(Rules.FW)) {
            TextView t = a.text(a.page, "Update this board's firmware to " + Rules.SCHED_FW + " or newer to use rules.", 14, true);   // the newest has everything
            t.setTextColor(MainActivity.AMBER_TEXT);
        } else {
            dim(a.page, Rules.clockWords(a.info.optJSONObject("time"), a.info.optBoolean("rules_wait_clock")));
        }
        if (outs.isEmpty()) dim(a.page, "This board has no outputs, so it has no rules of its own.");
        LinearLayout l = a.list();
        for (int i = 0; i < outs.size(); i++) {
            final int ch = outs.get(i);
            a.row(l, outNames.get(i), Rules.outputLine(ch, map, sched, names), v -> to(() -> output(ch)));
        }
        a.back(a::boardMenu);
    }

    // ---------- one output ----------

    private void output(final int ch) {
        a.title(outName(ch));
        final boolean neu = fwAtLeast(Rules.FW), schedOk = fwAtLeast(Rules.SCHED_FW);
        final boolean noRules = Rules.scheduleOnly(ch, map);
        if (noRules) dim(a.page, "No button or switch works this output yet, so only a schedule can switch it.");

        // 1. Time limit
        LinearLayout c1 = a.card();
        a.text(c1, "Time limit", 15, true);
        int[] lim = Rules.limitOf(ch, map);
        final CheckBox timed = a.check(c1, "Only works between set times", lim != null);
        final EditText from = a.edit(c1, lim != null ? Rules.clock(lim[0]) : "6:00 PM", "From (like 6:00 PM)");
        final EditText until = a.edit(c1, lim != null ? Rules.clock(lim[1]) : "6:00 AM", "To (like 6:00 AM)");
        dim(c1, "Like a gate light that only works at night. Outside those times its buttons do nothing.");

        // 2. Wait time
        LinearLayout c2 = a.card();
        a.text(c2, "Wait time", 15, true);
        long w = Rules.waitOf(ch, map);
        final EditText wait = a.edit(c2, w > 0 ? String.valueOf(w / 1000.0).replaceAll("\\.0$", "") : "", "Seconds the input must stay on first (empty: at once)");
        dim(c2, "Like a pump that only starts once a float switch has been up for 10 seconds. Not for buttons that are pressed and let go.");

        // 3. While another output is on
        LinearLayout c3 = a.card();
        a.text(c3, "While another output is on", 15, true);
        final List<String> wNames = new ArrayList<>();
        final List<int[]> wVals = new ArrayList<>();
        wNames.add("No condition");
        wVals.add(null);
        for (int o : outs) {
            if (o == ch) continue;
            wNames.add("Only while " + outName(o) + " is on");
            wVals.add(new int[]{o, 1});
            wNames.add("Only while " + outName(o) + " is off");
            wVals.add(new int[]{o, 0});
        }
        int[] cur = Rules.whileOf(ch, map);
        int ws = 0;
        for (int i = 1; cur != null && i < wVals.size(); i++) if (wVals.get(i)[0] == cur[0] && wVals.get(i)[1] == cur[1]) ws = i;
        final Spinner whileOut = a.spinner(c3, wNames, ws);
        if (outs.size() < 2) dim(c3, "This board has only one output.");

        // 4. Schedules
        LinearLayout c4 = a.card();
        a.text(c4, "Schedule", 15, true);
        dim(c4, "Switches it on and off at set times by itself, like shed lights on at 6:00 PM and off at 10:00 PM.");
        for (int i = 0; i < sched.length(); i++) {
            final int k = i;
            JSONObject s = sched.optJSONObject(i);
            if (s.optInt("out") != ch) continue;
            a.button(c4, Rules.schedWords(s) + "   ✕", v -> a.confirm("Remove this schedule?", Rules.schedWords(sched.optJSONObject(k)), () -> {
                JSONArray next = new JSONArray();
                for (int j = 0; j < sched.length(); j++) if (j != k) next.put(sched.opt(j));
                send(() -> new JSONObject().put("cmd", "rules").put("sched", next), () -> sched = next, () -> output(ch));
            })).setAllCaps(false);
        }
        if (!schedOk) {
            TextView t = a.text(c4, "Update this board's firmware to " + Rules.SCHED_FW + " or newer for schedules.", 13, true);
            t.setTextColor(MainActivity.AMBER_TEXT);
        } else if (sched.length() < Rules.MAX_SCHED) {
            a.button(c4, "Add a schedule", v -> to(() -> schedEdit(ch)));
        }

        // 5. Readings with levels (item 47), where the group has any
        final List<ReadingsPage.Level> lv = levels();
        final Spinner reading;
        if (!lv.isEmpty() && neu) {
            LinearLayout c5 = a.card();
            a.text(c5, "When a reading is low or high", 15, true);
            List<String> rn = new ArrayList<>();
            rn.add("No reading");
            int rs = 0;
            for (int i = 0; i < lv.size(); i++) {
                ReadingsPage.Level x = lv.get(i);
                rn.add("On when " + x.reading + " is " + x.name.toLowerCase() + " (" + x.words() + ")");
                if (Rules.hasLevelRule(map, ch, x.node, x.ch, x.below)) rs = i + 1;
            }
            reading = a.spinner(c5, rn, rs);
            dim(c5, "Like a pump that comes on when the tank is low. Levels are set in the Readings menu of the board that reads it.");
        } else reading = null;

        Runnable vis = () -> {
            from.setVisibility(timed.isChecked() ? View.VISIBLE : View.GONE);
            until.setVisibility(timed.isChecked() ? View.VISIBLE : View.GONE);
        };
        timed.setOnCheckedChangeListener((b, x) -> vis.run());
        timed.setEnabled(neu && !noRules);
        wait.setEnabled(neu && !noRules);
        whileOut.setEnabled(neu && !noRules);
        vis.run();

        a.mainButton(a.page, "Save", v -> {
            try {
                int[] limit = null;
                if (timed.isChecked()) {
                    int f = Rules.parseClock(from.getText().toString()), t = Rules.parseClock(until.getText().toString());
                    if (f < 0 || t < 0) { a.failed("Give the times like 6:00 PM."); return; }
                    if (f == t) { a.failed("The two times must differ."); return; }
                    limit = new int[]{f, t};
                }
                String wt = wait.getText().toString().trim();
                long waitMs = wt.isEmpty() ? 0 : Math.round(Double.parseDouble(wt.replace(',', '.')) * 1000);
                if (waitMs < 0 || waitMs > 86400000L) { a.failed("Wait at most a day."); return; }
                JSONArray next = Rules.applyOutput(map, ch, limit, waitMs, wVals.get(whileOut.getSelectedItemPosition()));
                if (reading != null) {
                    int r = reading.getSelectedItemPosition();
                    ReadingsPage.Level x = r == 0 ? null : lv.get(r - 1);
                    next = Rules.setLevelRule(next, ch, x == null ? null : x.node, x == null ? 0 : x.ch, x != null && x.below,
                            x == null ? 0 : x.lo, x == null ? 0 : x.hi, limit, waitMs, wVals.get(whileOut.getSelectedItemPosition()));
                }
                String p = Rules.problem(next);
                if (p == null) p = Rules.tooOld(next, a.info.optString("fw"), "this board");
                if (p != null) { a.failed(p); return; }
                final JSONArray send = next;
                send(() -> new JSONObject().put("cmd", "rules").put("map", send), () -> map = send, this::list);
            } catch (NumberFormatException x) {
                a.failed("The wait is a number of seconds.");
            } catch (Exception x) {
                a.failed(x.getMessage());
            }
        });
        a.back(() -> to(this::list));
    }

    // ---------- a new schedule ----------

    private void schedEdit(final int ch) {
        a.title("New schedule");
        LinearLayout c = a.card();
        a.text(c, outName(ch), 15, true);
        final EditText on = a.edit(c, "6:00 PM", "On at (like 6:00 PM)");
        final EditText off = a.edit(c, "10:00 PM", "Off at (like 10:00 PM)");
        a.text(c, "Days", 13, true);
        final CheckBox[] day = new CheckBox[7];
        for (int d = 0; d < 7; d++) day[d] = a.check(c, Rules.DAY_SHORT[d], true);
        dim(c, "An off time earlier than the on time runs past midnight into the next morning. The board needs to know the time: "
                + "the phone sets it each time it connects, and the boards pass it on to each other.");
        a.mainButton(a.page, "Save this schedule", v -> {
            try {
                int f = Rules.parseClock(on.getText().toString()), t = Rules.parseClock(off.getText().toString());
                int mask = 0;
                for (int d = 0; d < 7; d++) if (day[d].isChecked()) mask |= 1 << d;
                JSONObject s = Rules.sched(ch, f, t, mask);
                String p = Rules.schedProblem(s);
                if (p != null) { a.failed(p); return; }
                JSONArray next = new JSONArray(sched.toString()).put(s);
                send(() -> new JSONObject().put("cmd", "rules").put("sched", next), () -> sched = next, () -> output(ch));
            } catch (Exception x) {
                a.failed(x.getMessage());
            }
        });
        a.back(() -> to(() -> output(ch)));
    }

    // ---------- sending ----------

    private interface Make { JSONObject make() throws Exception; }

    private void send(Make q, Runnable done, Runnable then) {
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
                load();
                cur = then;
                show();
                if (fe != null) a.failed("Didn't save: " + fe);
                else a.toastPage("Saved");
            });
        });
    }

    private void dim(LinearLayout p, String t) {
        TextView v = a.text(p, t, 13, false);
        v.setTextColor(Cine.DIM);
        v.setPadding(0, 0, 0, 6 * a.dp);
    }
}
