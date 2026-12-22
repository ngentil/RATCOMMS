package app.ratcomms;

import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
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
    private static final int GREEN = 0xFF22C55E, RED = 0xFFEF4444, GREY = 0xFF5E5B57, WARN = 0xFFF0B35A, BLE_BLUE = 0xFF7DB2FF;

    /** One board as last reported. Times are kept as phone time, so they count on smoothly between reports. */
    static final class Board {
        String node, name, role = "";
        boolean me, heard, gone, lock;
        String fw = "";                            // as the phone last saw it (the connected board: right now)
        long lastAt;                               // when it was last heard
        long bleEnd;                               // when its Bluetooth closes (if 0 < ble < OPEN)
        int ble = -1;                              // -1 = its firmware doesn't say
        int rssi;
        String drop = "";                          // "Back after 18.2 s · ..." for a while after a dropout
        boolean lr;                                // it sends in ESP-NOW long range mode (firmware 0.31.0)
        long dropAt;
        long offAt;                                // asked to turn its Bluetooth off then (0 = not)
        boolean airKnown, air;                     // its firmware says whether Bluetooth is really on air, and it is (0.32.0)
        long faultSince;                           // timer running but not on air since then (0 = it isn't)
        long keepAt;                               // asked to keep Bluetooth open (or turn it off) then, waiting for its own answer (0 = not)
        boolean askOff;                            // ...and the ask was to turn it off
        int keepWant = 3600;                       // ...for this many seconds
        String keepSaid;                           // the answer, once there is one
        boolean offCap, wifiOff, bleTimed;         // takes radios off for a time; its Wi-Fi / Bluetooth is off for a time (0.37.0, item 32)
        boolean btlink, onBtlink;                  // can use the Bluetooth link; is on it now (0.37.0, item 30)
    }

    private final MainActivity a;
    private final String me;
    private final JSONObject group;
    private final Map<String, Board> boards = new LinkedHashMap<>();
    /** A partner the connected board says hasn't come back (missing partner alert, firmware 0.29.0). */
    static final class Miss { String node, name; long ms; boolean never, inGroup; }
    private volatile List<Miss> missing = new ArrayList<>();
    private volatile long missingAt;
    volatile int missingMin = -1;                  // the board's alert time, minutes (0 = off, -1 = its firmware doesn't say)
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
        if (x != null) b.fw = x.optString("fw");
        if (node.equalsIgnoreCase(me)) b.fw = a.info.optString("fw");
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
        if (m != null) {
            Board b = board(me);
            bluetooth(b, m, now);
            JSONObject ro = m.optJSONObject("radio_off");
            b.offCap = ro != null;
            b.wifiOff = ro != null && ro.optInt("wifi") > 0;
            b.bleTimed = ro != null && ro.optInt("ble") > 0;
            JSONObject bt = m.optJSONObject("btlink");
            b.btlink = bt != null && bt.optBoolean("can");
            b.onBtlink = bt != null && bt.optBoolean("on");
            meNow = m;
        }
        JSONArray ps = r.optJSONArray("partners");
        for (int i = 0; ps != null && i < ps.length(); i++) {
            JSONObject x = ps.optJSONObject(i);
            Board b = board(x.optString("node"));
            b.heard = true;
            b.gone = x.optBoolean("gone");
            b.lastAt = now - x.optLong("age");
            b.rssi = x.optInt("rssi");
            b.lr = x.optBoolean("lr");
            b.offCap = x.optBoolean("radio_off");
            b.wifiOff = x.optBoolean("wifi_off");
            b.bleTimed = x.optBoolean("ble_timed");
            b.btlink = x.optBoolean("btlink");
            b.onBtlink = x.optBoolean("on_btlink");
            bluetooth(b, x, now);
        }
        missingMin = m == null ? -1 : m.optInt("missing_min", -1);
        List<Miss> ms = new ArrayList<>();
        JSONArray mi = r.optJSONArray("missing");
        for (int i = 0; mi != null && i < mi.length(); i++) {
            JSONObject x = mi.optJSONObject(i);
            Miss k = new Miss();
            k.node = x.optString("node");
            k.inGroup = group != null && Store.boardIn(group, k.node) != null;
            k.name = board(k.node).name;
            k.ms = x.optLong("ms");
            k.never = x.optBoolean("never");
            ms.add(k);
        }
        missing = ms;
        missingAt = now;
        if (group != null) seen(ms, now);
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
        b.airKnown = x.optBoolean("air_known");
        b.air = x.optBoolean("air");
        if (BleState.show(b.ble, b.airKnown, b.air) != BleState.FAULT) b.faultSince = 0;
        else if (b.faultSince == 0) b.faultSince = now;
        long end = now + b.ble * 1000L;
        if (Math.abs(end - b.bleEnd) > 1500) b.bleEnd = end;   // whole seconds jitter: don't make the clock twitch
    }

    /** Kept for the group page: what this board said, and when. */
    private void seen(List<Miss> ms, long now) {
        try {
            JSONArray l = new JSONArray();
            for (Miss k : ms) l.put(new JSONObject().put("node", k.node).put("name", k.name).put("ms", k.ms).put("never", k.never));
            a.missingSeen.put(group.optString("id"), new JSONObject().put("at", now).put("from", board(me).name).put("list", l));
        } catch (Exception ignored) {}
    }

    volatile JSONObject meNow;   // what the connected board said about itself last time (its light, Bluetooth)

    /** A dropout in words: how long, why, and how long linking up again took. */
    static String said(JSONObject d) {
        String s = "Back after " + secs(d.optLong("out"));
        if (!d.optBoolean("reboot")) return s + " · signal lost, never lost power";
        return s + " · " + StartCheck.startedBy(d.optString("why")) + (d.has("link") ? ", reconnected in " + secs(d.optLong("link")) : "");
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
        return (s < 2 ? "Connected" : "Heard " + s + " s ago") + (b.rssi != 0 ? " · " + b.rssi + "\u00A0dBm" : "") + (b.lr ? " · long range" : "");
    }

    /** The same in a few words, for narrow places. */
    String brief(Board b, long now) {
        if (asked && err == null && b.heard && !b.gone && b.rssi != 0 && now - b.lastAt < 2000 && now - b.dropAt > 60000) return b.rssi + "\u00A0dBm";
        String s = line(b, now);
        int dot = s.startsWith("Back after") ? s.indexOf(" · ") : -1;
        return dot > 0 ? s.substring(0, dot) : s;
    }

    synchronized int colour(Board b) {
        if (b.me) return err == null ? GREEN : RED;
        return !asked || !b.heard ? GREY : b.gone ? RED : GREEN;
    }

    // ================= missing partner alert, at the top of the board's page =================

    private LinearLayout missCard, missStop;
    private TextView missText;
    private String missShown = "";

    /** Adds the (hidden until needed) alert card. Call before card(); draw() fills it. */
    void missingCard() {
        missCard = a.card();
        missCard.setBackground(Cine.box(0xFF1F1810, 0x99D9A35B, 8 * a.dp, Math.max(1, a.dp / 2 + 1)));
        a.text(missCard, "A partner board hasn't come back", 15, true).setTextColor(MainActivity.AMBER_TEXT);
        missText = a.text(missCard, "", 14, false);
        missText.setTextColor(0xFFF0C48A);
        TextView tip = a.text(missCard, "Switch that board off and on, or plug it in by USB so the app can restart it. "
                + "The warning stops by itself once it answers. It never switches anything.", 13, false);
        tip.setTextColor(Cine.DIM);
        missStop = new LinearLayout(a);
        missStop.setOrientation(LinearLayout.VERTICAL);
        missCard.addView(missStop);
        missCard.setVisibility(android.view.View.GONE);
    }

    private void drawMissing(long now) {
        if (missCard == null) return;
        List<Miss> ms = missing;
        if (ms.isEmpty() || old) { missCard.setVisibility(android.view.View.GONE); missShown = ""; return; }
        missCard.setVisibility(android.view.View.VISIBLE);
        StringBuilder t = new StringBuilder(), key = new StringBuilder();
        for (Miss k : ms) {
            if (t.length() > 0) t.append("\n");
            t.append(GroupSet.missingLine(k.name, k.ms + (now - missingAt), k.never)).append('.');
            if (!k.inGroup) t.append(" It isn't in this group on this phone any more.");
            key.append(k.node).append(k.inGroup).append(';');
        }
        missText.setText(t);
        if (key.toString().equals(missShown)) return;
        missShown = key.toString();
        missStop.removeAllViews();
        for (Miss k : ms) {
            if (k.inGroup) continue;
            a.button(missStop, "Stop watching " + k.name, v -> forget(k));
        }
    }

    /** A board that was taken out of the group: this board stops watching it, until it's heard again. */
    private void forget(Miss k) {
        a.bg.execute(() -> {
            String e = null;
            try {
                JSONObject r = a.node.send(new JSONObject().put("cmd", "missing").put("forget", k.node), 2500);
                if (r == null) e = "No answer from the board.";
                else if (!r.optBoolean("ok")) e = r.optString("error") + ".";
            } catch (Exception x) { e = "Couldn't reach the board: " + x.getMessage(); }
            final String fe = e;
            a.runOnUiThread(() -> {
                if (list == null || !list.isAttachedToWindow()) return;
                say(fe != null ? fe : "This board stopped watching " + k.name + ".");
            });
        });
    }

    // ================= the card =================

    private static final class Row { Board b; TextView dot, name, line, time, label, why; LinearLayout acts; Button off, open; TextView keep; }
    private final List<Row> rows = new ArrayList<>();
    private LinearLayout list, txCard, rxCard;
    private TextView txHead, rxHead, note;

    /**
     * Where the card is (agreed with Nathan, 21 Dec 2026). HOME = the board page: each board's name, how it's doing and a few
     * words about its Bluetooth, nothing to tap. MENU = the Radio menu: the TX and the RXs in cards of their own, each board
     * with its own "Turn ... Bluetooth on" (for a time picked from 1 minute to 24 hours) and "off", and its name opens its
     * radio page. ONE = one board's radio page: the same two buttons for that board alone. Restart is in the Board menu.
     */
    static final int HOME = 0, MENU = 1, ONE = 2;
    private int mode = HOME;
    private String only;

    /** One board's Bluetooth, on its radio page. */
    void boardCard(String node) {
        only = node;
        board(node);
        card(ONE);
    }

    private TextView lastText() { return (TextView) a.page.getChildAt(a.page.getChildCount() - 1); }

    /** Adds the card (in the Radio menu, the TX and RX cards) to the page. Then call poll() from a worker and draw() from the screen refresh. */
    void card(int mode) {
        this.mode = mode;
        rows.clear();
        if (mode == MENU) {
            a.sub("TX");
            txHead = lastText();
            txCard = a.card();
            a.sub("RX");
            rxHead = lastText();
            rxCard = a.card();
            note = a.text(a.page, "", 13, false);
        } else {
            LinearLayout c = a.card();
            list = new LinearLayout(a);
            list.setOrientation(LinearLayout.VERTICAL);
            c.addView(list);
            note = a.text(c, "", 12, false);
        }
        note.setTextColor(Cine.DIM);
        note.setVisibility(android.view.View.GONE);
        draw();
    }

    /** A TX (or two-way board) goes in the TX card; everything else in the RX card. */
    static boolean isTx(Board b) { return b.role.contains("TX"); }

    /** "TX" when the group has one, else the board's name: what its buttons call it. */
    private String who(Board b) {
        if (!isTx(b)) return b.name;
        int n = 0;
        synchronized (this) { for (Board x : boards.values()) if (isTx(x)) n++; }
        return n == 1 ? "TX" : b.name;
    }

    private Row row(Board b) {
        Row r = new Row();
        r.b = b;
        LinearLayout parent = mode == MENU ? (isTx(b) ? txCard : rxCard) : list;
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
        if (mode == MENU) {   // tops the countdown back up, without the "on" button (Radio menu only)
            r.keep = a.flat(end, "Keep on 30 min", v -> keepOpen(b, KEEP_DEFAULT));
            r.keep.setTextSize(13);
            r.keep.setTextColor(Cine.AMBER);
            r.keep.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            r.keep.setPadding(8 * a.dp, 0, 0, 0);
            r.keep.setContentDescription("Keep " + who(b) + " Bluetooth on for 30 minutes");
            ((LinearLayout.LayoutParams) r.keep.getLayoutParams()).gravity = Gravity.END;
            r.keep.setVisibility(android.view.View.GONE);
        }
        for (TextView t : new TextView[]{r.name, r.line, r.time, r.label}) t.setPadding(0, 0, 0, 0);
        r.line.setTextColor(Cine.DIM);
        r.label.setTextColor(Cine.DIM);
        ((LinearLayout.LayoutParams) r.time.getLayoutParams()).gravity = Gravity.END;
        ((LinearLayout.LayoutParams) r.label.getLayoutParams()).gravity = Gravity.END;
        parent.addView(l);
        if (mode == MENU) {   // its name opens its own radio page (signal, channel, LoRa)
            l.setContentDescription(b.name + ", opens its radio page");
            l.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33D9A35B), null, Cine.box(0xFFFFFFFF, 0, 6 * a.dp, 0)));
            l.setOnClickListener(v -> new RadioPage(a, b.node).show());
        }
        r.acts = new LinearLayout(a);
        r.acts.setOrientation(LinearLayout.VERTICAL);
        r.acts.setPadding(22 * a.dp, 0, 0, 8 * a.dp);
        r.open = a.button(r.acts, "Turn " + who(b) + " Bluetooth on", v -> pickTime(b));
        r.off = a.button(r.acts, "Turn " + who(b) + " Bluetooth off", v -> turnOff(b));
        r.why = a.text(r.acts, "", 13, false);
        r.why.setTextColor(Cine.DIM);
        parent.addView(r.acts);
        r.acts.setVisibility(mode == HOME ? android.view.View.GONE : android.view.View.VISIBLE);
        return r;
    }

    void draw() {
        long now = System.currentTimeMillis();
        drawMissing(now);
        if (list == null && txCard == null) return;
        List<Board> all;
        synchronized (this) {
            all = new ArrayList<>();
            for (Board x : boards.values()) if (mode != ONE || x.node.equalsIgnoreCase(only)) all.add(x);
        }
        for (int i = rows.size(); i < all.size(); i++) rows.add(row(all.get(i)));
        boolean anyTx = false, anyRx = false;
        for (Row r : rows) {
            Board b = r.b;
            if (isTx(b)) anyTx = true; else anyRx = true;
            r.dot.setTextColor(colour(b));
            r.line.setText(line(b, now));
            r.line.setTextColor(b.gone ? WARN : Cine.DIM);
            long left = b.bleEnd - now;
            String t = "", l = "";
            int col = Cine.TEXT;
            int st = BleState.show(b.ble, b.airKnown, b.air);
            boolean fault = st == BleState.FAULT && b.faultSince > 0 && now - b.faultSince >= BleState.FAULT_GRACE_MS;
            if (old || b.ble < 0 || (!b.me && (!b.heard || b.gone))) { /* nothing to say */ }
            // Timer running but not broadcasting: a phone can't find it, so never "on".
            else if (fault) { t = "Not broadcasting"; l = "Bluetooth fault"; col = RED; }
            else if (st == BleState.FAULT) { t = "Starting…"; l = "Bluetooth"; col = Cine.DIM; }
            // Says "Bluetooth on" / "Bluetooth off": a bare "Closed" read like the gate was closed.
            else if (b.ble == OPEN) { t = "Bluetooth on"; l = b.me && a.viaBle() ? "Connected" : ""; }
            else if (b.ble == 0 && b.onBtlink) { t = "Bluetooth link"; l = "USB or interrupt sequence only"; col = Cine.DIM; }   // item 30: not "Bluetooth off"
            else if (b.ble == 0) { t = "Bluetooth off"; l = b.lock ? "Pairing lock on" : ""; col = Cine.DIM; }
            else if (left <= 0) { t = "Turning off…"; l = "Bluetooth"; col = Cine.DIM; }   // only "Bluetooth off" once the board says so
            else { t = clock(left + 999); l = "Bluetooth on for"; if (left < 120000) col = WARN; }
            if (mode == HOME) {   // a few words: the buttons are in the Radio menu
                boolean quiet = old || (!b.me && (!b.heard || b.gone));
                r.time.setVisibility(android.view.View.GONE);
                r.label.setText(quiet ? "" : b.ble == 0 && b.onBtlink ? "Bluetooth link: USB or interrupt sequence only" : Radios.bleShort(b.ble, b.airKnown, b.air, fault, left));
                r.label.setTextColor(fault ? RED : b.ble == 0 || st == BleState.FAULT ? Cine.DIM : left > 0 && left < 120000 ? WARN : BLE_BLUE);
                continue;
            }
            boolean mine = b.me && a.viaBle(), off = b.ble == 0;
            // Greyed out by what the board itself says, never by the last button tapped. Waiting for its answer: both.
            boolean known = b.me ? err == null : b.heard && !b.gone, waiting = asking.contains(b.node) || (b.keepAt > 0 && b.keepSaid == null);
            MainActivity.enable(r.off, !mine && BleState.canOff(known, waiting, st));
            MainActivity.enable(r.open, !lockHolds(b) && !mine && BleState.canOn(known, waiting, st, b.onBtlink));
            if (r.keep != null) {
                r.keep.setVisibility(BleState.canKeep(known, st, b.ble, left, KEEP_DEFAULT * 60000L) && !lockHolds(b) ? android.view.View.VISIBLE : android.view.View.GONE);
                r.keep.setEnabled(!waiting);
                r.keep.setAlpha(waiting ? 0.4f : 1f);
            }
            int bt = b.ble < 0 ? android.view.View.GONE : android.view.View.VISIBLE;   // its firmware doesn't say: nothing to turn on or off
            r.off.setVisibility(bt);
            r.open.setVisibility(bt);
            r.off.setText(b.offAt > 0 ? "Turning off…" : "Turn " + who(b) + " Bluetooth off");
            r.open.setText("Turn " + who(b) + " Bluetooth on");
            r.why.setText(fault ? "Its Bluetooth timer is running, but it isn't broadcasting, so a phone can't find it. The board tries to start it again "
                            + "by itself. If this stays, switch the board off and on."
                    : mine ? "Can't turn off Bluetooth while you're connected with it. Connect by USB to turn it off."
                    : lockHolds(b) ? "The pairing lock is on, so only its sequence opens Bluetooth. Update its firmware to " + Fw.KEEP_PAST_LOCK + " to turn it on from here too."
                    : b.lock && off ? "The pairing lock is on. Turning it on here still opens it."
                    : off ? "Off until it's next powered up, or until you turn it on here." : "");
            r.why.setVisibility(r.why.length() > 0 ? android.view.View.VISIBLE : android.view.View.GONE);
            if (b.offAt > 0 && (b.keepAt == 0 || b.keepSaid != null)) b.offAt = 0;   // answered: see the list under the buttons
            r.time.setText(t);
            r.time.setTextColor(col);
            r.label.setText(l);
        }
        if (mode == MENU) {
            int tx = anyTx ? android.view.View.VISIBLE : android.view.View.GONE, rx = anyRx ? android.view.View.VISIBLE : android.view.View.GONE;
            txHead.setVisibility(tx);
            txCard.setVisibility(tx);
            rxHead.setVisibility(rx);
            rxCard.setVisibility(rx);
        }
        keepAnswers(now);
        if (old) say("Update this board's firmware to see Bluetooth timers and dropouts here.");
    }

    /** Minutes to offer for "Turn ... Bluetooth on": 1 minute to 24 hours, 30 minutes picked to start with (Nathan, 21 Dec 2026). */
    static final int[] KEEP_MIN = {1, 5, 15, 30, 60, 120, 240, 480, 720, 1440};
    static final int KEEP_DEFAULT = 30;

    private void pickTime(Board b) {
        String[] names = new String[KEEP_MIN.length];
        int at = 0;
        for (int i = 0; i < KEEP_MIN.length; i++) {
            names[i] = GroupSet.duration(KEEP_MIN[i] * 60000L);
            if (KEEP_MIN[i] == KEEP_DEFAULT) at = i;
        }
        final int[] pick = {at};
        new android.app.AlertDialog.Builder(a).setTitle("Turn " + who(b) + " Bluetooth on for")
                .setSingleChoiceItems(names, at, (d, w) -> pick[0] = w)
                .setPositiveButton("Turn on", (d, w) -> keepOpen(b, KEEP_MIN[pick[0]]))
                .setNegativeButton("Cancel", null).show();
    }

    private void say(String s) {
        if (note == null) return;
        note.setText(s);
        note.setVisibility(android.view.View.VISIBLE);
    }

    /** Turns Bluetooth off until the next power-up: one board, or (null) all of them. It only counts as off once the board says so. */
    private void turnOff(Board b) {
        boolean others = a.viaBle();
        String who = b != null ? b.name : others ? "every other board" : "every board";
        a.confirm("Turn " + (b != null ? who(b) : "Bluetooth") + (b != null ? " Bluetooth off?" : " off?"), "On " + who + ". Its Bluetooth radio shuts down completely. Phones can't connect by Bluetooth until it's next powered up, or you turn it on here. "
                + "Switches keep working, and so does a long test.", () -> { if (b != null) asking.add(b.node); draw(); a.bg.execute(() -> {
            String e = null;
            try {
                JSONObject q = new JSONObject().put("cmd", "ble_off");
                if (b != null) q.put("node", b.node); else q.put("all", true);
                JSONObject r = a.node.send(q, 2500);
                if (r == null) e = "No answer from the board.";
                else if (!r.optBoolean("ok")) e = r.optString("error").equals("unknown command") ? "Update this board's firmware to turn Bluetooth off from here." : r.optString("error") + ".";
            } catch (Exception x) { e = "Couldn't reach the board: " + x.getMessage(); }
            final String fe = e;
            a.runOnUiThread(() -> {
                if (b != null) asking.remove(b.node);
                if (note == null || !note.isAttachedToWindow()) return;
                if (fe != null) { say(fe); draw(); return; }
                long now = System.currentTimeMillis();
                synchronized (this) {
                    for (Board x : boards.values()) { x.keepAt = 0; x.keepSaid = null; }
                    for (Board x : boards.values()) {
                        if (!(x == b || (b == null && x.heard && !x.gone && x.ble != 0 && !(x.me && others)))) continue;
                        x.offAt = now;
                        x.keepAt = now;      // each one confirms by name once its radio is really shut down
                        x.askOff = true;
                    }
                }
                keeping = true;
                keepAnswers(now);
            });
        }); });
    }

    private final java.util.Set<String> asking = new java.util.HashSet<>();   // boards a Bluetooth command is on its way to (screen thread only)
    private boolean keeping;          // answers to "Turn ... Bluetooth on" still coming in

    /**
     * Asks another board to restart, through the connected one (firmware 0.33.0: reboot_node, then rebootstat for its answer).
     * Only boards of the group can ask, and the far board only obeys one it has heard from since it powered up. From the
     * Board menu's Restart a board (BoardHome). Call from a worker thread.
     */
    static String restartAsk(MainActivity a, String node, String name) throws Exception {
        JSONObject r = a.node.send(new JSONObject().put("cmd", "reboot_node").put("node", node), 2500);
        if (r == null) return "No answer from the board you're connected to.";
        if (!r.optBoolean("ok")) return r.optString("error").equals("unknown command")
                ? "Update this board's firmware to restart other boards from here." : r.optString("error") + ".";
        long until = System.currentTimeMillis() + 9000;   // 15 tries over normal wireless, or 4 over LoRa
        while (System.currentTimeMillis() < until) {
            Thread.sleep(300);
            JSONObject s = a.node.send(new JSONObject().put("cmd", "rebootstat"), 2000);
            if (s == null || !node.equalsIgnoreCase(s.optString("node"))) continue;
            if (s.optBoolean("got")) return name + " is restarting. Its outputs come back in a few seconds.";
            if (!s.optBoolean("waiting")) break;
        }
        return "No answer from " + name + ", so it didn't restart. It may be out of range, or need firmware 0.33.0 or newer to be restarted from here.";
    }

    /** The boards it can reach right now (heard, not gone), this one first: names by node. For Restart a board. */
    synchronized java.util.LinkedHashMap<String, String> reachable(long now) {
        java.util.LinkedHashMap<String, String> m = new java.util.LinkedHashMap<>();
        for (Board b : boards.values()) if (b.me || (asked && err == null && b.heard && !b.gone)) m.put(b.node, b.name);
        return m;
    }

    /**
     * One board, for this many minutes (1 to 1440; firmware before 0.35.0 takes at most 60). It only counts as on once its own
     * check-in says it's really broadcasting (firmware 0.32.0): it gets a line by name, never just "Asked".
     */
    private void keepOpen(Board b, int minutes) {
        final boolean shortOnly = Fw.older(a.info.optString("fw"), BleState.DAY_FW);
        final int min = shortOnly ? Math.min(60, minutes) : minutes;
        if (b != null) asking.add(b.node);
        draw();
        a.bg.execute(() -> {
            String m = null;
            boolean group = false;
            try {
                JSONObject q = new JSONObject().put("cmd", "ble_keep").put("min", min);
                if (b != null) q.put("node", b.node);
                JSONObject r = a.node.send(q, 2000);
                if (r == null) m = "No answer from the board.";
                else if (!r.optBoolean("ok")) m = r.optString("error");
                else group = r.optBoolean("group");
            } catch (Exception e) { m = "Couldn't reach the board: " + e.getMessage(); }
            final String fm = m;
            final boolean fg = group;
            a.runOnUiThread(() -> {
                if (b != null) asking.remove(b.node);
                if (note == null || !note.isAttachedToWindow()) return;
                if (fm != null) { keeping = false; say(fm); draw(); return; }
                long now = System.currentTimeMillis();
                synchronized (this) {
                    for (Board x : boards.values()) { x.keepAt = 0; x.keepSaid = null; }
                    for (Board x : boards.values()) {
                        if (b != null && x != b) continue;
                        x.keepAt = now;
                        x.askOff = false;
                        x.keepWant = min * 60;
                        // Not encrypted: only the connected board itself can be told.
                        if (!x.me && !fg) x.keepSaid = x.name + ": this group isn't encrypted, so it can't be told. Plug it in to open it";
                    }
                }
                keeping = true;
                keepAnswers(now);
                if (shortOnly && minutes > 60) Toast.makeText(a, "The board you're connected to stops at 1 hour until its firmware is updated to " + BleState.DAY_FW + ".", Toast.LENGTH_LONG).show();
            });
        });
    }

    /** Fills in each board's answer as its check-ins come in, and shows them all under the buttons. */
    private void keepAnswers(long now) {
        if (!keeping || note == null) return;
        StringBuilder t = new StringBuilder();
        boolean waiting = false, meKnows = meNow != null && meNow.optBoolean("air_known");
        synchronized (this) {
            for (Board x : boards.values()) {
                if (x.keepAt == 0) continue;
                if (x.keepSaid == null) {
                    boolean seen = x.me || (x.heard && !x.gone);
                    x.keepSaid = x.askOff ? BleState.afterOff(x.name, seen ? x.ble : -1, x.airKnown, x.air, meKnows, now - x.keepAt)
                            : BleState.afterKeep(x.name, lockHolds(x), seen ? x.ble : -1, x.airKnown, x.air, meKnows, now - x.keepAt, x.keepWant);
                }
                if (t.length() > 0) t.append('\n');
                if (x.keepSaid == null) { waiting = true; t.append(x.name).append(x.askOff ? ": waiting for it to say its radio is off…" : ": waiting for it to say it's on…"); }
                else t.append(x.keepSaid).append('.');
            }
        }
        if (!waiting) keeping = false;
        say(t.toString());
    }

    boolean encrypted() { return encrypt; }

    /** Its pairing lock keeps Bluetooth shut even after Keep open: only on firmware older than 0.34.1. */
    static boolean lockHolds(Board b) { return b.lock && Fw.older(b.fw, Fw.KEEP_PAST_LOCK); }
}
