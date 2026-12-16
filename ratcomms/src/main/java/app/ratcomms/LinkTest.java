package app.ratcomms;

import android.Manifest;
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
        double furthest;       // range test, metres
        int lastRssi;          // range test: signal at the last answer
    }

    private static final class Send { int ch; boolean on, dry, ping; long notBefore; }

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
    private long startedAt = System.currentTimeMillis();

    LinkTest(MainActivity a) {
        super(a);
        me = a.info.optString("node");
        JSONObject g = a.store.groupOf(me);
        gid = g == null ? "" : g.optString("id");
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String n = b.optString("node");
            if (n.equals(me)) continue;
            JSONObject st = b.optJSONObject("setup");
            String role = b.optString("role");
            boolean rx = st != null ? st.optString("side").equals("rx") : role.contains("RX") || role.equals("Vehicle") || role.equals("TRX");
            if (!rx) continue;
            Rx r = new Rx();
            r.node = n;
            r.name = b.optString("name").isEmpty() ? "RX " + n : b.optString("name");
            r.color = b.has("color") ? b.optInt("color") : rxs.size() % PALETTE.length;
            rxs.add(r);
        }
        JSONObject cfg = a.info.optJSONObject("config");
        JSONArray ins = cfg == null ? null : cfg.optJSONArray("inputs");
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            String nm = x.optString("name");
            inputs.add(new String[]{String.valueOf(x.optInt("ch")), nm.isEmpty() ? "Input " + x.optInt("ch") : nm});
        }
        if (inputs.isEmpty()) inputs.add(new String[]{"1", "Input 1"});
        loadHeat();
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
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < MODES.length; i++) {
            final int k = i;
            Button b = a.button(tabs, MODES[i], v -> { mode = k; show(); });
            b.setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
            b.setTextSize(12);
            b.setAllCaps(false);
            b.setPadding(2, 0, 2, 0);
            if (k == mode) { b.setBackground(Cine.box(Cine.AMBER, 0, 4 * a.dp, 0)); b.setTextColor(0xFF17120A); }
        }
        a.page.addView(tabs);
        if (rxs.isEmpty()) {
            a.text(a.card(), "No RX boards in this group yet. Set one up for this TX first.", 15, true);
            a.button(a.page, "Back", v -> a.boardPage()).setAlpha(0.7f);
            return;
        }
        rxCard();
        if (mode == 0) testScreen();
        else if (mode == 1) walkScreen();
        else if (mode == 2) rangeScreen();
        else heatScreen();
        a.button(a.page, "Back", v -> a.boardPage()).setAlpha(0.7f);
        tone();
        worker();
    }

    /** Which RXs take part, each in its own colour, with a Blink button to find it. */
    private void rxCard() {
        LinearLayout c = a.card();
        a.text(c, "Receivers", 15, true);
        for (Rx r : rxs) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            final TextView dot = a.text(row, "●", 26, true);
            dot.setTextColor(PALETTE[r.color % PALETTE.length]);
            dot.setPadding(0, 0, 8 * a.dp, 0);
            dot.setOnClickListener(v -> {   // tap the dot: next colour
                r.color = (r.color + 1) % PALETTE.length;
                dot.setTextColor(PALETTE[r.color]);
                saveColour(r);
                a.toastPage(r.name + " is now " + PALETTE_NAMES[r.color].toLowerCase(Locale.ROOT) + ".");
            });
            CheckBox cb = a.check(row, r.name + "  ·  " + shortId(r.node), r.on);
            cb.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            cb.setOnCheckedChangeListener((b, x) -> r.on = x);
            Button bl = a.button(row, "Blink", v -> blink(r));
            bl.setLayoutParams(new LinearLayout.LayoutParams(-2, 44 * a.dp));
            c.addView(row);
        }
        a.text(c, "Tap a coloured dot to change that RX's colour. Blink flashes just that board's light white.", 12, false).setAlpha(0.6f);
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

    private void blink(Rx r) {
        a.bg.execute(() -> {
            try { a.node.send(new JSONObject().put("cmd", "blink").put("node", r.node).put("ms", 4000), 2000); } catch (Exception ignored) {}
        });
    }

    // ---------- link test ----------

    private TextView results;

    private void testScreen() {
        a.text(a.page, "Tap an input: the TX sends it exactly like the real switch, and each RX answers.", 14, false).setAlpha(0.75f);
        LinearLayout c = a.card();
        final CheckBox r = a.check(c, "Switch the outputs for real", real);
        a.text(c, "Off: each RX answers and blinks white, but nothing switches.", 12, false).setAlpha(0.6f);
        r.setOnCheckedChangeListener((b, x) -> real = x);
        LinearLayout grid = null;
        for (int i = 0; i < inputs.size(); i++) {
            if (i % 2 == 0) { grid = new LinearLayout(a); c.addView(grid); }
            final String[] in = inputs.get(i);
            Button b = a.button(grid, in[1], v -> press(Integer.parseInt(in[0])));
            b.setLayoutParams(new LinearLayout.LayoutParams(0, 56 * a.dp, 1));
            b.setAllCaps(false);
        }
        Button burst = a.button(c, "Send 20", v -> {
            synchronized (lock) {
                long t = System.currentTimeMillis();
                for (int i = 0; i < 20; i++) {
                    Send s = new Send();
                    s.ch = Integer.parseInt(inputs.get(0)[0]);
                    s.on = true;
                    s.dry = true;
                    s.notBefore = t + i * 300L;
                    queue.add(s);
                }
            }
        });
        burst.setAllCaps(false);
        results = a.text(a.card(), "", 14, false);
        LinearLayout row = new LinearLayout(a);
        a.button(row, "Clear", v -> { clearCounts(); }).setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.button(row, "Share report", v -> shareReport()).setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.page.addView(row);
        every(300, () -> results.setText(report(false)));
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
            }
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

    private static String via(String v) { return v.equals("lora") ? "long range" : v.equals("cable") ? "cable" : v.isEmpty() ? "" : "ESP-NOW"; }

    private String report(boolean full) {
        StringBuilder s = new StringBuilder();
        synchronized (lock) {
            if (full) {
                JSONObject g = a.store.group(gid);
                s.append("Ratcomms link test\n").append(new SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(new Date()))
                        .append("\nGroup: ").append(g == null ? "" : g.optString("name"))
                        .append("\nTX: ").append(a.info.optString("node")).append("\n\n");
            }
            if (presses0 == 0 && !full) return "Nothing sent yet.";
            for (Rx r : rxs) {
                if (!r.on && !full) continue;
                s.append(r.name).append(" (").append(shortId(r.node)).append(")\n");
                if (r.sent == 0) { s.append("   not tested\n"); continue; }
                s.append("   ").append(r.got).append(" of ").append(r.sent).append(" answered");
                if (r.lost > 0) s.append(", ").append(r.lost).append(" lost");
                if (r.resent > 0) s.append(", ").append(r.resent).append(" needed a resend");
                s.append('\n');
                if (r.got > 0) {
                    s.append("   ").append(r.minMs).append(" / ").append(r.sumMs / r.got).append(" / ").append(r.maxMs).append(" ms (fastest / average / slowest)\n");
                    if (r.rssi != 0) s.append("   Signal at the RX: ").append(r.rssi).append(" dBm ").append(bars(r.rssi)).append(" ").append(SurveyPage.quality(r.rssi)).append('\n');
                    if (r.back != 0) s.append("   Its answer here: ").append(r.back).append(" dBm\n");
                    if (!r.via.isEmpty()) s.append("   Over: ").append(via(r.via)).append('\n');
                }
            }
            if (!full && !log.isEmpty()) {
                s.append("\nLast few:\n");
                for (int i = Math.max(0, log.size() - 6); i < log.size(); i++) s.append(log.get(i)).append('\n');
            }
        }
        return s.toString().trim();
    }

    private void shareReport() {
        try {
            File f = new File(ShareFiles.dir(a), "Link test.txt");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(report(true).getBytes("UTF-8")); }
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, ShareFiles.uri(f))
                    .putExtra(Intent.EXTRA_SUBJECT, "Ratcomms link test")
                    .putExtra(Intent.EXTRA_TEXT, report(true))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(i, "Share the report"));
        } catch (Exception e) { a.toastPage("Couldn't share it: " + e.getMessage()); }
    }

    // ---------- walk test ----------

    private TextView walkSays;

    private void walkScreen() {
        a.text(a.page, "Pings once a second. Walk around: it beeps while it's heard and goes quiet when it's lost.", 14, false).setAlpha(0.75f);
        LinearLayout c = a.card();
        a.text(c, "Beep", 13, true);
        Spinner sp = a.spinner(c, java.util.Arrays.asList(BEEPS), beepMode);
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
        a.text(c, "Different beeps: each RX has its own note, lowest first in the list.", 12, false).setAlpha(0.6f);
        walkSays = a.text(a.card(), "", 17, true);
        every(300, () -> walkSays.setText(lastPing()));
    }

    private volatile String lastPingText = "Starting…";

    private String lastPing() { return lastPingText; }

    // ---------- range test ----------

    private TextView rangeSays;

    private void rangeScreen() {
        a.text(a.page, "Stand at the RX and tap Start, then walk away. It records the signal along the way and the furthest "
                + "point each RX still answered.", 14, false).setAlpha(0.75f);
        LinearLayout c = a.card();
        a.button(c, origin == null ? "I'm at the RX: start" : "Start again from here", v -> a.withPerms(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, () -> {
            startGps();
            synchronized (lock) {
                origin = fix;
                for (Rx r : rxs) { r.furthest = 0; r.lastRssi = 0; }
            }
            if (fix == null) a.toastPage("Waiting for GPS. Stay put until it says it's ready.");
        }));
        rangeSays = a.text(a.card(), "", 15, false);
        every(500, () -> rangeSays.setText(rangeText()));
        if (origin != null) a.withPerms(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, this::startGps);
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
        a.text(a.page, "Every ping is a dot where you were: green strong, amber weak, red lost.", 14, false).setAlpha(0.75f);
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
            a.withPerms(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, this::startGps);
        }
        List<String> layers = new ArrayList<>();
        for (Rx r : rxs) layers.add(r.name);
        layers.add("Weakest (any RX)");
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
        a.button(row, "Share", v -> shareHeat()).setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.page.addView(row);
        every(700, () -> {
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
        } catch (Exception e) { a.toastPage("Couldn't use that picture: " + e.getMessage()); }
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

    private void shareHeat() {
        if (heat == null || heat.getWidth() == 0) return;
        try {
            Bitmap b = Bitmap.createBitmap(heat.getWidth(), heat.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            cv.drawColor(Cine.BG);
            heat.draw(cv);
            File f = new File(ShareFiles.dir(a), "Heat map.png");
            try (FileOutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
            Intent i = new Intent(Intent.ACTION_SEND).setType("image/png")
                    .putExtra(Intent.EXTRA_STREAM, ShareFiles.uri(f))
                    .putExtra(Intent.EXTRA_SUBJECT, "Ratcomms heat map: " + layerName())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(i, "Share the heat map"));
        } catch (Exception e) { a.toastPage("Couldn't share it: " + e.getMessage()); }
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
        catch (Exception e) { lm = null; a.toastPage("GPS isn't available: " + e.getMessage()); }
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
        if (lm != null) try { lm.removeUpdates(gps); } catch (Exception ignored) {}
        lm = null;
        if (tone != null) { tone.release(); tone = null; }
        saveHeat();
    }

    // ================= the worker: sends, pings, reads the answers =================

    private void worker() {
        final int pingCh = Integer.parseInt(inputs.get(0)[0]);
        work(() -> {
            long nextPing = 0, nextStat = 0;
            while (running) {
                long now = System.currentTimeMillis();
                try {
                    Send s = null;
                    synchronized (lock) {
                        if (mode > 0 && now >= nextPing) {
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
                    boolean waiting;
                    synchronized (lock) {
                        waiting = false;
                        for (Press p : presses.values()) waiting |= !p.done;
                    }
                    if (waiting && now >= nextStat) {
                        nextStat = now + (a.viaBle() ? 500 : 250);
                        JSONObject r = a.node.send(new JSONObject().put("cmd", "linkstat"), 2000);
                        if (r != null && r.optBoolean("ok")) take(r.optJSONArray("tests"));
                        else if (r != null) lastPingText = "Board says: " + r.optString("error");
                    }
                } catch (Exception e) {
                    lastPingText = "No answer from the TX: " + e.getMessage();
                }
                sleep(40);
            }
        });
    }

    private void send(Send s) throws Exception {
        JSONArray exp = new JSONArray();
        synchronized (lock) { for (Rx r : chosen()) exp.put(r.node); }
        JSONObject r = a.node.send(new JSONObject().put("cmd", "linktest").put("in", s.ch).put("on", s.on).put("dry", s.dry).put("expect", exp), 2000);
        if (r == null) { lastPingText = "No answer from the TX"; return; }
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
                        line.append("  ✗ ").append(r.name);
                        if (spot != null) spot.rssi.put(r.node, null);
                        continue;
                    }
                    answered++;
                    int ms = x.optInt("ms");
                    r.got++;
                    r.sumMs += ms;
                    r.minMs = Math.min(r.minMs, ms);
                    r.maxMs = Math.max(r.maxMs, ms);
                    if (x.has("rssi")) r.rssi = x.optInt("rssi");
                    if (x.has("back")) r.back = x.optInt("back");
                    r.via = x.optString("via");
                    if (t.optInt("resends") > 0) r.resent++;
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
