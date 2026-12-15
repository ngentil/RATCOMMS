package app.ratcomms;

import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Switch combos: what a person does on the real switches to open the web setup page, open phone pairing or
 * clear paired phones. You do it once and the board's own timings are written down ("edges" command). Stored
 * as conditions that hold the whole time ("while") + steps in order, and sent with {"cmd":"set"}.
 */
class ComboPage extends LivePage {
    private static final String[] NAMES = {"pair", "web", "reset"};
    private static final String[] TITLES = {"Pair a phone", "Open the web setup page", "Clear paired phones"};
    private static final String[] HELP = {"Opens phone pairing for 3 minutes, for the rider app.", "Opens the board's setup page for 10 minutes.",
            "Removes every paired phone. Everything else stays."};
    // The board's own limits (firmware combo.h), with a little to spare.
    private static final int PRESS_GAP = 1400, STEP_GAP = 3800, HOLD = 900;

    /** An input a combo can use. */
    private static final class Ref {
        String node, name;
        int ch;
        boolean latched, starter;
        boolean is(String n, int c) { return node.equals(n) && ch == c; }
    }

    private static final class Step { Ref r; int presses, hold; }

    private static final class Combo {
        final List<Ref> on = new ArrayList<>(), off = new ArrayList<>();
        final List<Step> steps = new ArrayList<>();
        int size() { int n = 0; for (Step s : steps) n += s.presses > 0 ? s.presses : 2; return n; }

        String key() {
            StringBuilder b = new StringBuilder();
            List<String> c = new ArrayList<>();
            for (Ref r : on) c.add(r.node + r.ch);
            for (Ref r : off) c.add("-" + r.node + r.ch);
            java.util.Collections.sort(c);
            b.append(c);
            for (Step s : steps) b.append('|').append(s.r.node).append(s.r.ch).append(':').append(s.presses).append('/').append(s.hold);
            return b.toString();
        }

        String say() {
            List<String> c = new ArrayList<>();
            for (Ref r : on) c.add(r.name + " on");
            for (Ref r : off) c.add(r.name + " off");
            List<Object[]> l = new ArrayList<>();
            for (Step s : steps) l.add(new Object[]{s.r.name, s.presses, s.hold});
            return Job.say(c, l);
        }
    }

    private final String me;
    private final List<Ref> refs = new ArrayList<>();
    private final Combo[] combos = new Combo[3];
    private final boolean vehicle;
    private Runnable cur = this::list;
    private int which;
    private boolean trying;

    ComboPage(MainActivity a) {
        super(a);
        me = a.info.optString("node");
        JSONObject cfg = a.info.optJSONObject("config"), g = a.store.groupOf(me);
        JSONObject mine = g == null ? null : Store.boardIn(g, me);
        addInputs(me, cfg == null ? null : cfg.optJSONArray("inputs"), mine, "");
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String n = b.optString("node");
            // A partner's inputs only count if this board already listens to it.
            if (!me.equals(n) && listensTo(cfg, n)) addInputs(n, b.optJSONArray("inputs"), b, "");
        }
        JSONObject st = mine == null ? null : mine.optJSONObject("setup");
        vehicle = st != null ? Job.vehicle(st.optString("type")) : true;
        JSONObject have = cfg == null ? null : cfg.optJSONObject("combos");
        for (int k = 0; k < 3; k++) combos[k] = read(have == null ? null : have.optJSONObject(NAMES[k]));
    }

    private static boolean listensTo(JSONObject cfg, String node) {
        JSONArray m = cfg == null ? null : cfg.optJSONArray("map");
        for (int i = 0; m != null && i < m.length(); i++) if (node.equals(m.optJSONObject(i).optString("src"))) return true;
        return false;
    }

    private void addInputs(String node, JSONArray ins, JSONObject board, String prefix) {
        JSONObject st = board == null ? null : board.optJSONObject("setup");
        JSONArray full = st == null ? null : st.optJSONArray("inputs");
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            Ref r = new Ref();
            r.node = node;
            r.ch = x.optInt("ch");
            r.name = prefix + (x.optString("name").isEmpty() ? "Input " + r.ch : x.optString("name"));
            for (int k = 0; full != null && k < full.length(); k++) {
                Job.In in = Job.In.from(full.optJSONObject(k));
                if (in.ch == r.ch) { r.latched = in.type.equals("lat"); r.starter = in.lock(); }
            }
            refs.add(r);
        }
    }

    private Ref ref(String node, int ch) {
        for (Ref r : refs) if (r.is(node, ch)) return r;
        return null;
    }

    /** A combo from the board, or null if there's none (or it uses an input this phone doesn't know). */
    private Combo read(JSONObject x) {
        JSONArray w = x == null ? null : x.optJSONArray("while"), s = x == null ? null : x.optJSONArray("steps");
        if (s == null || s.length() == 0) return null;
        Combo c = new Combo();
        for (int i = 0; w != null && i < w.length(); i++) {
            JSONObject o = w.optJSONObject(i);
            (o.optBoolean("want", true) ? c.on : c.off).add(named(o));
        }
        for (int i = 0; i < s.length(); i++) {
            JSONObject o = s.optJSONObject(i);
            Step p = new Step();
            p.r = named(o);
            p.presses = o.optInt("presses");
            if (p.presses == 0) p.hold = Math.max(1, Math.round(o.optInt("hold_ms") / 1000f));
            c.steps.add(p);
        }
        return c;
    }

    private Ref named(JSONObject o) {
        Ref r = ref(o.optString("src", me), o.optInt("in"));
        if (r != null) return r;
        r = new Ref();
        r.node = o.optString("src", me);
        r.ch = o.optInt("in");
        r.name = "Input " + r.ch;
        return r;
    }

    /** True if the board already has a pairing combo. */
    static boolean hasPair(JSONObject info) {
        JSONObject cfg = info == null ? null : info.optJSONObject("config");
        JSONObject c = cfg == null ? null : cfg.optJSONObject("combos");
        JSONObject p = c == null ? null : c.optJSONObject("pair");
        JSONArray s = p == null ? null : p.optJSONArray("steps");
        return s != null && s.length() > 0;
    }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        cur.run();
    }

    private void to(Runnable r) { cur = r; show(); }

    /** The phone's back button. */
    void back() { if (a.busy) return; if (which < 0) a.boardPage(); else to(this::list); }

    // ---------- the list ----------

    private void list() {
        which = -1;
        a.title("Secret switch combos");
        a.text(a.page, "Do these with the real switches, with no laptop and no BOOT button.", 14, false).setAlpha(0.75f);
        boolean button = false;
        for (Ref r : refs) button |= !r.latched;
        if (!Setup.firmwareOk(a.info)) {
            a.text(a.page, "Recording needs newer firmware on this board. Update it from the board's page first.", 15, true);
            button = false;
        } else if (!button)
            a.text(a.page, "This board has no push buttons or sensors to use. On an RX, set up its outputs first; on a TX, add a button.", 15, true);
        for (int k = 0; k < 3; k++) {
            if (k != 1 && !vehicle) continue;
            final int fk = k;
            final Combo c = combos[k];
            LinearLayout d = a.card();
            a.text(d, TITLES[k], 17, true);
            a.text(d, HELP[k], 13, false).setAlpha(0.7f);
            if (k == 1 && !a.info.optBoolean("web")) a.text(d, "The web page is off for this board. Turn it on from the board's page for this to work.", 13, false).setTextColor(0xFFF0C48A);
            a.text(d, c == null ? "Not set" : c.say(), 15, true);
            if (button) a.button(d, c == null ? "Record it" : "Change it", v -> { which = fk; trying = false; to(this::record); });
            if (button && c != null) a.button(d, "Try it", v -> { which = fk; trying = true; to(this::record); });
            if (c != null) a.button(d, "Remove", v -> a.confirm("Remove this combo?", TITLES[fk], () -> store(fk, null))).setAlpha(0.7f);
        }
        a.button(a.page, "Back", v -> a.boardPage()).setAlpha(0.7f);
    }

    // ---------- recording ----------

    /** Edges from the board turned into steps. Kept apart from the screen; touched only by the worker under lock. */
    private final class Tape {
        final Map<String, Long> down = new HashMap<>();
        final Map<String, Boolean> state = new HashMap<>();
        Combo c = new Combo();
        long lastUp;             // board time of the last step's end (0 = none yet)
        boolean slow;

        void clear() { c = new Combo(); lastUp = 0; slow = false; down.clear(); }

        void mask(String node, int bits) { for (Ref r : refs) if (r.node.equals(node)) state.put(r.node + r.ch, ((bits >> (r.ch - 1)) & 1) == 1); }

        void edge(String node, int in, boolean on, long t) {
            Ref r = ref(node, in);
            if (r == null) return;
            String k = node + in;
            state.put(k, on);
            if (r.latched) return;
            if (on) {
                down.put(k, t);
                if (c.steps.isEmpty()) {
                    c.on.clear();
                    for (Ref x : refs) if (x.latched && Boolean.TRUE.equals(state.get(x.node + x.ch))) c.on.add(x);
                } else {
                    Step l = c.steps.get(c.steps.size() - 1);
                    if (t - lastUp > (l.r == r && l.presses > 0 ? PRESS_GAP : STEP_GAP)) slow = true;
                }
                return;
            }
            Long d = down.remove(k);
            if (d == null) return;
            Step l = c.steps.isEmpty() ? null : c.steps.get(c.steps.size() - 1);
            if (t - d >= HOLD) {
                Step s = new Step();
                s.r = r;
                s.hold = (int) Math.max(1, Math.min(60, Math.round((t - d) / 1000.0)));
                c.steps.add(s);
            } else if (l != null && l.r == r && l.presses > 0) l.presses++;
            else {
                Step s = new Step();
                s.r = r;
                s.presses = 1;
                c.steps.add(s);
            }
            lastUp = t;
        }
    }

    private void record() {
        final Combo target = combos[which];
        a.title(trying ? "Do it now" : "Do your combo now");
        a.text(a.page, trying ? target.say() : "For: " + TITLES[which].toLowerCase() + ". Use the real switches. Presses and holds both count.", 15, false);
        a.text(a.page, "This board's outputs stay off while you do it. Other boards still react, so stand clear.", 13, false).setAlpha(0.7f);
        LinearLayout c = a.card();
        final TextView msg = a.text(c, "Waiting for you to press something…", 19, false);
        final TextView hint = a.text(c, "", 15, true);
        hint.setTextColor(0xFFF0C48A);
        final Tape tape = new Tape();
        final String[] err = {null};
        final long[] boardNow = {0};
        work(() -> {
            long next = Long.MAX_VALUE;
            while (running) {
                try {
                    JSONObject r = a.node.send(new JSONObject().put("cmd", "edges").put("from", next == Long.MAX_VALUE ? 4000000000L : next).put("quiet", true), 1200);
                    if (r == null || !r.optBoolean("ok")) err[0] = r == null ? "No answer from the board" : r.optString("error");
                    else synchronized (lock) {
                        err[0] = null;
                        JSONArray e = r.optJSONArray("edges");
                        if (next == Long.MAX_VALUE) {   // first look: only what's on right now
                            JSONObject m = r.optJSONObject("now_on");
                            if (m != null) for (java.util.Iterator<String> it = m.keys(); it.hasNext(); ) { String k = it.next(); tape.mask(k, m.optInt(k)); }
                        } else for (int i = 0; e != null && i < e.length(); i++) {
                            JSONObject x = e.optJSONObject(i);
                            tape.edge(x.optString("src"), x.optInt("in"), x.optBoolean("on"), x.optLong("t"));
                        }
                        next = r.optLong("next");
                        boardNow[0] = r.optLong("now");
                    }
                } catch (Exception e) { err[0] = e.getMessage(); }
                sleep(a.viaBle() ? 200 : 70);
            }
            try { a.node.send(new JSONObject().put("cmd", "edges").put("from", 4000000000L).put("quiet", false), 800); } catch (Exception ignored) {}
        });
        final Button save = trying ? null : a.button(a.page, "Save this combo", v -> {
            Combo got;
            synchronized (lock) { got = tape.c; }
            store(which, got);
        });
        if (save != null) {
            save.setBackground(Cine.box(Cine.AMBER, 0, 4 * a.dp, 0));
            save.setTextColor(0xFF17120A);
            a.button(a.page, "Start over", v -> { synchronized (lock) { tape.clear(); } });
        }
        a.button(a.page, trying ? "Done" : "Back", v -> back()).setAlpha(0.7f);
        every(80, () -> {
            if (err[0] != null) { msg.setText(err[0]); return; }
            synchronized (lock) {
                Combo x = tape.c;
                boolean ok = false;
                if (x.steps.isEmpty()) {
                    if (save != null || hint.getText().length() == 0) msg.setText("Waiting for you to press something…");
                    if (save != null) hint.setText("");
                } else if (trying) {
                    msg.setText(x.say());
                    hint.setText("");
                    if (tape.down.isEmpty() && boardNow[0] - tape.lastUp > 1700) {   // finished
                        boolean yes = matches(x, target) && !tape.slow;
                        hint.setText(yes ? "✓ That's it. It works." : tape.slow ? "Right idea, but too slow. Leave less time between presses." : "Not quite. Have another go.");
                        hint.setTextColor(yes ? 0xFF7FD08A : 0xFFF0C48A);
                        tape.clear();
                    }
                } else {
                    msg.setText(x.say());
                    String clash = null;
                    for (int k = 0; k < 3; k++) if (k != which && combos[k] != null && combos[k].key().equals(x.key())) clash = TITLES[k];
                    boolean starter = false;
                    for (Step s : x.steps) starter |= s.r.starter;
                    ok = x.size() >= 4 && clash == null && !tape.slow && x.steps.size() <= 16;
                    hint.setText(tape.slow ? "Too slow. Leave less than a second between presses, then tap Start over."
                            : clash != null ? "That's already used for \"" + clash.toLowerCase() + "\"."
                            : x.size() < 4 ? "Too easy to do by accident. Add a bit more."
                            : starter ? "Doing this for real will also crank the engine." : "");
                }
                if (save != null) { save.setEnabled(ok); save.setAlpha(ok ? 1f : 0.4f); }
            }
        });
    }

    /** Same switches in the same order. Holding longer than needed is fine, as it is on the board. */
    private static boolean matches(Combo got, Combo want) {
        if (got.steps.size() != want.steps.size()) return false;
        for (int i = 0; i < got.steps.size(); i++) {
            Step g = got.steps.get(i), w = want.steps.get(i);
            if (!g.r.is(w.r.node, w.r.ch) || (g.presses > 0) != (w.presses > 0) || g.presses != w.presses || g.hold < w.hold) return false;
        }
        for (Ref r : want.on) { boolean f = false; for (Ref x : got.on) f |= x.is(r.node, r.ch); if (!f) return false; }
        for (Ref r : want.off) for (Ref x : got.on) if (x.is(r.node, r.ch)) return false;
        return true;
    }

    // ---------- saving ----------

    private static JSONObject json(Combo c) throws Exception {
        JSONArray w = new JSONArray(), s = new JSONArray();
        for (Ref r : c.on) w.put(new JSONObject().put("src", r.node).put("in", r.ch).put("want", true));
        for (Ref r : c.off) w.put(new JSONObject().put("src", r.node).put("in", r.ch).put("want", false));
        for (Step x : c.steps) {
            JSONObject o = new JSONObject().put("src", x.r.node).put("in", x.r.ch);
            // A little under what was recorded, so doing it the same way again always counts.
            if (x.presses > 0) o.put("presses", x.presses); else o.put("hold_ms", Math.max(700, x.hold * 1000 - 400));
            s.put(o);
        }
        return new JSONObject().put("while", w).put("steps", s);
    }

    private void store(int k, Combo c) {
        a.stopLive();
        final Combo before = combos[k];
        combos[k] = c;
        a.busy = true;
        a.progressPage("Saving", "Sending to the board…");
        a.bg.execute(() -> {
            String err = null;
            try {
                JSONObject all = new JSONObject();
                for (int i = 0; i < 3; i++) if (combos[i] != null) all.put(NAMES[i], json(combos[i]));
                JSONObject r = a.node.send(new JSONObject().put("cmd", "set").put("combos", all), 4000);
                if (r == null) err = "No answer from the board.";
                else if (!r.optBoolean("ok")) err = r.optString("error");
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe != null) combos[k] = before;
                to(this::list);
                if (fe != null) a.toastPage("Didn't save: " + fe);
            });
        });
    }
}
