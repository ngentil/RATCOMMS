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
    /** How a board was doing that minute (board 255 = the TX). */
    static final class Health { int minute, board, temp, heap, low; long up; }
    /** Something that happened (kinds: firmware src/longtest.h). */
    static final class Event { long at, val; int board, kind, a, b; }

    private final List<String> picked;
    private volatile JSONObject st;
    private volatile String err;
    private volatile boolean busy;
    private String shown = "";
    private EditText notes;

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
            a.text(c, "Running" + (s.has("lr") ? (s.optBoolean("lr") ? " · ESP-NOW long range mode" : " · ESP-NOW normal mode") : ""), 15, true);
            clock = a.text(c, "", 30, false);
            clock.setTextColor(Cine.TEXT);
            clock.setFontFeatureSettings("tnum");
            bar = new Cine.Bar(a);
            c.addView(bar, new LinearLayout.LayoutParams(-1, 4 * a.dp));
            a.text(c, LinkTest.t("You can close the app. If the TX has its own power you can unplug the phone too (if the phone is powering it, that stops the test). ")
                    + (s.optBoolean("ble_off") ? LinkTest.t("You turned Bluetooth off on the TX, so come back with the cable") : LinkTest.t("Bluetooth stays open on the TX so you can come back")
                    + (a.info.optBoolean("pair_lock") ? " (not with the pairing lock on: use the cable)" : "")) + ". Switches work as normal.", 13, false).setTextColor(Cine.DIM);
            totals(s, live);
            a.button(a.page, "Stop and keep the log", v -> a.confirm("Stop the test?", "The log so far is kept.", () -> act("stop")));
        } else {
            if (!shown.equals("none")) {
                LinearLayout c = a.card();
                a.text(c, shown.equals("done") ? "Finished" : "Stopped early", 15, true);
                a.text(c, when(s.optLong("epoch")) + " · ran for " + GroupLive.secs(s.optLong("el") * 1000)
                        + (s.has("lr") ? (s.optBoolean("lr") ? " · long range mode" : " · normal mode") : ""), 14, false);
                if (s.optInt("restarts") > 0) a.text(c, LinkTest.t("The TX restarted ") + times(s.optInt("restarts")) + " during it", 14, false).setTextColor(0xFFF0C48A);
                totals(s, live);
                LinearLayout nc = a.card();
                a.text(nc, "Notes", 15, true);
                notes = a.edit(nc, a.settings.getString("lt_note", ""), LinkTest.t("e.g. RX in the shed, two brick walls"));
                notes.setSingleLine(false);
                notes.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
                a.text(nc, "Goes in the file with the results, both boards' stats and everything that happened.", 13, false).setTextColor(Cine.DIM);
                LinearLayout two = new LinearLayout(a);
                a.mainButton(two, "Save to phone", v -> collect(true)).setLayoutParams(half(true));
                a.button(two, "Share", v -> collect(false)).setLayoutParams(half(false));
                a.page.addView(two);
                say = a.text(a.page, s.optBoolean("collected") ? "Saved already. The board keeps it until the next long test." : s.optBoolean("ble_off") ? "The board keeps it until the next long test." : LinkTest.t("Bluetooth stays open on the TX until you save this."), 13, false);
                say.setTextColor(Cine.DIM);
                a.sub("Start another");
            }
            start();
        }
        a.back(() -> new LinkTest(a).show());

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
        final EditText note = a.edit(c, "", LinkTest.t("Notes, e.g. RX in the shed, two brick walls"));
        note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        a.text(c, LinkTest.t("Sends one test message a second. Nothing switches, and the TX keeps the log, with stats from both boards. Starting a new test replaces the last log."), 13, false).setTextColor(Cine.DIM);
        a.mainButton(a.page, "Start", v -> {
            int k = sp.getSelectedItemPosition(), m = 0;
            if (k < MINS.length) m = MINS[k];
            else try { m = Integer.parseInt(other.getText().toString().trim()); } catch (Exception ignored) {}
            if (m < 1 || m > 1440) { a.toastPage("Type how many minutes: 1 to 1440 (24 hours)."); return; }
            final JSONArray on = new JSONArray();
            for (int i = 0; i < nodes.size(); i++) if (boxes.get(i).isChecked()) on.put(nodes.get(i));
            if (on.length() == 0) { a.toastPage(LinkTest.t("Tick at least one receiver.")); return; }
            final int fm = m;
            Runnable go = () -> {
                a.settings.edit().putString("lt_note", note.getText().toString().trim()).apply();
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
            if (LinkTest.isRx(b) != LinkTest.swapped() && !b.optString("node").equals(a.info.optString("node"))) l.add(b.optString("node"));
        }
        return l;
    }

    private String name(String node) {
        JSONObject g = a.store.groupOf(node), b = g == null ? null : Store.boardIn(g, node);
        return b == null || b.optString("name").isEmpty() ? LinkTest.t("RX ") + LinkTest.shortId(node) : b.optString("name");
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
        final String note = notes == null ? "" : notes.getText().toString().trim();
        a.settings.edit().putString("lt_note", note).apply();
        busy = true;
        a.progressPage("Long test", "Reading the log from the board…");
        stop();
        a.bg.execute(() -> {
            Map<String, byte[]> files = null;
            String e = null;
            try { files = file(s, note, bytes("rows"), bytes("gaps"), bytes("health"), bytes("events")); } catch (Exception x) { e = x.getMessage(); }
            final Map<String, byte[]> ff = files;
            final String fe = e;
            a.runOnUiThread(() -> {
                busy = false;
                show();
                if (ff == null) { a.failed("Couldn't read the log: " + fe); return; }
                if (save) a.saveToPhone(ff, () -> act("collected"));
                else a.shareFiles(ff, Product.NAME + " long link test", null);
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

    static List<Health> health(byte[] b) {
        List<Health> l = new ArrayList<>();
        ByteBuffer x = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        while (x.remaining() >= 12) {
            Health h = new Health();
            h.minute = x.getShort() & 0xFFFF;
            h.board = x.get() & 0xFF;
            h.temp = x.get();
            h.heap = x.getShort() & 0xFFFF;
            h.low = x.getShort() & 0xFFFF;
            h.up = x.getInt() & 0xFFFFFFFFL;
            l.add(h);
        }
        return l;
    }

    static List<Event> events(byte[] b) {
        List<Event> l = new ArrayList<>();
        ByteBuffer x = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        while (x.remaining() >= 12) {
            Event e = new Event();
            e.at = x.getInt() & 0xFFFFFFFFL;
            e.board = x.get() & 0xFF;
            e.kind = x.get() & 0xFF;
            e.a = x.get() & 0xFF;
            e.b = x.get() & 0xFF;
            e.val = x.getInt() & 0xFFFFFFFFL;
            l.add(e);
        }
        return l;
    }

    /** Names for the file: who the boards are and what their inputs and outputs are called. */
    static final class Who {
        String group = "", tx = LinkTest.t("TX"), txNode = "", txFw = "", profile = "", link = "", note = "";
        final List<String> rx = new ArrayList<>();
        final Map<Integer, String> inputs = new LinkedHashMap<>();
        final Map<String, String> outputs = new LinkedHashMap<>();   // "board:ch" -> name

        String board(int i) { return i == 255 ? tx : i < rx.size() ? rx.get(i) : LinkTest.t("RX ") + (i + 1); }
        String outs(int board, long mask) {
            List<String> l = new ArrayList<>();
            for (int ch = 1; ch <= 16; ch++)
                if ((mask >> (ch - 1) & 1) != 0) { String n = outputs.get(board + ":" + ch); l.add(n == null ? "output " + ch : n); }
            return l.isEmpty() ? "all off" : String.join(", ", l) + " on";
        }
    }

    private static void names(JSONArray l, int board, Who w) {
        for (int i = 0; l != null && i < l.length(); i++) {
            JSONObject o = l.optJSONObject(i);
            if (o != null && !o.optString("name").isEmpty()) w.outputs.put(board + ":" + o.optInt("ch"), o.optString("name"));
        }
    }

    private Map<String, byte[]> file(JSONObject s, String note, byte[] rowBytes, byte[] gapBytes, byte[] healthBytes, byte[] eventBytes) {
        Who w = new Who();
        String me = a.info.optString("node");
        JSONObject g = a.store.groupOf(me), mine = g == null ? null : Store.boardIn(g, me), cfg = a.info.optJSONObject("config");
        w.group = g == null ? "" : g.optString("name");
        w.txNode = me;
        if (mine != null && !mine.optString("name").isEmpty()) w.tx = mine.optString("name");
        w.txFw = a.info.optString("fw").replace("ratcomms ", "");
        w.note = note;
        JSONObject setup = mine == null ? null : mine.optJSONObject("setup");
        if (setup != null) w.profile = setup.optString("type");
        if (cfg != null) {
            String l = cfg.optString("link", "espnow");
            w.link = (cfg.optBoolean("bt") && l.equals("none") ? "Bluetooth link" : l.equals("espnow") ? "ESP-NOW" : l.equals("lora") ? "LoRa" : l.equals("both") ? "ESP-NOW and LoRa" : "Cable")
                    + (cfg.optBoolean("bt") && !l.equals("none") ? " and Bluetooth link" : "")
                    + (l.equals("espnow") || l.equals("both") ? ", channel " + cfg.optInt("channel", 1) : "") + (cfg.optBoolean("encrypt", true) ? ", encrypted" : ", not encrypted");
            JSONArray ins = cfg.optJSONArray("inputs");
            for (int i = 0; ins != null && i < ins.length(); i++) {
                String n = ins.optJSONObject(i).optString("name");
                if (!n.isEmpty()) w.inputs.put(ins.optJSONObject(i).optInt("ch"), n);
            }
            names(cfg.optJSONArray("outputs"), 255, w);
        }
        JSONArray rx = s.optJSONArray("rx");
        for (int i = 0; rx != null && i < rx.length(); i++) {
            String n = rx.optJSONObject(i).optString("node");
            w.rx.add(name(n));
            JSONObject b = g == null ? null : Store.boardIn(g, n);
            names(b == null ? null : b.optJSONArray("outputs"), i, w);
        }
        String base = "Long test " + (s.optLong("epoch") > 0 ? new SimpleDateFormat("yyyy-MM-dd HHmm", Locale.ROOT).format(new Date(s.optLong("epoch") * 1000)) : MainActivity.stamp());
        String t = text(w, s, rows(rowBytes), gaps(gapBytes), health(healthBytes), events(eventBytes), TimeZone.getDefault());
        Map<String, byte[]> f = new LinkedHashMap<>();
        f.put(base + ".txt", ("\uFEFF" + t).getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static String csv(String s) { return s.matches(".*[\",\n].*") ? "\"" + s.replace("\"", "\"\"") + "\"" : s; }
    private static String dbm(int v) { return v == 0 ? "" : String.valueOf(v); }

    private static String restartWhy(int r) {
        switch (r) {
            case 1: return "powered up (it was unplugged, or the power was cut)";
            case 2: return "reset pin";
            case 3: return "restarted by its own software";
            case 4: return "crash";
            case 5: case 6: case 7: return "froze, and restarted itself";
            case 9: return "the voltage dipped too low";
            default: return "cause unknown";
        }
    }

    private static String say(Event e, Who w) {
        switch (e.kind) {
            case 1: return "Bluetooth " + (e.a != 0 ? "on" : "off");
            case 2: return "Phone " + (e.a != 0 ? "connected" : "disconnected") + " by Bluetooth";
            case 3: String n = w.inputs.get(e.a); return (n == null ? "Input " + e.a : n) + (e.b != 0 ? " switched on" : " switched off");
            case 4: return "Outputs: " + w.outs(e.board, e.val);
            case 5: return "Restarted: " + restartWhy(e.a);
            case 6: return e.a != 0 ? "Fault: lost contact with a partner" : "Fault cleared: partners are back";
            case 7: return e.val == 1 ? "Missed 1 test message" : "Missed " + e.val + " test messages in a row";
            case 8: return "Range: " + LinkTest.metres(e.val);
            case 9: return "A real switch press got no answer";
            case 10: return "Fault: a radio failed";
            default: return "Event " + e.kind;
        }
    }

    private static void head(StringBuilder t, String s) { t.append("\r\n\r\n=== ").append(s).append(" ===\r\n"); }

    /** The whole test in one file: summary, setup, everything that happened in order, then the minute-by-minute tables.
     *  Never has keys, pairing codes or secret sequences in it. Plain Java, so it can be tested on a PC. */
    static String text(Who w, JSONObject s, List<Row> rows, List<Gap> gaps, List<Health> health, List<Event> events, TimeZone tz) {
        final long epoch = s.optLong("epoch");
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        day.setTimeZone(tz);
        StringBuilder t = new StringBuilder("RATCOMMS LONG TEST\r\n");
        JSONArray rx = s.optJSONArray("rx");
        long sent = 0, got = 0, longest = 0;
        int drops = 0;
        for (int i = 0; rx != null && i < rx.length(); i++) { sent += rx.optJSONObject(i).optLong("sent"); got += rx.optJSONObject(i).optLong("got"); }
        for (Gap g : gaps) if (g.rx != 255) { drops++; longest = Math.max(longest, g.len); }
        boolean good = sent > 0 && got >= sent * 0.99 && drops == 0 && s.optInt("restarts") == 0;
        t.append("\r\nResult: ").append(sent == 0 ? "nothing was sent" : good ? "GOOD" : "NEEDS A LOOK").append("\r\n");
        if (sent > 0) t.append(percent(got, sent)).append(" answered, ").append(drops == 0 ? "no dropouts" : drops + (drops == 1 ? " dropout, " : " dropouts, longest ") + GroupLive.secs(longest))
                .append(s.optInt("restarts") > 0 ? LinkTest.t(", the TX restarted ") + times(s.optInt("restarts")) : "").append("\r\n");
        int[] bad = new int[25];
        for (Row r : rows) bad[Math.min(24, r.minute / 60)] += r.lost * 10 + r.resent;
        int wh = 0;
        for (int i = 1; i < 25; i++) if (bad[i] > bad[wh]) wh = i;
        if (s.optLong("el") > 7200 && bad[wh] > 0) t.append("Worst hour: ").append(epoch > 0 ? day.format(new Date((epoch + wh * 3600L) * 1000)) + " onwards" : "hour " + (wh + 1)).append("\r\n");
        if (!w.note.isEmpty()) t.append("\r\nNotes: ").append(w.note.replace("\n", "\r\n       ")).append("\r\n");

        head(t, "SETUP");
        if (epoch > 0) t.append("Started: ").append(day.format(new Date(epoch * 1000))).append("\r\nEnded:   ").append(day.format(new Date((epoch + s.optLong("el")) * 1000))).append("\r\n");
        t.append("Ran for: ").append(GroupLive.secs(s.optLong("el") * 1000)).append(" of ").append(GroupLive.secs(s.optLong("s") * 1000))
                .append(s.optString("state").equals("stopped") ? " (stopped early)" : "").append("\r\n");
        t.append("Group: ").append(w.group).append("\r\n");
        if (!w.profile.isEmpty()) t.append("Profile: ").append(w.profile).append("\r\n");
        if (!w.link.isEmpty()) t.append("Link: ").append(w.link).append("\r\n");
        if (s.has("lr")) t.append("ESP-NOW mode: ").append(s.optBoolean("lr") ? "long range (250 kbit)" : "normal (1 Mbit)").append("\r\n");
        t.append(LinkTest.t("TX: ")).append(w.tx).append(" (").append(LinkTest.shortId(w.txNode)).append(")").append(w.txFw.isEmpty() ? "" : ", firmware " + w.txFw).append("\r\n");
        if (s.optInt("restarts") > 0) t.append(LinkTest.t("The TX restarted ")).append(times(s.optInt("restarts"))).append(". Up to 10 minutes of results before each restart are missing.\r\n");
        for (int i = 0; rx != null && i < rx.length(); i++) {
            JSONObject x = rx.optJSONObject(i);
            t.append(LinkTest.t("RX: ")).append(w.board(i)).append(" (").append(LinkTest.shortId(x.optString("node"))).append(")").append(x.has("fw") ? ", firmware " + x.optString("fw") : "").append("\r\n");
        }

        head(t, "RESULTS");
        for (int i = 0; rx != null && i < rx.length(); i++) {
            JSONObject x = rx.optJSONObject(i);
            long xs = x.optLong("sent"), xg = x.optLong("got");
            int n = 0;
            long worst = 0, out = 0;
            for (Gap g : gaps) if (g.rx == i) { n++; out += g.len; worst = Math.max(worst, g.len); }
            t.append(i > 0 ? "\r\n" : "").append(w.board(i)).append("\r\n")
                    .append("  Answered: ").append(xg).append(" of ").append(xs).append(" (").append(percent(xg, xs)).append(")\r\n")
                    .append("  Lost: ").append(x.optLong("lost")).append("\r\n  Needed a resend: ").append(x.optLong("resent")).append("\r\n");
            if (xg > 0) t.append("  Fastest / average / slowest: ").append(x.optInt("min")).append(" / ").append(x.optInt("avg")).append(" / ").append(x.optInt("max")).append(" ms\r\n");
            if (x.has("wm")) t.append("  Worst minute: ").append(x.optInt("wm") + 1).append(epoch > 0 ? " (" + day.format(new Date((epoch + x.optInt("wm") * 60L) * 1000)) + ")" : "")
                    .append(", ").append(x.optInt("wl")).append(" lost, ").append(x.optInt("wr")).append(" resent\r\n");
            t.append("  Dropouts: ").append(n);
            if (n > 0) t.append(", longest ").append(GroupLive.secs(worst)).append(", total ").append(GroupLive.secs(out));
            t.append("\r\n");
        }
        for (int b : new int[]{255, 0, 1, 2, 3, 4, 5, 6, 7}) {
            int hot = -200, cold = 200, low = Integer.MAX_VALUE;
            for (Health h : health) if (h.board == b) { hot = Math.max(hot, h.temp); cold = Math.min(cold, h.temp); low = Math.min(low, h.low); }
            if (hot > -200) t.append("\r\n").append(w.board(b)).append(" health\r\n  Chip temperature: ").append(cold).append(" to ").append(hot).append(" C\r\n  Least free memory: ").append(low).append(" KB\r\n");
        }

        head(t, "WHAT HAPPENED, IN ORDER");
        List<Object[]> all = new ArrayList<>();
        for (Gap g : gaps) {
            String why = (g.flags & 1) != 0 ? "lost power or restarted" : "signal lost";
            all.add(new Object[]{g.start, g.rx, g.len > 0 ? "Dropout: gone for " + GroupLive.secs(g.len) + ", " + why + (g.link > 0 ? ", reconnected in " + GroupLive.secs(g.link) : "")
                    : "Dropout: " + why + ", length unknown"});
        }
        for (Event e : events) all.add(new Object[]{e.at, e.board, say(e, w)});
        java.util.Collections.sort(all, (p, q) -> Long.compare((Long) p[0], (Long) q[0]));
        for (Object[] o : all)
            t.append(epoch > 0 ? day.format(new Date(epoch * 1000 + (Long) o[0])) : GroupLive.clock((Long) o[0])).append("  ").append(w.board((Integer) o[1])).append(": ").append(o[2]).append("\r\n");
        if (all.isEmpty()) t.append("Nothing out of the ordinary.\r\n");

        head(t, "LINK, EVERY MINUTE");
        t.append(LinkTest.t("Time,Minute,Receiver,Answered,Lost,Resent,Average ms,Slowest ms,RX hears TX dBm,TX hears RX dBm,Phone on Bluetooth\r\n"));
        for (Row r : rows)
            t.append(epoch > 0 ? day.format(new Date((epoch + r.minute * 60L) * 1000)) : "").append(',').append(r.minute + 1).append(',')
                    .append(csv(w.board(r.rx))).append(',').append(r.got).append(',').append(r.lost).append(',').append(r.resent).append(',')
                    .append(r.got > 0 ? r.avg : "").append(',').append(r.got > 0 ? r.max : "").append(',').append(dbm(r.rssi)).append(',').append(dbm(r.back)).append(',')
                    .append(r.phone ? "yes" : "").append("\r\n");

        head(t, "BOARD HEALTH, EVERY MINUTE");
        if (health.isEmpty()) t.append(LinkTest.t("Not recorded: update the firmware on the TX and RX.\r\n"));
        else {
            t.append("Time,Minute,Board,Chip C,Free memory KB,Lowest free memory KB,Up for s\r\n");
            for (Health h : health)
                t.append(epoch > 0 ? day.format(new Date((epoch + h.minute * 60L) * 1000)) : "").append(',').append(h.minute + 1).append(',').append(csv(w.board(h.board))).append(',')
                        .append(h.temp).append(',').append(h.heap).append(',').append(h.low).append(',').append(h.up).append("\r\n");
        }
        return t.toString();
    }
}
