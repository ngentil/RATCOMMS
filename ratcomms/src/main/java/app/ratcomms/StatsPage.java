package app.ratcomms;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Board stats: what's on right now (inputs, outputs, partners: what Live status used to show), how the board is doing (uptime, temperature, restarts and why, memory), how its links are
 * doing (signal from each partner, messages, answers), and lifetime totals kept on the board. The phone
 * also keeps a short history each time it looks, because the board only keeps totals.
 */
class StatsPage extends LivePage {
    StatsPage(MainActivity a) { super(a); }

    private volatile JSONObject last, nowSt;
    private volatile String nowErr;
    private volatile String err;
    private volatile JSONArray drops;
    private volatile boolean refresh = true, reset;

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title("Board stats");
        final TextView right = section("Right now"), health = section("Health"), link = section("Link"), drop = section("Dropouts (newest first)"), board = section("Board"), rst = section("Restarts (newest first)");
        LinearLayout row = new LinearLayout(a);
        a.button(row, "Refresh", v -> refresh = true).setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.button(row, "Reset counters", v -> a.confirm("Reset the counters?", "Starts this power-up's message counts again, "
                + "for a fresh test. Lifetime totals stay.", () -> { reset = true; refresh = true; }))
                .setLayoutParams(new LinearLayout.LayoutParams(0, 48 * a.dp, 1));
        a.page.addView(row);
        final TextView hist = a.text(a.page, "", 12, false);
        hist.setAlpha(0.6f);
        a.back(() -> a.boardPage());
        work(() -> {
            long next = 0;
            while (running) {
                long now = System.currentTimeMillis();
                if (refresh || now >= next) {
                    boolean first = last == null;
                    try {   // what's on right now: every firmware answers this, even ones too old for stats
                        JSONObject r = a.node.send(new JSONObject().put("cmd", "status"), a.viaBle() ? 5000 : 2500);
                        if (r == null) nowErr = "No answer from the board.";
                        else { nowErr = null; nowSt = r; }
                    } catch (Exception e) { nowErr = e.getMessage(); }
                    try {
                        JSONObject q = new JSONObject().put("cmd", "stats");
                        if (reset) q.put("reset", true);
                        JSONObject r = a.node.send(q, a.viaBle() ? 5000 : 2500);
                        if (r == null) err = "No answer from the board.";
                        else if (!r.optBoolean("ok")) err = r.optString("error").contains("unknown") ? "This board needs newer firmware for stats." : r.optString("error");
                        else {
                            err = null;
                            JSONObject dr = a.node.send(new JSONObject().put("cmd", "drops"), a.viaBle() ? 5000 : 2500);
                            drops = dr != null && dr.optBoolean("ok") ? dr.optJSONArray("drops") : null;
                            last = r;
                            if (first) keep(r);
                        }
                    } catch (Exception e) { err = e.getMessage(); }
                    reset = false;
                    refresh = false;
                    next = now + 5000;
                }
                sleep(100);
            }
        });
        every(500, () -> {
            JSONObject n = nowSt;
            right.setText(n != null ? rightNow(n) : nowErr != null ? nowErr : "Reading…");
            JSONObject s = last;
            if (err != null && s == null) { health.setText(err); return; }
            if (s == null) { health.setText("Reading…"); return; }
            health.setText(health(s));
            link.setText(link(s));
            drop.setText(dropouts(drops));
            board.setText(board(s));
            rst.setText(restarts(s));
            hist.setText("This phone has kept " + history(a.info.optString("node")).length() + " snapshots of this board.");
        });
    }

    /** Inputs, outputs and partners as the board has them now (the old Live status page). */
    private String rightNow(JSONObject fr) {
        StringBuilder b = new StringBuilder();
        b.append(fr.optBoolean("fault") ? "⚠ A board it listens to is missing" : "All good");
        JSONArray l = fr.optJSONArray("inputs");
        for (int i = 0; l != null && i < l.length(); i++)
            b.append("\nInput ").append(l.optJSONObject(i).optInt("ch")).append(": ").append(l.optJSONObject(i).optBoolean("active") ? "ON" : "off");
        l = fr.optJSONArray("outputs");
        for (int i = 0; l != null && i < l.length(); i++)
            b.append("\nOutput ").append(l.optJSONObject(i).optInt("ch")).append(": ").append(l.optJSONObject(i).optBoolean("on") ? "ON" : "off")
                    .append(l.optJSONObject(i).optBoolean("wait") ? ", starter held back (engine running, or its running signal is missing)" : "");
        l = fr.optJSONArray("peers");
        for (int i = 0; l != null && i < l.length(); i++) {
            JSONObject pe = l.optJSONObject(i);
            String st = !pe.optBoolean("online") ? "NOT HEARD" : pe.has("live") && !pe.optBoolean("live") ? "heard, handshake pending" : "online";
            b.append("\nBoard ").append(name(pe.optString("node"))).append(": ").append(st);
        }
        JSONObject ak = fr.optJSONObject("acks");
        if (ak != null && ak.optLong("sent") > 0)
            b.append("\nSwitch presses answered by a receiver: ").append(ak.optLong("answered")).append(" of ").append(ak.optLong("sent"))
                    .append(ak.optLong("resends") > 0 ? " (" + ak.optLong("resends") + " sent again)" : "");
        if (fr.has("ghost")) b.append("\n").append(ComboPage.ghostName(a.info.optString("node"), a.store)).append(": ")
                .append("open".equals(fr.optString("ghost")) ? "unlocked, " + fr.optLong("ghost_left") + " s left" : "locked");
        if (fr.has("pair_left")) b.append("\nPairing open: ").append(fr.optLong("pair_left")).append(" s left");
        return b.toString();
    }

    private String name(String nid) {
        JSONObject g = a.store.groupOf(nid), bd = g == null ? null : Store.boardIn(g, nid);
        return bd != null ? bd.optString("name") + " (" + nid + ")" : nid;
    }

    private TextView section(String name) {
        LinearLayout c = a.card();
        a.text(c, name, 16, true);
        return a.text(c, "", 14, false);
    }

    static String dur(long s) {
        if (s < 120) return s + " s";
        if (s < 7200) return (s / 60) + " min";
        if (s < 172800) return String.format(Locale.ROOT, "%.1f h", s / 3600.0);
        return String.format(Locale.ROOT, "%.1f days", s / 86400.0);
    }

    private static String why(String w) {
        switch (w) {
            case "power": return "power on (or power was cut)";
            case "brownout": return "brownout: the supply voltage dipped";
            case "crash": return "crash";
            case "froze": return "froze, restarted by the watchdog";
            case "restart": return "restarted (update, settings or the app)";
            case "reset pin": return "reset button or pin";
            default: return w;
        }
    }

    private String health(JSONObject s) {
        StringBuilder b = new StringBuilder();
        b.append("Up for ").append(dur(s.optLong("uptime"))).append('\n');
        b.append(String.format(Locale.ROOT, "Chip temperature %.0f °C (hottest this run %.0f, ever %.0f)\n",
                s.optDouble("temp"), s.optDouble("temp_max_run"), s.optDouble("temp_max")));
        b.append("Powered up ").append(s.optLong("boots")).append(" times");
        JSONArray r = s.optJSONArray("restarts");
        if (r != null && r.length() > 0) b.append(". Last time: ").append(why(r.optJSONObject(r.length() - 1).optString("why")));
        b.append('\n');
        b.append(String.format(Locale.ROOT, "Free memory %d KB (lowest %d KB)", s.optLong("heap") / 1024, s.optLong("heap_min") / 1024));
        b.append("\nThe chip reads warmer than the air around it.");
        return b.toString();
    }

    private String link(JSONObject s) {
        StringBuilder b = new StringBuilder();
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        JSONArray ps = s.optJSONArray("partners");
        if (ps == null || ps.length() == 0) b.append("No partner boards heard yet.\n");
        for (int i = 0; ps != null && i < ps.length(); i++) {
            JSONObject p = ps.optJSONObject(i);
            String node = p.optString("node");
            JSONObject bd = g == null ? null : Store.boardIn(g, node);
            String name = bd == null ? "Board" : bd.optString("name");
            b.append("● ").append(name).append(" (").append(LinkTest.shortId(node)).append(")\n   ")
                    .append(p.optInt("rssi")).append(" dBm, weakest ").append(p.optInt("worst"))
                    .append("  ·  heard ").append(String.format(Locale.ROOT, "%.0f s ago", p.optDouble("age")))
                    .append("  ·  ").append("lora".equals(p.optString("via")) ? "LoRa" : "ESP-NOW");
            if (p.has("snr")) b.append(String.format(Locale.ROOT, " (SNR %.0f dB)", p.optDouble("snr")));
            b.append('\n');
        }
        JSONObject c = s.optJSONObject("counts"), l = s.optJSONObject("life");
        if (c != null) {
            int ev = c.optInt("events"), ans = c.optInt("answered");
            b.append("\nSince power-up (or reset): sent ").append(c.optLong("sent")).append(", received ").append(c.optLong("recv"))
                    .append("\nSwitch changes answered: ").append(ans).append(" of ").append(ev)
                    .append(ev > 0 ? String.format(Locale.ROOT, " (%.0f%%)", 100.0 * ans / ev) : "")
                    .append(", resent ").append(c.optLong("resent")).append(", lost ").append(c.optLong("lost"));
        }
        if (l != null) b.append("\nLifetime: sent ").append(l.optLong("sent")).append(", received ").append(l.optLong("recv"))
                .append(", resent ").append(l.optLong("resent")).append(", lost ").append(l.optLong("lost"));
        b.append("\nLink: ").append(s.optString("link")).append(s.optBoolean("cable") ? " + cable" : "");
        return b.toString();
    }

    private String board(JSONObject s) {
        StringBuilder b = new StringBuilder();
        b.append("Firmware ").append(s.optString("fw")).append("  ·  ").append(Boards.discreet ? Product.NAME + " module" : s.optString("board"))
                .append("\nID ").append(s.optString("node")).append(" (").append(LinkTest.shortId(s.optString("node"))).append(")")
                .append("\nRunning time, lifetime: ").append(dur(s.optLong("life_s")))
                .append("\nSettings saved ").append(s.optLong("cfg_saves")).append(" times");
        if (s.has("cfg_age_s")) b.append(", last ").append(dur(s.optLong("cfg_age_s"))).append(" of running ago");
        b.append("\nBluetooth connections: ").append(s.optLong("ble")).append(" this run, ").append(s.optLong("ble_life")).append(" lifetime");
        // Firmware 0.32.0: Bluetooth meant to be on but not broadcasting, so the board started it again.
        if (s.has("ble_fix")) b.append("\nBluetooth not broadcasting, started again by itself: ").append(s.optLong("ble_fix")).append(" this run")
                .append(s.optBoolean("ble_stuck") ? ". It has stopped trying: switch the board off and on" : "");
        return b.toString();
    }

    private String dropouts(JSONArray d) {
        if (d == null) return "This board needs newer firmware to time dropouts.";
        if (d.length() == 0) return "None yet.";
        long min = Long.MAX_VALUE, max = 0, sum = 0;
        int n = 0;
        StringBuilder b = new StringBuilder();
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        for (int i = d.length() - 1; i >= 0; i--) {
            JSONObject x = d.optJSONObject(i);
            if (x.has("link")) { long l = x.optLong("link"); min = Math.min(min, l); max = Math.max(max, l); sum += l; n++; }
            JSONObject bd = g == null ? null : Store.boardIn(g, x.optString("node"));
            String name = x.optBoolean("self") ? "This board" : bd == null ? "Board " + LinkTest.shortId(x.optString("node")) : bd.optString("name");
            b.append(name).append(", ").append(dur(x.optLong("ago"))).append(" ago\n   ").append(GroupLive.said(x)).append('\n');
        }
        String top = n == 0 ? "" : "Reconnecting after a power cut: fastest " + GroupLive.secs(min) + ", average " + GroupLive.secs(sum / n) + ", slowest " + GroupLive.secs(max) + "\n\n";
        return top + b.toString().trim();
    }

    private static String restarts(JSONObject s) {
        JSONArray r = s.optJSONArray("restarts");
        if (r == null || r.length() == 0) return "None recorded yet.";
        StringBuilder b = new StringBuilder();
        java.util.Map<String, Integer> count = new java.util.LinkedHashMap<>();
        for (int i = r.length() - 1; i >= 0; i--) {
            JSONObject x = r.optJSONObject(i);
            String w = x.optString("why");
            count.put(w, count.containsKey(w) ? count.get(w) + 1 : 1);
            b.append(why(w)).append(x.optLong("run_s") > 0 ? " after " + dur(x.optLong("run_s")) : "").append('\n');
        }
        StringBuilder t = new StringBuilder("Of the last ").append(r.length()).append(": ");
        int k = 0;
        for (java.util.Map.Entry<String, Integer> e : count.entrySet()) t.append(k++ > 0 ? ", " : "").append(e.getKey()).append(" ×").append(e.getValue());
        return t.append("\n\n").append(b).toString().trim();
    }

    // ---------- the phone's own copy ----------

    private SharedPreferences prefs() { return a.getSharedPreferences("ratcomms_stats", Context.MODE_PRIVATE); }

    private JSONArray history(String node) {
        try { return new JSONArray(prefs().getString(node, "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    /** One snapshot each time the stats are opened; the last 200 kept. */
    private void keep(JSONObject s) {
        try {
            String node = s.optString("node");
            JSONArray h = history(node), out = new JSONArray();
            for (int i = Math.max(0, h.length() - 199); i < h.length(); i++) out.put(h.get(i));
            JSONObject x = new JSONObject().put("t", System.currentTimeMillis()).put("life_s", s.optLong("life_s"))
                    .put("boots", s.optLong("boots")).put("temp_max", s.optDouble("temp_max")).put("heap_min", s.optLong("heap_min"))
                    .put("life", s.optJSONObject("life")).put("restarts", s.optJSONArray("restarts"));
            out.put(x);
            prefs().edit().putString(node, out.toString()).apply();
        } catch (Exception ignored) {}
    }
}
