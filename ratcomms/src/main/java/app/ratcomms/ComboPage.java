package app.ratcomms;

import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Switch sequences: what a person does on the real switches to open pairing, unlock Ghost Start outputs or
 * clear a vehicle's paired phones. You do it once and the board's own timings are written down ("edges"
 * command); then every step can be fine-tuned (presses, holds in half seconds, "keep it held", time limits).
 * Steps can be on different boards, so a sequence can need two people. Stored as conditions that hold the
 * whole time ("while") + steps in order, and sent with {"cmd":"set"}, with the pairing lock and Ghost Start.
 */
class ComboPage extends LivePage {
    private static final String[] NAMES = {"pair", "ghost", "reset", "", "btint"};   // 3 is the input sequence, kept apart
    private String what(int k) { return k == 0 ? "Pairing sequence" : k == 1 ? ghostName(vehicle) + " sequence" : k == 2 ? "Clear paired phones" : k == 4 ? BT_INT : INPUT_SEQ; }

    /** The fifth sequence (firmware 0.37.0, item 30): pauses the Bluetooth link and lets a known phone in for 10 minutes. */
    static final String BT_INT = "Interrupt Bluetooth comms";
    static final String BT_INT_HELP = "Pauses the Bluetooth link between the boards and lets a phone that's set them up before connect for 10 minutes, "
            + "no cable needed. While it's paused, switches do nothing on the RX and its outputs go to their lost-link setting. "
            + "The link comes back by itself after 10 minutes, or straight away with Resume link in the app. Without a sequence, it's the USB cable only.";

    /** The fourth sequence (firmware 0.36.0): it switches outputs like any input, through its own input channel. */
    static final String INPUT_SEQ = "Switch an output";

    /** The same feature: Ghost Start on vehicles, Ghost Switch on everything else. */
    static String ghostName(boolean vehicle) { return vehicle ? "Ghost Start" : "Ghost Switch"; }
    static String ghostName(String node, Store store) {
        JSONObject g = store.groupOf(node);
        return ghostName(isVehicle(g == null ? null : Store.boardIn(g, node)));
    }
    static boolean isVehicle(JSONObject board) {
        JSONObject st = board == null ? null : board.optJSONObject("setup");
        return st != null ? Job.vehicle(st.optString("type")) : board != null && "Vehicle".equals(board.optString("role"));
    }
    // The board's default limits (firmware combo.h), with a little to spare when checking a recording.
    private static final int PRESS_GAP = 1500, STEP_GAP = 4000, HOLD = 900;
    private static final int STEADY = 80, DROPOUT = 150, SLACK = 500;   // the board's debounce and hold slack (combo.h)
    private static final int[] UNLOCK_S = {30, 60, 120, 300, 600, 1800};

    /** An input a sequence can use. */
    private static final class Ref {
        String node, name;
        int ch;
        boolean latched, starter;
        boolean is(String n, int c) { return node.equals(n) && ch == c; }
    }

    private static final class Step { Ref r; int presses, hold; boolean keep; }   // hold in ms

    private static final class Combo {
        final List<Ref> on = new ArrayList<>(), off = new ArrayList<>();
        final List<Step> steps = new ArrayList<>();
        int pressGap, stepGap, total;   // ms, 0 = the board's default
        boolean timed;                  // false: order only (holds can be any length); true: holds must match
        boolean holds() { for (Step s : steps) if (s.presses == 0) return true; return false; }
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

        List<String> conds() {
            List<String> c = new ArrayList<>();
            for (Ref r : on) c.add(r.name + " on");
            for (Ref r : off) c.add(r.name + " off");
            return c;
        }

        String say() {
            List<Object[]> l = new ArrayList<>();
            for (Step s : steps) l.add(new Object[]{s.r.name, s.presses, timed ? s.hold : 0, s.keep});
            return Job.say(conds(), l);
        }

        boolean twoBoards() {
            Set<String> n = new HashSet<>();
            for (Step s : steps) n.add(s.r.node);
            return n.size() > 1;
        }
    }

    private static final class Out { int ch; String name; }

    private final String me;
    private final List<Ref> refs = new ArrayList<>();
    private final List<Out> outs = new ArrayList<>();
    private final Combo[] combos = new Combo[5];   // pair, ghost, reset, (0.36.0) the sequence used as an input, (0.37.0) interrupt Bluetooth comms
    private int seqCh, seqMs = 1000;
    private final boolean vehicle;
    private final Set<Integer> ghostOuts = new HashSet<>(), ghostIns = new HashSet<>();
    private int ghostMs = 60000;
    private boolean pairLock;
    private Runnable cur = this::list;
    private String screen = "list";   // list, ghost, record, tune
    private int which = -1;
    private boolean trying;

    ComboPage(MainActivity a) {
        super(a);
        me = a.info.optString("node");
        JSONObject cfg = a.info.optJSONObject("config"), g = a.store.groupOf(me);
        JSONObject mine = g == null ? null : Store.boardIn(g, me);
        addInputs(me, cfg == null ? null : cfg.optJSONArray("inputs"), mine);
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String n = b.optString("node");
            // A partner's inputs only count if this board already listens to it.
            if (!me.equals(n) && listensTo(cfg, n)) addInputs(n, b.optJSONArray("inputs"), b);
        }
        JSONArray os = cfg == null ? null : cfg.optJSONArray("outputs");
        for (int i = 0; os != null && i < os.length(); i++) {
            Out o = new Out();
            o.ch = os.optJSONObject(i).optInt("ch");
            o.name = os.optJSONObject(i).optString("name");
            if (o.name.isEmpty()) o.name = "Output " + o.ch;
            outs.add(o);
        }
        vehicle = isVehicle(mine);
        JSONObject have = cfg == null ? null : cfg.optJSONObject("combos");
        for (int k = 0; k < 3; k++) combos[k] = read(have == null ? null : have.optJSONObject(NAMES[k]));
        combos[4] = read(have == null ? null : have.optJSONObject(NAMES[4]));
        JSONObject si = cfg == null ? null : cfg.optJSONObject("seq_in");
        if (si != null && si.optInt("ch") > 0) {
            combos[3] = read(si);
            seqCh = si.optInt("ch");
            seqMs = si.optInt("ms", 1000);
        }
        pairLock = cfg != null && cfg.optBoolean("pair_lock");
        JSONObject gh = cfg == null ? null : cfg.optJSONObject("ghost");
        JSONArray go = gh == null ? null : gh.optJSONArray("outs");
        for (int i = 0; go != null && i < go.length(); i++) ghostOuts.add(go.optInt(i));
        JSONArray gi = gh == null ? null : gh.optJSONArray("ins");
        for (int i = 0; gi != null && i < gi.length(); i++) ghostIns.add(gi.optInt(i));
        if (gh != null) ghostMs = gh.optInt("ms", 60000);
    }

    private static boolean listensTo(JSONObject cfg, String node) {
        JSONArray m = cfg == null ? null : cfg.optJSONArray("map");
        for (int i = 0; m != null && i < m.length(); i++) if (node.equals(m.optJSONObject(i).optString("src"))) return true;
        return false;
    }

    private String boardName(String node) {
        JSONObject g = a.store.groupOf(me);
        JSONObject b = g == null ? null : Store.boardIn(g, node);
        String n = b == null ? "" : b.optString("name");
        return n.isEmpty() ? "board " + node : n;
    }

    private void addInputs(String node, JSONArray ins, JSONObject board) {
        JSONObject st = board == null ? null : board.optJSONObject("setup");
        JSONArray full = st == null ? null : st.optJSONArray("inputs");
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            Ref r = new Ref();
            r.node = node;
            r.ch = x.optInt("ch");
            r.name = x.optString("name").isEmpty() ? "Input " + r.ch : x.optString("name");
            if (!node.equals(me)) r.name += " (" + boardName(node) + ")";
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

    /** A sequence from the board, or null if there's none. */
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
            if (p.presses == 0) p.hold = Math.max(500, o.optInt("hold_ms"));
            p.keep = o.optBoolean("keep");
            c.steps.add(p);
        }
        c.pressGap = x.optInt("press_gap_ms");
        c.stepGap = x.optInt("step_gap_ms");
        c.total = x.optInt("total_ms");
        c.timed = x.optBoolean("timed");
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

    /** The board is set to use the Bluetooth link between boards (now, or from its next power-up). */
    static boolean btLinkSet(JSONObject info) {
        JSONObject b = info == null ? null : info.optJSONObject("btlink");
        return b != null && b.optBoolean("set");
    }

    /** True if the board has an Interrupt Bluetooth comms sequence. */
    static boolean hasBtInt(JSONObject info) {
        JSONObject cfg = info == null ? null : info.optJSONObject("config");
        JSONObject c = cfg == null ? null : cfg.optJSONObject("combos");
        JSONObject p = c == null ? null : c.optJSONObject("btint");
        JSONArray s = p == null ? null : p.optJSONArray("steps");
        return s != null && s.length() > 0;
    }

    /** True if the board already has a pairing sequence. */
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
    void back() {
        if (a.busy) return;
        if (screen.equals("list")) a.securityPage();
        else if (screen.equals("ghost")) to(this::list);
        else to(which == 1 ? this::ghost : this::list);
    }

    private boolean canRecord() {
        boolean button = false;
        for (Ref r : refs) button |= !r.latched;
        return button && Setup.firmwareOk(a.info);
    }

    // ---------- the list ----------

    private void list() {
        which = -1;
        screen = "list";
        a.title("Pairing Lock and " + ghostName(vehicle));
        a.text(a.page, "Secret sequences on the real switches: no laptop, no BOOT button.", 14, false).setAlpha(0.75f);
        if (!Setup.firmwareOk(a.info))
            a.text(a.page, "Recording needs newer firmware on this board. Update it from the board's page first.", 15, true);
        else if (!canRecord())
            a.text(a.page, "This board has no push buttons or sensors to use. On an RX, set up its outputs first; on a TX, add a button.", 15, true);

        // Pairing.
        LinearLayout d = a.card();
        a.titled(d, "Pairing Lock", pairLock);
        a.text(d, "The sequence opens pairing for 3 minutes (the light cycles red, blue, green), so this app or a new phone can connect by Bluetooth.",
                13, false).setAlpha(0.7f);
        sequenceCard(d, 0);
        final CheckBox lockBox = a.check(d, "Turn on: Bluetooth only opens after the sequence, or Keep open in the Radio menu", pairLock);
        a.text(d, (combos[0] == null ? "Record a sequence first. " : "") + "While this is off, Bluetooth opens for 10 minutes after each power-up. USB always works.",
                12, false).setAlpha(0.6f);
        lockBox.setEnabled(combos[0] != null);
        lockBox.setOnCheckedChangeListener((b, on) -> { if (on != pairLock) saveSettings(on, null, null, null); });

        // Ghost Start: its own page.
        LinearLayout g = a.card();
        a.titled(g, ghostName(vehicle), ghostOn());
        a.text(g, ghostOn() ? ghostSummary() : (vehicle ? "Lock" : "Hide") + " an output behind a secret switch / button sequence.", 13, false).setAlpha(0.75f);
        a.button(g, "Open " + ghostName(vehicle), v -> to(this::ghost));

        if (vehicle) {
            LinearLayout r = a.card();
            a.text(r, "Clear paired phones", 17, true);
            a.text(r, "Removes every paired phone. Everything else stays.", 13, false).setAlpha(0.7f);
            sequenceCard(r, 2);
        } else if (Fw.atLeast(a.info.optString("fw"), Rules.FW) && Fw.parse(a.info.optString("fw")) != null) {
            // A sequence that switches outputs like a button (0.36.0). Not on vehicles: Ratwire stays as it is.
            LinearLayout r = a.card();
            a.text(r, INPUT_SEQ, 17, true);
            a.text(r, combos[3] == null ? "The sequence works like a button press: pick what it switches on the Rules page."
                    : "Done right, it turns input " + seqCh + " on for " + secsShort(seqMs) + ", like a button. Pick what it switches on the Rules page.",
                    13, false).setAlpha(0.7f);
            sequenceCard(r, 3);
        }
        if (btLinkSet(a.info)) {
            LinearLayout r = a.card();
            a.text(r, BT_INT, 17, true);
            a.text(r, BT_INT_HELP, 13, false).setAlpha(0.7f);
            sequenceCard(r, 4);
        }
        a.back(a::securityPage);
    }

    /** Opens straight on the Ghost Start / Ghost Switch page (from the Security tab). */
    ComboPage ghostFirst() { cur = this::ghost; return this; }

    /** One sequence inside a card: what it is, and record / try / fine-tune / PDF / remove. */
    private void sequenceCard(LinearLayout d, int k) {
        final Combo c = combos[k];
        TextView t = a.text(d, c == null ? "No sequence yet" : c.say(), 15, true);
        if (c != null && c.twoBoards()) a.text(d, "Uses switches on more than one board: can be set up to need two people.", 12, false).setAlpha(0.6f);
        if (canRecord()) a.button(d, c == null ? "Record it" : "Record it again", v -> { which = k; trying = false; to(this::record); });
        if (c == null) return;
        if (canRecord()) a.button(d, "Try it", v -> { which = k; trying = true; to(this::record); });
        a.button(d, "Fine-tune the steps", v -> { which = k; to(this::tune); });
        if (c.holds()) {
            final CheckBox tb = a.check(d, "Also match how long each is held", c.timed);
            final TextView w = a.text(d, "Much harder to do reliably, in a hurry or in the cold. Each hold counts if it's within half a second "
                    + "or a quarter of the time, whichever is more.", 13, false);
            w.setTextColor(0xFFF0C48A);
            w.setVisibility(c.timed ? View.VISIBLE : View.GONE);
            dim(d, c.timed ? "" : "Order only: which switches, in which order, how many presses. Holds can be any length.");
            tb.setOnCheckedChangeListener((b, x) -> {
                Combo e = copy(c);
                e.timed = x;
                store(k, e);
            });
        }
        if (k < 2) a.button(d, "Save as PDF or send", v -> pdfAsk(k));
        a.button(d, "Remove", v -> a.confirm("Remove this sequence?", what(k), () -> {
            if (k == 0 && pairLock) { pairLock = false; saveSettings(false, null, null, null); }
            store(k, null);
        })).setAlpha(0.7f);
    }

    private void dim(LinearLayout d, String t) { if (!t.isEmpty()) a.text(d, t, 12, false).setAlpha(0.6f); }

    // ---------- Ghost Start ----------

    private boolean ghostOn() { return !ghostOuts.isEmpty() || !ghostIns.isEmpty(); }

    private List<Ref> myIns() {
        List<Ref> l = new ArrayList<>();
        for (Ref r : refs) if (r.node.equals(me)) l.add(r);
        return l;
    }

    private List<String> lockedNames() {
        List<String> n = new ArrayList<>();
        for (Ref r : myIns()) if (ghostIns.contains(r.ch)) n.add(r.name);
        for (Out o : outs) if (ghostOuts.contains(o.ch)) n.add(o.name);
        return n;
    }

    private String ghostSummary() {
        return "Locks: " + String.join(", ", lockedNames()) + (combos[1] == null ? " (no sequence yet, so nothing is locked)" : ". Works for " + secsShort(ghostMs) + " after the sequence");
    }

    private void ghost() {
        which = 1;
        screen = "ghost";
        a.title(ghostName(vehicle));
        final List<Ref> mine = myIns();
        a.text(a.page, (mine.isEmpty() ? "Pick the outputs to lock. They stay off" : "Pick the switches to lock. Whatever they control won't work")
                + " until the sequence is done. Get it wrong and nothing happens: no light, no clue why.",
                14, false).setAlpha(0.75f);
        if (mine.isEmpty() && outs.isEmpty()) {
            a.text(a.card(), "This board has no inputs or outputs to lock yet. Set it up first.", 15, true);
            a.back(() -> to(this::list));
            return;
        }
        LinearLayout c = a.card();
        final CheckBox on = a.check(c, "Use " + ghostName(vehicle), ghostOn());
        final LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        c.addView(body);
        final List<CheckBox> inPicks = new ArrayList<>(), outPicks = new ArrayList<>();
        boolean fresh = !ghostOn();   // nothing picked yet: suggest the start button
        if (!mine.isEmpty()) {
            a.text(body, "Lock these switches", 15, true);
            dim(body, "Not sent to the receivers until the sequence is done. Already on at power-up: let go and press again.");
            for (Ref r : mine) inPicks.add(a.check(body, r.name, ghostIns.contains(r.ch) || (fresh && r.starter)));
        }
        if (!outs.isEmpty()) {
            a.text(body, "Lock these outputs", 15, true);
            for (Out o : outs) outPicks.add(a.check(body, o.name, ghostOuts.contains(o.ch)));
        }
        a.text(body, "After the sequence, they work for", 15, true);
        List<String> times = new ArrayList<>();
        int sel = 1;
        for (int i = 0; i < UNLOCK_S.length; i++) { times.add(secsShort(UNLOCK_S[i] * 1000)); if (UNLOCK_S[i] * 1000 == ghostMs) sel = i; }
        final android.widget.Spinner sp = a.spinner(body, times, sel);
        body.setVisibility(on.isChecked() ? View.VISIBLE : View.GONE);
        on.setOnCheckedChangeListener((b, x) -> body.setVisibility(x ? View.VISIBLE : View.GONE));
        a.button(c, "Save", v -> {
            Set<Integer> wi = new HashSet<>(), wo = new HashSet<>();
            if (on.isChecked()) {
                for (int i = 0; i < mine.size(); i++) if (inPicks.get(i).isChecked()) wi.add(mine.get(i).ch);
                for (int i = 0; i < outs.size(); i++) if (outPicks.get(i).isChecked()) wo.add(outs.get(i).ch);
            }
            if (on.isChecked() && wi.isEmpty() && wo.isEmpty()) { a.toastPage("Pick at least one thing to lock."); return; }
            saveSettings(null, wi, wo, UNLOCK_S[sp.getSelectedItemPosition()] * 1000);
        });
        LinearLayout s = a.card();
        a.text(s, "The sequence", 17, true);
        a.text(s, "Any inputs this board listens to, on this board or its partners. Put steps on switches far apart and "
                + "give it a short time limit, and it takes two people.", 13, false).setAlpha(0.7f);
        sequenceCard(s, 1);
        a.back(() -> to(this::list));
    }

    private static String secsShort(int ms) {
        int s = ms / 1000;
        return s < 60 ? s + " seconds" : s % 60 == 0 ? (s / 60) + (s == 60 ? " minute" : " minutes") : Job.secs(ms);
    }

    // ---------- fine-tuning ----------

    private void tune() {
        final Combo c = combos[which];
        if (c == null) { to(this::list); return; }
        final Combo e = copy(c);
        screen = "tune";
        a.title("Fine-tune");
        a.text(a.page, what(which), 14, false).setAlpha(0.7f);
        final TextView said = a.text(a.page, e.say(), 15, true);
        final Runnable redo = () -> said.setText(e.say());
        for (int i = 0; i < e.steps.size(); i++) {
            final Step st = e.steps.get(i);
            LinearLayout d = a.card();
            a.text(d, "Step " + (i + 1) + ": " + st.r.name, 16, true);
            if (st.presses > 0) stepper(d, "Presses", () -> String.valueOf(st.presses), v -> { st.presses = clamp(st.presses + v, 1, 20); redo.run(); });
            else if (e.timed) stepper(d, "Hold for", () -> Job.secs(st.hold), v -> { st.hold = clamp(st.hold + v * 500, 500, 60000); redo.run(); });
            else dim(d, "Press or hold, any length. To set a time, tick \"Also match how long each is held\".");
            CheckBox k = a.check(d, "Keep it held until the end", st.keep);
            k.setOnCheckedChangeListener((b, x) -> { st.keep = x; redo.run(); });
        }
        LinearLayout t = a.card();
        a.text(t, "Time limits", 16, true);
        stepper(t, "Between presses", () -> Job.secs(e.pressGap > 0 ? e.pressGap : PRESS_GAP), v -> { e.pressGap = clamp((e.pressGap > 0 ? e.pressGap : PRESS_GAP) + v * 500, 500, 10000); });
        stepper(t, "To start the next step", () -> Job.secs(e.stepGap > 0 ? e.stepGap : STEP_GAP), v -> { e.stepGap = clamp((e.stepGap > 0 ? e.stepGap : STEP_GAP) + v * 500, 500, 30000); });
        stepper(t, "Whole sequence", () -> e.total > 0 ? Job.secs(e.total) : "No limit", v -> { e.total = e.total == 0 && v < 0 ? 0 : clamp((e.total > 0 ? e.total : 0) + v * 1000, 0, 300000); });
        a.text(t, "Short limits plus switches far apart = it needs two people.", 12, false).setAlpha(0.6f);
        Button save = a.button(a.page, "Save", v -> store(which, e));
        save.setBackground(Cine.box(Cine.AMBER, 0, 4 * a.dp, 0));
        save.setTextColor(0xFF17120A);
        a.back(() -> back());
    }

    private interface Num { String get(); }
    private interface Bump { void by(int v); }

    private void stepper(LinearLayout parent, String label, Num n, Bump b) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView l = a.text(row, label, 14, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        Button m = a.button(row, "−", null);
        final TextView v = a.text(row, n.get(), 15, true);
        v.setPadding(12 * a.dp, 0, 12 * a.dp, 0);
        Button p = a.button(row, "+", null);
        m.setOnClickListener(x -> { b.by(-1); v.setText(n.get()); });
        p.setOnClickListener(x -> { b.by(1); v.setText(n.get()); });
        for (Button x : new Button[]{m, p}) x.setLayoutParams(new LinearLayout.LayoutParams(48 * a.dp, 48 * a.dp));
        parent.addView(row);
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static Combo copy(Combo c) {
        Combo e = new Combo();
        e.on.addAll(c.on);
        e.off.addAll(c.off);
        for (Step s : c.steps) { Step t = new Step(); t.r = s.r; t.presses = s.presses; t.hold = s.hold; t.keep = s.keep; e.steps.add(t); }
        e.pressGap = c.pressGap; e.stepGap = c.stepGap; e.total = c.total; e.timed = c.timed;
        return e;
    }

    // ---------- PDF ----------

    private void pdfAsk(int k) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(20 * a.dp, 8 * a.dp, 20 * a.dp, 0);
        a.text(box, "Optional password. Tell it to them out loud or text it: never in the same email.", 13, false).setAlpha(0.8f);
        final EditText pw = a.edit(box, "", "Password (leave empty for none)");
        new android.app.AlertDialog.Builder(a)
                .setTitle("PDF of the " + (k == 0 ? "pairing" : ghostName(vehicle)) + " sequence")
                .setView(box)
                .setPositiveButton("Make it", (dlg, w) -> pdf(k, pw.getText().toString()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pdf(int k, String password) {
        Combo c = combos[k];
        if (c == null) return;
        try {
            SequencePdf.Sheet s = new SequencePdf.Sheet();
            s.brand = Product.NAME;
            s.title = k == 0 ? "Pairing sequence" : ghostName(vehicle);
            s.what = k == 0 ? (pairLock ? "Pairing lock on" : "Opens pairing") : "Unlocks: " + ghostSummaryShort();
            JSONObject g = a.store.groupOf(me);
            s.site = g == null ? "" : g.optString("name");
            Set<String> nodes = new java.util.LinkedHashSet<>();
            nodes.add(me);
            for (Step st : c.steps) nodes.add(st.r.node);
            List<String> bn = new ArrayList<>();
            for (String n : nodes) bn.add(boardName(n));
            s.boards = String.join(", ", bn);
            s.date = new SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(new Date());
            s.whileOn.addAll(c.conds());
            for (Step st : c.steps) s.steps.add(new SequencePdf.Step(st.r.name, st.presses, c.timed ? st.hold : 0, st.keep));
            s.pressGapMs = c.pressGap > 0 ? c.pressGap : PRESS_GAP;
            s.stepGapMs = c.stepGap > 0 ? c.stepGap : STEP_GAP;
            s.totalMs = c.total;
            if (k == 0) s.warning = "Keep this somewhere safe. With the pairing lock on, this sequence is the key to adding boards.";
            else s.warning = "Keep this somewhere safe. Anyone with this sheet and the switches can unlock " + ghostSummaryShort() + ".";
            byte[] pdf = SequencePdf.make(s, password);
            String name = (k == 0 ? "Pairing sequence" : ghostName(vehicle)) + (s.site.isEmpty() ? "" : " - " + s.site.replaceAll("[^A-Za-z0-9 _.-]", "")) + ".pdf";
            File dir = ShareFiles.dir(a);
            File[] old = dir.listFiles();
            for (int i = 0; old != null && i < old.length; i++) //noinspection ResultOfMethodCallIgnored
                old[i].delete();
            File f = new File(dir, name);
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(pdf); }
            Intent send = new Intent(Intent.ACTION_SEND).setType("application/pdf")
                    .putExtra(Intent.EXTRA_STREAM, ShareFiles.uri(f))
                    .putExtra(Intent.EXTRA_SUBJECT, s.title + (s.site.isEmpty() ? "" : ": " + s.site))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(send, "Save or send the PDF"));
        } catch (Exception e) {
            a.failed("Couldn't make the PDF: " + e.getMessage());
        }
    }

    private String ghostSummaryShort() {
        List<String> n = lockedNames();
        return n.isEmpty() ? "nothing yet" : String.join(", ", n);
    }

    // ---------- recording ----------

    /** Edges from the board turned into steps. Kept apart from the screen; touched only by the worker under lock. */
    private final class Tape {
        final Map<String, Long> down = new HashMap<>();
        final Map<String, Step> holding = new HashMap<>();   // held while later steps happened: already a "keep" step
        final Map<String, Boolean> state = new HashMap<>();
        Combo c = new Combo();
        long lastUp;             // board time of the last step's end (0 = none yet)
        String relKey;           // the last hold that ended, in case it was only a dropout
        long relAt, relDown, relUp;
        Step relStep;
        boolean slow;
        int pressGap = PRESS_GAP, stepGap = STEP_GAP;

        void clear() { c = new Combo(); lastUp = 0; slow = false; down.clear(); holding.clear(); relStep = null; }

        void mask(String node, int bits) { for (Ref r : refs) if (r.node.equals(node)) state.put(r.node + r.ch, ((bits >> (r.ch - 1)) & 1) == 1); }

        void edge(String node, int in, boolean on, long t) {
            Ref r = ref(node, in);
            if (r == null) return;
            String k = node + in;
            state.put(k, on);
            if (r.latched) return;
            if (on) {
                // A hold that dropped out for under 150 ms (a bouncy switch or wire): it's still the same hold.
                if (k.equals(relKey) && relStep != null && t - relAt < DROPOUT && !c.steps.isEmpty() && c.steps.get(c.steps.size() - 1) == relStep) {
                    c.steps.remove(c.steps.size() - 1);
                    down.put(k, relDown);
                    lastUp = relUp;
                    relStep = null;
                    return;
                }
                // Something else is still held from before, long enough to be a hold: it's a step that's kept held.
                for (Map.Entry<String, Long> e : down.entrySet()) {
                    if (holding.containsKey(e.getKey()) || t - e.getValue() < HOLD) continue;
                    Ref hr = null;
                    for (Ref x : refs) if ((x.node + x.ch).equals(e.getKey())) hr = x;
                    if (hr == null) continue;
                    Step s = new Step();
                    s.r = hr;
                    s.hold = (int) Math.max(500, Math.min(60000, (t - e.getValue()) / 500 * 500));
                    s.keep = true;
                    c.steps.add(s);
                    holding.put(e.getKey(), s);
                    lastUp = t;
                }
                down.put(k, t);
                if (c.steps.isEmpty()) {
                    c.on.clear();
                    for (Ref x : refs) if (x.latched && Boolean.TRUE.equals(state.get(x.node + x.ch))) c.on.add(x);
                } else {
                    Step l = c.steps.get(c.steps.size() - 1);
                    if (t - lastUp > (l.r == r && l.presses > 0 ? pressGap : stepGap)) slow = true;
                }
                return;
            }
            Long d = down.remove(k);
            if (d == null) return;
            if (holding.remove(k) != null) return;   // its step was written when the next one began
            if (t - d < STEADY) return;              // shorter than 80 ms: bounce or a bump, not a press
            long upBefore = lastUp;
            Step l = c.steps.isEmpty() ? null : c.steps.get(c.steps.size() - 1);
            if (t - d >= HOLD) {
                Step s = new Step();
                s.r = r;
                // Rounded down to half a second, so doing it the same way again always counts.
                s.hold = (int) Math.max(500, Math.min(60000, (t - d) / 500 * 500));
                c.steps.add(s);
                relKey = k; relAt = t; relDown = d; relUp = upBefore; relStep = s;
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
        screen = "record";
        a.title(trying ? "Do it now" : "Do your sequence now");
        a.text(a.page, trying ? target.say() : "For: " + what(which).toLowerCase() + ". Use the real switches. Presses and holds both count. "
                + "Hold one switch while you do the next steps and it's marked \"keep it held\".", 15, false);
        a.text(a.page, "This board's outputs stay off while you do it. Other boards still react, so stand clear.", 13, false).setAlpha(0.7f);
        LinearLayout c = a.card();
        final TextView msg = a.text(c, "Waiting for you to press something…", 19, false);
        final TextView hint = a.text(c, "", 15, true);
        hint.setTextColor(0xFFF0C48A);
        final Tape tape = new Tape();
        if (trying && target != null) {
            if (target.pressGap > 0) tape.pressGap = target.pressGap;
            if (target.stepGap > 0) tape.stepGap = target.stepGap;
        }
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
        final Button save = trying ? null : a.button(a.page, "Save this sequence", v -> {
            Combo got;
            synchronized (lock) { got = tape.c; }
            store(which, got);
        });
        if (save != null) {
            save.setBackground(Cine.box(Cine.AMBER, 0, 4 * a.dp, 0));
            save.setTextColor(0xFF17120A);
            a.button(a.page, "Start over", v -> { synchronized (lock) { tape.clear(); } });
        }
        a.back(trying ? "Done" : "Back", () -> back());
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
                    for (int k = 0; k < combos.length; k++) if (k != which && combos[k] != null && combos[k].key().equals(x.key())) clash = what(k);
                    boolean starter = false;
                    for (Step s : x.steps) starter |= s.r.starter;
                    ok = x.size() >= 4 && clash == null && !tape.slow && x.steps.size() <= 16;
                    hint.setText(tape.slow ? "Too slow. Leave less than a second between presses, then tap Start over."
                            : clash != null ? "That's already used for \"" + clash.toLowerCase() + "\"."
                            : x.size() < 4 ? "Too easy to do by accident. Add a bit more."
                            : starter && which != 1 ? "Doing this for real will also crank the engine." : "");
                }
                if (save != null) { save.setEnabled(ok); save.setAlpha(ok ? 1f : 0.4f); }
            }
        });
    }

    /** Same switches in the same order, as the board checks it: order only, or with hold times and their slack. */
    private static boolean matches(Combo got, Combo want) {
        if (got.steps.size() != want.steps.size()) return false;
        for (int i = 0; i < got.steps.size(); i++) {
            Step g = got.steps.get(i), w = want.steps.get(i);
            if (!g.r.is(w.r.node, w.r.ch)) return false;
            if (!want.timed || w.presses > 0) {
                int gn = g.presses > 0 ? g.presses : 1, wn = w.presses > 0 ? w.presses : 1;
                if (gn != wn || (want.timed && g.presses == 0)) return false;
            } else {
                if (g.presses > 0) return false;
                int slack = Math.max(SLACK, w.hold / 4);
                // Recorded holds are rounded down to half a second, so allow that too.
                if (g.hold + 499 < w.hold - slack || (!w.keep && g.hold > w.hold + slack)) return false;
            }
            if (w.keep && !g.keep) return false;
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
            if (x.presses > 0) o.put("presses", x.presses); else o.put("hold_ms", Math.max(500, x.hold));
            if (x.keep) o.put("keep", true);
            s.put(o);
        }
        JSONObject o = new JSONObject().put("while", w).put("steps", s);
        if (c.pressGap > 0) o.put("press_gap_ms", c.pressGap);
        if (c.stepGap > 0) o.put("step_gap_ms", c.stepGap);
        if (c.total > 0) o.put("total_ms", c.total);
        if (c.timed) o.put("timed", true);
        return o;
    }

    private void store(int k, Combo c) {
        if (k == 3) { storeInput(c); return; }
        a.stopLive();
        final Combo before = combos[k];
        combos[k] = c;
        send(new Runnable() { public void run() { combos[k] = before; } }, () -> {
            JSONObject all = new JSONObject();
            for (int i = 0; i < combos.length; i++) if (i != 3 && combos[i] != null) all.put(NAMES[i], json(combos[i]));
            return new JSONObject().put("cmd", "set").put("combos", all);
        });
    }

    /** The sequence used as an input: its own input channel, the first one this board doesn't use. */
    private void storeInput(Combo c) {
        a.stopLive();
        final Combo before = combos[3];
        final int chBefore = seqCh;
        combos[3] = c;
        if (c != null && seqCh == 0) seqCh = freeInputCh();
        if (c != null && seqCh == 0) { combos[3] = before; a.failed("This board has no input channel left for the sequence."); return; }
        send(() -> { combos[3] = before; seqCh = chBefore; }, () -> {
            JSONObject si = c == null ? new JSONObject().put("ch", 0) : json(c).put("ch", seqCh).put("ms", seqMs);
            if (c == null) seqCh = 0;
            return new JSONObject().put("cmd", "rules").put("seq_in", si);
        });
    }

    private int freeInputCh() {
        JSONObject cfg = a.info.optJSONObject("config");
        Set<Integer> used = new HashSet<>();
        JSONArray ins = cfg == null ? null : cfg.optJSONArray("inputs");
        for (int i = 0; ins != null && i < ins.length(); i++) used.add(ins.optJSONObject(i).optInt("ch"));
        JSONObject wg = cfg == null ? null : cfg.optJSONObject("wiegand");
        if (wg != null) used.add(wg.optInt("ch"));
        for (int ch = 16; ch >= 1; ch--) if (!used.contains(ch)) return ch;  // from the top, away from the real inputs
        return 0;
    }

    /** Pairing lock and/or Ghost Start settings (null = leave as it is). */
    private void saveSettings(Boolean lockOn, Set<Integer> gIns, Set<Integer> gOuts, Integer ms) {
        a.stopLive();
        final boolean lockBefore = pairLock;
        final Set<Integer> insBefore = new HashSet<>(ghostIns), outsBefore = new HashSet<>(ghostOuts);
        final int msBefore = ghostMs;
        if (lockOn != null) pairLock = lockOn;
        if (gOuts != null) { ghostOuts.clear(); ghostOuts.addAll(gOuts); ghostIns.clear(); ghostIns.addAll(gIns); }
        if (ms != null) ghostMs = ms;
        send(() -> { pairLock = lockBefore; ghostOuts.clear(); ghostOuts.addAll(outsBefore); ghostIns.clear(); ghostIns.addAll(insBefore); ghostMs = msBefore; }, () -> {
            JSONObject q = new JSONObject().put("cmd", "set");
            if (lockOn != null) q.put("pair_lock", lockOn);
            if (gOuts != null) q.put("ghost", new JSONObject().put("outs", sorted(gOuts)).put("ins", sorted(gIns)).put("ms", ghostMs));
            return q;
        });
    }

    private static JSONArray sorted(Set<Integer> x) {
        Integer[] l = x.toArray(new Integer[0]);
        Arrays.sort(l);
        return new JSONArray(Arrays.asList(l));
    }

    private interface Make { JSONObject make() throws Exception; }

    private void send(Runnable undo, Make q) {
        a.busy = true;
        final Runnable back = which == 1 ? (Runnable) this::ghost : this::list;
        a.progressPage("Saving", "Sending to the board…");
        a.bg.execute(() -> {
            String err = null;
            try {
                JSONObject r = a.node.send(q.make(), 4000);
                if (r == null) err = "No answer from the board.";
                else if (!r.optBoolean("ok")) err = r.optString("error");
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe != null) undo.run();
                to(back);
                if (fe != null) a.failed("Didn't save: " + fe);
            });
        });
    }
}
