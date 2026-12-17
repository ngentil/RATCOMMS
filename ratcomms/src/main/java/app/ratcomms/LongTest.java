package app.ratcomms;

import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Long link test: the TX sends one test message a second for minutes to a day and keeps the log itself, so the
 * phone can leave and come back for it. Nothing switches, and the real inputs keep working.
 */
class LongTest extends LivePage {
    private static final int[] MINS = {5, 30, 60, 480, 1440};
    private static final String[] NAMES = {"5 minutes", "30 minutes", "1 hour", "8 hours", "24 hours", "Other"};

    /** One minute of one receiver, as the board logs it (firmware src/longtest.h). */
    static final class Row { int minute, rx, got, lost, resent, avg, max, rssi, back; boolean phone; }
    /** A dropout, or (rx 255) the TX itself restarting. */
    static final class Gap { long start, len; int link, rx, flags; }

    private final List<String> picked;
    private volatile JSONObject st;
    private volatile String err;
    private volatile boolean busy;
    private String shown = "";

    LongTest(MainActivity a, List<String> rxNodes) { super(a); picked = rxNodes; }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title("Long test");
        final JSONObject s = st;
        shown = s == null ? "" : s.optString("state");
        TextView say = null, clock = null;
        Cine.Bar bar = null;
        final List<TextView[]> live = new ArrayList<>();
        if (s == null) {
            say = a.text(a.page, "Asking the board…", 15, false);
        } else if (shown.equals("running")) {
            LinearLayout c = a.card();
            a.text(c, "Running", 15, true);
            clock = a.text(c, "", 30, false);
            clock.setTextColor(Cine.TEXT);
            clock.setFontFeatureSettings("tnum");
            bar = new Cine.Bar(a);
            c.addView(bar, new LinearLayout.LayoutParams(-1, 4 * a.dp));
            a.text(c, "You can close the app. If the TX has its own power you can unplug the phone too (if the phone is powering it, that stops the test). Bluetooth stays open on the TX so you can come back"
                    + (a.info.optBoolean("pair_lock") ? " (not with the pairing lock on: use the cable)" : "") + ". Switches work as normal.", 13, false).setTextColor(Cine.DIM);
            totals(s, live);
            a.button(a.page, "Stop and keep the log", v -> a.confirm("Stop the test?", "The log so far is kept.", () -> act("stop")));
        } else {
            if (!shown.equals("none")) {
                LinearLayout c = a.card();
                a.text(c, shown.equals("done") ? "Finished" : "Stopped early", 15, true);
                a.text(c, when(s.optLong("epoch")) + " · ran for " + GroupLive.secs(s.optLong("el") * 1000), 14, false);
                if (s.optInt("restarts") > 0) a.text(c, "The TX restarted " + times(s.optInt("restarts")) + " during it", 14, false).setTextColor(0xFFF0C48A);
                totals(s, live);
                LinearLayout two = new LinearLayout(a);
                a.mainButton(two, "Save to phone", v -> collect(true)).setLayoutParams(half(true));
                a.button(two, "Share", v -> collect(false)).setLayoutParams(half(false));
                a.page.addView(two);
                say = a.text(a.page, s.optBoolean("collected") ? "Saved already. The board keeps it until the next long test." : "Bluetooth stays open on the TX until you save this.", 13, false);
                say.setTextColor(Cine.DIM);
                a.sub("Start another");
            }
            start();
        }
        a.flat(a.page, "Back", v -> new LinkTest(a).show());

        final TextView fSay = say, fClock = clock;
        final Cine.Bar fBar = bar;
        final long got = System.currentTimeMillis();
        work(() -> {
            while (running) {
                if (!busy) ask(null);
                for (int i = 0; i < 20 && running; i++) sleep(50);
            }
        });
        every(250, () -> {
            JSONObject n = st;
            if (err != null && fSay != null) fSay.setText(err);
            if (n == null) return;
            if (!n.optString("state").equals(shown)) { show(); return; }
            if (fClock != null) {
                long left = n.optLong("s") - n.optLong("el");
                fClock.setText(GroupLive.clock(left * 1000) + " to go");
                fBar.set((int) (100 * n.optLong("el") / Math.max(1, n.optLong("s"))));
                JSONArray rx = n.optJSONArray("rx");
                for (int i = 0; rx != null && i < rx.length() && i < live.size(); i++) fill(live.get(i), rx.optJSONObject(i));
            }
        });
    }

    private LinearLayout.LayoutParams half(boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 52 * a.dp, 1);
        lp.setMargins(left ? 0 : 5 * a.dp, 0, left ? 5 * a.dp : 0, 6 * a.dp);
        return lp;
    }

    private void start() {
        LinearLayout c = a.card();
        a.text(c, "How long", 15, true);
        final Spinner sp = a.spinner(c, Arrays.asList(NAMES), 2);
        final EditText other = a.edit(c, "", "Minutes, up to 1440");
        other.setInputType(InputType.TYPE_CLASS_NUMBER);
        other.setVisibility(View.GONE);
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { other.setVisibility(pos == MINS.length ? View.VISIBLE : View.GONE); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        a.text(c, "Receivers", 15, true);
        final List<CheckBox> boxes = new ArrayList<>();
        final List<String> nodes = rxNodes();
        for (String n : nodes) boxes.add(a.check(c, name(n), picked.isEmpty() || picked.contains(n)));
        a.text(c, "Sends one test message a second. Nothing switches, and the log stays on the TX. Starting a new test replaces the last log.", 13, false).setTextColor(Cine.DIM);
        a.mainButton(a.page, "Start", v -> {
            int k = sp.getSelectedItemPosition(), m = 0;
            if (k < MINS.length) m = MINS[k];
            else try { m = Integer.parseInt(other.getText().toString().trim()); } catch (Exception ignored) {}
            if (m < 1 || m > 1440) { a.toastPage("Type how many minutes: 1 to 1440 (24 hours)."); return; }
            final JSONArray on = new JSONArray();
            for (int i = 0; i < nodes.size(); i++) if (boxes.get(i).isChecked()) on.put(nodes.get(i));
            if (on.length() == 0) { a.toastPage("Tick at least one receiver."); return; }
            final int fm = m;
            Runnable go = () -> {
                try { act(new JSONObject().put("cmd", "lt").put("do", "start").put("s", fm * 60).put("nodes", on).put("epoch", System.currentTimeMillis() / 1000)); }
                catch (Exception ignored) {}
            };
            JSONObject s = st;
            if (s != null && s.has("id") && !s.optBoolean("collected")) a.confirm("Replace the last log?", "You haven't saved the last long test yet. Starting a new one deletes it.", go);
            else go.run();
        });
    }

    private List<String> rxNodes() {
        List<String> l = new ArrayList<>();
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length() && l.size() < 8; i++) {
            JSONObject b = bs.optJSONObject(i);
            if (LinkTest.isRx(b) && !b.optString("node").equals(a.info.optString("node"))) l.add(b.optString("node"));
        }
        return l;
    }

    private String name(String node) {
        JSONObject g = a.store.groupOf(node), b = g == null ? null : Store.boardIn(g, node);
        return b == null || b.optString("name").isEmpty() ? "RX " + LinkTest.shortId(node) : b.optString("name");
    }

    private void totals(JSONObject s, List<TextView[]> live) {
        JSONArray rx = s.optJSONArray("rx");
        for (int i = 0; rx != null && i < rx.length(); i++) {
            JSONObject x = rx.optJSONObject(i);
            LinearLayout c = a.card();
            a.text(c, name(x.optString("node")), 15, true);
            TextView[] t = {a.pair(c, "Answered", ""), a.pair(c, "Lost", ""), a.pair(c, "Needed a resend", ""), a.pair(c, "Fastest, average, slowest", ""), a.pair(c, "Worst minute", "")};
            fill(t, x);
            live.add(t);
        }
    }

    private static void fill(TextView[] t, JSONObject x) {
        long sent = x.optLong("sent"), got = x.optLong("got");
        t[0].setText(sent == 0 ? "Nothing sent yet" : got + " of " + sent + " (" + percent(got, sent) + ")");
        t[1].setText(String.valueOf(x.optLong("lost")));
        t[1].setTextColor(x.optLong("lost") > 0 ? 0xFFFF9D7A : Cine.TEXT);
        t[2].setText(String.valueOf(x.optLong("resent")));
        t[3].setText(got == 0 ? "-" : x.optInt("min") + ", " + x.optInt("avg") + ", " + x.optInt("max") + " ms");
        t[4].setText(!x.has("wm") ? "None yet" : "Minute " + (x.optInt("wm") + 1) + ": " + x.optInt("wl") + " lost, " + x.optInt("wr") + " resent");
    }

    static String percent(long a, long b) {
        if (b == 0) return "-";
        if (a == b) return "100%";
        return String.format(Locale.ROOT, "%.2f%%", Math.floor(1e4 * a / b) / 100);   // never rounds up to 100%
    }

    private static String times(int n) { return n == 1 ? "once" : n == 2 ? "twice" : n + " times"; }

    private static String when(long epoch) {
        return epoch <= 0 ? "Time unknown" : new SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(new Date(epoch * 1000));
    }

    // ---------- talking to the board ----------

    private void ask(JSONObject cmd) {
        try {
            JSONObject q = cmd != null ? cmd : new JSONObject().put("cmd", "lt");
            JSONObject r = cmd != null ? a.node.send(q, 15000) : a.node.poll(q, a.viaBle() ? 4000 : 2000);   // the first start readies the board's storage
            if (r == null) err = "No answer from the board.";
            else if (!r.optBoolean("ok")) {
                String e = r.optString("error");
                err = e.contains("unknown") ? "This board needs newer firmware for the long test. Update it from its Board page." : e;
                if (cmd != null) { final String fe = err; ui.post(() -> a.failed(fe)); }
            } else { err = null; st = r; }
        } catch (Exception e) { err = "No answer from the board: " + e.getMessage(); }
    }

    private void act(JSONObject cmd) {
        if (busy) return;
        busy = true;
        a.bg.execute(() -> { ask(cmd); busy = false; });
    }

    private void act(String what) {
        try { act(new JSONObject().put("cmd", "lt").put("do", what)); } catch (Exception ignored) {}
    }

    /** Fetches the whole log, then saves or shares it. Only saving tells the board it has been collected. */
    private void collect(boolean save) {
        if (busy) return;
        final JSONObject s = st;
        busy = true;
        a.progressPage("Long test", "Reading the log from the board…");
        stop();
        a.bg.execute(() -> {
            Map<String, byte[]> files = null;
            String e = null;
            try { files = files(s, bytes("rows"), bytes("gaps")); } catch (Exception x) { e = x.getMessage(); }
            final Map<String, byte[]> ff = files;
            final String fe = e;
            a.runOnUiThread(() -> {
                busy = false;
                show();
                if (ff == null) { a.failed("Couldn't read the log: " + fe); return; }
                if (save) a.saveToPhone(ff, () -> act("collected"));
                else a.shareFiles(ff, "Ratcomms long link test", null);
            });
        });
    }

    private byte[] bytes(String what) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        int from = 0, total = 1;
        while (from < total) {
            JSONObject r = null;
            for (int t = 0; t < 3 && r == null; t++)
                r = a.node.poll(new JSONObject().put("cmd", "lt").put("do", what).put("from", from).put("n", a.viaBle() ? 50 : 100), 5000);
            if (r == null) throw new Exception("the board stopped answering");
            if (!r.optBoolean("ok")) throw new Exception(r.optString("error"));
            total = r.optInt("total");
            int n = r.optInt("n");
            if (n == 0) break;
            String h = r.optString("data");
            for (int i = 0; i + 1 < h.length(); i += 2) o.write(Integer.parseInt(h.substring(i, i + 2), 16));
            from += n;
        }
        return o.toByteArray();
    }

    // ---------- the files ----------

    static List<Row> rows(byte[] b) {
        List<Row> l = new ArrayList<>();
        ByteBuffer x = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        while (x.remaining() >= 12) {
            Row r = new Row();
            r.minute = x.getShort() & 0xFFFF;
            int k = x.get() & 0xFF;
            r.rx = k & 0x0F;
            r.phone = (k & 0x80) != 0;
            r.got = x.get() & 0xFF;
            r.lost = x.get() & 0xFF;
            r.resent = x.get() & 0xFF;
            r.avg = x.getShort() & 0xFFFF;
            r.max = x.getShort() & 0xFFFF;
            r.rssi = x.get();
            r.back = x.get();
            l.add(r);
        }
        return l;
    }

    static List<Gap> gaps(byte[] b) {
        List<Gap> l = new ArrayList<>();
        ByteBuffer x = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        while (x.remaining() >= 12) {
            Gap g = new Gap();
            g.start = x.getInt() & 0xFFFFFFFFL;
            g.len = x.getInt() & 0xFFFFFFFFL;
            g.link = x.getShort() & 0xFFFF;
            g.rx = x.get() & 0xFF;
            g.flags = x.get() & 0xFF;
            l.add(g);
        }
        return l;
    }

    private Map<String, byte[]> files(JSONObject s, byte[] rowBytes, byte[] gapBytes) {
        List<String> names = new ArrayList<>();
        JSONArray rx = s.optJSONArray("rx");
        for (int i = 0; rx != null && i < rx.length(); i++) names.add(name(rx.optJSONObject(i).optString("node")));
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        String base = "Long test " + (s.optLong("epoch") > 0 ? new SimpleDateFormat("yyyy-MM-dd HHmm", Locale.ROOT).format(new Date(s.optLong("epoch") * 1000)) : MainActivity.stamp());
        return files(base, g == null ? "" : g.optString("name"), a.info.optString("node"), s, names, rows(rowBytes), gaps(gapBytes), TimeZone.getDefault());
    }

    private static String csv(String s) { return s.matches(".*[\",\n].*") ? "\"" + s.replace("\"", "\"\"") + "\"" : s; }
    private static String dbm(int v) { return v == 0 ? "" : String.valueOf(v); }

    /** The summary, the minute-by-minute log and the dropouts. Plain Java, so it can be tested on a PC. */
    static Map<String, byte[]> files(String base, String group, String tx, JSONObject s, List<String> names, List<Row> rows, List<Gap> gaps, TimeZone tz) {
        long epoch = s.optLong("epoch");
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        day.setTimeZone(tz);
        StringBuilder m = new StringBuilder("Time,Minute,Receiver,Answered,Lost,Resent,Average ms,Slowest ms,RX hears TX dBm,TX hears RX dBm,Phone connected\r\n");
        for (Row r : rows)
            m.append(epoch > 0 ? day.format(new Date((epoch + r.minute * 60L) * 1000)) : "").append(',').append(r.minute + 1).append(',')
                    .append(csv(r.rx < names.size() ? names.get(r.rx) : "RX " + (r.rx + 1))).append(',').append(r.got).append(',').append(r.lost).append(',').append(r.resent).append(',')
                    .append(r.got > 0 ? r.avg : "").append(',').append(r.got > 0 ? r.max : "").append(',').append(dbm(r.rssi)).append(',').append(dbm(r.back)).append(',')
                    .append(r.phone ? "yes" : "").append("\r\n");
        StringBuilder d = new StringBuilder("Started,Into the test,Board,Away for s,Cause,Reconnected in s\r\n");
        Gap longest = null;
        for (Gap g : gaps) {
            boolean self = g.rx == 255;
            if (!self && (longest == null || g.len > longest.len)) longest = g;
            d.append(epoch > 0 ? day.format(new Date(epoch * 1000 + g.start)) : "").append(',').append(GroupLive.clock(g.start)).append(',')
                    .append(self ? "This TX" : csv(g.rx < names.size() ? names.get(g.rx) : "RX " + (g.rx + 1))).append(',')
                    .append(g.len > 0 ? String.format(Locale.ROOT, "%.1f", g.len / 1000.0) : "unknown").append(',')
                    .append((g.flags & 1) != 0 ? "lost power or restarted" : "signal lost").append(',')
                    .append(g.link > 0 ? String.format(Locale.ROOT, "%.1f", g.link / 1000.0) : "").append("\r\n");
        }
        StringBuilder t = new StringBuilder("Ratcomms long link test\r\n");
        if (epoch > 0) t.append("Started: ").append(day.format(new Date(epoch * 1000))).append("\r\n");
        t.append("Ran for: ").append(GroupLive.secs(s.optLong("el") * 1000)).append(" of ").append(GroupLive.secs(s.optLong("s") * 1000))
                .append(s.optString("state").equals("stopped") ? " (stopped early)" : "").append("\r\n");
        t.append("Group: ").append(group).append("\r\nTX: ").append(tx).append("\r\n");
        if (s.optInt("restarts") > 0) t.append("The TX restarted ").append(times(s.optInt("restarts"))).append(". Up to 10 minutes of results before each restart are missing.\r\n");
        JSONArray rx = s.optJSONArray("rx");
        for (int i = 0; rx != null && i < rx.length(); i++) {
            JSONObject x = rx.optJSONObject(i);
            long sent = x.optLong("sent"), got = x.optLong("got");
            int n = 0;
            long worst = 0, out = 0;
            for (Gap g : gaps) if (g.rx == i) { n++; out += g.len; worst = Math.max(worst, g.len); }
            t.append("\r\n").append(i < names.size() ? names.get(i) : "RX " + (i + 1)).append(" (").append(LinkTest.shortId(x.optString("node"))).append(")\r\n")
                    .append("  Answered: ").append(got).append(" of ").append(sent).append(" (").append(percent(got, sent)).append(")\r\n")
                    .append("  Lost: ").append(x.optLong("lost")).append("\r\n  Needed a resend: ").append(x.optLong("resent")).append("\r\n");
            if (got > 0) t.append("  Fastest / average / slowest: ").append(x.optInt("min")).append(" / ").append(x.optInt("avg")).append(" / ").append(x.optInt("max")).append(" ms\r\n");
            if (x.has("wm")) t.append("  Worst minute: ").append(x.optInt("wm") + 1).append(epoch > 0 ? " (" + day.format(new Date((epoch + x.optInt("wm") * 60L) * 1000)) + ")" : "")
                    .append(", ").append(x.optInt("wl")).append(" lost, ").append(x.optInt("wr")).append(" resent\r\n");
            t.append("  Dropouts: ").append(n);
            if (n > 0) t.append(", longest ").append(GroupLive.secs(worst)).append(", total ").append(GroupLive.secs(out));
            t.append("\r\n");
        }
        Map<String, byte[]> f = new LinkedHashMap<>();
        f.put(base + " summary.txt", t.toString().getBytes(StandardCharsets.UTF_8));
        f.put(base + " minutes.csv", ("\uFEFF" + m).getBytes(StandardCharsets.UTF_8));
        f.put(base + " dropouts.csv", ("\uFEFF" + d).getBytes(StandardCharsets.UTF_8));
        return f;
    }
}
