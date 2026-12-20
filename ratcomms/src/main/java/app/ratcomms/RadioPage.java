package app.ratcomms;

import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Radio menu (agreed 20 Dec 2026): everything radio for the board you're connected to and every board it talks to.
 * The menu lists the boards (this one first) with their Bluetooth, and Bluetooth for all of them. Each board's own page
 * has its Bluetooth, its signal, the group's normal wireless channel and long range mode, and LoRa on boards that have it.
 * Channel and long range are the whole group's: a change goes to every board at once (firmware 0.34.0, Radios), so
 * boards can't lose each other. Encryption and the pairing lock stay on the Security page; restarting stays on the
 * Board menu (this board) and the board page's list (other boards).
 */
final class RadioPage extends LivePage {
    private final String node;   // null = the menu
    private GroupLive live;
    private TextView signal, mode, change;
    private Button chanBtn, lrBtn;
    private volatile boolean moving;

    RadioPage(MainActivity a, String node) { super(a); this.node = node; }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        live = new GroupLive(a);
        if (node == null) menu();
        else board();
        work(() -> { while (running) { live.poll(); for (int i = 0, n = a.viaBle() ? 40 : 20; i < n && running; i++) sleep(50); } });
        every(250, this::draw);
    }

    private JSONObject group() { return a.store.groupOf(a.info.optString("node")); }

    private void menu() {
        a.title("Radio");
        TextView t = a.text(a.page, "Every board in the group, starting with the one you're connected to" + (a.viaBle() ? " by Bluetooth." : " by USB."), 14, false);
        t.setTextColor(Cine.DIM);
        t.setPadding(0, 0, 0, 10 * a.dp);
        live.card(GroupLive.MENU);
        wirelessCard(null);
        a.back(a::boardPage);
    }

    private void board() {
        String me = a.info.optString("node");
        boolean mine = me.equalsIgnoreCase(node);
        JSONObject g = group(), rec = g == null ? null : Store.boardIn(g, node);
        GroupLive.Board b = live.get(node);
        a.title(b != null ? b.name : rec != null && !rec.optString("name").isEmpty() ? rec.optString("name") : "Board " + LinkTest.shortId(node));
        TextView t = a.text(a.page, mine ? "The board you're connected to." : "Reached through the board you're connected to.", 14, false);
        t.setTextColor(Cine.DIM);
        t.setPadding(0, 0, 0, 10 * a.dp);

        a.sub("Bluetooth");
        live.boardCard(node);

        a.sub("Normal wireless");
        wirelessCard(node);

        boolean lora = mine ? BoardHome.useLora(a.info.optJSONObject("config")) : Radios.usesLora(g, rec);
        if (lora) {
            a.sub("LoRa");
            LinearLayout c = a.card();
            JSONObject cfg = a.info.optJSONObject("config");
            JSONObject lo = mine && cfg != null && cfg.optJSONObject("lora") != null ? cfg.optJSONObject("lora") : g == null ? null : g.optJSONObject("lora");
            a.pair(c, "Settings", Radios.loraWords(lo));
            if (mine && !a.info.optString("lora").isEmpty()) a.pair(c, "Radio chip", a.info.optString("lora"));
            TextView n = a.text(c, "Set when the group was set up, the same on every LoRa board in it.", 12, false);
            n.setTextColor(Cine.DIM);
        }
        a.back(() -> new RadioPage(a, null).show());
    }

    /** Signal (one board), the group's channel and long range mode, and the buttons that change them for everyone. */
    private void wirelessCard(String one) {
        JSONObject cfg = a.info.optJSONObject("config"), g = group();
        LinearLayout c = a.card();
        if (one != null) {
            signal = a.text(c, "", 15, true);
            mode = a.text(c, "", 13, false);
            mode.setTextColor(Cine.DIM);
        } else a.text(c, "For the whole group", 15, true);
        boolean espnow = cfg == null || !"lora".equals(cfg.optString("link")) && !"none".equals(cfg.optString("link"));
        if (!espnow) {
            a.text(c, "The board you're connected to doesn't use normal wireless, so its channel and long range can't be changed from here.", 13, false).setTextColor(Cine.DIM);
            return;
        }
        int ch = cfg == null ? Radios.channel(g) : cfg.optInt("channel", Radios.channel(g));
        boolean lr = cfg != null && cfg.optBoolean("lr");
        a.pair(c, "Channel", String.valueOf(ch));
        a.pair(c, "Long range", lr ? "On" : "Off");
        TextView n = a.text(c, "Channel and long range are the same on every board. A change goes to all of them at once, so they can't lose each other.", 12, false);
        n.setTextColor(Cine.DIM);
        chanBtn = a.button(c, "Change channel", v -> pickChannel(ch));
        String not = GroupSet.lrNotHere(g);
        lrBtn = a.button(c, lr ? "Turn long range off" : "Turn long range on", v -> askLr(!lr));
        if (not != null) {
            lrBtn.setVisibility(android.view.View.GONE);
            a.text(c, "Long range: " + not, 12, false).setTextColor(Cine.DIM);
        }
        change = a.text(c, "", 13, false);
        change.setVisibility(android.view.View.GONE);
    }

    private void draw() {
        live.draw();
        if (signal == null || node == null) return;
        long now = System.currentTimeMillis();
        GroupLive.Board b = live.get(node);
        if (b == null) { signal.setText("Not heard yet"); return; }
        if (b.me) {
            JSONObject me = live.meNow;
            String strongest = strongest();
            signal.setText(strongest == null ? "No partner heard right now" : "Strongest partner: " + strongest);
            mode.setText(me == null ? "Asking the board…" : me.optBoolean("finding") ? "Looking for its group on the other channels right now"
                    : me.optJSONObject("lr") != null && me.optJSONObject("lr").optBoolean("on") ? "Sending in long range mode" : "Sending at normal speed");
        } else {
            signal.setText(b.heard && !b.gone && b.rssi != 0 ? "Signal " + b.rssi + "\u00A0dBm" : live.line(b, now));
            mode.setText((b.heard && !b.gone ? "As the board you're connected to hears it · " : "")
                    + (b.lr ? "sending in long range mode" : "sending at normal speed"));
        }
    }

    /** "Gate RX, -61 dBm" for the partner heard best. */
    private String strongest() {
        long now = System.currentTimeMillis();
        String best = null;
        int at = -200;
        JSONObject g = group();
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            GroupLive.Board b = live.get(bs.optJSONObject(i).optString("node"));
            if (b == null || b.me || !b.heard || b.gone || b.rssi == 0 || now - b.lastAt > 5000) continue;
            if (b.rssi > at) { at = b.rssi; best = b.name + ", " + b.rssi + "\u00A0dBm"; }
        }
        return best;
    }

    // ================= a change for the whole group =================

    private String fwProblem() {
        String fw = a.info.optString("fw");
        if (Fw.parse(fw) != null && Fw.compare(fw, Radios.FW) < 0)
            return "Update this board's firmware to " + Radios.FW + " or newer to change the whole group from here.";
        if (group() == null) return "This board isn't in one of your groups on this phone.";
        return null;
    }

    private void pickChannel(int now) {
        String p = fwProblem();
        if (p != null) { a.failed(p); return; }
        JSONObject g = group();
        List<String> notReady = Radios.notReady(g);
        notReady.remove(meName(g));   // the connected board was just checked above (and checks itself)
        if (!notReady.isEmpty()) {
            new android.app.AlertDialog.Builder(a).setTitle("Update these boards first")
                    .setMessage("A channel change needs firmware " + Radios.FW + " or newer on every board in the group, or a board could be left on the old channel:\n\n"
                            + String.join("\n", notReady))
                    .setPositiveButton("OK", null).show();
            return;
        }
        String[] names = new String[Radios.CHANNEL_MAX];
        for (int i = 0; i < names.length; i++) names[i] = "Channel " + (i + 1) + (i + 1 == now ? " (now)" : "");
        new android.app.AlertDialog.Builder(a).setTitle("Move every board to")
                .setSingleChoiceItems(names, now - 1, (d, w) -> {
                    d.dismiss();
                    int to = w + 1;
                    if (to == now) return;
                    new android.app.AlertDialog.Builder(a).setTitle("Move to channel " + to + "?")
                            .setMessage(Radios.channelAsk(g.optString("name"), now, to))
                            .setPositiveButton("Move", (d2, w2) -> send(to, null)).setNegativeButton("Cancel", null).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private String meName(JSONObject g) {
        JSONObject r = g == null ? null : Store.boardIn(g, a.info.optString("node"));
        return r == null ? "" : r.optString("name", r.optString("node")) + " (firmware " + a.info.optString("fw").replace("ratcomms ", "") + ")";
    }

    private void askLr(boolean on) {
        String p = fwProblem();
        if (p != null) { a.failed(p); return; }
        JSONObject g = group();
        if (on) {
            List<String> notReady = GroupSet.lrNotReady(g);
            if (!notReady.isEmpty()) {
                new android.app.AlertDialog.Builder(a).setTitle("Update these boards first")
                        .setMessage("Long range needs firmware " + GroupSet.LR_FW + " or newer on every board in the group, or a board could miss messages:\n\n"
                                + String.join("\n", notReady))
                        .setPositiveButton("OK", null).show();
                return;
            }
        }
        a.confirm(on ? "Turn long range on?" : "Turn long range off?", on
                ? "Every board switches together in about 8 seconds. They hear about 4 dB weaker signals, so they may reach further, often much less than that through walls. "
                  + "Messages take 2 to 4 times longer. Boards with a starter, a hold-to-run output or a brake stay at normal speed. "
                  + "A board on older firmware, off or out of range switches when you next open its page. Every board hears both modes meanwhile."
                : "Every board goes back to normal speed together in about 8 seconds. A board on older firmware, off or out of range switches when you next open its page. "
                  + "Every board hears both modes meanwhile, so nothing stops working.",
                () -> send(0, on));
    }

    /** Asks the connected board to move the whole group, then follows the answers until the moment has passed. */
    private void send(int channel, Boolean lr) {
        if (moving) return;
        moving = true;
        final String what = channel > 0 ? "every board that answered is on channel " + channel : "long range is " + (lr ? "on" : "off") + " on every board that answered";
        showChange("Asking every board…");
        enableButtons(false);
        a.bg.execute(() -> {
            String err = null;
            JSONObject stat = null;
            Map<String, String> names = names();
            try {
                JSONObject q = new JSONObject().put("cmd", "radio");
                if (channel > 0) q.put("channel", channel);
                if (lr != null) q.put("lr", lr.booleanValue());
                JSONObject r = a.node.send(q, 3000);
                if (r == null) err = "No answer from the board you're connected to. Nothing changed.";
                else if (!r.optBoolean("ok")) err = r.has("old") ? Radios.oldWords(r.optJSONArray("old"), names)
                        : r.optString("error").equals("unknown command") ? "Update this board's firmware to " + Radios.FW + " or newer to change the whole group from here."
                        : cap(r.optString("error")) + ". Nothing changed.";
                else if (r.optBoolean("nothing")) err = "Every board is already set that way.";
                else {
                    long until = System.currentTimeMillis() + r.optLong("in_ms", 8000) + 4000;
                    while (System.currentTimeMillis() < until) {
                        Thread.sleep(500);
                        JSONObject s = a.node.send(new JSONObject().put("cmd", "radiostat"), 2500);
                        if (s == null) continue;
                        stat = s;
                        final List<String> lines = Radios.after(s, names);
                        final long left = s.optLong("in_ms");
                        a.runOnUiThread(() -> showChange((left > 0 ? "Switching in " + ((left + 999) / 1000) + " s" : "Switching…") + (lines.isEmpty() ? "" : "\n" + String.join("\n", lines))));
                        if (!s.optString("state").equals("asking")) break;
                    }
                    if (stat == null) err = "Lost touch with the board you're connected to. Open Radio again to see where things stand.";
                }
            } catch (Exception e) { err = "Couldn't reach the board: " + e.getMessage(); }
            final String fe = err;
            final JSONObject fs = stat;
            a.runOnUiThread(() -> {
                moving = false;
                enableButtons(true);
                if (fe != null) { showChange(fe); return; }
                String head = Radios.result(fs, what);
                if ("switched".equals(fs.optString("state"))) saved(fs, channel, lr);
                List<String> lines = Radios.after(fs, names);
                if (head == null) head = "Still waiting for the board to say how it went. Open Radio again in a moment.";
                showChange(head + (lines.isEmpty() ? "" : "\n" + String.join("\n", lines)));
                if ("switched".equals(fs.optString("state")) && change != null && change.isAttachedToWindow()) ui.postDelayed(() -> { if (change.isAttachedToWindow()) refresh(); }, 2500);
            });
        });
    }

    /** The group's own record, and the connected board's settings as the app holds them (so a later setup or card list doesn't put the old ones back). */
    private void saved(JSONObject stat, int channel, Boolean lr) {
        try {
            JSONObject g = group();
            if (g == null) return;
            String gid = g.optString("id");
            if (channel > 0) Radios.setChannel(g, channel);
            if (lr != null) GroupSet.setLr(g, lr);
            a.store.putGroup(g);
            JSONObject cfg = a.info.optJSONObject("config");
            if (cfg != null) {
                if (channel > 0) cfg.put("channel", channel);
                if (lr != null) cfg.put("lr", lr.booleanValue());
            }
            if (lr != null) {   // boards that answered switched too: nothing to visit for them
                JSONArray bs = stat.optJSONArray("boards");
                for (int i = 0; bs != null && i < bs.length(); i++) {
                    JSONObject x = bs.optJSONObject(i);
                    if (!x.optBoolean("ok")) continue;
                    JSONObject rec = Store.boardIn(g, x.optString("node"));
                    if (rec != null) { rec.put("lr_applied", lr.booleanValue()); a.store.putBoard(gid, rec); }
                }
                JSONObject mine = Store.boardIn(g, a.info.optString("node"));
                if (mine != null) { mine.put("lr_applied", lr.booleanValue()); a.store.putBoard(gid, mine); }
            }
            a.backupSoon();
        } catch (Exception e) { a.failed("Couldn't save on this phone: " + e.getMessage()); }
    }

    /** Shows this page again with the new settings, keeping the result line. */
    private void refresh() {
        CharSequence said = change == null ? "" : change.getText();
        new RadioPage(a, node).show();
        a.page.post(() -> { if (a.live instanceof RadioPage) ((RadioPage) a.live).showChange(said.toString()); });
    }

    private void showChange(String s) {
        if (change == null || !change.isAttachedToWindow()) return;
        change.setText(s);
        change.setVisibility(s.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private void enableButtons(boolean on) {
        if (chanBtn != null) MainActivity.enable(chanBtn, on);
        if (lrBtn != null) MainActivity.enable(lrBtn, on);
    }

    private Map<String, String> names() {
        Map<String, String> m = new HashMap<>();
        JSONObject g = group();
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (!b.optString("name").isEmpty()) m.put(b.optString("node").toLowerCase(Locale.ROOT), b.optString("name"));
        }
        return m;
    }

    private static String cap(String s) { return s.isEmpty() ? "It said no" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}
