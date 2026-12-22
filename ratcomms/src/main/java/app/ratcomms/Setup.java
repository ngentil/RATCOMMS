package app.ratcomms;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Setting up a board, one thing at a time. A TX board only has inputs, an RX board only has outputs, and
 * the RX is where you say which inputs set off which outputs. What's available for each kind of job, and
 * how it all becomes board settings, is in Job.
 */
class Setup extends LivePage {
    private static final int RED = 0xFFA5140C;

    private final Boards.Board bd;
    private final String nodeId;
    private final ArrayDeque<Runnable> backs = new ArrayDeque<>();
    private int listDepth = -1;   // how deep the back stack was on the input (or output) list, for "Back to the list"

    /** Straight back to the list of inputs or outputs, without stepping back through each one. */
    private void backToList() {
        if (listDepth < 0 || listDepth >= backs.size()) { back(); return; }
        while (backs.size() > listDepth + 1) backs.pop();
        cur = backs.pop();
        show();
    }
    private Runnable cur;

    private String type;                 // Job type: "car", "gate", ...
    private boolean isTx;
    private boolean rxSide;   // setting up an RX: its status light stays off meanwhile
    private JSONObject group;            // the job's group; null = a new one is made on save
    private String jobName = "";
    private String txNode = "", place = "";
    private final List<Job.In> ins = new ArrayList<>();      // TX: this board's. RX: the TX's.
    private final List<Job.Out> outs = new ArrayList<>();
    private final Set<Integer> oldCh = new HashSet<>();      // channels other boards may still point at
    private String link;                 // RX: cable | both | air | lora
    private String want;                 // wireless choice waiting for the warning to be accepted
    private boolean lora;                // TX: also send over LoRa
    private int region, range;
    private Boolean relayLow;            // last answer to "it's backwards": the next relay is probably the same
    private boolean suggested;
    private boolean canCable;            // this RX could use a cable (no other one does)
    private boolean editingRx;           // an RX that was set up before: its own outputs come back
    private boolean joined;              // TX: it joins a job that already has one (item 56): it has a spot of its own, and the job keeps its name
    private boolean moveOk;              // agreed to move this board to another group

    Setup(MainActivity a) {
        super(a);
        Boards.Board b = Boards.byId(a.info.optString("board"));
        bd = b != null ? b : Boards.ALL[0];
        nodeId = a.info.optString("node");
    }

    /** The board needs firmware with the newer output settings. */
    static boolean firmwareOk(JSONObject info) {
        try {
            String[] v = info.optString("fw").replaceAll("[^0-9.]", "").split("\\.");
            int major = Integer.parseInt(v[0]), minor = Integer.parseInt(v[1]);
            return major > 0 || minor >= 16;
        } catch (Exception e) { return false; }
    }

    void start() {
        if (!firmwareOk(a.info)) { cur = this::oldFirmware; show(); return; }
        JSONObject g = a.store.groupOf(nodeId), rec = g == null ? null : Store.boardIn(g, nodeId);
        JSONObject st = rec == null ? null : rec.optJSONObject("setup");
        cur = this::kinds;
        if (Front.type() != null) { setType(Front.type()); cur = this::sides; }   // picked on the start screen
        if (st != null && a.info.optBoolean("has_key") && Job.known(st.optString("type"))) {
            type = st.optString("type");
            group = g;
            jobName = g.optString("name");
            if (st.optString("side").equals("tx")) {
                isTx = true;
                txNode = nodeId;
                readIns(rec, ins);
                for (Job.In i : ins) oldCh.add(i.ch);
                JSONArray o = st.optJSONArray("old_ch");
                for (int i = 0; o != null && i < o.length(); i++) oldCh.add(o.optInt(i));
                lora = !g.optString("link", "espnow").equals("espnow");
                place = st.optString("place");
                joined = !place.isEmpty();
                cur = this::pickIns;
            } else {
                JSONObject tx = Store.boardIn(g, st.optString("tx"));
                if (tx == null) {   // its first TX has left the job: carry on with the next one it answers, if there is one
                    try {
                        st = new JSONObject(st.toString());
                        if (TxSet.promote(g, st) != null) tx = Store.boardIn(g, st.optString("tx"));
                    } catch (Exception ignored) {}
                }
                if (tx != null && tx.optJSONObject("setup") != null) {
                    txNode = st.optString("tx");
                    ins.clear();
                    ins.addAll(TxSet.inputs(g, txNode, st));
                    place = st.optString("place");
                    link = st.optString("link");
                    JSONArray o = st.optJSONArray("outputs");
                    for (int i = 0; o != null && i < o.length(); i++) outs.add(Job.Out.from(o.optJSONObject(i)));
                    suggested = true;
                    editingRx = true;
                    rxSide = true;
                    cur = toWire ? this::wire : this::pickOuts;
                }
            }
        }
        show();
    }

    private static void readIns(JSONObject tx, List<Job.In> to) {
        to.clear();
        JSONArray l = tx.optJSONObject("setup").optJSONArray("inputs");
        for (int i = 0; l != null && i < l.length(); i++) to.add(Job.In.from(l.optJSONObject(i)));
    }

    // ================= moving around =================

    @Override void build() {
        ((View) a.page.getParent()).setBackgroundColor(Cine.BG);
        ((ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.back(this::back);
        if (rxSide) a.quietLight(() -> a.live == this);
        cur.run();
    }

    private void go(Runnable next) { backs.push(cur); cur = next; show(); }

    /** Back one screen; from the first one, to the board's page. */
    void back() {
        if (a.busy) return;
        if (backs.isEmpty()) { a.guide = null; a.boardPage(); return; }
        cur = backs.pop();
        show();
    }

    private Button primary(ViewGroup p, String s, View.OnClickListener l) {
        Button b = a.button(p, s, l);
        b.setBackground(Cine.box(Cine.AMBER, 0, 4 * a.dp, 0));
        b.setTextColor(0xFF17120A);
        return b;
    }

    /** Greys out a main button. By colour, not alpha: the page fades new views in and would undo that. */
    private void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setBackground(Cine.box(on ? Cine.AMBER : 0xFF3A2E1D, 0, 4 * a.dp, 0));
        b.setTextColor(on ? 0xFF17120A : 0xFF8E8A84);
    }

    private TextView warn(ViewGroup p, String s) {
        TextView t = a.text(p, s, 14, false);
        t.setTextColor(0xFFF0C48A);
        return t;
    }

    private TextView dim(ViewGroup p, String s) {
        TextView t = a.text(p, s, 14, false);
        t.setAlpha(0.75f);
        return t;
    }

    static final String[] NAME_HINTS = {
        "Where it is + what it controls, like Front gate or Shed roller door",
        "Name it so you'd know it in a list of jobs, like Back shed lights",
        "Add the site if you have more than one, like Farm main gate or Depot roller door",
        "Keep it short: this name shows on every board in the job",
    };

    /** "Open button (reed switch) wired to GPIO 4" (items 40, 42, 44). */
    private String wiredLine(Job.In i) { return i.name + (i.dev.isEmpty() ? "" : " (" + i.dev.toLowerCase() + ")") + " wired to " + bd.label(i.pin); }

    /** The grey line on the Activate input card (item 43): it only talks about the board's light when there is one. */
    static String testLine(String ledType) {
        if ("rgb".equals(ledType)) return "The icon lights while this input is on, and so does the light on the board: flashing for indicators, blue for high beam.";
        if ("plain".equals(ledType)) return "The icon lights while this input is on. The light on the board comes on too.";
        return "The icon lights while this input is on.";
    }

    /**
     * "What is it? (optional)" (item 42): the physical device, for reference only. Changes nothing in how the input works,
     * never blocks Next, and is shown again wherever the input is shown.
     */
    private void deviceField(LinearLayout q, Job.In i) {
        a.text(q, "What is it? (optional)", 13, true);
        final List<String> items = Job.deviceChoices();
        int sel = i.dev.isEmpty() ? 0 : items.indexOf(i.dev);
        boolean custom = !i.dev.isEmpty() && sel < 0;
        final Spinner sp = a.spinner(q, items, custom ? items.size() - 1 : Math.max(0, sel));
        final EditText own = a.edit(q, custom ? i.dev : "", "Type what it is");
        own.setVisibility(custom ? View.VISIBLE : View.GONE);
        own.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence x, int st, int c, int n) {}
            @Override public void onTextChanged(CharSequence x, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable x) { i.dev = x.toString().trim(); }
        });
        onPick(sp, k -> {
            String it = items.get(k);
            if (Job.deviceHeading(it)) { sp.setSelection(Math.min(items.size() - 1, k + 1)); return; }   // a group name: take its first device
            if (it.equals(Job.DEV_CUSTOM)) { own.setVisibility(View.VISIBLE); i.dev = own.getText().toString().trim(); own.requestFocus(); return; }
            own.setVisibility(View.GONE);
            i.dev = k == 0 ? "" : it;
        });
    }

    private String tx() { return type != null && Job.vehicle(type) ? Vehicle.BRAND + " TX" : "RatTX"; }
    private String rx() { return type != null && Job.vehicle(type) ? Vehicle.BRAND + " RX" : "RatRX"; }

    // ================= before we start =================

    private void oldFirmware() {
        a.title("New firmware first");
        LinearLayout c = a.card();
        a.text(c, "This setup needs newer firmware on the board.", 16, true);
        a.text(c, "Its settings stay as they are. It takes about 20 seconds.", 14, false);
        if (a.port != null) primary(c, "Update firmware", v -> a.flash(bd, false));
        else warn(c, "Plug the board in with a USB cable to update it.");
    }

    /** TX boards this phone knows: {group, board}. */
    private List<JSONObject[]> txBoards(String wantType) {
        List<JSONObject[]> r = new ArrayList<>();
        JSONArray gs = a.store.groups();
        for (int i = 0; i < gs.length(); i++) {
            JSONObject g = gs.optJSONObject(i);
            JSONArray bs = g.optJSONArray("boards");
            for (int k = 0; bs != null && k < bs.length(); k++) {
                JSONObject b = bs.optJSONObject(k), st = b.optJSONObject("setup");
                if (st == null || !st.optString("side").equals("tx") || nodeId.equals(b.optString("node"))) continue;
                if (wantType == null || wantType.equals(st.optString("type"))) r.add(new JSONObject[]{g, b});
            }
        }
        return r;
    }

    private void kinds() {
        a.title(Product.VEHICLES ? "What's it going in?" : "What are you setting up?");
        List<JSONObject[]> known = txBoards(null);
        if (!known.isEmpty()) {
            LinearLayout c = a.card();
            a.text(c, "Adding an RX to a job you've started?", 15, true);
            for (JSONObject[] t : known) primary(c, "RX for " + t[0].optString("name"), v -> startRx(t[0], t[1]));
        }
        if (Product.VEHICLES) { vehicleTypes(); return; }
        for (int i = 0; i < Job.KINDS.length; i++) {
            final String k = Job.KINDS[i];
            choice(Job.KIND_NAMES[i], Job.KIND_HELP[i], v -> {
                if (k.equals("vehicle")) { go(this::vehicles); return; }
                setType(k);
                go(this::sides);
            });
        }
    }

    private void choice(String name, String help, View.OnClickListener l) {
        LinearLayout c = a.card();
        a.text(c, name, 17, true);
        if (help != null && !help.isEmpty()) dim(c, help);
        c.setOnClickListener(l);
        c.setContentDescription(name);
    }

    private void vehicles() {
        a.title("What's it going in?");
        vehicleTypes();
    }

    private void vehicleTypes() {
        for (int i = 0; i < Job.VEHICLES.length; i++) {
            final String t = Job.VEHICLES[i];
            choice(Job.VEHICLE_NAMES[i], i == 4 ? "Start blank and add your own" : null, v -> { setType(t); go(this::sides); });
        }
    }

    private void setType(String t) {
        if (t.equals(type)) return;
        type = t;
        ins.clear();
        outs.clear();
        oldCh.clear();
        group = null;
        jobName = "";
        suggested = false;
    }

    private void sides() {
        a.title("Which board is this?");
        dim(a.page, Job.typeName(type));
        choice(tx(), "Inputs: switches, buttons and sensors", v -> {
            isTx = true;
            txNode = nodeId;
            go(!Job.vehicle(type) && !txBoards(type).isEmpty() ? this::newOrJoin : this::pickIns);
        });
        final List<JSONObject[]> t = txBoards(type);
        choice(rx(), t.isEmpty() ? "Outputs. Set up the TX first, then come back with this one" : "Outputs: what gets switched on", v -> {
            if (t.isEmpty()) { a.toastPage("Set up the TX first. The RX copies what it needs from it."); return; }
            if (t.size() == 1) startRx(t.get(0)[0], t.get(0)[1]);
            else go(() -> {
                a.title("Which TX is it for?");
                for (JSONObject[] x : t) choice(x[0].optString("name"), x[1].optString("name"), w -> startRx(x[0], x[1]));
            });
        });
    }

    /** The phone already knows a job of this type: a second TX for it, or a new job (item 56). */
    private void newOrJoin() {
        a.title("New job, or add it to one you've got?");
        dim(a.page, "Several TX boards can work the same RX, like a button at the front door and one at the back.");
        choice("New job", "Its own boards and its own key", v -> { joined = false; group = null; place = ""; go(this::pickIns); });
        Set<String> seen = new HashSet<>();
        for (JSONObject[] t : txBoards(type)) {
            final JSONObject g = t[0];
            if (seen.add(g.optString("id"))) choice("Add it to " + g.optString("name"), Groups.contents(g), v -> join(g));
        }
    }

    private void join(JSONObject g) {
        String no = AddTx.cant(g);
        if (no != null) { a.toastPage(no); return; }
        if (a.viaBle() && !a.node.claiming() && !sameGroup(g)) { a.toastPage("Moving a board to another job needs the USB cable."); return; }
        isTx = joined = true;
        txNode = nodeId;
        group = g;
        jobName = g.optString("name");
        type = Groups.tx(g).optJSONObject("setup").optString("type");
        lora = !g.optString("link", "espnow").equals("espnow");
        place = "";
        go(this::pickIns);
    }

    /** From "Add another TX": straight to this board's inputs. */
    void startTxFor(JSONObject g) {
        if (!firmwareOk(a.info)) { cur = this::oldFirmware; show(); return; }
        cur = this::kinds;
        join(g);
    }

    /** From the TX-to-RX guide: straight to "Where is this RX going?" for this TX, without asking what's being set up. */
    void startRxFor(JSONObject g, JSONObject txb) {
        if (!firmwareOk(a.info)) { cur = this::oldFirmware; show(); return; }
        cur = this::kinds;
        startRx(g, txb);
    }

    private void startRx(JSONObject g, JSONObject txb) {
        if (a.viaBle() && !a.node.claiming() && !sameGroup(g)) { a.toastPage("Moving a board to another job needs the USB cable."); return; }
        isTx = false;
        rxSide = true;
        group = g;
        jobName = g.optString("name");
        type = txb.optJSONObject("setup").optString("type");
        txNode = txb.optString("node");
        String no = sameGroup(g) ? null : TxSet.full(g);
        if (no != null) { a.toastPage(no); return; }
        ins.clear();
        ins.addAll(TxSet.inputs(g, txNode, null));
        outs.clear();
        link = null;
        suggested = false;
        go(this::place);
    }

    private boolean sameGroup(JSONObject g) {
        JSONObject now = a.store.groupOf(nodeId);
        return now != null && now.optString("id").equals(g.optString("id"));
    }

    /** Other RX boards in this job. */
    private List<JSONObject> otherRx() {
        List<JSONObject> r = new ArrayList<>();
        JSONArray bs = group == null ? null : group.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i), st = b.optJSONObject("setup");
            if (st != null && st.optString("side").equals("rx") && !nodeId.equals(b.optString("node"))) r.add(b);
        }
        return r;
    }

    // ================= TX: inputs =================

    private void pickIns() {
        a.title("What's wired to the TX?");
        dim(a.page, "Inputs only: switches, buttons and sensors.");
        final TextView count = a.text(a.page, "", 15, true);
        final String armAt = joined && type.equals("alarm") ? TxSet.armElsewhere(group, nodeId) : null;
        if (armAt != null) dim(a.page, "The arm key is on the " + armAt + ". One arm key works the whole alarm.");
        final TextView arm = warn(a.page, "No arm key switch picked, so the alarm is always on.");
        final Button[] next = new Button[1];
        final Runnable upd = () -> {
            int max = maxOn(false);
            count.setText(ins.size() + " used, " + (max - ins.size()) + " left");
            arm.setVisibility(type.equals("alarm") && armAt == null && !Job.hasArm(ins) ? View.VISIBLE : View.GONE);
            if (next[0] != null) enable(next[0], !ins.isEmpty());
        };
        for (String id : Job.inputs(type)) {
            final String fid = id;
            toggle(Job.inName(id), () -> inById(fid) != null, () -> {
                Job.In have = inById(fid);
                if (have != null) ins.remove(have); else addIn(Job.In.make(fid, null));
                upd.run();
            });
        }
        List<String> usualIns = Arrays.asList(Job.inputs(type));
        for (Job.In i : new ArrayList<>(ins)) if (!usualIns.contains(i.id)) removable(i.name, () -> { ins.remove(i); upd.run(); });
        primary(a.page, "+ Add an input (list or custom)", v -> go(() -> library(false)));
        if (maxOn(false) > ins.size()) a.button(a.page, "Use all the spare inputs", v -> {
            int n = customs();
            long id = System.currentTimeMillis();
            while (ins.size() < maxOn(false)) if (!addIn(Job.In.make("c" + (id++), "Input " + (++n)))) break;
            show();
        }).setAlpha(0.85f);
        next[0] = primary(a.page, "Next: wire it up", v -> {
            if (armAt != null && Job.hasArm(ins)) { a.toastPage("The arm key is already on the " + armAt + ". Take it off this one: two would argue."); return; }
            listDepth = backs.size();
            go(() -> wireIn(0));
        });
        upd.run();
    }

    /**
     * The big list: search, or browse by group. Each one comes with its usual settings filled in (changeable on
     * its wiring screen). Not there, or not quite right: Custom, with your own name and settings.
     */
    private void library(boolean outputs) {
        a.title(outputs ? "Add an output" : "Add an input");
        dim(a.page, (outputs ? "Things the RX switches on." : "Switches, buttons and sensors.")
                + " Each comes with its usual settings; you can change them when you wire it.");
        final EditText q = a.edit(a.page, "", "Search, like fog or float");
        LinearLayout own = a.card();
        a.text(own, "Not in the list, or not quite right?", 15, true);
        final EditText name = a.edit(own, "", outputs ? "Custom name, like Fridge" : "Custom name, like Fridge switch");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        a.button(own, "+ Add custom", v -> {
            String n = name.getText().toString().trim();
            if (outputs) {
                Job.Out o = Job.Out.make("x" + System.currentTimeMillis(), n.isEmpty() ? "Output " + (outs.size() + 1) : n);
                if (addOut(o)) back();
            } else {
                Job.In i = Job.In.make("c" + System.currentTimeMillis(), n.isEmpty() ? "Input " + (customs() + 1) : n);
                if (addIn(i)) back();
            }
        });
        final LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        a.page.addView(list);
        final java.util.Map<String, List<String>> groups = outputs ? Library.OUT_GROUPS : Library.IN_GROUPS;
        final Runnable fill = () -> {
            list.removeAllViews();
            String f = q.getText().toString().trim().toLowerCase();
            int shown = 0;
            for (java.util.Map.Entry<String, List<String>> g : groups.entrySet()) {
                List<String> hit = new ArrayList<>();
                for (String id : g.getValue()) {
                    String nm = outputs ? Job.outName(id) : Job.inName(id);
                    if (f.isEmpty() || nm.toLowerCase().contains(f) || g.getKey().toLowerCase().contains(f)) hit.add(id);
                }
                if (hit.isEmpty()) continue;
                TextView h = a.text(list, g.getKey(), 13, true);
                h.setAllCaps(true);
                h.setAlpha(0.6f);
                h.setPadding(0, 18 * a.dp, 0, 4 * a.dp);
                for (String id : hit) {
                    final String fid = id;
                    boolean have = outputs ? outById(id) != null : inById(id) != null;
                    String nm = outputs ? Job.outName(id) : Job.inName(id);
                    Button b = a.button(list, (have ? "✓   " : "") + nm + "\n" + (outputs ? Job.outSummary(id) : Job.inSummary(id)), v -> {
                        if (outputs) { if (outById(fid) != null) { a.toastPage("Already added."); return; } if (addOut(Job.Out.make(fid, null))) back(); }
                        else { if (inById(fid) != null) { a.toastPage("Already added."); return; } if (addIn(Job.In.make(fid, null))) back(); }
                    });
                    b.setAllCaps(false);
                    b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    b.setPadding(16 * a.dp, 8 * a.dp, 16 * a.dp, 8 * a.dp);
                    b.setAlpha(have ? 0.5f : 1f);
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
                    lp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
                    b.setMinHeight(60 * a.dp);
                    b.setLayoutParams(lp);
                    b.setLetterSpacing(0f);
                    b.setTextSize(15);
                    shown++;
                }
            }
            if (shown == 0) dim(list, "Nothing matches. Use Custom above.");
        };
        q.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence x, int i, int c, int n) {}
            @Override public void onTextChanged(CharSequence x, int i, int b, int c) {}
            @Override public void afterTextChanged(Editable x) { fill.run(); }
        });
        fill.run();
    }

    private int customs() { int n = 0; for (Job.In i : ins) if (i.custom()) n++; return n; }
    private int maxOn(boolean outputs) { return Math.min(Job.MAX, Job.pins(bd, outputs).size()); }
    private Job.In inById(String id) { for (Job.In i : ins) if (i.id.equals(id)) return i; return null; }
    private Job.Out outById(String id) { for (Job.Out o : outs) if (o.id.equals(id)) return o; return null; }

    private boolean addIn(Job.In i) {
        if (ins.size() >= maxOn(false)) { a.toastPage("All " + maxOn(false) + " inputs are used. Remove one first."); return false; }
        Set<Integer> used = new HashSet<>(), pins = new HashSet<>();
        for (Job.In x : ins) { used.add(x.ch); pins.add(x.pin); }
        Set<Integer> avoid = new HashSet<>(used);
        avoid.addAll(oldCh);             // an RX may still listen to a channel that was removed here
        i.ch = Job.freeCh(avoid);
        if (i.ch == 0) i.ch = Job.freeCh(used);
        i.pin = pickPin(Job.pins(bd, false), pins, Arrays.asList(Job.inputs(type)).indexOf(i.id), Job.inputs(type).length);
        ins.add(i);
        List<String> order = Arrays.asList(Job.inputs(type));
        ins.sort((p, q) -> Integer.compare(rank(order, p.id), rank(order, q.id)));
        return true;
    }

    private static int rank(List<String> order, String id) { int n = order.indexOf(id); return n < 0 ? 999 : n; }

    /** A catalogue item's own pin if it's free (so every job of a kind is wired the same), else a spare one. */
    private static int pickPin(List<Integer> pins, Set<Integer> used, int slot, int slots) {
        if (slot >= 0 && slot < pins.size() && !used.contains(pins.get(slot))) return pins.get(slot);
        for (int i = slots; i < pins.size(); i++) if (!used.contains(pins.get(i))) return pins.get(i);
        for (int p : pins) if (!used.contains(p)) return p;
        return -1;
    }

    // what the live check saw; written by the worker, read by the screen
    private volatile boolean liveOn, liveLit, seenPress, liveHigh, liveRead;
    private volatile long flashUntil;
    private volatile String liveErr;

    private void wireIn(int n) {
        if (n >= ins.size()) { cur = backs.isEmpty() ? this::pickIns : backs.pop(); show(); return; }
        final Job.In i = ins.get(n);
        final boolean sensor = i.name.toLowerCase().matches(".*(sensor|contact|float).*");
        a.title(i.name);
        dim(a.page, "TX input, " + (n + 1) + " of " + ins.size());
        LinearLayout c = a.card();
        wireTo(c, i.name, i.pin);
        final boolean down = i.down && !Job.vehicle(type) && i.pin < 100;
        if (type.equals("trailer")) warn(c, "Use a 12 V input module. Never put 12 V straight on a pin.");   // the tow vehicle's feeds are 12 V
        else if (Job.vehicle(type)) {
            a.text(c, "Dry switch: connects to ground, no voltage", 14, true);
            warn(c, "Never connect 12 V or 24 V to this input. One side of the switch to the pin, the other to ground.");
        } else if (down) warn(c, "The sensor sends 3.3 V to the pin when it's on. Never more than 3.3 V, and join the sensor's ground to the board's GND.");
        else warn(c, "For plain switch contacts only: one side to the pin, the other to GND. Never put any voltage straight on a pin.");

        final TextView[] hintBox = {null};
        if (!i.lock() && !i.arm()) {
            // The two things that decide how it acts, in the proper terms (items 19 and 41). The pin and pulse time stay in Advanced.
            LinearLayout q = a.card();
            a.text(q, "Switch type", 15, true);
            String usual = Job.inUsualType(i.id);
            boolean stays = i.type.equals("lat");
            onPick(a.spinner(q, Arrays.asList("Momentary (push button, springs back)", "Latching (toggle switch, stays where you put it)"), stays ? 1 : 0), k -> {
                i.type = k == 1 ? "lat" : "mom";
                show();
            });
            deviceField(q, i);
            if (!stays) {
                a.text(q, "What a press does", 13, true);
                List<String> does = Arrays.asList("Hold to run", "Push on, push off", "Timed (runs for a set time)");
                String[] types = {"mom", "tog", "pul"};
                onPick(a.spinner(q, does, Math.max(0, Arrays.asList(types).indexOf(i.type))), k -> { i.type = types[k]; show(); });
            }
            if (usual != null) dim(q, "Usually: " + Job.typeShort(usual) + ".");
            a.text(q, "Contacts at rest", 15, true);
            onPick(a.spinner(q, Arrays.asList("Normally open (NO)", "Normally closed (NC)"), i.nc ? 1 : 0), k -> { i.nc = k == 1; show(); });
            hintBox[0] = dim(q, "Leave it alone and the app reads the pin to suggest NO or NC.");
        } else {
            LinearLayout q = a.card();
            deviceField(q, i);
        }

        LinearLayout l = a.card();
        a.text(l, "Activate input", 15, true);   // item 43
        dim(l, testLine(bd.ledType));
        final Lamp st = lamp(l);
        st.dot.sym = sym(i);
        try { JSONObject sh = Job.show(i); setLook(st, sh.optInt("col"), sh.optInt("rate")); } catch (Exception ignored) {}
        final boolean lat = i.type.equals("lat"), press = i.type.equals("mom") || lat;
        liveOn = seenPress = liveRead = false;
        liveErr = null;
        flashUntil = 0;
        work(() -> {
            int last = -1;
            while (running) {
                try {
                    JSONObject r = a.node.send(new JSONObject().put("cmd", "peek").put("pin", i.pin).put("pull", down ? "down" : "up")
                            .put("deb", i.canDeb() ? i.deb : 30).put("nc", i.nc).put("show", Job.show(i)), 1200);
                    if (r == null) liveErr = "No answer from the board";
                    else if (!r.optBoolean("ok")) liveErr = r.optString("error");
                    else {
                        liveErr = null;
                        liveHigh = r.optBoolean("high");
                        liveRead = true;
                        liveOn = liveHigh == (down ? !i.nc : i.nc);
                        liveLit = r.optBoolean("lit", liveOn);   // what the board's light is showing
                        int ch = r.optInt("changes");
                        if (last >= 0 && ch != last) { seenPress = true; flashUntil = System.currentTimeMillis() + 350; }
                        last = ch;
                    }
                } catch (Exception e) { liveErr = e.getMessage(); }
                sleep(a.viaBle() ? 150 : 50);
            }
        });
        every(70, () -> {
            if (liveErr != null) { setLamp(st, false, liveErr); return; }
            if (hintBox[0] != null && liveRead) {
                boolean closed = down ? liveHigh : !liveHigh;   // to ground pulls it low; a 3.3 V sensor drives it high
                hintBox[0].setText("Reads " + (closed ? "closed" : "open") + " now. Not touching it? Pick " + (closed ? "NC" : "NO")
                        + (closed == i.nc ? " ✓" : ""));
            }
            boolean on = liveOn || (!lat && System.currentTimeMillis() < flashUntil);
            // The dot does exactly what the board's light does (toggles stay on, timed ones run out); the words say the switch.
            boolean dot = liveLit || (press && !lat && System.currentTimeMillis() < flashUntil);
            setLamp(st, dot, (on ? lat ? "Switched on" : sensor ? "Set off" : "Pressed" : lat ? "Switched off" : "Not " + (sensor ? "set off" : "pressed"))
                    + (seenPress ? "   ✓ works" : ""));
        });

        if (i.arm()) {
            LinearLayout r = a.card();
            a.text(r, "Switch on = armed. Switch off = disarmed.", 15, true);
            seconds(r, "Time to get out after arming (seconds)", i.exit, 0, 300, x -> i.exit = x);
            seconds(r, "Time to disarm when you come in (seconds)", i.entry, 0, 300, x -> i.entry = x);
        } else if (type.equals("alarm") && Job.hasArm(ins)) {
            CheckBox al = a.check(a.page, "Works even when disarmed (panic buttons, tamper switches)", i.always);
            al.setOnCheckedChangeListener((b, on) -> i.always = on);
        }

        if ((i.flashes() || i.canAuto()) && !i.lock() && !i.arm()) {
            // Timing lives here on the TX: every RX this sets off copies it, so front and rear always match.
            LinearLayout tm = a.card();
            a.text(tm, "Timing", 16, true);
            dim(tm, "Copied to everything this sets off, on every RX. Set it once, here.");
            if (i.flashes()) {
                if (i.rate <= 0) i.rate = i.usualRate();
                seconds(tm, "Flashes per minute (30 to 150; indicators are usually 60 to 120)", i.rate, 30, 150, x -> {
                    i.rate = (int) Math.round(x);
                    try { JSONObject sh = Job.show(i); setLook(st, sh.optInt("col"), sh.optInt("rate")); } catch (Exception ignored) {}
                });
            }
            if (i.canAuto()) {
                final int shown = i.autoShown();
                final LinearLayout secs = new LinearLayout(a);
                secs.setOrientation(LinearLayout.VERTICAL);
                CheckBox auto = a.check(tm, "Turn off by itself after...", shown > 0);
                tm.addView(secs);
                seconds(secs, "Seconds (" + (i.type.equals("tog") ? "press again to turn it back on" : "let go and use it again to turn it back on") + ")",
                        shown > 0 ? shown : 600, 1, 86400, x -> { i.auto = (int) Math.round(x); i.off = i.auto; });
                secs.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
                auto.setOnCheckedChangeListener((b, on) -> {
                    i.auto = on ? (shown > 0 ? shown : 600) : 0;
                    i.off = i.auto;
                    secs.setVisibility(on ? View.VISIBLE : View.GONE);
                });
                if (Job.brake(i.id, i.name) || i.name.toLowerCase().matches(".*(head ?light|brake|stop light).*"))
                    warn(tm, "Careful: if this turns itself off, the " + (i.name.toLowerCase().contains("head") ? "headlights" : "brake lights")
                            + " go out while you're still using them.");
            }
        }

        LinearLayout ad = advanced(i.extra());
        pinChoice(ad, i.pin, Job.pins(bd, false), p -> {
            for (Job.In x : ins) if (x != i && x.pin == p) return x.name;
            i.pin = p;
            if (p >= 100) i.down = false;   // expander pins only pull up
            return null;
        });
        if (i.lock()) dim(ad, "Switch type: momentary. Locked for the starter, so it always stops when you let go.");
        else if (i.arm()) dim(ad, "Switch type: latched key switch.");
        else if (i.type.equals("pul")) seconds(ad, "Runs for (seconds)", i.sec, 0.5, 300, x -> i.sec = x);
        if (i.canDeb()) {
            a.text(ad, "Debounce", 13, true);
            final int[] debs = {10, 30, 200, 2000};
            int at = 1;
            for (int k = 0; k < debs.length; k++) if (debs[k] == i.deb) at = k;
            onPick(a.spinner(ad, Arrays.asList("Quick (10 ms)", "Normal (30 ms)", "Slow (200 ms)", "Very slow (2 s, for floats)"), at), k -> { i.deb = debs[k]; show(); });
        }
        if (!Job.vehicle(type) && i.pin < 100) {
            a.text(ad, "Sensor type", 13, true);
            onPick(a.spinner(ad, Arrays.asList("Switch to ground (usual)", "Sends 3.3 V (on when high)"), i.down ? 1 : 0), k -> { i.down = k == 1; show(); });
            if (i.down) warn(ad, "Never more than 3.3 V on the pin, and join the sensor's ground to the board's GND.");
        }

        if (n + 1 < ins.size()) primary(a.page, "Next: " + ins.get(n + 1).name, v -> go(() -> wireIn(n + 1)));
        else primary(a.page, "Next", v -> go(this::finishTx));
        if (ins.size() > 1) a.button(a.page, "Press anything: which input is it?", v -> go(this::testAny));
        a.button(a.page, "Skip testing", v -> go(this::finishTx)).setAlpha(0.85f);
        if (n > 0) a.button(a.page, "Back to the input list", v -> backToList()).setAlpha(0.85f);
    }

    // ================= hold to test (starters) =================

    private static final java.util.concurrent.ExecutorService HOLD = java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile boolean holding;

    /** A button that runs the output only while it's held: a mis-tap can't crank the engine. The board stops it after a second anyway. */
    private void holdToTest(LinearLayout p, Job.Out o, Lamp tl, TextView res) {
        Button b = a.button(p, "Hold to test " + o.name.toLowerCase(), null);
        b.setOnTouchListener((v, e) -> {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                res.setVisibility(View.VISIBLE);
                res.setText("Running while you hold it…");
                int[] lk = Job.look(o, ins);
                setLook(tl, lk[0], lk[1]);
                setLamp(tl, true, "On");
                holding = true;
                HOLD.execute(() -> {
                    String m;
                    try {
                        JSONObject r = a.node.send(new JSONObject().put("cmd", "pulse").put("hold", true).put("pin", o.pin).put("level", o.low ? 0 : 1)
                                .put("ms", 1000).put("col", lk[0]).put("rate", lk[1]), 3000);
                        m = r == null ? "No answer from the board." : r.optBoolean("ok") ? null : "Couldn't: " + r.optString("error");
                    } catch (Exception ex) { m = ex.getMessage(); }
                    final String fm = m;
                    if (fm != null) ui.post(() -> res.setText(fm));
                });
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                stopHold();
                setLamp(tl, false, "Off");
                o.tested = true;
                res.setText("Stopped. If nothing happened, tap \"It's backwards\" and hold it again.");
            }
            return true;
        });
    }

    private void stopHold() {
        if (!holding) return;
        holding = false;
        HOLD.execute(() -> { try { a.node.send(new JSONObject().put("cmd", "pulse_stop"), 1500); } catch (Exception ignored) {} });
    }

    @Override void onStop() { stopHold(); }

    /** Every input watched at once: press or switch anything and the app says which one it is. */
    private void testAny() {
        a.title("Press anything");
        dim(a.page, "Press or switch any input on the TX, in any order. The app says which one it is, and the board's light goes green while it's on.");
        LinearLayout c = a.card();
        final Lamp big = lamp(c);
        final TextView last = a.text(c, "", 14, false);
        last.setAlpha(0.7f);
        LinearLayout list = a.card();
        final List<Lamp> each = new ArrayList<>();
        for (Job.In i : ins) {
            a.text(list, i.name + "   (" + bd.label(i.pin) + ")", 14, true);
            Lamp l = lamp(list);
            l.dot.setLayoutParams(new LinearLayout.LayoutParams(56 * a.dp, 56 * a.dp));
            l.dot.sym = sym(i);
            try { JSONObject sh = Job.show(i); setLook(l, sh.optInt("col"), sh.optInt("rate")); } catch (Exception ignored) {}
            l.text.setTextSize(16);
            each.add(l);
        }
        final boolean[] on = new boolean[ins.size()], lit = new boolean[ins.size()];
        final long[] flash = new long[ins.size()];
        final String[] err = {null}, lastName = {null};
        work(() -> {
            long[] seen = new long[ins.size()];
            java.util.Arrays.fill(seen, -1);
            while (running) {
                try {
                    JSONArray pins = new JSONArray(), nc = new JSONArray(), show = new JSONArray(), pull = new JSONArray(), deb = new JSONArray();
                    for (Job.In i : ins) {
                        pins.put(i.pin); nc.put(i.nc); show.put(Job.show(i));
                        pull.put(i.down && !Job.vehicle(type) && i.pin < 100 ? "down" : "up");
                        deb.put(i.canDeb() ? i.deb : 30);
                    }
                    JSONObject r = a.node.send(new JSONObject().put("cmd", "peek").put("pins", pins).put("pull", pull).put("deb", deb).put("nc", nc).put("show", show), 1200);
                    if (r == null) err[0] = "No answer from the board";
                    else if (!r.optBoolean("ok")) err[0] = r.optString("error");
                    else {
                        err[0] = null;
                        JSONArray ps = r.optJSONArray("pins");
                        for (int k = 0; ps != null && k < ps.length() && k < ins.size(); k++) {
                            JSONObject x = ps.optJSONObject(k);
                            on[k] = x.optBoolean("on");
                            lit[k] = x.optBoolean("lit", on[k]);
                            long ch = x.optLong("changes");
                            if (seen[k] >= 0 && ch != seen[k]) { flash[k] = System.currentTimeMillis() + 500; lastName[0] = ins.get(k).name; }
                            if (on[k]) lastName[0] = ins.get(k).name;
                            seen[k] = ch;
                        }
                    }
                } catch (Exception e) { err[0] = e.getMessage(); }
                sleep(a.viaBle() ? 150 : 50);
            }
            try { a.node.send(new JSONObject().put("cmd", "peek").put("pin", -1), 800); } catch (Exception ignored) {}
        });
        every(70, () -> {
            if (err[0] != null) { setLamp(big, false, err[0]); return; }
            long now = System.currentTimeMillis();
            List<String> names = new ArrayList<>();
            int first = -1;
            for (int k = 0; k < ins.size(); k++) {
                boolean x = on[k] || now < flash[k];
                if (x) names.add(ins.get(k).name);
                if (lit[k] && first < 0) first = k;
                setLamp(each.get(k), lit[k], lit[k] ? "On" : "Off");
            }
            // The big light shows what the board's light shows: the first input that's acting on.
            if (first >= 0) {
                setLook(big, each.get(first).dot.color == 0 ? 0 : indexOf(each.get(first).dot.color), each.get(first).dot.rate);
                if (big.dot.sym != each.get(first).dot.sym) { big.dot.sym = each.get(first).dot.sym; big.dot.invalidate(); }
            }
            setLamp(big, first >= 0, names.isEmpty() ? (first >= 0 ? ins.get(first).name + " (still on)" : "Nothing on") : String.join(" + ", names));
            last.setText(lastName[0] == null ? "Nothing pressed yet." : "Last one: " + lastName[0]);
        });
    }

    private static int indexOf(int rgb) { for (int k = 0; k < Job.RGB.length; k++) if (Job.RGB[k] == rgb) return k; return 0; }

    /** A TX that joins a job is named by its spot, like an RX. The job keeps its name and its radio settings. */
    private void finishJoined() {
        a.title("Where is this TX?");
        dim(a.page, "For " + jobName + ". Name it by its spot, so you can tell its inputs from the other TX's.");
        final Set<String> taken = new HashSet<>();
        for (JSONObject b : TxSet.all(group)) if (!nodeId.equals(b.optString("node"))) taken.add(b.optString("name").toLowerCase());
        LinearLayout c = a.card();
        final EditText e = a.edit(c, place, "e.g. Back door");
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        for (Job.In i : ins) dim(c, wiredLine(i));
        a.button(c, "Press anything: which input is it?", v -> go(this::testAny));
        primary(a.page, "Save to the TX", v -> {
            String s = Reply.spot(e.getText().toString(), "TX");
            if (s.isEmpty()) { a.toastPage("Type where it is first."); return; }
            if (taken.contains((s + " TX").toLowerCase())) { a.toastPage("There's already a " + s + " TX in this job."); return; }
            place = s;
            save();
        });
    }

    private void finishTx() {
        if (joined) { finishJoined(); return; }
        a.title("Save the TX");
        LinearLayout c = a.card();
        a.text(c, "Name this job", 15, true);
        // Item 44: starts empty (an empty name falls back to the job type's name), with hints on what makes a good name.
        final EditText e = a.edit(c, jobName.equals(Job.typeName(type)) ? "" : jobName, "e.g. Front gate");
        for (String h : NAME_HINTS) dim(c, h).setTextSize(13);
        for (Job.In i : ins) dim(c, wiredLine(i));
        a.button(c, "Press anything: which input is it?", v -> go(this::testAny));
        if (!a.info.optString("lora").isEmpty()) {
            LinearLayout l = a.card();
            CheckBox on = a.check(l, "Also send over LoRa", lora);
            dim(l, "For RX boards that are too far away for normal wireless. They need a LoRa radio too.");
            final LinearLayout more = new LinearLayout(a);
            more.setOrientation(LinearLayout.VERTICAL);
            l.addView(more);
            a.text(more, "Region", 13, true);
            onPick(a.spinner(more, Arrays.asList(SetupWizard.REGIONS), region), k -> region = k);
            a.text(more, "Range", 13, true);
            onPick(a.spinner(more, Arrays.asList("Normal", "Longer (slower)", "Longest (slowest)"), range), k -> range = k);
            more.setVisibility(lora && group == null ? View.VISIBLE : View.GONE);
            on.setOnCheckedChangeListener((b, x) -> {
                lora = x;
                boolean was = group != null && group.optJSONObject("lora") != null;   // keep what the other boards use
                more.setVisibility(x && !was ? View.VISIBLE : View.GONE);
            });
        }
        primary(a.page, "Save to the TX", v -> {
            String s = e.getText().toString().trim();
            jobName = s.isEmpty() ? (jobName.isEmpty() ? Job.typeName(type) : jobName) : s;   // empty: keep the name it had, or the job type's
            save();
        });
    }

    // ================= RX: outputs =================

    private static String[] places(String type) {
        if (Job.vehicle(type)) return new String[]{"Front", "Rear", "Cab", "Tray"};
        switch (type) {
            case "gate": return new String[]{"Gate", "House", "Shed"};
            case "alarm": return new String[]{"House", "Shed", "Garage", "Front gate"};
            case "pump": return new String[]{"Pump", "Generator", "Shed"};
            default: return new String[]{"House", "Shed", "Garage"};
        }
    }

    private void place() {
        a.title("Where is this RX going?");
        strip();
        dim(a.page, "For " + jobName + ". This RX will link to " + txName() + ". Name it by its spot, so you can tell them apart later.");
        Set<String> taken = new HashSet<>();
        for (JSONObject b : otherRx()) taken.add(b.optJSONObject("setup").optString("place").toLowerCase());
        for (String p : places(type)) if (!taken.contains(p.toLowerCase())) a.button(a.page, p, v -> { place = p; go(editingRx ? this::pickOuts : this::match); });
        addOwn("Somewhere else", "Like Back paddock", n -> {
            if (n.isEmpty()) { a.toastPage("Type a name first."); return; }
            if (taken.contains(n.toLowerCase())) { a.toastPage("There's already an RX called " + n + "."); return; }
            place = n;
            go(editingRx ? this::pickOuts : this::match);
        });
        if (!taken.isEmpty()) dim(a.page, "Already set up: " + String.join(", ", taken));
    }

    private boolean addOut(Job.Out o) {
        if (outs.size() >= maxOn(true)) { a.toastPage("All " + maxOn(true) + " outputs are used. Remove one first."); return false; }
        Set<Integer> used = new HashSet<>(), pins = new HashSet<>();
        for (Job.Out x : outs) { used.add(x.ch); pins.add(x.pin); }
        o.ch = Job.freeCh(used);
        List<String> order = Arrays.asList(Job.outputs(type));
        o.pin = pickPin(Job.pins(bd, true), pins, order.indexOf(o.id), order.size());
        if (relayLow != null) o.low = relayLow;
        if (o.by.isEmpty()) o.by.addAll(Job.usual(o, ins, type));
        outs.add(o);
        outs.sort((p, q) -> Integer.compare(rank(order, p.id), rank(order, q.id)));
        return true;
    }

    /** The first RX starts with the outputs that match the inputs. Later ones start empty: only the installer knows what's there. */
    private void suggest() {
        if (suggested) return;
        suggested = true;
        if (!otherRx().isEmpty()) return;
        for (String id : Job.outputs(type)) {
            if (type.equals("alarm") && !id.equals("siren")) continue;
            Job.Out o = Job.Out.make(id, null);
            if (!Job.usual(o, ins, type).isEmpty() && outs.size() < maxOn(true)) addOut(o);
        }
        if (!type.equals("alarm")) for (Job.In i : ins) if (i.extra() && outs.size() < maxOn(true)) {
            Job.Out have = outById("o" + i.id);   // the same thing on another TX works the same output
            if (have != null) { have.by.add(i.ch); continue; }
            Job.Out o = Job.Out.make("o" + i.id, i.name.replaceAll("(?i)\\s+(switch|button)$", ""));
            o.by.add(i.ch);
            addOut(o);
        }
    }

    // ---------- matching the TX ----------

    private String txName() {
        JSONObject txb = group == null ? null : Store.boardIn(group, txNode);
        return txb != null ? txb.optString("name") : "the TX";
    }

    /** The TX, a line, this RX: which board this one links to, at the top of each RX step. */
    private void strip() {
        if (isTx) return;
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, 0, 0, 10 * a.dp);
        a.text(r, txName(), 14, true).setTextColor(Cine.AMBER);
        a.text(r, "  ────  ", 14, false).setTextColor(Cine.DIM);
        a.text(r, place.isEmpty() ? "this RX" : place + " RX", 14, true);
        a.page.addView(r);
    }

    /** The outputs that match the TX, each set off by its usual inputs. chosen: only those for these inputs (null = all). */
    private List<Job.Out> matchFor(Set<Integer> chosen) {
        List<Job.Out> r = new ArrayList<>();
        for (String id : Job.outputs(type)) {
            if (type.equals("alarm") && !id.equals("siren")) continue;
            Job.Out o = Job.Out.make(id, null);
            List<Integer> u = Job.usual(o, ins, type);
            boolean any = false;
            for (int c : u) any |= chosen == null || chosen.contains(c);
            if (!any) continue;
            o.by.addAll(u);
            r.add(o);
        }
        if (!type.equals("alarm")) for (Job.In i : ins) if (i.extra() && (chosen == null || chosen.contains(i.ch))) {
            Job.Out have = null;   // the same thing on another TX works the same output
            for (Job.Out x : r) if (x.id.equals("o" + i.id)) have = x;
            if (have != null) { have.by.add(i.ch); continue; }
            Job.Out o = Job.Out.make("o" + i.id, i.name.replaceAll("(?i)\\s+(switch|button)$", ""));
            o.by.add(i.ch);
            r.add(o);
        }
        return r;
    }

    /** TX inputs that something on an RX can answer to. The rest have no output of their own. */
    private Set<Integer> matchable() {
        Set<Integer> r = new HashSet<>();
        for (Job.Out o : matchFor(null)) r.addAll(o.by);
        return r;
    }

    /** TX input channel -> the other RX that already has an output for it. */
    private java.util.Map<Integer, String> usedElsewhere() {
        java.util.Map<Integer, String> r = new java.util.HashMap<>();
        java.util.Map<String, Integer> slots = TxSet.slots(group, txNode, null);
        for (JSONObject b : otherRx()) {
            JSONArray os = b.optJSONObject("setup").optJSONArray("outputs");
            for (int i = 0; os != null && i < os.length(); i++) {
                JSONArray by = os.optJSONObject(i).optJSONArray("by");
                for (int k = 0; by != null && k < by.length(); k++) r.put(TxSet.translate(b.optJSONObject("setup"), by.optInt(k), txNode, slots), b.optJSONObject("setup").optString("place"));
            }
        }
        return r;
    }

    private void applyMatch(Set<Integer> chosen) {
        outs.clear();
        suggested = true;
        for (Job.Out o : matchFor(chosen)) if (outs.size() < maxOn(true)) addOut(o);
    }

    private void toWiring() {
        listDepth = backs.size();
        go(() -> wireOut(0));
    }

    private void match() {
        a.title("What should the " + place + " RX do?");
        strip();
        final Set<Integer> can = matchable();
        final boolean pick = !usedElsewhere().isEmpty() || matchFor(null).size() > maxOn(true);
        choice("Match the TX", "One output for each TX input, already linked, on this board's usual pins", v -> {
            if (pick) go(() -> matchIns(false)); else { applyMatch(null); toWiring(); }
        });
        choice("Match, then change a few", "The same, then add or take away outputs before wiring", v -> {
            if (pick) go(() -> matchIns(true)); else { applyMatch(null); go(this::pickOuts); }
        });
        choice("Start from scratch", "Pick every output yourself", v -> { outs.clear(); suggested = true; go(this::pickOuts); });
        List<String> skipped = new ArrayList<>();
        for (Job.In i : ins) if (!can.contains(i.ch)) skipped.add(i.full());
        if (!skipped.isEmpty()) dim(a.page, "Not matched, as they have no output of their own: " + String.join(", ", skipped) + ".");
    }

    /** Which TX inputs get an output on this RX: unused ones ticked, ones another RX has unticked, saying where. */
    private void matchIns(boolean thenChange) {
        a.title("Which TX inputs go on this RX?");
        strip();
        dim(a.page, "Ticked ones get an output here. One input can work outputs on two boards: tick it on both.");
        final Set<Integer> can = matchable();
        final java.util.Map<Integer, String> used = usedElsewhere();
        final Set<Integer> chosen = new HashSet<>();
        for (Job.In i : ins) if (can.contains(i.ch) && !used.containsKey(i.ch)) chosen.add(i.ch);
        final TextView count = a.text(a.page, "", 15, true);
        final int max = maxOn(true);
        final Runnable upd = () -> {
            int n = matchFor(chosen).size();
            count.setText(n + (n == 1 ? " output" : " outputs") + " needed. This board has " + max + ".");
            count.setTextColor(n > max ? 0xFFF0C48A : Cine.TEXT);
        };
        LinearLayout c = a.card();
        for (Job.In i : ins) {
            if (!can.contains(i.ch)) continue;
            String where = used.get(i.ch);
            CheckBox b = a.check(c, i.full() + (where != null ? "   (already on the " + where + " RX)" : ""), chosen.contains(i.ch));
            b.setMinHeight(44 * a.dp);
            b.setOnCheckedChangeListener((x, on) -> { if (on) chosen.add(i.ch); else chosen.remove(i.ch); upd.run(); });
        }
        upd.run();
        primary(a.page, "Next", v -> {
            int n = matchFor(chosen).size();
            if (n == 0) { a.toastPage("Tick at least one, or go back and start from scratch."); return; }
            if (n > max) { a.toastPage("This RX can take " + max + " outputs. Untick a few: they can go on another RX."); return; }
            applyMatch(chosen);
            if (thenChange) go(this::pickOuts); else toWiring();
        });
    }

    private void pickOuts() {
        suggest();
        a.title("What does the " + place + " RX switch on?");
        strip();
        dim(a.page, "Outputs only: lights, sirens, relays.");
        List<String> idle = idleTx();
        if (!idle.isEmpty()) warn(a.page, "Not used by this RX yet: " + String.join(", ", idle) + ". Tick its inputs under \"What sets it off?\" on the next pages, on each output it should work.");
        final TextView count = a.text(a.page, "", 15, true);
        final Button[] next = new Button[1];
        final Runnable upd = () -> {
            count.setText(outs.size() + " used, " + (maxOn(true) - outs.size()) + " left");
            if (next[0] != null) enable(next[0], !outs.isEmpty());
        };
        for (String id : Job.outputs(type)) {
            final String fid = id;
            toggle(Job.outName(id), () -> outById(fid) != null, () -> {
                Job.Out have = outById(fid);
                if (have != null) outs.remove(have); else addOut(Job.Out.make(fid, null));
                upd.run();
            });
        }
        List<String> cat = Arrays.asList(Job.outputs(type));
        for (Job.Out o : new ArrayList<>(outs)) if (!cat.contains(o.id)) removable(o.name, () -> { outs.remove(o); upd.run(); });
        primary(a.page, "+ Add an output (list or custom)", v -> go(() -> library(true)));
        next[0] = primary(a.page, "Next: wire it up", v -> { listDepth = backs.size(); go(() -> wireOut(0)); });
        upd.run();
    }

    /** TX boards in this job that no output here answers to (only with several TX boards). */
    private List<String> idleTx() {
        java.util.Map<String, Boolean> m = new java.util.LinkedHashMap<>();
        for (Job.In i : ins) {
            if (i.from.isEmpty()) continue;
            boolean u = Boolean.TRUE.equals(m.get(i.from));
            for (Job.Out o : outs) u |= o.by.contains(i.ch);
            m.put(i.from, u);
        }
        List<String> r = new ArrayList<>();
        for (java.util.Map.Entry<String, Boolean> e : m.entrySet()) if (!e.getValue()) r.add(e.getKey());
        return r;
    }

    private boolean usesFirstTx() {
        for (Job.In i : ins) if (i.src.isEmpty()) for (Job.Out o : outs) if (o.by.contains(i.ch)) return true;
        return false;
    }

    private boolean manyTx() { for (Job.In i : ins) if (!i.src.isEmpty()) return true; return false; }

    /** Some output here answers a TX other than the first one. */
    private boolean usesOtherTx() {
        for (Job.In i : ins) if (!i.src.isEmpty()) for (Job.Out o : outs) if (o.by.contains(i.ch)) return true;
        return false;
    }

    private void wireOut(int n) {
        if (n >= outs.size()) { cur = backs.isEmpty() ? this::pickOuts : backs.pop(); show(); return; }
        final Job.Out o = outs.get(n);
        a.title(o.name);
        dim(a.page, place + " RX, output " + (n + 1) + " of " + outs.size());
        LinearLayout c = a.card();
        wireTo(c, o.name, o.pin);
        final TextView relay = warn(c, "");
        final Runnable relayText = () -> relay.setText(o.pin >= 100 ? "Use the C and " + (o.nc ? "NC" : "NO") + " terminals of that relay."
                : "Goes to a relay module, not straight to the load. Use the relay's C and " + (o.nc ? "NC" : "NO") + " terminals.");
        relayText.run();

        // which inputs: matched for you; the full list only when it's needed
        LinearLayout w = a.card();
        a.text(w, "What sets it off?", 16, true);
        final List<Job.In> can = Job.choices(o, ins);
        final TextView said = a.text(w, "", 15, true);
        final TextView any = a.text(w, "", 14, false);
        final LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable anyText = () -> {
            List<String> n2 = new ArrayList<>();
            for (Job.In i : can) if (o.by.contains(i.ch)) n2.add(i.full());
            said.setText(n2.isEmpty() ? "Nothing yet" : "Set off by: " + String.join(", ", n2));
            any.setText(n2.size() > 1 ? "Any one of these sets it off." : n2.isEmpty() ? "Nothing sets this off yet. Pick at least one." : "");
            any.setVisibility(n2.size() == 1 ? View.GONE : View.VISIBLE);
            any.setTextColor(n2.isEmpty() ? 0xFFF0C48A : 0xFFC9C5BE);
        };
        final LinearLayout spares = new LinearLayout(a);
        spares.setOrientation(LinearLayout.VERTICAL);
        int nSpare = 0;
        String head = "";
        for (Job.In i : can) {
            boolean sp = Job.spare(i) && !o.by.contains(i.ch);
            if (!sp && !i.from.equals(head)) { head = i.from; a.text(list, head, 13, true).setTextColor(Cine.AMBER); }   // under each TX's name
            if (sp) nSpare++;
            CheckBox b = a.check(sp ? spares : list, sp ? i.full() : i.name, o.by.contains(i.ch));
            b.setMinHeight(44 * a.dp);
            b.setOnCheckedChangeListener((x, on) -> {
                o.by.remove((Integer) i.ch);
                if (on) o.by.add(i.ch);
                anyText.run();
            });
        }
        if (nSpare > 0) {
            final int ns = nSpare;
            final Button more = a.button(list, "Show " + ns + " spare input" + (ns == 1 ? "" : "s"), null);
            more.setOnClickListener(v -> { list.removeView(more); spares.setVisibility(View.VISIBLE); });
            spares.setVisibility(View.GONE);
            list.addView(spares);
        }
        w.addView(list);
        boolean open = o.by.isEmpty() || manyTx() && !idleTx().isEmpty();   // a TX still to be ticked: show the list
        list.setVisibility(open ? View.VISIBLE : View.GONE);
        if (!open) {
            final Button change = a.button(w, "Change", null);
            change.setOnClickListener(v -> { list.setVisibility(View.VISIBLE); w.removeView(change); });
        }
        anyText.run();
        if (can.isEmpty() && o.crank()) any.setText("Only a start button can run this. Add one on the TX.");
        String timing = Job.timingFrom(o, ins);
        if (timing != null) dim(w, timing);
        if (type.equals("alarm") && Job.hasArm(ins))
            a.check(w, "Only when armed (panic and tamper still work any time)", o.armed).setOnCheckedChangeListener((x, on) -> o.armed = on);

        if (o.crank() && Job.vehicle(type)) {
            // Optional: a signal that says the engine is running keeps the starter off it.
            LinearLayout rs = a.card();
            a.text(rs, "Block the starter while the engine is running?", 15, true);
            final List<Job.In> sig = Job.runSignals(ins);
            if (sig.isEmpty()) dim(rs, "Off. Add an oil pressure switch or an engine running signal on the TX to turn this on.");
            else {
                List<String> names = new ArrayList<>();
                names.add("No, nothing wired up for it");
                int at = 0;
                for (int k = 0; k < sig.size(); k++) { names.add("Yes, from " + sig.get(k).name); if (sig.get(k).ch == o.run) at = k + 1; }
                onPick(a.spinner(rs, names, at), k -> { o.run = k == 0 ? 0 : sig.get(k - 1).ch; show(); });
                if (o.run > 0) dim(rs, "Running when you press start: nothing happens. Fires while cranking: the starter lets go and needs a fresh press. "
                        + "If the signal goes missing, holding start for 5 seconds cranks it anyway.");
            }
        }

        if (o.note() != null) { TextView t = warn(a.page, o.note()); t.setTypeface(Cine.MEDIUM); }
        if (!Job.vehicle(type)) warn(a.page, "Mains power? A licensed electrician has to wire that side.");

        // try it
        LinearLayout t = a.card();
        a.text(t, "Try it", 16, true);
        dim(t, o.crank() ? "Hold the button to run the starter. It stops when you let go, and after a second at most."
                : o.flash() ? "Switches the relay for two seconds. The board's light flashes like the real thing." : "Switches the relay for one second. The board's light comes on with it.");
        final Lamp tl = lamp(t);
        { int[] lk = Job.look(o, ins); setLook(tl, lk[0], lk[1]); }
        setLamp(tl, false, "Same as the board's light");
        final TextView res = a.text(t, "", 14, false);
        res.setVisibility(View.GONE);
        if (o.crank()) holdToTest(t, o, tl, res);
        else a.button(t, "Test " + o.name.toLowerCase(), v -> {
            res.setVisibility(View.VISIBLE);
            res.setText("Testing…");
            int[] lk0 = Job.look(o, ins);
            setLook(tl, lk0[0], lk0[1]);
            setLamp(tl, true, "On");
            work(() -> {
                String m;
                try {
                    int[] lk = Job.look(o, ins);
                    JSONObject r = a.node.send(new JSONObject().put("cmd", "pulse").put("pin", o.pin).put("level", o.low ? 0 : 1)
                            .put("ms", lk[1] > 0 ? 2000 : 1000).put("col", lk[0]).put("rate", lk[1]), 5000);
                    m = r == null ? "No answer from the board." : r.optBoolean("ok") ? null : "Couldn't: " + r.optString("error");
                } catch (Exception e) { m = e.getMessage(); }
                final String fm = m;
                ui.post(() -> {
                    setLamp(tl, false, "Off");
                    if (fm == null) o.tested = true;
                    res.setText(fm != null ? fm : o.nc ? "Done. It should have gone off for a second. If nothing happened, tap \"It's backwards\" and test again."
                            : "Done. If nothing happened, tap \"It's backwards\" and test again.");
                });
            });
        });
        final TextView[] rb = new TextView[1];
        final Runnable rbText = () -> rb[0].setText(o.low ? "It's backwards (now: on when LOW)" : "It's backwards (now: on when HIGH)");
        rb[0] = a.button(t, "", v -> {
            o.low = !o.low;
            relayLow = o.low;
            o.tested = false;
            for (int k = n + 1; k < outs.size(); k++) if (!outs.get(k).tested) outs.get(k).low = o.low;
            rbText.run();
            res.setVisibility(View.VISIBLE);
            res.setText("Flipped. Test it again.");
        });
        rbText.run();

        // advanced
        LinearLayout ad = advanced(false);
        pinChoice(ad, o.pin, Job.pins(bd, true), p -> {
            for (Job.Out x : outs) if (x != o && x.pin == p) return x.name;
            o.pin = p;
            o.tested = false;
            return null;
        });
        if (!o.crank()) {
            CheckBox fl = a.check(ad, "Flashes while on (like indicators or beacons)", o.flash());
            fl.setOnCheckedChangeListener((b, x) -> { o.flashing = x; o.tested = false; show(); });
        }
        if (!o.crank()) seconds(ad, "Keep running after the input stops (seconds)" + (o.flash() ? ", still flashing" : ""), o.tail, 0, 900, x -> o.tail = x);
        final TextView[] what = new TextView[1];
        final Runnable whatText = () -> {
            String s = "Link drops out: " + plain(Job.onLink(o)) + "\nRX loses power: " + plain(Job.onPower(o));
            if (o.secure) s += "\n\nIf it was on when the link dropped, it stays on until the link comes back.";
            if (o.nc) s += (o.secure ? " " : "\n\n") + "It comes on by itself if the RX loses power.";
            what[0].setText(s);
        };
        if (o.crank()) dim(ad, "Fail behaviour: fail safe, C and NO. Locked for the starter: it stops when you let go"
                + (Job.vehicle(type) ? ", after " + Job.CRANK_MS / 1000 + " seconds of cranking" : "") + ", within a second of losing the TX"
                + (Job.vehicle(type) ? " (0.2 seconds on a cable)" : "") + ", and needs a fresh press to run again.");
        else {
            a.text(ad, "If something fails", 13, true);
            onPick(a.spinner(ad, Arrays.asList("Fail safe: the relay lets go", "Fail secure: the relay holds"), o.secure ? 1 : 0), k -> { o.secure = k == 1; whatText.run(); });
            a.text(ad, "Relay terminals", 13, true);
            onPick(a.spinner(ad, Arrays.asList("C and NO: off if the RX loses power", "C and NC: on if the RX loses power"), o.nc ? 1 : 0), k -> {
                if (o.nc != (k == 1)) o.tested = false;
                o.nc = k == 1;
                whatText.run();
                relayText.run();
            });
        }
        a.text(ad, "What happens", 13, true);
        what[0] = a.text(ad, "", 14, false);
        whatText.run();

        final Runnable on = () -> { if (n + 1 < outs.size()) go(() -> wireOut(n + 1)); else afterOuts(); };
        primary(a.page, n + 1 < outs.size() ? "Next: " + outs.get(n + 1).name : Job.vehicle(type) && !loraHere() ? "Save to the RX" : "Next: link the boards", v -> {
            if (o.tested) on.run();
            else a.confirm("Not tested yet", "If the relay turns out to be backwards, " + o.name.toLowerCase() + " will switch on as soon as you save. Carry on anyway?", on);
        });
        a.button(a.page, "Skip testing", v -> a.confirm("Skip testing?", "Goes straight on to saving. If a relay turns out to be backwards, "
                + "that output switches on as soon as you save. You can test them later from the board's page.", this::afterOuts)).setAlpha(0.85f);
        if (n > 0) a.button(a.page, "Back to the output list", v -> backToList()).setAlpha(0.85f);
    }

    private static String plain(String s) { return s.equals("hold") ? "stays as it was" : s.equals("on") ? "turns ON" : "turns OFF"; }

    /** Why this RX can't use the Bluetooth link (null = it can). */
    private String btNotHere(boolean crank) {
        if (Job.vehicle(type)) return "not on a vehicle: paired phones need Bluetooth.";
        if (crank) return "it's not for a starter, like LoRa, until it's proven.";
        if (usesOtherTx()) return "it's a trial between two boards, and this RX answers more than one TX.";
        for (Job.Out o : outs) if (Job.brake(o.id, o.name)) return "brake lights stay off it until it's proven.";
        JSONObject txb = Store.boardIn(group, txNode);
        String fw = txb == null ? "" : txb.optString("fw");
        if (Fw.parse(fw) == null || Fw.compare(fw, BtLinkPage.FW) < 0)
            return "the TX needs firmware " + BtLinkPage.FW + " or newer" + (fw.isEmpty() ? "." : " (it has " + fw.replace("ratcomms ", "") + ").");
        return null;
    }

    /** Any RX of this group set up on the Bluetooth link. */
    private boolean btInGroup() {
        for (JSONObject b : otherRx()) if ("bt".equals(b.optJSONObject("setup").optString("link"))) return true;
        return false;
    }

    /** After saving an RX on the Bluetooth link: it starts at the restart, then no phone can connect. */
    private void btDone() {
        a.title("Reboot now");
        LinearLayout c = a.card();
        a.text(c, "Saved. The Bluetooth link starts when this board restarts. Until then it stays exactly as it was.", 15, true);
        warn(c, BtLinkPage.WARNING);
        dim(c, "The TX needs the Bluetooth link too: plug it in and turn it on from its Radio menu (Bluetooth link). Until the two have linked once, "
                + "phone Bluetooth still opens 5 minutes after a power-up if the partner hasn't answered.");
        primary(a.page, "Reboot now", v -> a.restartThis("Restarting onto the Bluetooth link. Phones can't connect to it by Bluetooth now. "
                + "Now set up the other board the same way, then check the lights."));
        a.button(a.page, "Later", v -> a.boardPage()).setAlpha(0.85f);
    }

    /** Both boards have LoRa on, so it's one of the ways to link them. */
    private boolean loraHere() {
        for (Job.Out o : outs) if (o.crank()) return false;
        return !a.info.optString("lora").isEmpty() && !group.optString("link", "espnow").equals("espnow");
    }

    /** Vehicles don't choose a link: it's saved on radio with the wire ready, and the last step tests the wire or warns. */
    private void afterOuts() {
        if (!Job.vehicle(type) || loraHere()) { go(this::links); return; }
        link = cableFree() ? "both" : "air";
        save();
    }

    /** Both boards have pins for the wire, and no other RX has it. */
    private boolean cableFree() {
        JSONObject txb = Store.boardIn(group, txNode);
        if (Job.cable(bd) == null || txb == null || txb.optJSONObject("setup").optJSONObject("cable") == null) return false;
        for (JSONObject b : otherRx()) {
            String l = b.optJSONObject("setup").optString("link");
            if (l.equals("cable") || l.equals("both")) return false;
        }
        return true;
    }

    private void cableLines(LinearLayout c) {
        JSONObject txb = Store.boardIn(group, txNode), tc = txb == null ? null : txb.optJSONObject("setup").optJSONObject("cable");
        int[] mine = Job.cable(bd);
        if (tc == null || mine == null) return;
        a.text(c, "TX board " + bd.label(tc.optInt("tx")) + "  →  this board " + bd.label(mine[1]), 15, true);
        a.text(c, "TX board " + bd.label(tc.optInt("rx")) + "  →  this board " + bd.label(mine[0]), 15, true);
        a.text(c, "GND  →  GND", 15, true);
    }

    private void links() {
        final int[] mine = Job.cable(bd);
        JSONObject txb = Store.boardIn(group, txNode), tc = txb == null ? null : txb.optJSONObject("setup").optJSONObject("cable");
        String cabled = null;
        for (JSONObject b : otherRx()) {
            String l = b.optJSONObject("setup").optString("link");
            if (l.equals("cable") || l.equals("both")) cabled = b.optJSONObject("setup").optString("place");
        }
        boolean crank = false, head = false;
        for (Job.Out o : outs) { crank |= o.crank(); head |= o.id.equals("head"); }
        a.title("How does the " + place + " RX talk to the TX?");
        canCable = mine != null && tc != null && cabled == null;
        if (cabled != null) dim(a.page, "The TX cable already goes to the " + cabled + " RX. A cable can only join two boards, so this one is wireless.");
        else if (mine == null || tc == null) dim(a.page, "One of these boards is too small to spare pins for a cable, so this one is wireless.");
        else if (crank || head) warn(a.page, "You're running the " + (crank && head ? "headlight and starter" : crank ? "starter" : "headlight") + ", so a cable is the better choice.");
        if (canCable) {
            if (!usesOtherTx()) linkChoice("cable", "Cable", "A wire between the TX and RX");
            else dim(a.page, "The cable goes to the " + txName() + ". The other TX is heard by radio.");
            linkChoice("both", "Cable and wireless", "If one drops out, the other carries on");
        }
        linkChoice("air", "Wireless only", Job.vehicle(type) ? "No wire. There's a warning at the end" : "No wire. Read the warning first");
        boolean txLora = !group.optString("link", "espnow").equals("espnow");
        if (!a.info.optString("lora").isEmpty()) {
            if (crank) dim(a.page, "LoRa isn't offered: it's too slow to trust with a starter.");
            else if (!txLora) dim(a.page, "To use LoRa, plug the TX back in and turn it on there first.");
            else linkChoice("lora", "LoRa radio", "Reaches much further, but reacts slower");
        }
        // The Bluetooth link (item 30): a trial, opt-in, never the default.
        if (BtLinkPage.can(a.info)) {
            String no = btNotHere(crank);
            if (no == null) linkChoice("bt", "Bluetooth link (trial)", "Bluetooth long range between the boards. Phones can't connect to them by Bluetooth after");
            else dim(a.page, "Bluetooth link isn't offered: " + no);
        }
        if (canCable && ("cable".equals(link) || "both".equals(link))) {
            LinearLayout c = a.card();
            a.text(c, "Three wires between the boards", 16, true);
            cableLines(c);
            dim(c, "Good for 1 to 2 metres. For longer runs put an RS232 (MAX3232) module at each end.");
        }
        Button b = primary(a.page, "Save to the RX", v -> save());
        enable(b, wired() || Job.vehicle(type) && link != null);
    }

    private void linkChoice(String id, String name, String help) {
        LinearLayout c = a.card();
        boolean wireless = id.equals("air") || id.equals("lora") || id.equals("bt"), ask = wireless && !Job.vehicle(type), on = id.equals(link) && !ask;
        if (on) c.setBackground(Cine.box(0xFF2A2014, Cine.AMBER, 6 * a.dp, Math.max(1, a.dp)));
        a.text(c, name, 17, true);
        dim(c, help);
        c.setOnClickListener(v -> {
            if (id.equals("bt")) a.confirm("Use the Bluetooth link?", BtLinkPage.WARNING, () -> { want = id; go(this::risk); });
            else if (ask) { want = id; go(this::risk); } else { link = id; show(); }
        });
    }

    // ---------- the wireless warning ----------

    private void risk() {
        ((View) a.page.getParent()).setBackgroundColor(RED);
        List<String> hold = new ArrayList<>(), on = new ArrayList<>(), off = new ArrayList<>();
        for (Job.Out o : outs) (Job.onLink(o).equals("hold") ? hold : Job.onLink(o).equals("on") ? on : off).add(o.name);
        boolean bad = !hold.isEmpty() || !on.isEmpty();
        TextView mark = a.text(a.page, "⚠", 72, true);
        mark.setTextColor(0xFFFFFFFF);
        mark.setGravity(Gravity.CENTER);
        TextView h = a.text(a.page, bad ? "If the radio drops out, you can't switch these off" : "If the radio drops out, your inputs stop working", 32, true);
        h.setTextColor(0xFFFFFFFF);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        white(Job.vehicle(type) ? "It can happen while you're driving, with no warning." : "It can happen at any time, with no warning.", 18);
        if ("lora".equals(want)) white("On LoRa it can take over three minutes to notice.", 18).setTypeface(Typeface.DEFAULT_BOLD);
        if ("bt".equals(want)) white("The Bluetooth link is a trial. It's slower than normal wireless.", 18).setTypeface(Typeface.DEFAULT_BOLD);
        riskCard("Stuck on", "If it's on, it stays on until the radio comes back.", hold);
        riskCard("Comes on by itself", "Even if nobody touched anything.", on);
        riskCard("Shuts off", "Even if you still need it.", off);
        white("Someone could get hurt.", 20).setTypeface(Typeface.DEFAULT_BOLD);
        white("Fit an isolator you can reach that cuts the power feeding the outputs themselves, not just the RX.", 16);
        final boolean end = Job.vehicle(type);   // vehicles read this last, instead of before saving
        Button safe = a.button(a.page, end ? wired() ? "Go back and connect the wire" : "Go back" : canCable ? "Go back and use a cable" : "Go back", v -> back());
        safe.setBackground(Cine.box(0xFFFFFFFF, 0, 4 * a.dp, 0));
        safe.setTextColor(0xFF1C0503);
        holdButton();
        white("By holding, you confirm that you understand outputs can be held on, come on or stop working if the radio link is lost.", 13);
        if (end) white("You use this at your own risk. As far as the law allows, the developer of " + Vehicle.BRAND + " takes no responsibility and accepts no liability for any injury, "
                + "loss or damage from using this app, the boards, or running a vehicle on radio only.", 13);
    }

    private TextView white(String s, int size) {
        TextView t = a.text(a.page, s, size, false);
        t.setTextColor(0xFFFFFFFF);
        t.setTypeface(Typeface.DEFAULT);
        return t;
    }

    private void riskCard(String t, String d, List<String> names) {
        if (names.isEmpty()) return;
        LinearLayout c = a.card();
        c.setBackground(Cine.box(0xFFFFFFFF, 0, 8 * a.dp, 0));
        TextView h = a.text(c, t, 22, true);
        h.setTextColor(RED);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        a.text(c, d, 15, false).setTextColor(0xFF1C0503);
        TextView l = a.text(c, "•  " + String.join("\n•  ", names), 18, true);
        l.setTextColor(0xFF1C0503);
        l.setTypeface(Typeface.DEFAULT_BOLD);
    }

    /** Three seconds of holding, or nothing. Letting go early starts again. */
    private void holdButton() {
        final String idle = "Hold for 3 seconds to accept the risk";
        final TextView b = new TextView(a);
        b.setText(idle);
        b.setTextSize(16);
        b.setTextColor(0xFFFFFFFF);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        final android.graphics.drawable.ClipDrawable fill = new android.graphics.drawable.ClipDrawable(Cine.box(0xFFE2382C, 0, 4 * a.dp, 0), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        b.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{Cine.box(0xFF4D0803, 0xFFFFFFFF, 4 * a.dp, 2 * a.dp), fill}));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 66 * a.dp);
        lp.setMargins(0, 7 * a.dp, 0, 7 * a.dp);
        a.page.addView(b, lp);
        final Runnable accept = () -> { if (Job.vehicle(type)) { acceptRadio(); return; } link = want; save(); };
        final Runnable done = () -> { if (b.isAttachedToWindow()) accept.run(); };
        final ValueAnimator va = ValueAnimator.ofInt(0, 10000);
        va.setDuration(3000);
        va.setInterpolator(null);
        va.addUpdateListener(x -> fill.setLevel((int) x.getAnimatedValue()));
        b.setOnTouchListener((v, e) -> {
            int k = e.getActionMasked();
            if (k == MotionEvent.ACTION_DOWN) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                b.setText("Keep holding…");
                va.start();
                ui.postDelayed(done, 3000);      // not the animation's end: phones can have animations switched off
            } else if (k == MotionEvent.ACTION_UP || k == MotionEvent.ACTION_CANCEL) {
                ui.removeCallbacks(done);
                va.cancel();
                fill.setLevel(0);
                b.setText(idle);
            }
            return true;
        });
        // TalkBack and switch access can't hold: they get a question instead.
        b.setOnClickListener(v -> a.confirm("Accept the risk?", "Outputs can be held on, come on or stop working if the radio link is lost.", accept));
    }

    // ================= saving =================

    /** If saving takes this board out of a group with other boards in it, what to say first. Null if it doesn't. */
    private String moveWarning() {
        JSONObject now = a.store.groupOf(nodeId);
        if (now == null || (group != null && now.optString("id").equals(group.optString("id")))) return null;
        JSONObject me = Store.boardIn(now, nodeId);
        boolean meTx = me != null && (me.optJSONObject("setup") != null ? "tx".equals(me.optJSONObject("setup").optString("side")) : "Sender".equals(me.optString("role")));
        List<String> with = new ArrayList<>();
        JSONArray bs = now.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i), st = b.optJSONObject("setup");
            if (nodeId.equals(b.optString("node"))) continue;
            boolean tx = st != null ? "tx".equals(st.optString("side")) : "Sender".equals(b.optString("role"));
            if (tx != meTx) with.add(b.optString("name"));
        }
        if (with.isEmpty()) return null;
        return "This will go in a different group. " + (me != null ? me.optString("name") : "This board") + " will stop working with " + String.join(", ", with) + ".";
    }

    private void save() {
        String mv = moveOk ? null : moveWarning();
        if (mv != null) {
            new android.app.AlertDialog.Builder(a).setTitle("Move to another group?").setMessage(mv)
                    .setPositiveButton("Go ahead", (d, w) -> { moveOk = true; save(); })
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        try {
            if (!isTx) {
                TxSet.tidy(outs, ins);
                String p = Job.problem(outs, ins, link);
                if (p == null) p = TxSet.problem(outs, ins, link, a.info.optString("fw"));
                if (p != null) { a.toastPage(p); return; }
            }
            if (a.viaBle() && !a.node.claiming() && (group == null || !sameGroup(group))) {
                a.toastPage("Starting a new job on this board needs the USB cable.");
                return;
            }
        } catch (Exception e) { a.failed("Couldn't save: " + e.getMessage()); return; }
        a.stopLive();
        ((View) a.page.getParent()).setBackgroundColor(Cine.BG);
        a.busy = true;
        final boolean signed = a.viaBle() && !a.node.claiming();   // Bluetooth service mode: the group can't change
        final Sequence sq = new Sequence(a, isTx ? "Saving the TX" : "Saving the RX");
        a.bg.execute(() -> {
            String err = null;
            try {
                String ck = KeySync.check(a, group, true);
                if (ck != null) throw new Exception(ck);
                if (group == null) {
                    sq.step("Making a key", 8);
                    group = a.store.newGroup(jobName, true);
                    sq.done("256-bit key made and locked in this phone");
                }
                if (isTx && !joined) {
                    group.put("name", Groups.uniqueName(a.store.groups(), jobName, group.optString("id")));
                    group.put("link", lora ? "both" : "espnow");
                    if (lora && group.optJSONObject("lora") == null) group.put("lora", SetupWizard.loraSettings(region, range));
                    a.store.putGroup(group);
                }
                JSONObject conf = config(signed);
                sq.step("Sending the settings", 30);
                JSONObject r = a.node.send(new JSONObject().put("cmd", "config").put("config", conf), 5000);
                if (r == null) throw new Exception("The board didn't answer.");
                if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The board refused the settings."));
                sq.done("settings saved on the board");
                JSONObject rec = record();
                if (KeySync.on(a.store.group(group.getString("id"))) && !signed) {
                    sq.step("Giving it its own keys", 40);
                    KeySync.give(a, group.getString("id"), nodeId, conf, rec, isTx ? "" : txNode);
                    sq.done("its own key with each partner");
                }
                JSONObject st = a.node.cmd("selftest", 3000);
                if (st != null && st.optBoolean("roundtrip")) sq.done("encryption checked");
                a.store.putBoard(group.getString("id"), rec);
                KeySync.finishMove(a.store, group.getString("id"));
                group = a.store.group(group.getString("id"));
                a.backupSoon();
                if (!isTx && !link.equals("lora") && !link.equals("bt")) {
                    sq.step("Listening for the TX", 70);
                    boolean heard = false;
                    long end = System.currentTimeMillis() + 12000;
                    while (!heard && System.currentTimeMillis() < end) {
                        JSONObject s = a.node.cmd("status", 1500);
                        JSONArray ps = s == null ? null : s.optJSONArray("peers");
                        for (int i = 0; ps != null && i < ps.length(); i++)
                            heard |= txNode.equals(ps.optJSONObject(i).optString("node")) && ps.optJSONObject(i).optBoolean("online");
                        if (!heard) Thread.sleep(500);
                    }
                    if (heard) sq.done("it can hear the TX");
                    else sq.note("can't hear the TX yet (is it powered?)");
                }
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
                sq.step("Done", 100);
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            if (fe != null) sq.note(fe);
            sq.finish(() -> {
                a.busy = false;
                if (fe != null) { afterSave = null; show(); a.failed("Didn't save: " + fe); return; }
                backs.clear();
                if (afterSave != null) { Runnable r = afterSave; afterSave = null; r.run(); return; }
                for (Job.In i : ins) oldCh.add(i.ch);
                cur = isTx ? this::txDone : "bt".equals(link) ? this::btDone : this::rxDone;
                show();
            });
        });
    }

    private JSONObject config(boolean signed) throws Exception {
        JSONObject c = new JSONObject();
        c.put("name", isTx ? (joined ? place : jobName) + " TX" : place + " RX").put("role", isTx ? "TX" : "RX");
        if (type != null && type.matches("[a-z0-9]{1,16}")) c.put("job", type);   // the board says it at power-up (firmware 0.23)
        if (!signed) c.put("group", group.getString("id")).put("key", a.store.key(group));
        c.put("channel", group.optInt("channel", 1)).put("encrypt", group.optBoolean("encrypt", true));
        if (GroupSet.missingSet(group)) c.put("missing_min", GroupSet.missing(group));   // missing partner alert (firmware 0.29.0; older firmware ignores it)
        if (GroupSet.lrSet(group)) c.put("lr", GroupSet.lr(group));   // ESP-NOW long range mode (firmware 0.31.0)
        c.put("led", new JSONObject().put("pin", bd.ledPin).put("type", bd.ledType).put("active_low", bd.ledLow));
        String radio = isTx ? group.optString("link", "espnow") : link.equals("cable") || link.equals("bt") ? "none" : link.equals("lora") ? "lora" : "espnow";
        c.put("link", radio);
        // The Bluetooth link (item 30): an RX picks it in the link step; a TX keeps it while any of its RXs uses it.
        if (isTx ? btInGroup() || BtLinkPage.line(a.info) != null && a.info.optJSONObject("btlink").optBoolean("set") : link.equals("bt")) c.put("bt", true);
        if (radio.equals("lora") || radio.equals("both")) c.put("lora", group.optJSONObject("lora"));
        int[] cable = Job.cable(bd);
        if (cable != null && (isTx || link.equals("cable") || link.equals("both")))
            c.put("wired", new JSONObject().put("tx", cable[0]).put("rx", cable[1]).put("baud", 115200));
        c.put("inputs", isTx ? Job.inputsJson(ins, type) : new JSONArray());
        c.put("outputs", isTx ? new JSONArray() : Job.outputsJson(outs, ins, type, link, txNode));
        c.put("map", isTx ? new JSONArray() : Job.mapJson(txNode, outs, ins));
        JSONObject arm = isTx ? null : Job.armJson(txNode, outs, ins);
        if (arm != null) c.put("arm", arm);
        return c;
    }

    static String signature(JSONObject txSetup) { return TxSet.signature(txSetup); }

    /** True if this RX was saved before its TX's inputs were changed. */
    static boolean stale(JSONObject group, JSONObject board) {
        JSONObject st = board == null ? null : board.optJSONObject("setup");
        return st != null && st.optString("side").equals("rx") && TxSet.stale(group, st);
    }

    private JSONObject record() throws Exception {
        JSONArray si = new JSONArray(), so = new JSONArray(), full = new JSONArray();
        JSONObject st = new JSONObject().put("v", 1).put("side", isTx ? "tx" : "rx").put("type", type);
        if (isTx) {
            Set<Integer> now = new HashSet<>();
            for (Job.In i : ins) {
                now.add(i.ch);
                si.put(new JSONObject().put("ch", i.ch).put("name", i.name).put("pin", i.pin).put("kind", i.nc ? "normally closed switch" : "switch to gnd")
                        .put("dev", i.dev.isEmpty() ? null : i.dev));
                full.put(i.json());
            }
            st.put("inputs", full);
            JSONArray old = new JSONArray();
            for (int c : oldCh) if (!now.contains(c)) old.put(c);
            st.put("old_ch", old);
            if (joined) st.put("place", place);
            int[] cable = Job.cable(bd);
            if (cable != null) st.put("cable", new JSONObject().put("tx", cable[0]).put("rx", cable[1]));
        } else {
            for (Job.Out o : outs) {
                List<String> by = new ArrayList<>();
                for (Job.In i : ins) if (o.by.contains(i.ch)) by.add(i.full());
                so.put(new JSONObject().put("ch", o.ch).put("name", o.name).put("pin", o.pin).put("driven", String.join(", ", by)));
                full.put(o.json());
            }
            JSONObject txb = Store.boardIn(group, txNode);
            st.put("outputs", full).put("tx", txNode).put("place", place).put("link", link).put("sig", signature(txb == null ? null : txb.optJSONObject("setup")));
            JSONArray others = TxSet.used(group, outs, ins);
            if (others != null) st.put("txs", others);
        }
        return new JSONObject().put("node", nodeId).put("name", isTx ? (joined ? place : jobName) + " TX" : place + " RX").put("role", isTx ? "Sender" : "Receiver")
                .put("board", bd.id).put("inputs", si).put("outputs", so).put("setup", st).put("updated", System.currentTimeMillis());
    }

    private void txDone() {
        a.title("TX is done");
        LinearLayout c = a.card();
        List<String> again = new ArrayList<>(), fine = new ArrayList<>();
        final ToRx g = new ToRx(a, group.optString("id"), nodeId, ToRx.UNPLUG_TX);
        for (JSONObject b : otherRx()) {
            if (joined && !TxSet.uses(b.optJSONObject("setup"), nodeId)) {   // a TX that joined: every RX that could answer it
                again.add(b.optString("name"));
                g.queue.add(b.optString("node"));
            } else if (stale(group, b)) { again.add(b.optString("name")); g.queue.add(b.optString("node")); }
            else fine.add(b.optString("name"));
        }
        a.guide = g;   // unplugging the TX now moves on to the next step instead of closing this page
        if (!again.isEmpty()) {
            a.text(c, joined ? "Now tell the RX about it" : "Now save these again", 17, true);
            a.text(c, "•  " + String.join("\n•  ", again), 16, true);
            dim(c, joined ? "Plug in each RX this TX should work, and tick its inputs on the outputs they set off. Skip any it shouldn't. Everything else keeps working as it is."
                    : "They still work the old way until you do.");
        } else if (!fine.isEmpty()) a.text(c, "Your RX boards don't need changing.", 16, true);
        else {
            a.text(c, "Next: the RX", 17, true);
            a.text(c, "That's the kind that switches things on. You can have as many as you need.", 14, false);
        }
        final GroupLive live = new GroupLive(a);
        live.card(GroupLive.HOME);
        work(() -> { while (running) { live.poll(); for (int i = 0, n = a.viaBle() ? 40 : 20; i < n && running; i++) sleep(50); } });   // every 2 s over Bluetooth, which is slower and shares the radio
        every(250, live::draw);
        if (!again.isEmpty()) primary(a.page, "Next: the " + again.get(0), v -> guide(g));
        else if (fine.isEmpty()) primary(a.page, "Set up the RX", v -> guide(g));
        else a.button(a.page, "Add another RX", v -> guide(g));
        (again.isEmpty() && !fine.isEmpty() ? primary(a.page, "Finish", v -> leave()) : a.button(a.page, "Finish", v -> leave())).setAlpha(1f);
        a.back(this::leave);
        anotherTx();
        a.button(a.page, "Optional: pairing lock and " + ComboPage.ghostName(type != null && Job.vehicle(type)), v -> { a.guide = null; new ComboPage(a).show(); }).setAlpha(0.8f);
    }

    /** "Add another TX", beside "Add another RX" (item 56). Not on vehicles. */
    private void anotherTx() {
        if (group != null && !Job.vehicle(type)) a.button(a.page, "Add another TX", v -> new AddTx(a, group.optString("id")).open());
    }

    private void leave() { a.guide = null; a.boardPage(); }

    /** On to the RX boards. Over Bluetooth the TX stays where it is: let go of it and wait for an RX on USB. */
    private void guide(ToRx g) {
        if (a.viaBle()) {
            BleLink l = a.ble;
            a.ble = null;
            a.near = null;
            a.nearInfo = null;
            a.node = null;
            a.info = null;
            if (l != null) a.bg.execute(l::close);
            g.bleTx = true;
            g.open(ToRx.PLUG_RX);
            return;
        }
        g.open(a.port == null ? ToRx.POWER_TX : ToRx.UNPLUG_TX);
    }

    private volatile JSONObject live0;

    private void rxDone() {
        a.title("All done");
        dim(a.page, "Press the real inputs and watch. The TX has to be powered.");
        LinearLayout c = a.card();
        final TextView tx = a.text(c, "Checking the link to " + txName() + "…", 15, true);
        final TextView arm = a.text(c, "", 15, true);
        arm.setVisibility(View.GONE);
        final List<Lamp> l = new ArrayList<>();
        for (Job.Out o : outs) {
            a.text(c, o.name, 15, true);
            Lamp lp = lamp(c);
            int[] lk = Job.look(o);
            setLook(lp, lk[0], lk[1]);
            l.add(lp);
        }
        live0 = null;
        final GroupLive live = new GroupLive(a);
        live.card(GroupLive.HOME);
        work(() -> {
            long next = 0;
            while (running) {
                if (System.currentTimeMillis() >= next) { live.poll(); next = System.currentTimeMillis() + (a.viaBle() ? 2000 : 1000); }
                try { live0 = a.node.cmd("status", 1200); } catch (Exception e) { live0 = null; }
                sleep(120);
            }
        });
        every(120, () -> {
            live.draw();
            JSONObject s = live0;
            if (s == null) { tx.setText("No answer from the board"); return; }
            boolean on = true;
            JSONArray ps = s.optJSONArray("peers");
            StringBuilder lk = new StringBuilder();
            java.util.Map<String, String> want = new java.util.LinkedHashMap<>();   // every TX an output here answers to
            if (!usesOtherTx() || usesFirstTx()) want.put(txNode, txName());
            for (Job.In i : ins) if (!i.src.isEmpty()) for (Job.Out o : outs) if (o.by.contains(i.ch)) want.put(i.src, i.from);
            for (java.util.Map.Entry<String, String> t : want.entrySet()) {
                boolean one = false;
                for (int i = 0; ps != null && i < ps.length(); i++)
                    one |= t.getKey().equals(ps.optJSONObject(i).optString("node")) && ps.optJSONObject(i).optBoolean("online");
                lk.append(lk.length() > 0 ? "\n" : "").append(one ? "Linked to " + t.getValue() : "Not linked to " + t.getValue() + " yet. Is it powered?");
                on &= one;
            }
            tx.setText(lk);
            tx.setTextColor(on ? 0xFF7FD08A : 0xFFFF9D7A);
            String st = s.optString("arm");
            arm.setVisibility(st.isEmpty() ? View.GONE : View.VISIBLE);
            arm.setText(st.equals("on") ? "Armed" : st.equals("exit") ? "Arming: time to get out" : st.equals("entry") ? "Set off: waiting to be disarmed" : "Disarmed");
            JSONArray os = s.optJSONArray("outputs");
            for (int i = 0; i < outs.size(); i++) {
                boolean run = false;
                for (int k = 0; os != null && k < os.length(); k++)
                    if (os.optJSONObject(k).optInt("ch") == outs.get(i).ch) run = os.optJSONObject(k).optBoolean("on");
                setLamp(l.get(i), run, run ? "On" : "Off");
            }
        });
        final ToRx g = a.guide instanceof ToRx && ((ToRx) a.guide).gid.equals(group.optString("id")) ? (ToRx) a.guide : new ToRx(a, group.optString("id"), txNode, ToRx.UNPLUG_RX);
        g.rxSaved(nodeId, place + " RX");   // unplugging this RX moves on to the next one
        if (!g.queue.isEmpty()) primary(a.page, "Next: the " + g.nameOf(g.queue.get(0)), v -> g.open(ToRx.UNPLUG_RX));
        else a.button(a.page, "Add another RX", v -> g.open(ToRx.UNPLUG_RX));
        final Runnable end = Job.vehicle(type) ? () -> go(this::wire) : this::leave;   // vehicles: one last step
        (g.queue.isEmpty() ? primary(a.page, "Finish", v -> end.run()) : a.button(a.page, "Finish", v -> leave())).setAlpha(1f);
        a.back(this::leave);
        anotherTx();
        a.button(a.page, "Optional: pairing lock and " + ComboPage.ghostName(type != null && Job.vehicle(type)), v -> { a.guide = null; new ComboPage(a).show(); }).setAlpha(0.8f);
    }

    // ---------- the last step on a vehicle: the wire (agreed 22 Dec 2026) ----------

    /** Firmware with the wire test, on both boards. */
    static final String WIRE_FW = "0.39.0";

    private Runnable afterSave;          // runs once a save has worked, instead of the usual next page
    private boolean toWire;              // opened from the board's page to finish the last step
    private volatile JSONObject wireNow;

    /** From the board's page: straight to the last step of an RX that's saved but not finished. */
    void finishWire() { toWire = true; start(); }

    /** This vehicle RX is saved, but its last step (the wire, or accepting radio only) hasn't been done. */
    static boolean unfinished(JSONObject board) {
        JSONObject st = board == null ? null : board.optJSONObject("setup");
        return st != null && Job.vehicle(st.optString("type")) && "rx".equals(st.optString("side")) && !st.has("wire");
    }

    private boolean wired() { return "both".equals(link) || "cable".equals(link); }

    /**
     * Everything is set up over radio, then the wire goes in and both boards test it. A vehicle can be left on radio only, but
     * only past the red warning. The test covers whatever the wired link is: the bench cable today, LIN or CAN on finished boards.
     */
    private void wire() {
        final MainActivity.Guide g = new MainActivity.Guide() {   // unplugging the USB cable mustn't close the page
            @Override public void arrived() {
                if (nodeId.equals(a.info.optString("node"))) { cur = Setup.this::wire; show(); return; }
                a.guide = null;
                a.boardPage();
            }
            @Override public void unplugged() { cur = Setup.this::wire; show(); }
        };
        a.guide = g;
        a.title("Last step");
        if (a.node == null || a.info == null || !nodeId.equals(a.info.optString("node"))) {
            LinearLayout c = a.card();
            a.text(c, "Connect this phone to the " + place + " RX again", 20, true);
            a.text(c, "This page carries on by itself once it's plugged in. Keep the TX powered.", 15, false);
            a.button(a.page, "Finish later", v -> { a.guide = null; a.home(); });
            a.back(() -> { a.guide = null; a.home(); });
            return;
        }
        if (!wired()) {
            LinearLayout c = a.card();
            a.text(c, "This RX has no wire to the TX", 20, true);
            a.text(c, "It runs on radio only. Read the warning to finish.", 15, false);
            primary(a.page, "Next", v -> { want = "lora".equals(link) ? "lora" : "air"; go(this::risk); });
            return;
        }
        LinearLayout c = a.card();
        a.text(c, "Connect the wire between the TX and the RX", 20, true);
        cableLines(c);
        dim(c, "On finished " + Vehicle.BRAND + " boards this is the LIN or CAN wire. Keep the TX powered.");
        LinearLayout t = a.card();
        a.text(t, "Both boards are testing it", 16, true);
        final TextView there = a.pair(t, "RX to TX", "Waiting…"), back = a.pair(t, "TX to RX", "Waiting…"), hint = dim(t, "");
        hint.setVisibility(View.GONE);
        final Button ok = primary(a.page, "Finish", v -> { mark("ok"); good(); });
        enable(ok, false);
        a.button(a.page, "Run it without the wire", v -> { want = "air"; go(this::risk); });
        JSONObject txb = Store.boardIn(group, txNode);
        final String old = Fw.older(a.info.optString("fw"), WIRE_FW) ? "this RX" : txb != null && Fw.older(txb.optString("fw"), WIRE_FW) ? "the TX" : null;
        wireNow = null;
        work(() -> {
            while (running) {
                try {
                    JSONObject r = a.node.poll(new JSONObject().put("cmd", "wiretest").put("node", txNode), 1500);
                    if (r != null && r.optBoolean("ok")) {
                        for (int i = 0; i < 6 && running; i++) {
                            sleep(400);
                            JSONObject s = a.node.poll(new JSONObject().put("cmd", "wirestat"), 1500);
                            if (s != null && (s.optBoolean("there") && s.optBoolean("back") || !s.optBoolean("asking"))) { wireNow = s; break; }
                        }
                    }
                } catch (Exception ignored) {}
                for (int i = 0; i < 10 && running; i++) sleep(100);
            }
        });
        every(200, () -> {
            JSONObject s = wireNow;
            boolean x = s != null && s.optBoolean("there"), y = s != null && s.optBoolean("back");
            wireLine(there, s, x);
            wireLine(back, s, y);
            enable(ok, x && y);
            String h = old != null && !(x && y) ? "Update " + old + " to firmware " + WIRE_FW + " so it can take part in the test."
                    : s == null || x && y ? null
                    : x || y ? "It only works one way. Check the wire that carries " + (x ? "TX to RX" : "RX to TX") + "."
                    : "Nothing on the wire yet. Check both ends, the GND, and that the TX has power.";
            hint.setVisibility(h == null ? View.GONE : View.VISIBLE);
            if (h != null && !h.contentEquals(hint.getText())) hint.setText(h);
        });
    }

    private static void wireLine(TextView t, JSONObject s, boolean on) {
        t.setText(on ? "Connected" : s == null ? "Waiting…" : "Not connected");
        t.setTextColor(on ? 0xFF7FD08A : s == null ? Cine.DIM : 0xFFFF9D7A);
    }

    /** Radio only, accepted on the red page. The wire link comes off the RX too, so its starter cut-off uses the radio's timing. */
    private void acceptRadio() {
        if (!wired()) { mark("radio"); good(); return; }
        final String was = link;
        link = "lora".equals(want) ? "lora" : "air";
        afterSave = () -> { mark("radio"); good(); };
        save();
        if (!a.busy) { link = was; afterSave = null; }   // it couldn't start
    }

    /** Remembers how the last step ended, on the phone's record of this RX. */
    private void mark(String how) {
        try {
            JSONObject rec = Store.boardIn(a.store.group(group.optString("id")), nodeId);
            rec.getJSONObject("setup").put("wire", how).put("wire_at", System.currentTimeMillis());
            a.store.putBoard(group.optString("id"), rec);
            a.backupSoon();
        } catch (Exception e) { a.failed("Couldn't save that: " + e.getMessage()); }
    }

    private void good() {
        a.guide = null;
        a.home();   // the board's page, or the start screen if it's been unplugged
        a.moment("GOOD TO GO", jobName);
    }

    // ================= small parts =================

    private interface Got<T> { void got(T t); }
    private interface PinPick { String pick(int pin); }   // returns the name of what already uses it, or null
    private interface Is { boolean is(); }

    private void wireTo(LinearLayout c, String name, int pin) {
        a.text(c, name + " wired to", 15, false);
        TextView p = a.text(c, bd.label(pin), 38, false);
        p.setTextColor(Cine.AMBER);
    }

    /** A big test light: a glowing green dot when on, a dark ring when off, and what it means in large type. */
    static final class Lamp {
        final Dot dot;
        final TextView text;
        Lamp(Dot d, TextView t) { dot = d; text = t; }
    }

    // Dashboard-style symbols for the test lights (custom inputs keep the round dot).
    static final int DOT = 0, LEFT = 1, RIGHT = 2, HAZARD = 3, LOW = 4, HIGH = 5, BRAKE = 6, HORN = 7, START = 8, KEY = 9,
            GATE = 10, DROP = 11, SENSE = 12, SWITCH = 13, DOOR = 14, BELL = 15, FAN = 16;

    /** Which symbol an input gets, from its name. */
    static int sym(Job.In i) {
        if (i.custom()) return DOT;
        String n = i.name.toLowerCase();
        if (n.matches(".*(hazard).*")) return HAZARD;
        if (n.matches(".*(left).*(indicator|blinker|turn).*|.*(indicator|blinker|turn).*left.*")) return LEFT;
        if (n.matches(".*(right).*(indicator|blinker|turn).*|.*(indicator|blinker|turn).*right.*")) return RIGHT;
        if (n.matches(".*(indicator|blinker|turn signal).*")) return LEFT;
        if (n.matches(".*(brake|handbrake).*")) return BRAKE;
        if (n.matches(".*(high beam|full beam|main beam|spot|driving light|light bar).*")) return HIGH;
        if (n.matches(".*(headlight|low beam|dip|park|tail|fog|light|lamp).*")) return LOW;
        if (n.matches(".*(horn|siren|buzzer).*")) return HORN;
        if (n.matches(".*(start|crank).*")) return START;
        if (n.matches(".*(ignition|key|accessor|arm switch|arm key).*")) return KEY;
        if (n.matches(".*(gate|boom|barrier).*")) return GATE;
        if (n.matches(".*(door|window|garage|roller|lid|bonnet|boot|hatch).*")) return DOOR;
        if (n.matches(".*(pump|float|level|water|tank|rain|flood|leak).*")) return DROP;
        if (n.matches(".*(pir|motion|sensor|beam|smoke|gas|heat|vibration|tamper|detector).*")) return SENSE;
        if (n.matches(".*(bell|doorbell|call|panic|alarm).*")) return BELL;
        if (n.matches(".*(fan|blower|vent).*")) return FAN;
        return SWITCH;
    }

    static final class Dot extends View {
        boolean on;
        int color = 0xFF22C55E, rate, sym;   // same colour and flash rate as the board's light
        private final long t0 = android.os.SystemClock.uptimeMillis();
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        Dot(android.content.Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas cv) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy) * 0.55f;
            boolean lit = on;
            if (on && rate > 0) {   // flashing: on for the first half of each period, like the board
                long period = 60000L / rate;
                lit = ((android.os.SystemClock.uptimeMillis() - t0) % period) < period / 2;
                postInvalidateOnAnimation();
            }
            if (sym != DOT) { symbol(cv, cx, cy, Math.min(cx, cy), lit); return; }
            if (lit) {
                int c = color & 0x00FFFFFF;
                p.setShader(new android.graphics.RadialGradient(cx, cy, r * 1.8f, 0x99000000 | c, c, android.graphics.Shader.TileMode.CLAMP));
                cv.drawCircle(cx, cy, r * 1.8f, p);
                p.setShader(null);
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(color);
                cv.drawCircle(cx, cy, r, p);
                p.setColor(0x66FFFFFF);
                cv.drawCircle(cx - r * 0.35f, cy - r * 0.35f, r * 0.25f, p);
            } else {
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(0xFF1E1E22);
                cv.drawCircle(cx, cy, r, p);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeWidth(r * 0.12f);
                p.setColor(0xFF4A4A52);
                cv.drawCircle(cx, cy, r, p);
            }
        }

        // Symbols are drawn on a 32 x 32 grid, scaled to fit.
        private float k, ox, oy;
        private float X(float x) { return ox + x * k; }
        private float Y(float y) { return oy + y * k; }
        private void poly(float... xy) { path.moveTo(X(xy[0]), Y(xy[1])); for (int i = 2; i < xy.length; i += 2) path.lineTo(X(xy[i]), Y(xy[i + 1])); path.close(); }
        private void line(float x1, float y1, float x2, float y2) { path.moveTo(X(x1), Y(y1)); path.lineTo(X(x2), Y(y2)); }
        private void arc(float cx, float cy, float rr, float from, float sweep) {
            path.arcTo(new android.graphics.RectF(X(cx - rr), Y(cy - rr), X(cx + rr), Y(cy + rr)), from, sweep, true);
        }
        private void lamp(float... rays) {   // a headlamp facing left, with rays
            path.moveTo(X(18), Y(8));
            path.cubicTo(X(28), Y(8), X(28), Y(24), X(18), Y(24));
            path.close();
            for (int i = 0; i < rays.length; i += 4) line(rays[i], rays[i + 1], rays[i + 2], rays[i + 3]);
        }

        private void symbol(android.graphics.Canvas cv, float cx, float cy, float half, boolean lit) {
            k = half * 1.5f / 32f;
            ox = cx - 16 * k;
            oy = cy - 16 * k;
            int c = lit ? color : 0xFF55524D;
            if (lit) {   // a soft glow behind it, like a lit dashboard lamp
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setShader(new android.graphics.RadialGradient(cx, cy, half, 0x55000000 | (color & 0xFFFFFF), 0, android.graphics.Shader.TileMode.CLAMP));
                cv.drawCircle(cx, cy, half, p);
                p.setShader(null);
            }
            path.reset();
            boolean fill = false;
            switch (sym) {
                case LEFT: poly(14, 6, 4, 16, 14, 26, 14, 20, 28, 20, 28, 12, 14, 12); fill = true; break;
                case RIGHT: poly(18, 6, 28, 16, 18, 26, 18, 20, 4, 20, 4, 12, 18, 12); fill = true; break;
                case HAZARD: poly(16, 4, 29, 27, 3, 27); poly(16, 11, 23, 23, 9, 23); break;
                case LOW: lamp(3, 10, 13, 13, 3, 16, 13, 19, 3, 22, 13, 25); break;
                case HIGH: lamp(3, 10, 13, 10, 3, 16, 13, 16, 3, 22, 13, 22); break;
                case BRAKE: path.addCircle(X(16), Y(16), 9 * k, android.graphics.Path.Direction.CW); line(16, 11, 16, 17.5f); line(16, 20.5f, 16, 21);
                    arc(16, 16, 13, 130, 100); arc(16, 16, 13, -50, 100); break;
                case HORN: poly(4, 13, 4, 19, 9, 19, 20, 26, 20, 6, 9, 13); arc(21, 16, 6, -40, 80); break;
                case START: line(16, 4, 16, 15); arc(16, 17, 10, -50, 280); break;
                case KEY: path.addCircle(X(10), Y(16), 5 * k, android.graphics.Path.Direction.CW); line(15, 16, 28, 16); line(24, 16, 24, 21); line(28, 16, 28, 20); break;
                case GATE: poly(4, 9, 28, 9, 28, 25, 4, 25); line(10, 9, 10, 25); line(16, 9, 16, 25); line(22, 9, 22, 25); break;
                case DOOR: poly(8, 4, 24, 4, 24, 28, 8, 28); path.addCircle(X(20), Y(17), 1.2f * k, android.graphics.Path.Direction.CW); break;
                case DROP: path.moveTo(X(16), Y(4)); path.cubicTo(X(10), Y(13), X(7), Y(17), X(7), Y(20));
                    path.cubicTo(X(7), Y(26), X(12), Y(28), X(16), Y(28)); path.cubicTo(X(20), Y(28), X(25), Y(26), X(25), Y(20));
                    path.cubicTo(X(25), Y(17), X(22), Y(13), X(16), Y(4)); path.close(); break;
                case SENSE: path.addCircle(X(9), Y(16), 3 * k, android.graphics.Path.Direction.CW); arc(9, 16, 8, -45, 90); arc(9, 16, 13, -45, 90); arc(9, 16, 18, -40, 80); break;
                case BELL: path.moveTo(X(8), Y(23)); path.lineTo(X(8), Y(15)); path.cubicTo(X(8), Y(6), X(24), Y(6), X(24), Y(15));
                    path.lineTo(X(24), Y(23)); path.close(); line(5, 23, 27, 23); line(14, 27, 18, 27); break;
                case FAN: path.addCircle(X(16), Y(16), 2.5f * k, android.graphics.Path.Direction.CW);
                    for (int a = 0; a < 3; a++) { float t = (float) Math.toRadians(a * 120); float ex = 16 + 11 * (float) Math.cos(t), ey = 16 + 11 * (float) Math.sin(t);
                        float sx = 16 + 11 * (float) Math.cos(t + 0.9), sy = 16 + 11 * (float) Math.sin(t + 0.9);
                        path.moveTo(X(16), Y(16)); path.quadTo(X(ex), Y(ey), X(sx), Y(sy)); path.close(); } break;
                default: poly(6, 18, 26, 18, 26, 26, 6, 26); line(14, 18, 22, 6); path.addCircle(X(22), Y(6), 2 * k, android.graphics.Path.Direction.CW); break;
            }
            p.setColor(c);
            p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            p.setStrokeWidth(2.4f * k);
            p.setStyle(fill && lit ? android.graphics.Paint.Style.FILL_AND_STROKE : android.graphics.Paint.Style.STROKE);
            cv.drawPath(path, p);
        }
    }

    private Lamp lamp(LinearLayout c) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 6 * a.dp, 0, 10 * a.dp);
        Dot d = new Dot(a);
        row.addView(d, new LinearLayout.LayoutParams(84 * a.dp, 84 * a.dp));
        TextView t = a.text(row, "…", 22, true);
        t.setPadding(12 * a.dp, 0, 0, 0);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        c.addView(row);
        return new Lamp(d, t);
    }

    private static void setLamp(Lamp l, boolean on, String s) {
        if (!s.contentEquals(l.text.getText())) l.text.setText(s);
        l.text.setTextColor(on ? 0xFFECE8E1 : 0xFFC9C5BE);
        if (l.dot.on != on) { l.dot.on = on; l.dot.invalidate(); }
    }

    /** The on-screen light takes the same colour and flash rate as the board's. */
    private static void setLook(Lamp l, int col, int rate) {
        l.dot.color = Job.RGB[Math.max(0, Math.min(Job.RGB.length - 1, col))];
        l.dot.rate = rate;
        l.dot.invalidate();
    }

    /** A pick-list button that shows whether it's chosen, without redrawing the page. */
    private void toggle(String name, Is on, Runnable flip) {
        final Button b = a.button(a.page, name, null);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setPadding(16 * a.dp, 0, 16 * a.dp, 0);
        final Runnable paint = () -> {
            boolean x = on.is();
            b.setText(x ? "✓   " + name : name);
            b.setSelected(x);
            b.setBackground(Cine.box(x ? 0xFF2A2014 : 0, x ? Cine.AMBER : 0x99D9A35B, 4 * a.dp, Math.max(1, a.dp)));
        };
        b.setOnClickListener(v -> { flip.run(); paint.run(); });
        paint.run();
    }

    /** A picked item: tapping takes just that one out, with no redraw, so the page stays where it is. */
    private void removable(String name, Runnable remove) {
        final Button b = a.button(a.page, "✓   " + name + "   (tap to remove)", null);
        b.setOnClickListener(v -> {
            remove.run();
            ViewGroup p = (ViewGroup) b.getParent();
            if (p != null) p.removeView(b);
        });
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setPadding(16 * a.dp, 0, 16 * a.dp, 0);
        b.setBackground(Cine.box(0xFF2A2014, Cine.AMBER, 4 * a.dp, Math.max(1, a.dp)));
    }

    private void addOwn(String label, String hint, Got<String> add) {
        LinearLayout c = a.card();
        a.text(c, label, 15, true);
        final EditText e = a.edit(c, "", hint);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        a.button(c, "+ Add", v -> add.got(e.getText().toString().trim()));
    }

    private LinearLayout advanced(boolean open) {
        final LinearLayout c = a.card();
        final LinearLayout in = new LinearLayout(a);
        in.setOrientation(LinearLayout.VERTICAL);
        final TextView t = a.text(c, "", 15, true);
        final boolean[] on = {open};
        final Runnable paint = () -> { t.setText(on[0] ? "Advanced  ▾" : "Advanced  ▸"); in.setVisibility(on[0] ? View.VISIBLE : View.GONE); };
        t.setMinHeight(40 * a.dp);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setOnClickListener(v -> { on[0] = !on[0]; paint.run(); });
        c.addView(in, new LinearLayout.LayoutParams(-1, -2));
        paint.run();
        return in;
    }

    private void onPick(Spinner s, Got<Integer> g) {
        final int[] last = {s.getSelectedItemPosition()};
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> av, View v, int pos, long id) {
                if (pos == last[0]) return;
                last[0] = pos;
                g.got(pos);
            }
            @Override public void onNothingSelected(AdapterView<?> av) {}
        });
    }

    private void pinChoice(LinearLayout p, int now, List<Integer> pins, PinPick pick) {
        a.text(p, "Pin", 13, true);
        List<String> names = new ArrayList<>();
        for (int x : pins) names.add(bd.label(x));
        onPick(a.spinner(p, names, Math.max(0, pins.indexOf(now))), k -> {
            String clash = pick.pick(pins.get(k));
            show();
            if (clash != null) a.toastPage(bd.label(pins.get(k)) + " is already used by " + clash + ".");
        });
    }

    /** − [number] +, half a second a tap, faster while held, or typed. */
    private void seconds(LinearLayout p, String label, double now, double min, double max, Got<Double> got) {
        a.text(p, label, 13, true);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        p.addView(row, new LinearLayout.LayoutParams(-1, -2));
        final EditText e = new EditText(a);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setSingleLine(true);
        e.setGravity(Gravity.CENTER);
        e.setTextColor(Cine.TEXT);
        e.setTypeface(Cine.LIGHT);
        e.setBackgroundTintList(ColorStateList.valueOf(Cine.LINE));
        e.setText(num(now));
        final double[] val = {now};
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int i, int c, int n) {}
            @Override public void onTextChanged(CharSequence s, int i, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                try {
                    double v = Double.parseDouble(s.toString().trim());
                    val[0] = Math.max(min, Math.min(max, Math.round(v * 2) / 2.0));
                    got.got(val[0]);
                } catch (NumberFormatException ignored) {}
            }
        });
        e.setOnFocusChangeListener((v, f) -> { if (!f) e.setText(num(val[0])); });
        row.addView(stepper("−", -1, val, min, max, e));
        row.addView(e, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(stepper("+", 1, val, min, max, e));
    }

    private static String num(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }

    private Button stepper(String s, int dir, double[] val, double min, double max, EditText e) {
        final Button b = new Button(a);
        b.setText(s);
        Cine.styleButton(b, a.dp);
        b.setLayoutParams(new LinearLayout.LayoutParams(56 * a.dp, 48 * a.dp));
        b.setContentDescription(dir < 0 ? "Less" : "More");
        final Got<Double> move = by -> e.setText(num(Math.max(min, Math.min(max, val[0] + dir * by))));
        final int[] n = {0};
        final Runnable rep = new Runnable() {
            @Override public void run() {
                if (!b.isAttachedToWindow() || !b.isPressed()) return;
                n[0]++;
                move.got(n[0] > 30 ? 10.0 : n[0] > 12 ? 5.0 : 0.5);
                ui.postDelayed(this, 110);
            }
        };
        b.setOnClickListener(v -> move.got(0.5));
        b.setOnLongClickListener(v -> { n[0] = 0; ui.post(rep); return true; });
        return b;
    }
}
