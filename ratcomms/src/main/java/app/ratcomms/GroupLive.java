package app.ratcomms;

import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The boards of a group, live: is each one there, how strong, how long its Bluetooth stays open, and how long
 * a dropout lasted. The connected board knows all of it (every board says so in its check-ins), so this works
 * over the USB cable too. Asking with "watch" makes the boards check in 4 times a second while it's on screen.
 */
final class GroupLive {
    static final int OPEN = 65535;                 // Bluetooth stays open, no time limit
    private static final int GREEN = 0xFF22C55E, RED = 0xFFEF4444, GREY = 0xFF5E5B57, WARN = 0xFFF0B35A;

    /** One board as last reported. Times are kept as phone time, so they count on smoothly between reports. */
    static final class Board {
        String node, name, role = "";
        boolean me, heard, gone, lock;
        long lastAt;                               // when it was last heard
        long bleEnd;                               // when its Bluetooth closes (if 0 < ble < OPEN)
        int ble = -1;                              // -1 = its firmware doesn't say
        int rssi;
        String drop = "";                          // "Back after 18.2 s · ..." for a while after a dropout
        long dropAt;
    }

    private final MainActivity a;
    private final String me;
    private final JSONObject group;
    private final Map<String, Board> boards = new LinkedHashMap<>();
    private volatile String err;
    private volatile boolean asked, old, encrypt = true;
    private int dropSeen = -1;

    GroupLive(MainActivity a) {
        this.a = a;
        me = a.info.optString("node");
        group = a.store.groupOf(me);
        Board m = board(me);
        m.me = m.heard = true;
        JSONArray bs = group == null ? null : group.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) board(bs.optJSONObject(i).optString("node"));
    }

    private Board board(String node) {
        Board b = boards.get(node);
        if (b != null) return b;
        b = new Board();
        b.node = node;
        JSONObject x = group == null ? null : Store.boardIn(group, node);
        b.name = x == null || x.optString("name").isEmpty() ? "Board " + LinkTest.shortId(node) : x.optString("name");
        if (x != null) b.role = SetupWizard.shownRole(x.optString("role"));
        boards.put(node, b);
        return b;
    }

    synchronized Board get(String node) { return boards.get(node); }

    /** Asks the connected board. Call from a worker thread, about once a second. */
    void poll() {
        JSONObject r;
        try { r = a.node.poll(new JSONObject().put("cmd", "partners").put("watch", true), a.viaBle() ? 3000 : 1200); }
        catch (Exception e) { err = "No answer from the board"; return; }
        if (r == null) { err = "No answer from the board"; return; }
        if (!r.optBoolean("ok")) { old = true; err = null; return; }
        take(r, System.currentTimeMillis());
    }

    synchronized void take(JSONObject r, long now) {
        err = null;
        old = false;
        asked = true;
        encrypt = r.optBoolean("encrypt", true);
        JSONObject m = r.optJSONObject("me");
        if (m != null) bluetooth(board(me), m, now);
        JSONArray ps = r.optJSONArray("partners");
        for (int i = 0; ps != null && i < ps.length(); i++) {
            JSONObject x = ps.optJSONObject(i);
            Board b = board(x.optString("node"));
            b.heard = true;
            b.gone = x.optBoolean("gone");
            b.lastAt = now - x.optLong("age");
            b.rssi = x.optInt("rssi");
            bluetooth(b, x, now);
        }
        int n = r.optInt("drop_n");
        JSONObject d = r.optJSONObject("last");
        if (d != null && n != dropSeen && d.optLong("ago") < 60) {
            Board b = board(d.optString("node"));
            b.drop = said(d);
            b.dropAt = now - d.optLong("ago") * 1000;
        }
        dropSeen = n;
    }

    private static void bluetooth(Board b, JSONObject x, long now) {
        b.lock = x.optBoolean("lock");
        b.ble = x.has("ble") ? x.optInt("ble") : -1;
        long end = now + b.ble * 1000L;
        if (Math.abs(end - b.bleEnd) > 1500) b.bleEnd = end;   // whole seconds jitter: don't make the clock twitch
    }

    /** A dropout in words: how long, why, and how long linking up again took. */
    static String said(JSONObject d) {
        String s = "Back after " + secs(d.optLong("out"));
        if (!d.optBoolean("reboot")) return s + " · signal lost, never lost power";
        return s + " · lost power" + (d.has("link") ? ", reconnected in " + secs(d.optLong("link")) : "");
    }

    static String secs(long ms) {
        if (ms < 60000) return String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
        long s = ms / 1000;
        if (s < 3600) return String.format(Locale.ROOT, "%d min %d s", s / 60, s % 60);
        return String.format(Locale.ROOT, "%d h %d min", s / 3600, s / 60 % 60);
    }

    static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /** What to say about a board right now. */
    synchronized String line(Board b, long now) {
        boolean recent = !b.drop.isEmpty() && now - b.dropAt < 60000;
        if (b.me) {
            if (err != null) return err;
            return recent ? b.drop : b.role + (group == null ? "" : " in " + group.optString("name"));
        }
        if (!asked) return "Looking…";
        if (!b.heard) return "Not heard yet";
        if (b.gone) return "Offline for " + clock(now - b.lastAt);
        if (recent) return b.drop;
        long s = (now - b.lastAt) / 1000;
        return (s < 2 ? "Connected" : "Heard " + s + " s ago") + (b.rssi != 0 ? " · " + b.rssi + " dBm" : "");
    }

    /** The same in a few words, for narrow places. */
    String brief(Board b, long now) {
        String s = line(b, now);
        int dot = s.startsWith("Back after") ? s.indexOf(" · ") : -1;
        return dot > 0 ? s.substring(0, dot) : s;
    }

    synchronized int colour(Board b) {
        if (b.me) return err == null ? GREEN : RED;
        return !asked || !b.heard ? GREY : b.gone ? RED : GREEN;
    }

    // ================= the card =================

    private static final class Row { Board b; TextView dot, name, line, time, label; }
    private final List<Row> rows = new ArrayList<>();
    private LinearLayout list;
    private Button keep;
    private TextView note;

    /** Adds the card to the page. Then call poll() from a worker and draw() from the screen refresh. */
    void card() {
        LinearLayout c = a.card();
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        c.addView(list);
        rows.clear();
        keep = a.button(c, "Keep Bluetooth open for 1 hour", v -> keepOpen());
        note = a.text(c, "", 12, false);
        note.setTextColor(Cine.DIM);
        note.setVisibility(android.view.View.GONE);
        draw();
    }

    private Row row(Board b) {
        Row r = new Row();
        r.b = b;
        LinearLayout l = new LinearLayout(a);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(0, 5 * a.dp, 0, 5 * a.dp);
        r.dot = a.text(l, "●", 12, true);
        r.dot.setPadding(0, 0, 10 * a.dp, 0);
        LinearLayout mid = new LinearLayout(a);
        mid.setOrientation(LinearLayout.VERTICAL);
        l.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        r.name = a.text(mid, b.name, 15, true);
        r.line = a.text(mid, "", 13, false);
        LinearLayout end = new LinearLayout(a);
        end.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = 10 * a.dp;
        l.addView(end, lp);
        r.time = a.text(end, "", 15, true);
        r.time.setGravity(Gravity.END);
        r.time.setFontFeatureSettings("tnum");
        r.label = a.text(end, "", 12, false);
        r.label.setGravity(Gravity.END);
        for (TextView t : new TextView[]{r.name, r.line, r.time, r.label}) t.setPadding(0, 0, 0, 0);
        r.line.setTextColor(Cine.DIM);
        r.label.setTextColor(Cine.DIM);
        ((LinearLayout.LayoutParams) r.time.getLayoutParams()).gravity = Gravity.END;
        ((LinearLayout.LayoutParams) r.label.getLayoutParams()).gravity = Gravity.END;
        list.addView(l);
        return r;
    }

    void draw() {
        if (list == null) return;
        long now = System.currentTimeMillis();
        List<Board> all;
        synchronized (this) { all = new ArrayList<>(boards.values()); }
        for (int i = rows.size(); i < all.size(); i++) rows.add(row(all.get(i)));
        boolean shut = false;
        for (Row r : rows) {
            Board b = r.b;
            r.dot.setTextColor(colour(b));
            r.line.setText(line(b, now));
            r.line.setTextColor(b.gone ? WARN : Cine.DIM);
            long left = b.bleEnd - now;
            String t = "", l = "";
            int col = Cine.TEXT;
            if (old || b.ble < 0 || (!b.me && (!b.heard || b.gone))) { /* nothing to say */ }
            else if (b.ble == OPEN) { t = b.me && a.viaBle() ? "Connected" : "Open"; l = "Bluetooth"; }
            else if (b.ble == 0 || left <= 0) { t = b.lock ? "Locked" : "Closed"; l = "Bluetooth"; col = Cine.DIM; shut |= !b.lock; }
            else { t = clock(left + 999); l = "Bluetooth left"; if (left < 120000) col = WARN; }
            r.time.setText(t);
            r.time.setTextColor(col);
            r.label.setText(l);
        }
        keep.setVisibility(old || !asked ? android.view.View.GONE : android.view.View.VISIBLE);
        if (old) say("Update this board's firmware to see Bluetooth timers and dropouts here.");
        else if (shut && note.getVisibility() != android.view.View.VISIBLE) say("Closed: tap above to open it again, or switch the board off and on.");
    }

    private void say(String s) {
        note.setText(s);
        note.setVisibility(android.view.View.VISIBLE);
    }

    private void keepOpen() {
        a.bg.execute(() -> {
            String m;
            try {
                JSONObject r = a.node.send(new JSONObject().put("cmd", "ble_keep").put("min", 60), 2000);
                if (r == null) m = "No answer from the board.";
                else if (!r.optBoolean("ok")) m = r.optString("error");
                else {
                    m = r.optBoolean("here") ? "Open for an hour" : "This board has its pairing lock on, so it stays shut";
                    m += r.optBoolean("group") ? (r.optBoolean("here") ? " on every board that can hear this one. Boards with the pairing lock on ignore it." : ". The others were asked to open.")
                            : ". This group isn't encrypted, so the other boards can't be told.";
                }
            } catch (Exception e) { m = "Couldn't reach the board: " + e.getMessage(); }
            final String fm = m;
            a.runOnUiThread(() -> { if (list != null && list.isAttachedToWindow()) say(fm); });
        });
    }

    boolean encrypted() { return encrypt; }
}
