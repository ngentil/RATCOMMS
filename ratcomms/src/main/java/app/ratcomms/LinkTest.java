package app.ratcomms;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Checking the link with nothing wired: the phone is on the TX, taps its inputs on screen, and every RX's
 * answer (ack) comes back with how long it took, how strong the signal was and which link carried it.
 * Also a walk test (beeps while it's heard), a range test (how far it reaches) and a heat map (where it's
 * strong or weak), outdoors on GPS or indoors on a photo of a floor plan.
 */
class LinkTest extends LivePage {
    static final int REQ_PLAN = 31;
    /** A colour per RX, used everywhere it shows up. */
    static final int[] PALETTE = {0xFF3B82F6, 0xFFF97316, 0xFFA855F7, 0xFF14B8A6, 0xFFEC4899, 0xFFEAB308, 0xFF84CC16, 0xFFEF4444};
    static final String[] PALETTE_NAMES = {"Blue", "Orange", "Purple", "Teal", "Pink", "Yellow", "Green", "Red"};
    private static final String[] MODES = {"Link test", "Walk", "Range", "Heat map"};
    private static final String[] BEEPS = {"Beep when every RX answered", "A different beep for each RX", "One RX at a time"};

    private static final class Rx {
        String node, name;
        int color;
        boolean on = true;
        int sent, got, lost, resent, rssi, back;
        long sumMs;
        int minMs = Integer.MAX_VALUE, maxMs;
        String via = "";
        final ArrayDeque<String> last = new ArrayDeque<>();   // newest first
        double furthest;       // range test, metres
        int lastRssi;          // range test: signal at the last answer
        Button blink;          // its Blink button on screen
        long blinkEnd;         // flashing until then (0 = not)
        TextView state;        // "Connected", "Offline for 0:14"...
        final ArrayDeque<Long> cm = new ArrayDeque<>();   // walk test: the last few distances, newest first
        long cmAt, walkFar = -1;   // walk test: when the last one came, and the furthest it still answered from (cm)
        boolean heard;             // answered the last ping
        String measured = "";      // Get range: what it said
        String fw = "";            // its firmware, as this phone last saw it ("" = not known)
    }

    private static final class Send { int ch; boolean on, dry, ping, burst; long notBefore; }

    private static final class Press {
        int seq, ch;
        boolean ping, done;
        long at;
        double lat, lon;       // where it was sent from (range, heat map); NaN = unknown
        float px = -1, py = -1;
    }

    /** One spot on the heat map: per RX, its signal there (null = lost). */
    private static final class Spot {
        double lat = Double.NaN, lon = Double.NaN;
        float px = -1, py = -1;
        final Map<String, Integer> rssi = new LinkedHashMap<>();
    }

    /** On an RX the same screens run the other way: the RX sends test messages and its TXs answer. */
    private static volatile boolean swap;
    /** The words for this end: on an RX, TX and RX change places. */
    static String t(String s) {
        if (!swap) return s;
        return s.replace("TX", "\u0001").replace("RX", "TX").replace("\u0001", "RX")
                .replace("receivers", "TXs").replace("receiver", "TX");
    }

    static boolean swapped() { return swap; }

    private final boolean onRx;
    private final String me, gid;
    private final List<Rx> rxs = new ArrayList<>();
    private final List<String[]> inputs = new ArrayList<>();   // {ch, name}
    private final ArrayDeque<Send> queue = new ArrayDeque<>();
    private final Map<Integer, Press> presses = new LinkedHashMap<>();
    private final List<Spot> spots = new ArrayList<>();
    private final List<String> log = new ArrayList<>();
    private int mode, beepMode, oneRx, layer;
    private boolean real, buzz = true, indoors;
    private int presses0;   // presses sent since the counters were last cleared
    private Location fix, origin;
    private LocationManager lm;
    private float hereX = -1, hereY = -1;   // indoors: where you last tapped
    private Bitmap plan;
    private ToneGenerator tone;
    private HeatView heat;
    private GroupLive live;
    private long startedAt = System.currentTimeMillis();

    LinkTest(MainActivity a) {
        super(a);
        me = a.info.optString("node");
        JSONObject cf = a.info.optJSONObject("config");
        JSONArray cin = cf == null ? null : cf.optJSONArray("inputs");
        onRx = (cin == null || cin.length() == 0) && cf != null && cf.optJSONArray("outputs") != null && cf.optJSONArray("outputs").length() > 0;
        swap = onRx;
        JSONObject g = a.store.groupOf(me);
        gid = g == null ? "" : g.optString("id");
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String n = b.optString("node");
            if (n.equals(me)) continue;
            if (isRx(b) == onRx) continue;   // the TX lists its RXs; an RX lists the TXs it's paired with
            Rx r = new Rx();
            r.node = n;
            r.name = b.optString("name").isEmpty() ? t("RX ") + n : b.optString("name");
            r.color = b.has("color") ? b.optInt("color") : rxs.size() % PALETTE.length;
            r.fw = b.optString("fw");
            rxs.add(r);
        }
        JSONObject cfg = a.info.optJSONObject("config");
        JSONArray ins = cfg == null ? null : cfg.optJSONArray("inputs");
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            String nm = x.optString("name");
            inputs.add(new String[]{String.valueOf(x.optInt("ch")), nm.isEmpty() ? "Input " + x.optInt("ch") : nm});
        }
        if (onRx) inputs.clear();   // an RX has no inputs: one test message, which its TXs answer
        if (inputs.isEmpty()) inputs.add(new String[]{"1", onRx ? "Send a test message" : "Input 1"});
        loadHeat();
    }

    /** A board in a group that has outputs. */
    static boolean isRx(JSONObject b) {
        JSONObject st = b.optJSONObject("setup");
        String role = b.optString("role");
        return st != null ? st.optString("side").equals("rx") : role.contains("RX") || role.equals("Vehicle") || role.equals("TRX") || role.equals("Receiver");
    }

    /** The colour an RX shows in the app (its own, or one by its place in the group). */
    static int colourOf(JSONObject g, String node) {
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        int k = 0;
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (b.optString("node").equals(node)) return PALETTE[(b.has("color") ? b.optInt("color") : k) % PALETTE.length];
            JSONObject st = b.optJSONObject("setup");
            if (st != null && st.optString("side").equals("rx")) k++;
        }
        return PALETTE[0];
    }

    static String shortId(String node) { return node.length() > 6 ? node.substring(node.length() - 6).toUpperCase(Locale.ROOT) : node.toUpperCase(Locale.ROOT); }

    private Rx rx(String node) { for (Rx r : rxs) if (r.node.equals(node)) return r; return null; }

    private List<Rx> chosen() {
        List<Rx> l = new ArrayList<>();
        for (Rx r : rxs) if (r.on) l.add(r);
        if (mode == 1 && beepMode == 2 && !l.isEmpty()) { l.clear(); l.add(rxs.get(Math.min(oneRx, rxs.size() - 1))); }
        return l;
    }

    // ================= the screen =================

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title(MODES[mode]);
        LinearLayout tabs = new LinearLayout(a);
        tabs.setPadding(3 * a.dp, 3 * a.dp, 3 * a.dp, 3 * a.dp);
        tabs.setBackground(Cine.box(Cine.CARD, Cine.LINE, 9 * a.dp, Math.max(1, a.dp / 2 + 1)));
        for (int i = 0; i < MODES.length; i++) {
            final int k = i;
            TextView b = new TextView(a);
            b.setText(MODES[i]);
            b.setTextSize(14);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setTypeface(Cine.MEDIUM);
            b.setTextColor(k == mode ? 0xFF17120A : 0xFFC9C5BE);
            if (k == mode) b.setBackground(Cine.box(Cine.AMBER, 0, 7 * a.dp, 0));
            b.setSelected(k == mode);
            b.setOnClickListener(v -> { if (k != mode && going()) stopFirst(() -> { mode = k; show(); }); else { mode = k; show(); } });
            // Width by label length, so the longest one isn't squeezed on a small phone.
            tabs.addView(b, new LinearLayout.LayoutParams(0, 44 * a.dp, MODES[i].length() + 4));
        }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.bottomMargin = 14 * a.dp;
        a.page.addView(tabs, tl);
        if (rxs.isEmpty()) {
            a.text(a.card(), t("No RX boards in this group yet. Set one up for this TX first."), 15, true);
            a.back(a::boardPage);
            return;
        }
        String mine = a.info.optString("fw");
        if (onRx && !Fw.atLeast(mine, Fw.RX_LINKTEST)) {
            // Don't send a command it doesn't have: say which board is too old instead of showing no answers.
            LinearLayout c = a.card();
            a.text(c, "This RX's firmware is too old to run a link test", 15, true);
            a.text(c, "It has " + mine.replace("ratcomms ", "") + ". A link test from an RX needs " + Fw.RX_LINKTEST
                    + " or newer, on this RX and on its TX. Update it from its Board page, or run the test from the TX.", 14, false);
            a.back(a::boardPage);
            return;
        }
        live = new GroupLive(a);
        if (a.node != null) a.node.quietLink(true);   // over Bluetooth: normal connection speed, so the phone leaves the radio to the test
        rxCard();
        if (mode == 0) testScreen();
        else if (mode == 1) walkScreen();
        else if (mode == 2) rangeScreen();
        else heatScreen();
        a.back(this::leave);
        tone();
        worker();
    }

    /** A test that would be cut off by leaving. */
    private boolean going() {
        if (mode == 1) return System.currentTimeMillis() - walkFrom > 5000;
        if (mode == 2) return origin != null;
        synchronized (lock) { for (Send s : queue) if (s.burst) return true; }
        return false;
    }
    private void stopFirst(Runnable then) {
        a.confirm("Stop the test?", mode == 0 ? "The results so far are kept until you leave this page." : "The distances on this page aren't kept.", () -> {
            synchronized (lock) { queue.clear(); origin = null; }
            then.run();
        });
    }
    private void leave() {
        if (going()) stopFirst(a::boardPage);
        else a.boardPage();
    }

    /** Which RXs take part, each in its own colour, whether it's there, and a Blink button to find it. */
    private void rxCard() {
        LinearLayout c = a.card();
        a.text(c, "Receivers", 15, true);
        for (Rx r : rxs) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            CheckBox cb = a.check(row, "", r.on);
            cb.setContentDescription("Test " + r.name);
            cb.setMinWidth(0);
            cb.setLayoutParams(new LinearLayout.LayoutParams(-2, 48 * a.dp));
            cb.setOnCheckedChangeListener((b, x) -> r.on = x);
            final TextView dot = a.text(row, "●", 24, true);
            dot.setTextColor(PALETTE[r.color % PALETTE.length]);
            dot.setGravity(Gravity.CENTER);
            dot.setPadding(0, 0, 0, 0);
            dot.setIncludeFontPadding(false);
            dot.setLayoutParams(new LinearLayout.LayoutParams(48 * a.dp, 48 * a.dp));   // easy to hit
            dot.setContentDescription("Change the colour of " + r.name);
            dot.setOnClickListener(v -> {   // tap the dot: next colour
                r.color = (r.color + 1) % PALETTE.length;
                dot.setTextColor(PALETTE[r.color]);
                saveColour(r);
            });
            LinearLayout t = new LinearLayout(a);
            t.setOrientation(LinearLayout.VERTICAL);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            a.text(t, r.name, 16, true).setPadding(0, 0, 0, 0);
            r.state = a.text(t, shortId(r.node), 13, false);
            r.state.setTextColor(Cine.DIM);
            r.state.setPadding(0, 0, 0, 0);
            r.blink = a.button(row, "Blink", v -> blink(r));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, 46 * a.dp);
            lp.leftMargin = 8 * a.dp;
            r.blink.setLayoutParams(lp);
            r.blink.setMinWidth(92 * a.dp);
            r.blink.setPadding(14 * a.dp, 0, 14 * a.dp, 0);
            c.addView(row);
        }
        TextView h = a.text(c, t("Tap the dot to pick a colour for this receiver in the app. Tap Blink to flash the light on the board so you can find it."), 12, false);
        h.setTextColor(Cine.DIM);
    }

    /** Keeps each receiver's line and Blink button right. */
    private void drawRx() {
        long now = System.currentTimeMillis();
        for (Rx r : rxs) {
            GroupLive.Board b = live == null ? null : live.get(r.node);
            String tooOld = onRx ? tooOld(r, b) : null;
            if (tooOld != null && r.state != null) {
                r.state.setText(tooOld);
                r.state.setTextColor(0xFFF0B35A);
            } else if (b != null && r.state != null) {
                r.state.setText(live.brief(b, now));
                r.state.setTextColor(b.gone ? 0xFFF0B35A : Cine.DIM);
            }
            if (r.blinkEnd > 0 && now > r.blinkEnd) { r.blinkEnd = 0; r.blink.setText("Blink"); }
        }
    }

    /**
     * On an RX: a TX that can't answer a link test from an RX (firmware older than 0.25.0) is named, instead of just
     * showing "lost". Known from the version this phone last saw on it, or, when that isn't known, from a TX that's
     * heard in the group but hasn't answered a single test message.
     */
    private String tooOld(Rx r, GroupLive.Board b) {
        if (!r.fw.isEmpty() && !Fw.atLeast(r.fw, Fw.RX_LINKTEST))
            return "Firmware " + r.fw.replace("ratcomms ", "") + " is too old to answer a test from an RX. Update it to " + Fw.RX_LINKTEST + " or newer";
        if (r.fw.isEmpty() && r.sent >= 3 && r.got == 0 && b != null && b.heard && !b.gone)
            return "Heard, but hasn't answered: its firmware may be older than " + Fw.RX_LINKTEST + ". Update it";
        return null;
    }

    private void saveColour(Rx r) {
        try {
            JSONObject g = a.store.group(gid);
            JSONObject b = g == null ? null : Store.boardIn(g, r.node);
            if (b == null) return;
            b.put("color", r.color);
            a.store.putBoard(gid, b);
        } catch (Exception ignored) {}
    }

    /** Flashes a receiver's light for 30 s and says whether it answered. Tapping again stops it. */
    private void blink(Rx r) {
        final boolean stop = r.blinkEnd > 0;
        r.blinkEnd = 0;
        r.blink.setEnabled(false);
        r.blink.setText(stop ? "Stopping" : "Asking");
        a.bg.execute(() -> {
            String say = "No answer";
            boolean got = false;
            try {
                JSONObject ask = new JSONObject().put("cmd", "blink").put("node", r.node).put("ms", stop ? 1 : 30000);
                if (!onRx) ask.put("rgb", String.format(Locale.ROOT, "%06X", PALETTE[r.color % PALETTE.length] & 0xFFFFFF));   // an RX strobes in its own colour
                JSONObject q = a.node.send(ask, 2000);
                long end = System.currentTimeMillis() + 7000;
                while (q != null && q.optBoolean("ok") && System.currentTimeMillis() < end) {
                    JSONObject s = a.node.send(new JSONObject().put("cmd", "blinkstat"), 2000);
                    if (s == null) break;
                    if (!s.optBoolean("ok")) { got = true; break; }   // older firmware can't say: take it as sent
                    if (s.optBoolean("got") && r.node.equals(s.optString("node"))) { got = true; break; }
                    if (!s.optBoolean("waiting")) break;
                    sleep(80);
                }
            } catch (Exception ignored) {}
            final boolean ok = got;
            final String fs = say;
            ui.post(() -> {
                r.blink.setEnabled(true);
                if (ok && !stop) { r.blinkEnd = System.currentTimeMillis() + 30000; r.blink.setText("Stop"); return; }
                r.blink.setText(ok ? "Blink" : fs);
                if (!ok) ui.postDelayed(() -> { if (r.blinkEnd == 0 && r.blink.isEnabled()) r.blink.setText("Blink"); }, 3000);
            });
        });
    }

    // ---------- link test ----------

    /** "Left indicator button" reads better as "Left indicator" on a button. */
    static String shortName(String n) { return n.length() > 12 || n.contains(" ") ? n.replaceAll("(?i) (button|switch)$", "") : n; }

    private void testScreen() {
        LinearLayout c = a.card();
        a.text(c, onRx ? "Test message" : "Inputs", 15, true);
        TextView h = a.text(c, onRx ? "Tap it: this RX sends a test message and each TX answers. Nothing switches." : "Tap one: the TX sends it exactly like the real switch.", 13, false);
        h.setTextColor(Cine.DIM);
        int gap = 5 * a.dp;
        LinearLayout grid = null;
        for (int i = 0; i < inputs.size(); i++) {
            if (i % 2 == 0) {
                grid = new LinearLayout(a);
                LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, -2);
                gl.topMargin = 2 * gap;
                c.addView(grid, gl);
            }
            final String[] in = inputs.get(i);
            Button b = a.button(grid, shortName(in[1]), v -> press(Integer.parseInt(in[0])));
            half(b, i % 2 == 0);
            if (i == inputs.size() - 1 && i % 2 == 0) half(new android.widget.Space(a), grid);
        }
        if (!onRx) realSwitch(c);
        signalAndRest();
    }

    /** "Switch outputs for real": on the TX only. A test from an RX never switches anything. */
    private void realSwitch(LinearLayout c) {
        View line = new View(a);
        line.setBackgroundColor(Cine.LINE);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, Math.max(1, a.dp / 2));
        ll.topMargin = 16 * a.dp;
        ll.bottomMargin = 8 * a.dp;
        c.addView(line, ll);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        a.text(t, "Switch outputs for real", 15, true).setPadding(0, 0, 0, 0);
        final TextView n = a.text(t, "", 13, false);
        n.setTextColor(Cine.DIM);
        n.setPadding(0, 0, 0, 0);
        final String off = t("Off: the RX just answers and blinks."), on = "On: the outputs will switch.";
        n.setText(real ? on : off);
        Switch sw = new Switch(a);
        sw.setChecked(real);
        sw.setContentDescription("Switch outputs for real");
        sw.setMinHeight(48 * a.dp);
        sw.setThumbTintList(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{Cine.AMBER, Cine.TEXT}));
        sw.setTrackTintList(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0xAAD9A35B, 0xFF8E8A84}));
        sw.setOnCheckedChangeListener((b, x) -> { real = x; n.setText(x ? on : off); });
        row.addView(sw);
        c.addView(row);
    }

    private void signalAndRest() {
        int gap = 5 * a.dp;
        LinearLayout q = a.card();
        a.text(q, "Signal test", 15, true);
        TextView qh = a.text(q, "Sends a run of test messages. Nothing switches.", 13, false);
        qh.setTextColor(Cine.DIM);
        LinearLayout two = new LinearLayout(a);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = 2 * gap;
        q.addView(two, tl);
        half(a.button(two, "Send 20", v -> burst(20)), true);
        half(a.mainButton(two, "Send 100", v -> burst(100)), false);
        sending = a.text(q, "", 13, false);
        sending.setTextColor(Cine.DIM);
        sending.setVisibility(View.GONE);

        LinearLayout lt = a.list();
        a.row(lt, "Long test", "5 minutes to 24 hours, logged on the board", v -> {
            List<String> on1 = new ArrayList<>();
            for (Rx r : rxs) if (r.on) on1.add(r.node);
            new LongTest(a, on1).show();
        });

        cards.clear();
        for (Rx r : rxs) cards.add(new Result(r));
        LinearLayout save = new LinearLayout(a);
        half(a.button(save, "Save to phone", v -> { saved = true; a.saveToPhone("Link test " + MainActivity.stamp() + ".txt", report().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }), true);
        half(a.button(save, "Share", v -> { saved = true; a.shareFiles(java.util.Collections.singletonMap("Link test.txt", report().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                Product.NAME + " link test", report()); }), false);
        a.page.addView(save);
        LinearLayout end = new LinearLayout(a);   // same size and look as the ones above
        end.setOrientation(LinearLayout.VERTICAL);
        final Button clear = a.button(end, "Clear results", v -> {
            if (saved) clearCounts();
            else a.confirm("Clear without saving?", "These results haven't been saved or shared.", this::clearCounts);
        });
        ((LinearLayout.LayoutParams) clear.getLayoutParams()).topMargin = 10 * a.dp;
        a.page.addView(end);
        every(250, () -> {
            drawRx();
            for (Result r : cards) r.draw();
            boolean any = false;
            for (Rx r : rxs) any |= r.sent > 0;
            if (clear.isEnabled() != any) MainActivity.enable(clear, any);
            int left = 0;
            synchronized (lock) { for (Send s : queue) if (s.dry && s.burst) left++; }
            sending.setVisibility(left > 0 ? View.VISIBLE : View.GONE);
            if (left > 0) sending.setText("Sending: " + left + " to go");
        });
    }

    private TextView sending;
    private volatile boolean saved;   // these results have been saved or shared
    private final List<Result> cards = new ArrayList<>();

    /** Two to a row, the same height, with a gap between. Long names wrap inside the button instead of being cut off. */
    private void half(View b, boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        lp.setMargins(left ? 0 : 5 * a.dp, 0, left ? 5 * a.dp : 0, 0);
        b.setLayoutParams(lp);
        b.setMinimumHeight(52 * a.dp);
        b.setPadding(8 * a.dp, 8 * a.dp, 8 * a.dp, 8 * a.dp);
        if (b instanceof Button) ((Button) b).setLetterSpacing(0.02f);
    }

    private void half(View b, LinearLayout parent) { parent.addView(b); half(b, false); }

    private void burst(int n) {
        synchronized (lock) {
            long t = System.currentTimeMillis();
            for (Send s : queue) if (s.burst) t = Math.max(t, s.notBefore + 250);   // tapped again: after the ones still going
            for (int i = 0; i < n; i++) {
                Send s = new Send();
                s.ch = Integer.parseInt(inputs.get(0)[0]);
                s.on = true;
                s.dry = true;
                s.burst = true;
                s.notBefore = t + i * 250L;
                queue.add(s);
            }
        }
    }

    /** One receiver's results. */
    private final class Result {
        final Rx r;
        final LinearLayout card, body;
        final TextView dot, via, big, note, fast, avg, slow, there, here, last;

        Result(Rx r) {
            this.r = r;
            card = a.card();
            LinearLayout top = new LinearLayout(a);
            top.setGravity(Gravity.CENTER_VERTICAL);
            dot = a.text(top, "●", 14, true);
            dot.setPadding(0, 0, 9 * a.dp, 0);
            TextView n = a.text(top, r.name, 15, true);
            n.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            via = a.text(top, "", 13, false);
            via.setTextColor(Cine.DIM);
            card.addView(top);
            big = a.text(card, "", 34, false);
            big.setTextColor(Cine.TEXT);
            big.setFontFeatureSettings("tnum");
            note = a.text(card, "", 14, false);
            body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            card.addView(body);
            rule();
            LinearLayout st = new LinearLayout(a);
            fast = stat(st, "Fastest");
            avg = stat(st, "Average");
            slow = stat(st, "Slowest");
            body.addView(st);
            rule();
            there = a.pair(body, t("RX hears the TX"), "");
            here = a.pair(body, t("TX hears the RX"), "");
            rule();
            a.text(body, "Last few", 13, false).setTextColor(Cine.DIM);
            last = a.text(body, "", 14, false);
            last.setFontFeatureSettings("tnum");
            draw();
        }

        private void rule() {
            View l = new View(a);
            l.setBackgroundColor(Cine.LINE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, a.dp / 2));
            lp.setMargins(0, 10 * a.dp, 0, 10 * a.dp);
            body.addView(l, lp);
        }

        private TextView stat(LinearLayout p, String name) {
            LinearLayout c = new LinearLayout(a);
            c.setOrientation(LinearLayout.VERTICAL);
            p.addView(c, new LinearLayout.LayoutParams(0, -2, 1));
            TextView v = a.text(c, "", 20, false);
            v.setTextColor(Cine.TEXT);
            v.setFontFeatureSettings("tnum");
            v.setPadding(0, 0, 0, 0);
            TextView l = a.text(c, name, 13, false);
            l.setTextColor(Cine.DIM);
            l.setPadding(0, 0, 0, 0);
            return v;
        }

        void draw() {
            synchronized (lock) {
                card.setVisibility(r.on ? View.VISIBLE : View.GONE);
                dot.setTextColor(PALETTE[r.color % PALETTE.length]);
                via.setText(shortId(r.node) + (r.via.isEmpty() ? "" : " · " + viaWords(r.via)));
                boolean any = r.sent > 0;
                big.setText(any ? r.got + " / " + r.sent + " answered" : "Nothing sent yet");
                if (any) {
                    android.text.SpannableString s = new android.text.SpannableString(big.getText());
                    s.setSpan(new android.text.style.RelativeSizeSpan(0.45f), s.length() - 9, s.length(), 0);
                    big.setText(s);
                }
                big.setTextSize(any ? 34 : 17);
                note.setVisibility(any ? View.VISIBLE : View.GONE);
                body.setVisibility(r.got > 0 ? View.VISIBLE : View.GONE);
                if (!any) return;
                String n = (r.lost > 0 ? r.lost + " lost" : "") + (r.lost > 0 && r.resent > 0 ? ", " : "") + (r.resent > 0 ? r.resent + " needed a resend" : "");
                note.setText(n.isEmpty() ? "Every one got through first time" : n);
                note.setTextColor(r.lost > 0 ? 0xFFFF9D7A : r.resent > 0 ? 0xFFF0C48A : 0xFF7FD08A);
                if (r.got == 0) return;
                fast.setText(r.minMs + " ms");
                avg.setText(r.sumMs / r.got + " ms");
                slow.setText(r.maxMs + " ms");
                there.setText(signal(r.rssi));
                here.setText(signal(r.back));
                StringBuilder b = new StringBuilder();
                for (String x : r.last) b.append(b.length() > 0 ? "\n" : "").append(x);
                last.setText(b);
            }
        }
    }

    /** "Good, -58 dBm" */
    private static String signal(int dbm) {
        if (dbm == 0) return "No reading";
        return (dbm >= -67 ? "Strong" : dbm >= -75 ? "Good" : dbm >= -82 ? "Fair" : "Weak") + ", " + dbm + " dBm";
    }

    private void press(int ch) {
        synchronized (lock) {
            Send s = new Send();
            s.ch = ch;
            s.on = true;
            s.dry = !real;
            queue.add(s);
            if (real) {   // a press: on, then off again
                Send off = new Send();
                off.ch = ch;
                off.on = false;
                off.dry = false;
                off.notBefore = System.currentTimeMillis() + 500;
                queue.add(off);
            }
        }
    }

    private void clearCounts() {
        synchronized (lock) {
            for (Rx r : rxs) {
                r.sent = r.got = r.lost = r.resent = r.rssi = r.back = r.maxMs = 0;
                r.sumMs = 0;
                r.minMs = Integer.MAX_VALUE;
                r.via = "";
                r.last.clear();
            }
            queue.clear();
            presses0 = 0;
            log.clear();
            startedAt = System.currentTimeMillis();
        }
    }

    private static String bars(int rssi) {
        if (rssi == 0) return "";
        int n = rssi >= -67 ? 4 : rssi >= -75 ? 3 : rssi >= -82 ? 2 : 1;
        return "▮▮▮▮".substring(0, n) + "▯▯▯▯".substring(n);
    }

    private static String via(String v) { return v.equals("lora") ? "LoRa" : v.equals("cable") ? "cable" : v.equals("bt") ? "Bluetooth link" : v.isEmpty() ? "" : "ESP-NOW"; }

    /** The TX's ESP-NOW mode, as its linkstat says (firmware 0.31.0): null = it doesn't say. */
    private volatile Boolean lrMode;

    private String viaWords(String v) {
        String w = via(v);
        if (!w.equals("ESP-NOW") || lrMode == null) return w;
        return w + (lrMode ? ", long range mode" : ", normal mode");
    }

    /** The whole test as text, to save or send. */
    private String report() {
        StringBuilder s = new StringBuilder();
        synchronized (lock) {
            JSONObject g = a.store.group(gid);
            s.append(Product.NAME + " link test\n").append(new SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(new Date()))
                    .append("\nGroup: ").append(g == null ? "" : g.optString("name"))
                    .append("\nTX: ").append(me).append("  (").append(a.info.optString("fw")).append(")\n")
                    .append(lrMode == null ? "" : "ESP-NOW mode: " + (lrMode ? "long range (250 kbit)" : "normal (1 Mbit)") + "\n").append('\n');
            for (Rx r : rxs) {
                s.append(r.name).append(" (").append(shortId(r.node)).append(")\n");
                if (!r.measured.isEmpty()) s.append("   Range: ").append(r.measured).append('\n');
                if (r.sent == 0) { s.append("   not tested\n"); continue; }
                s.append("   ").append(r.got).append(" of ").append(r.sent).append(" answered");
                if (r.lost > 0) s.append(", ").append(r.lost).append(" lost");
                if (r.resent > 0) s.append(", ").append(r.resent).append(" needed a resend");
                s.append('\n');
                if (r.got > 0) {
                    s.append("   ").append(r.minMs).append(" / ").append(r.sumMs / r.got).append(" / ").append(r.maxMs).append(" ms (fastest / average / slowest)\n");
                    s.append(t("   RX hears the TX: ")).append(signal(r.rssi)).append('\n');
                    s.append(t("   TX hears the RX: ")).append(signal(r.back)).append('\n');
                    if (!r.via.isEmpty()) s.append("   Over: ").append(viaWords(r.via)).append('\n');
                }
            }
            if (!log.isEmpty()) {
                s.append("\nLast ").append(log.size()).append(":\n");
                for (String x : log) s.append(x).append('\n');
            }
        }
        return s.toString().trim() + "\n";
    }

    // ---------- walk test ----------

    private TextView walkSays;
    private long walkFrom;
    private volatile String walkRangeErr = "";
    private volatile boolean measuring;   // Get range is running: no pings meanwhile

    private void walkScreen() {
        a.text(a.page, "Pings once a second. Walk around: it beeps while it's heard and goes quiet when it's lost.", 14, false).setPadding(0, 0, 0, 14 * a.dp);
        LinearLayout c = a.card();
        a.text(c, "Beep", 13, true);
        List<String> beeps = new ArrayList<>();
        for (String x : BEEPS) beeps.add(t(x));
        Spinner sp = a.spinner(c, beeps, beepMode);
        final LinearLayout one = new LinearLayout(a);
        one.setOrientation(LinearLayout.VERTICAL);
        c.addView(one);
        List<String> names = new ArrayList<>();
        for (Rx r : rxs) names.add(r.name);
        Spinner pick = a.spinner(one, names, Math.min(oneRx, names.size() - 1));
        one.setVisibility(beepMode == 2 ? View.VISIBLE : View.GONE);
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { beepMode = pos; one.setVisibility(pos == 2 ? View.VISIBLE : View.GONE); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        pick.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { oneRx = pos; }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        CheckBox bz = a.check(c, "Buzz as well", buzz);
        bz.setOnCheckedChangeListener((b, x) -> buzz = x);
        a.text(c, t("Different beeps: each RX has its own note, lowest first in the list."), 12, false).setAlpha(0.6f);
        LinearLayout w = a.card();
        walkSays = a.text(w, "", 17, true);
        final TextView far = a.text(w, "", 15, false);
        TextView n = a.text(w, "Range is approximate, and walls can make it read long.", 12, false);
        n.setTextColor(Cine.DIM);
        walkFrom = System.currentTimeMillis();
        walkRangeErr = "";
        synchronized (lock) { for (Rx r : rxs) { r.cm.clear(); r.walkFar = -1; r.cmAt = 0; } }
        every(300, () -> { drawRx(); walkSays.setText(lastPing()); far.setText(walkRange()); });
    }

    private volatile String lastPingText = "Starting…";

    private String lastPing() { return lastPingText; }

    /** "about 20 m". Timing the signal is good to a few metres, so it never pretends to be finer than that. */
    static String metres(long cm) {
        if (cm < 300) return "under 3 m";
        long m = Math.round(cm / 100.0);
        if (m >= 100) m = Math.round(m / 10.0) * 10;
        else if (m >= 20) m = Math.round(m / 5.0) * 5;
        return "about " + m + " m";
    }

    private static long middle(ArrayDeque<Long> d) {
        List<Long> l = new ArrayList<>(d);
        java.util.Collections.sort(l);
        return l.get((l.size() - 1) / 2);
    }

    private String walkRange() {
        if (!walkRangeErr.isEmpty()) return walkRangeErr;
        long now = System.currentTimeMillis();
        StringBuilder s = new StringBuilder();
        synchronized (lock) {
            for (Rx r : chosen()) {
                s.append(s.length() > 0 ? "\n" : "").append(r.name).append(": ");
                if (r.cm.isEmpty() || now - r.cmAt > 20000) s.append(now - walkFrom < 12000 ? "measuring range…" : "no range reading");
                else s.append(metres(middle(r.cm)));
                if (r.walkFar >= 0) s.append("\nFurthest it still answered: ").append(metres(r.walkFar));
            }
        }
        return s.toString();
    }

    /** Walk test: asks for a distance every 6 s and picks up the answers. Runs on the worker. */
    private long nextRange, nextRangeLook;
    private boolean rangePending;
    private void walkMeasure(long now) throws Exception {
        if (!walkRangeErr.isEmpty()) return;
        if (!rangePending && now >= nextRange) {
            nextRange = now + 6000;
            JSONArray n = new JSONArray();
            synchronized (lock) { for (Rx r : chosen()) n.put(r.node); }
            if (n.length() == 0) return;
            JSONObject r = a.node.poll(new JSONObject().put("cmd", "range").put("nodes", n).put("hold", true), 2000);
            if (r == null) return;
            if (!r.optBoolean("ok")) { walkRangeErr = rangeError(r); return; }
            if (r.has("guess")) return;   // long range only: no timing, and a guess is too rough to plot
            rangePending = true;
            nextRangeLook = now + 1000;
        } else if (rangePending && now >= nextRangeLook) {
            nextRangeLook = now + 500;
            JSONObject r = a.node.poll(new JSONObject().put("cmd", "rangestat"), 2000);
            if (r == null || r.optBoolean("busy")) return;
            rangePending = false;
            JSONArray l = r.optJSONArray("range");
            synchronized (lock) {
                for (int i = 0; l != null && i < l.length(); i++) {
                    JSONObject x = l.optJSONObject(i);
                    Rx q = rx(x.optString("node"));
                    if (q == null || !x.optString("state").equals("ok")) continue;
                    q.cm.addFirst(x.optLong("cm"));
                    while (q.cm.size() > 3) q.cm.removeLast();
                    q.cmAt = now;
                    if (q.heard) q.walkFar = Math.max(q.walkFar, middle(q.cm));
                }
            }
        }
    }

    private static String rangeError(JSONObject r) {
        String e = r.optString("error");
        return e.equals("unknown command") ? "Update the firmware on both boards to measure range." : e + ".";
    }

    /** A range guessed from signal strength: "roughly 40 to 250 m (a guess)". */
    static String guess(JSONObject x) {
        long lo = Math.max(1, Math.round(x.optLong("lo") / 100.0)), hi = Math.max(lo, Math.round(x.optLong("hi") / 100.0));
        return "roughly " + (hi >= 1000 ? round(lo) + " to " + round(hi) : lo + " to " + hi + " m") + " (a guess from signal strength)";
    }

    /** Metres, with km once it's 1000 or more, kept to two figures: a guess deserves no more. */
    private static String round(long m) {
        if (m < 1000) return m + " m";
        double k = m / 1000.0;
        return (k < 10 ? String.format(java.util.Locale.US, "%.1f", k) : String.valueOf(Math.round(k))) + " km";
    }

    /** Get range: board to board, wherever the phone is. */
    private void getRange(Button b, TextView out) {
        final List<Rx> who;
        synchronized (lock) { who = chosen(); }
        if (who.isEmpty()) { out.setText(t("Tick a receiver first.")); return; }
        MainActivity.enable(b, false);
        out.setText("Measuring…");
        measuring = true;
        a.bg.execute(() -> {
            String e = null;
            JSONArray l = null;
            try {
                JSONArray n = new JSONArray();
                for (Rx r : who) n.put(r.node);
                JSONObject r = null;
                long end = System.currentTimeMillis() + 10000 + 14000L * who.size();
                while (System.currentTimeMillis() < end) {   // another reading may still be finishing
                    r = a.node.send(new JSONObject().put("cmd", "range").put("nodes", n), 2000);
                    if (r == null || !r.optBoolean("ok") || r.optBoolean("started") || r.has("guess")) break;
                    sleep(400);
                }
                if (r == null) e = t("No answer from the TX.");
                else if (!r.optBoolean("ok")) e = rangeError(r);
                else if (r.has("guess")) l = r.optJSONArray("guess");   // long range only: a guess from signal strength
                while (e == null && l == null && System.currentTimeMillis() < end) {
                    sleep(400);
                    JSONObject s = a.node.poll(new JSONObject().put("cmd", "rangestat"), 2000);
                    if (s == null || s.optBoolean("busy")) continue;
                    l = s.optJSONArray("range");
                    break;
                }
                if (e == null && l == null) e = "Couldn't measure range. Try again.";
            } catch (Exception x) { e = "Couldn't reach the board: " + x.getMessage(); }
            measuring = false;
            final StringBuilder s = new StringBuilder(e == null ? "" : e);
            boolean guessed = false;
            for (int i = 0; l != null && i < l.length(); i++) {
                JSONObject x = l.optJSONObject(i);
                Rx r = rx(x.optString("node"));
                if (r == null) continue;
                GroupLive.Board g = live == null ? null : live.get(r.node);
                String st = x.optString("state");
                String said;
                if (st.equals("ok")) said = metres(x.optLong("cm")) + (g != null && g.rssi != 0 ? " · " + signal(g.rssi) : "");
                else if (x.has("hi")) { said = guess(x); guessed = true; }
                else if (x.optBoolean("unheard")) said = "not heard yet, so no guess. Press a switch on it and try again";
                else if (st.equals("silent")) said = "no answer. It may be off, out of range, or need its firmware updated";
                else said = "couldn't measure range";
                r.measured = said;
                s.append(s.length() > 0 ? "\n" : "").append(r.name).append(": ").append(said);
            }
            if (guessed) s.append("\nA guess is from signal strength only. Walls, hills and antennas make it very rough.");
            else if (l != null) s.append("\nApproximate. Walls can make it read long.");
            ui.post(() -> { MainActivity.enable(b, true); out.setText(s); });
        });
    }

    // ---------- range test ----------

    private TextView rangeSays;

    private void rangeScreen() {
        a.text(a.page, t("Stand at the RX and tap Start, then walk away. It records the signal along the way and the furthest ")
                + t("point each RX still answered."), 14, false).setPadding(0, 0, 0, 14 * a.dp);
        LinearLayout c = a.card();
        a.button(c, origin == null ? t("I'm at the RX: start") : "Start again from here", v -> a.withGps(() -> {
            startGps();
            synchronized (lock) {
                origin = fix;
                for (Rx r : rxs) { r.furthest = 0; r.lastRssi = 0; }
            }
            if (fix == null) a.toastPage("Waiting for GPS. Stay put until it says it's ready.");
        }));
        final Button[] get = new Button[1];
        final TextView[] got = new TextView[1];
        get[0] = a.button(c, "Get range", v -> getRange(get[0], got[0]));
        got[0] = a.text(c, t("Get range measures from the TX to each RX, without GPS or walking anywhere."), 13, false);
        got[0].setTextColor(0xFFC9C5BE);
        rangeSays = a.text(a.card(), "", 15, false);
        every(500, () -> { drawRx(); rangeSays.setText(rangeText()); });
        if (origin != null) a.withGps(this::startGps);
    }

    private String rangeText() {
        StringBuilder s = new StringBuilder();
        synchronized (lock) {
            if (fix == null) return "Waiting for GPS…";
            if (origin == null) { origin = fix; s.append("Start point set.\n"); }
            double d = origin.distanceTo(fix);
            s.append(String.format(Locale.ROOT, "Now %.0f m from the start (GPS ±%.0f m)\n\n", d, fix.getAccuracy()));
            for (Rx r : chosen())
                s.append("● ").append(r.name).append(": furthest ").append(String.format(Locale.ROOT, "%.0f m", r.furthest))
                        .append(r.lastRssi != 0 ? "  ·  last " + r.lastRssi + " dBm " + bars(r.lastRssi) : "").append('\n');
        }
        return s.toString().trim();
    }

    // ---------- heat map ----------

    private void heatScreen() {
        a.text(a.page, "Every ping is a dot where you were: green strong, amber weak, red lost.", 14, false).setPadding(0, 0, 0, 14 * a.dp);
        LinearLayout c = a.card();
        CheckBox in = a.check(c, "Indoors: use a floor plan photo", indoors);
        in.setOnCheckedChangeListener((b, x) -> { indoors = x; saveHeat(); show(); });
        if (indoors) {
            a.button(c, plan == null ? "Pick a floor plan photo" : "Change the floor plan", v -> {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*");
                a.startActivityForResult(Intent.createChooser(i, "Floor plan photo"), REQ_PLAN);
            });
            a.text(c, "Take a photo of the plan (or a sign) first. Then tap where you're standing as you walk.", 12, false).setAlpha(0.6f);
        } else {
            a.withGps(this::startGps);
        }
        List<String> layers = new ArrayList<>();
        for (Rx r : rxs) layers.add(r.name);
        layers.add(t("Weakest (any RX)"));
        Spinner sp = a.spinner(c, layers, Math.min(layer, layers.size() - 1));
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { layer = pos; if (heat != null) heat.invalidate(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        heat = new HeatView(a);
        int w = a.getResources().getDisplayMetrics().widthPixels;
        a.page.addView(heat, new LinearLayout.LayoutParams(-1, (int) (w * 1.1)));
        final TextView st = a.text(a.page, "", 13, false);
        LinearLayout row = new LinearLayout(a);
        a.button(row, "Clear", v -> a.confirm("Clear the heat map?", "Removes every dot for this job.", () -> {
            synchronized (lock) { spots.clear(); }
            saveHeat();
            heat.invalidate();
        })).setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.button(row, "Share", v -> shareHeat(false)).setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.button(row, "Save", v -> shareHeat(true)).setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.page.addView(row);
        every(700, () -> {
            drawRx();
            int n;
            synchronized (lock) { n = spots.size(); }
            st.setText(n + " dots" + (indoors ? (hereX < 0 ? " · tap the plan where you are" : "") : fix == null ? " · waiting for GPS…" : ""));
            heat.invalidate();
        });
    }

    /** The floor plan the person picked: kept with the job. */
    void planPicked(Uri u) {
        try (InputStream in = a.getContentResolver().openInputStream(u)) {
            File f = planFile();
            try (OutputStream o = new FileOutputStream(f)) {
                byte[] b = new byte[16384];
                int n;
                while (in != null && (n = in.read(b)) > 0) o.write(b, 0, n);
            }
            plan = null;
            loadPlan();
            synchronized (lock) { spots.clear(); }   // dots on the old plan don't fit the new one
            saveHeat();
            show();
        } catch (Exception e) { a.failed("Couldn't use that picture: " + e.getMessage()); }
    }

    private File planFile() {
        File d = new File(a.getFilesDir(), "plans");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return new File(d, (gid.isEmpty() ? "none" : gid) + ".img");
    }

    private void loadPlan() {
        File f = planFile();
        if (!f.isFile()) return;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        int s = 1;
        while (Math.max(o.outWidth, o.outHeight) / s > 1600) s *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = s;
        plan = BitmapFactory.decodeFile(f.getPath(), o);
    }

    private void loadHeat() {
        try {
            JSONObject h = new JSONObject(a.getSharedPreferences("retic", Context.MODE_PRIVATE).getString("heat_" + gid, "{}"));
            indoors = h.optBoolean("indoors");
            JSONArray l = h.optJSONArray("spots");
            for (int i = 0; l != null && i < l.length(); i++) {
                JSONObject x = l.optJSONObject(i);
                Spot s = new Spot();
                s.lat = x.optDouble("lat", Double.NaN);
                s.lon = x.optDouble("lon", Double.NaN);
                s.px = (float) x.optDouble("px", -1);
                s.py = (float) x.optDouble("py", -1);
                JSONObject r = x.optJSONObject("r");
                for (java.util.Iterator<String> it = r == null ? null : r.keys(); it != null && it.hasNext(); ) {
                    String k = it.next();
                    s.rssi.put(k, r.isNull(k) ? null : r.optInt(k));
                }
                spots.add(s);
            }
            if (indoors) loadPlan();
        } catch (Exception ignored) {}
    }

    private void saveHeat() {
        try {
            JSONArray l = new JSONArray();
            synchronized (lock) {
                for (int i = Math.max(0, spots.size() - 2000); i < spots.size(); i++) {
                    Spot s = spots.get(i);
                    JSONObject x = new JSONObject();
                    if (!Double.isNaN(s.lat)) x.put("lat", s.lat).put("lon", s.lon);
                    if (s.px >= 0) x.put("px", s.px).put("py", s.py);
                    JSONObject r = new JSONObject();
                    for (Map.Entry<String, Integer> e : s.rssi.entrySet()) r.put(e.getKey(), e.getValue() == null ? JSONObject.NULL : e.getValue());
                    x.put("r", r);
                    l.put(x);
                }
            }
            a.getSharedPreferences("retic", Context.MODE_PRIVATE).edit()
                    .putString("heat_" + gid, new JSONObject().put("indoors", indoors).put("spots", l).toString()).apply();
        } catch (Exception ignored) {}
    }

    private void shareHeat(boolean save) {
        if (heat == null || heat.getWidth() == 0) return;
        Bitmap b = Bitmap.createBitmap(heat.getWidth(), heat.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(Cine.BG);
        heat.draw(cv);
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        if (save) a.saveToPhone("Heat map " + MainActivity.stamp() + ".png", o.toByteArray());
        else a.shareFiles(java.util.Collections.singletonMap("Heat map.png", o.toByteArray()), Product.NAME + " heat map: " + layerName(), null);
    }

    private String layerName() { return layer < rxs.size() ? rxs.get(layer).name : "weakest"; }

    /** The value a spot shows on the chosen layer: the RX's signal, the weakest of them, null = lost, 1 = not tested there. */
    private Integer spotValue(Spot s) {
        if (layer < rxs.size()) {
            String k = rxs.get(layer).node;
            return s.rssi.containsKey(k) ? s.rssi.get(k) : Integer.valueOf(1);
        }
        Integer w = 1;
        for (Map.Entry<String, Integer> e : s.rssi.entrySet()) {
            if (e.getValue() == null) return null;
            if (w == 1 || e.getValue() < w) w = e.getValue();
        }
        return w;
    }

    private static int heatColour(Integer v) {
        if (v == null) return 0xFFD93025;              // lost
        if (v == 1) return 0xFF555555;                 // not tested there
        if (v == 0) return 0xFF2E9E44;                 // answered over the cable: no signal to show
        return v >= -75 ? 0xFF2E9E44 : v >= -85 ? 0xFFE8A20A : 0xFFD93025;
    }

    private class HeatView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF img = new RectF();

        HeatView(Context c) { super(c); }

        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            p.setColor(0x22888888);
            cv.drawRect(0, 0, w, h, p);
            List<Spot> pts;
            synchronized (lock) { pts = new ArrayList<>(spots); }
            p.setTextSize(13 * a.dp);
            if (indoors) {
                if (plan == null) { p.setColor(0xFF888888); cv.drawText("Pick a floor plan photo above", 16 * a.dp, 30 * a.dp, p); return; }
                float s = Math.min((float) w / plan.getWidth(), (float) h / plan.getHeight());
                float iw = plan.getWidth() * s, ih = plan.getHeight() * s;
                img.set((w - iw) / 2, (h - ih) / 2, (w + iw) / 2, (h + ih) / 2);
                cv.drawBitmap(plan, null, img, null);
                for (Spot sp : pts) {
                    if (sp.px < 0) continue;
                    p.setColor(heatColour(spotValue(sp)));
                    cv.drawCircle(img.left + sp.px * iw, img.top + sp.py * ih, 9 * a.dp, p);
                }
                if (hereX >= 0) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(3 * a.dp);
                    p.setColor(0xFFFFFFFF);
                    cv.drawCircle(img.left + hereX * iw, img.top + hereY * ih, 14 * a.dp, p);
                    p.setStyle(Paint.Style.FILL);
                }
                return;
            }
            double minLat = 1e9, maxLat = -1e9, minLon = 1e9, maxLon = -1e9;
            int n = 0;
            for (Spot s : pts) {
                if (Double.isNaN(s.lat)) continue;
                n++;
                minLat = Math.min(minLat, s.lat); maxLat = Math.max(maxLat, s.lat);
                minLon = Math.min(minLon, s.lon); maxLon = Math.max(maxLon, s.lon);
            }
            p.setColor(0xFF888888);
            if (n == 0) { cv.drawText("No dots yet: walk around", 16 * a.dp, 30 * a.dp, p); return; }
            double midLat = Math.toRadians((minLat + maxLat) / 2);
            double mx = (maxLon - minLon) * 111320 * Math.cos(midLat), my = (maxLat - minLat) * 110540;
            double span = Math.max(20, Math.max(mx, my));
            double scale = (Math.min(w, h) - 60) / span;
            double cx = (minLon + maxLon) / 2, cy = (minLat + maxLat) / 2;
            for (Spot s : pts) {
                if (Double.isNaN(s.lat)) continue;
                float x = (float) (w / 2.0 + (s.lon - cx) * 111320 * Math.cos(midLat) * scale);
                float y = (float) (h / 2.0 - (s.lat - cy) * 110540 * scale);
                p.setColor(heatColour(spotValue(s)));
                cv.drawCircle(x, y, 9 * a.dp, p);
            }
            p.setColor(0xFF888888);
            cv.drawText(String.format(Locale.ROOT, "%.0f m across · north up · %s", span, layerName()), 12 * a.dp, h - 12 * a.dp, p);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!indoors || plan == null) return false;
            if (e.getAction() == MotionEvent.ACTION_DOWN) { getParent().requestDisallowInterceptTouchEvent(true); return true; }
            if (e.getAction() != MotionEvent.ACTION_UP || img.width() <= 0) return true;
            hereX = Math.max(0, Math.min(1, (e.getX() - img.left) / img.width()));
            hereY = Math.max(0, Math.min(1, (e.getY() - img.top) / img.height()));
            invalidate();
            return true;
        }
    }

    // ================= GPS, beeps =================

    @SuppressLint("MissingPermission")
    private void startGps() {
        if (lm != null) return;
        lm = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return;
        try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gps); }
        catch (Exception e) { lm = null; a.failed("GPS isn't available: " + e.getMessage()); }
    }

    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location l) { if (l.getAccuracy() < 30) synchronized (lock) { fix = l; } }
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };

    private void tone() {
        if (tone == null) try { tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90); } catch (Exception ignored) {}
    }

    private static final int[] NOTES = {ToneGenerator.TONE_DTMF_1, ToneGenerator.TONE_DTMF_4, ToneGenerator.TONE_DTMF_7,
            ToneGenerator.TONE_DTMF_S, ToneGenerator.TONE_DTMF_2, ToneGenerator.TONE_DTMF_5, ToneGenerator.TONE_DTMF_8, ToneGenerator.TONE_DTMF_0};

    private void beep(List<Integer> notes) {
        if (tone == null || notes.isEmpty()) return;
        for (int i = 0; i < notes.size(); i++) {
            final int n = notes.get(i);
            ui.postDelayed(() -> { try { tone.startTone(n, 90); } catch (Exception ignored) {} }, i * 140L);
        }
        if (buzz) try {
            android.os.Vibrator v = (android.os.Vibrator) a.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(android.os.VibrationEffect.createOneShot(60, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {}
    }

    @Override void onStop() {
        if (a.node != null) a.node.quietLink(false);
        if (lm != null) try { lm.removeUpdates(gps); } catch (Exception ignored) {}
        lm = null;
        if (tone != null) { tone.release(); tone = null; }
        saveHeat();
    }

    // ================= the worker: sends, pings, reads the answers =================

    private void worker() {
        final int pingCh = Integer.parseInt(inputs.get(0)[0]);
        work(() -> {
            long nextPing = 0, nextStat = 0, nextLive = 0;
            while (running) {
                long now = System.currentTimeMillis();
                if (now >= nextLive) { live.poll(); nextLive = now + (a.viaBle() ? 2000 : 1000); }
                try {
                    Send s = null;
                    synchronized (lock) {
                        if (mode > 0 && !measuring && now >= nextPing) {
                            nextPing = now + 1000;
                            Send p = new Send();
                            p.ch = pingCh;
                            p.on = true;
                            p.dry = true;
                            p.ping = true;
                            queue.add(p);
                        }
                        Send head = queue.peek();
                        if (head != null && head.notBefore <= now) s = queue.poll();
                    }
                    if (s != null) send(s);
                    if (mode == 1) walkMeasure(now);
                    boolean waiting;
                    synchronized (lock) {
                        waiting = false;
                        for (Press p : presses.values()) waiting |= !p.done;
                    }
                    if (waiting && now >= nextStat) {
                        nextStat = now + (a.viaBle() ? 500 : 250);
                        JSONObject r = a.node.poll(new JSONObject().put("cmd", "linkstat"), 2000);
                        if (r != null && r.optBoolean("ok")) {
                            if (r.has("lr")) lrMode = r.optBoolean("lr");
                            take(r.optJSONArray("tests"));
                        }
                        else if (r != null) lastPingText = "Board says: " + r.optString("error");
                    }
                } catch (Exception e) {
                    lastPingText = t("No answer from the TX: ") + e.getMessage();
                }
                sleep(40);
            }
        });
    }

    private void send(Send s) throws Exception {
        JSONArray exp = new JSONArray();
        synchronized (lock) { for (Rx r : chosen()) exp.put(r.node); }
        JSONObject r = a.node.send(new JSONObject().put("cmd", "linktest").put("in", s.ch).put("on", s.on).put("dry", s.dry).put("expect", exp), 2000);
        if (r == null) { lastPingText = t("No answer from the TX"); return; }
        if (!r.optBoolean("ok")) { lastPingText = r.optString("error"); return; }
        if (!s.on && !s.dry) return;   // the "let go" half of a real press: not counted
        Press p = new Press();
        p.seq = r.optInt("seq");
        p.ch = s.ch;
        p.ping = s.ping;
        p.at = System.currentTimeMillis();
        synchronized (lock) {
            p.lat = fix == null ? Double.NaN : fix.getLatitude();
            p.lon = fix == null ? Double.NaN : fix.getLongitude();
            p.px = hereX;
            p.py = hereY;
            presses.put(p.seq, p);
            if (!p.ping) presses0++;
            while (presses.size() > 200) presses.remove(presses.keySet().iterator().next());
        }
    }

    private static void note(Rx r, Press p, String what) {
        if (p.ping) return;
        r.last.addFirst(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date(p.at)) + "    " + what);
        while (r.last.size() > 5) r.last.removeLast();
    }

    /** Answers from the TX's list: each press is settled once it's answered by everyone, or given up on. */
    private void take(JSONArray tests) {
        if (tests == null) return;
        long now = System.currentTimeMillis();
        List<Integer> notes = new ArrayList<>();
        boolean pinged = false;
        String pingText = null;
        synchronized (lock) {
            List<Rx> want = chosen();
            for (int i = 0; i < tests.length(); i++) {
                JSONObject t = tests.optJSONObject(i);
                Press p = presses.get(t.optInt("seq"));
                if (p == null || p.done) continue;
                JSONArray acks = t.optJSONArray("acks");
                Map<String, JSONObject> got = new HashMap<>();
                for (int k = 0; acks != null && k < acks.length(); k++) got.put(acks.optJSONObject(k).optString("node"), acks.optJSONObject(k));
                boolean all = true;
                for (Rx r : want) all &= got.containsKey(r.node);
                boolean over = !t.optBoolean("waiting") && t.optLong("age") > 400;
                if (!all && !over && now - p.at < 6000) continue;
                p.done = true;
                Spot spot = p.ping && mode == 3 && (indoors ? p.px >= 0 : !Double.isNaN(p.lat)) ? new Spot() : null;
                if (spot != null) { spot.lat = indoors ? Double.NaN : p.lat; spot.lon = indoors ? Double.NaN : p.lon; spot.px = indoors ? p.px : -1; spot.py = indoors ? p.py : -1; }
                StringBuilder line = new StringBuilder();
                int answered = 0;
                for (int k = 0; k < want.size(); k++) {
                    Rx r = want.get(k);
                    JSONObject x = got.get(r.node);
                    r.sent++;
                    if (x == null) {
                        r.lost++;
                        r.heard = false;
                        line.append("  ✗ ").append(r.name);
                        note(r, p, "lost");
                        if (spot != null) spot.rssi.put(r.node, null);
                        continue;
                    }
                    answered++;
                    r.heard = true;
                    int ms = x.optInt("ms");
                    r.got++;
                    r.sumMs += ms;
                    r.minMs = Math.min(r.minMs, ms);
                    r.maxMs = Math.max(r.maxMs, ms);
                    if (x.has("rssi")) r.rssi = x.optInt("rssi");
                    if (x.has("back")) r.back = x.optInt("back");
                    r.via = x.optString("via");
                    // With several receivers a message is resent until all have answered: only count the late ones.
                    if (t.optInt("resends") > 0 && (want.size() == 1 || ms >= 30)) r.resent++;
                    note(r, p, ms + " ms");
                    line.append("  ✓ ").append(r.name).append(' ').append(ms).append(" ms").append(x.has("rssi") ? " " + x.optInt("rssi") + " dBm" : "");
                    if (p.ping && beepMode == 1) notes.add(NOTES[rxs.indexOf(r) % NOTES.length]);
                    if (spot != null) spot.rssi.put(r.node, x.has("rssi") ? x.optInt("rssi") : 0);
                    if (mode == 2 && origin != null && !Double.isNaN(p.lat)) {
                        float[] d = new float[1];
                        Location.distanceBetween(origin.getLatitude(), origin.getLongitude(), p.lat, p.lon, d);
                        if (d[0] > r.furthest) r.furthest = d[0];
                        r.lastRssi = x.optInt("rssi");
                    }
                }
                if (spot != null) spots.add(spot);
                if (p.ping) {
                    pinged = true;
                    if (beepMode != 1 && answered == want.size() && answered > 0) notes.add(ToneGenerator.TONE_PROP_BEEP);
                    pingText = (answered == want.size() ? "Heard ✓" : answered == 0 ? "Lost ✗" : "Some lost") + "\n" + line.toString().trim();
                } else {
                    saved = false;
                    log.add(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date(p.at)) + line);
                    while (log.size() > 50) log.remove(0);
                }
            }
        }
        if (pingText != null) lastPingText = pingText;
        if (pinged && (mode == 1 || mode == 2)) {
            final List<Integer> n = notes;
            ui.post(() -> beep(n));
        }
    }
}
