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
    private Button chanBtn, findBtn, lrBtn;
    private volatile boolean moving;

    RadioPage(MainActivity a, String node) { super(a); this.node = node; }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        live = new GroupLive(a);
        if (node == null) menu();
        else board();
        work(() -> { while (running) { live.poll(); askPower(); for (int i = 0, n = a.viaBle() ? 40 : 20; i < n && running; i++) sleep(50); } });
        every(250, this::draw);
    }

    private JSONObject group() { return a.store.groupOf(a.info.optString("node")); }

    private void menu() {
        a.title("Radio");
        TextView t = a.text(a.page, "Each board's Bluetooth, with its own buttons. Tap a board's name for its signal, channel and LoRa.", 14, false);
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

        powerCard(mine);

        a.sub("Normal wireless");
        wirelessCard(node);

        a.sub("Off for a time");
        offCard(node, mine, g, rec);

        boolean lora = mine ? BoardHome.useLora(a.info.optJSONObject("config")) : Radios.usesLora(g, rec);
        if (lora) {
            a.sub("LoRa");
            LinearLayout c = a.card();
            JSONObject cfg = a.info.optJSONObject("config");
            JSONObject lo = mine && cfg != null && cfg.optJSONObject("lora") != null ? cfg.optJSONObject("lora") : g == null ? null : g.optJSONObject("lora");
            a.pair(c, "Settings", Radios.loraWords(lo));
            if (mine && !a.info.optString("lora").isEmpty()) a.pair(c, "Radio chip", a.info.optString("lora"));
            TextView n = a.text(c, "The same on every LoRa board in the group. A change goes to all of them at once.", 12, false);
            n.setTextColor(Cine.DIM);
            boolean meLora = BoardHome.useLora(cfg);
            if (meLora) a.button(c, "Change LoRa settings", v -> pickLora(lo));
            else a.text(c, "To change them, connect to a board that uses LoRa.", 12, false).setTextColor(Cine.DIM);
        }
        if (mine && BtLinkPage.can(a.info)) {
            a.sub("Bluetooth link");
            LinearLayout c = a.card();
            JSONObject bt = a.info.optJSONObject("btlink");
            a.text(c, BtLinkPage.words(bt), 14, true);
            a.text(c, "A trial: Bluetooth long range between the boards instead of normal wireless. Phones then reach these boards by USB or the interrupt sequence only.", 12, false).setTextColor(Cine.DIM);
            a.button(c, "Open Bluetooth link", v -> new BtLinkPage(a).show());
        }
        a.back(() -> new RadioPage(a, null).show());
    }

    // ================= Bluetooth power (item 51, firmware 0.47.0) =================

    private TextView powerLine;
    private Button powerBtn;
    private volatile String power;       // what the board itself last said it's at
    private volatile String powerErr;
    private long powerFrom, powerAsked;  // asked since, and last

    private void powerCard(boolean mine) {
        LinearLayout c = a.card();
        powerLine = a.text(c, "Power: asking…", 15, true);
        a.text(c, "How loudly this board talks over Bluetooth, so your phone can find it and stay connected from further away. TX to RX doesn't use it, unless they're on the Bluetooth link.", 12, false).setTextColor(Cine.DIM);
        String fw = a.info.optString("fw");
        if (Fw.parse(fw) != null && Fw.compare(fw, Radios.POWER_FW) < 0) {
            powerLine.setText("Bluetooth power");
            a.text(c, "Update the board you're connected to, to firmware " + Radios.POWER_FW + " or newer, to change it.", 13, false).setTextColor(MainActivity.AMBER_TEXT);
            powerLine = null;
            return;
        }
        powerFrom = System.currentTimeMillis();
        powerBtn = a.button(c, "Change Bluetooth power", v -> pickPower());
    }

    /** From the worker. Another board is asked by radio, so its answer comes with a later look. */
    private void askPower() {
        long now = System.currentTimeMillis();
        if (powerLine == null || (power != null && now - powerAsked < 10000)) return;
        powerAsked = now;
        try {
            JSONObject q = new JSONObject().put("cmd", "ble_power");
            if (!node.equalsIgnoreCase(a.info.optString("node"))) q.put("node", node);
            JSONObject r = a.node.poll(q, a.viaBle() ? 3000 : 1500);
            if (r == null) return;
            if (!r.optBoolean("ok")) { powerErr = cap(r.optString("error")) + "."; return; }
            if (r.has("level")) { power = r.optString("level"); powerErr = null; }
        } catch (Exception ignored) {}
    }

    private void drawPower() {
        if (powerLine == null) return;
        String p = power;
        powerLine.setText(p != null ? "Power: " + Radios.powerName(p) : powerErr != null ? powerErr
                : System.currentTimeMillis() - powerFrom < 8000 ? "Power: asking…"
                : "Power: no answer. It may be out of range, or need firmware " + Radios.POWER_FW + " or newer.");
        MainActivity.enable(powerBtn, p != null);
    }

    private void pickPower() {
        String[] names = new String[Radios.POWERS.length];
        int at = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = Radios.powerName(Radios.POWERS[i]) + "\n" + Radios.powerSmall(Radios.POWERS[i]);
            if (Radios.POWERS[i].equals(power)) at = i;
        }
        final int[] pick = {at};
        new android.app.AlertDialog.Builder(a).setTitle("Bluetooth power, for your phone")
                .setSingleChoiceItems(names, at, (d, w) -> pick[0] = w)
                .setPositiveButton("Set", (d, w) -> setPower(Radios.POWERS[pick[0]]))
                .setNegativeButton("Cancel", null).show();
    }

    private void setPower(String level) {
        power = null;
        powerFrom = System.currentTimeMillis();
        powerAsked = powerFrom;
        a.bg.execute(() -> {
            String e = null;
            try {
                JSONObject q = new JSONObject().put("cmd", "ble_power").put("level", level);
                if (!node.equalsIgnoreCase(a.info.optString("node"))) q.put("node", node);
                JSONObject r = a.node.send(q, 3000);
                if (r == null) e = "No answer from the board you're connected to.";
                else if (!r.optBoolean("ok")) e = cap(r.optString("error")) + ".";
                else if (r.has("level")) power = r.optString("level");
                powerAsked = 0;   // shown as set only once the board says so
            } catch (Exception x) { e = "Couldn't reach the board: " + x.getMessage(); }
            final String fe = e;
            if (fe != null) a.runOnUiThread(() -> a.failed(fe));
        });
    }

    // ================= Wi-Fi or Bluetooth off for a time (item 32, firmware 0.37.0) =================

    private TextView offLine;
    private Button wifiBtn, bleBtn;

    /** Wi-Fi (normal wireless) and Bluetooth off for 1 minute to 24 hours, back on by itself, power cuts included. */
    private void offCard(String one, boolean mine, JSONObject g, JSONObject rec) {
        LinearLayout c = a.card();
        offLine = a.text(c, "Asking the board…", 14, true);
        TextView n = a.text(c, "For saving power. Off means the radio is really shut down. It comes back on by itself when the time is up, "
                + "even through a power cut (the time it's unpowered doesn't count). Turning it back on is always allowed.", 12, false);
        n.setTextColor(Cine.DIM);
        String fw = a.info.optString("fw");
        if (Fw.parse(fw) != null && Fw.compare(fw, Radios.OFF_FW) < 0) {
            a.text(c, "Update the board you're connected to, to firmware " + Radios.OFF_FW + " or newer, to turn radios off for a time.", 13, false).setTextColor(MainActivity.AMBER_TEXT);
            offLine.setVisibility(android.view.View.GONE);
            return;
        }
        wifiBtn = a.button(c, "Turn Wi-Fi off for a time", v -> {
            GroupLive.Board b = live.get(one);
            if (b != null && b.wifiOff) radioOff(one, "wifi", 0, null);
            else pickOff(one, "wifi", Radios.wifiOffAsk(boardName(one), mine, Radios.usesLora(g, rec), a.viaBle(), a.port != null));
        });
        bleBtn = a.button(c, "Turn Bluetooth off for a time", v -> {
            GroupLive.Board b = live.get(one);
            if (b != null && b.bleTimed) radioOff(one, "ble", 0, null);
            else if (mine && a.viaBle()) a.failed("You're connected to this board by Bluetooth. Connect by USB to turn its Bluetooth off for a time.");
            else pickOff(one, "ble", boardName(one) + "'s Bluetooth radio shuts down. Phones can't connect to it by Bluetooth until the time is up, or you turn it back on here. "
                    + "Switches keep working.");
        });
    }

    private String boardName(String n) {
        GroupLive.Board b = live.get(n);
        return b != null ? b.name : "Board " + LinkTest.shortId(n);
    }

    /** Draws the Off for a time card from what the board itself last said (shown as off only once it says so). */
    private void drawOff() {
        if (offLine == null || node == null || wifiBtn == null) return;
        GroupLive.Board b = live.get(node);
        if (b == null) { offLine.setText("Not heard yet"); return; }
        if (!b.me && !b.offCap) {
            offLine.setText("Update " + b.name + "'s firmware to " + Radios.OFF_FW + " or newer to turn its radios off for a time.");
            MainActivity.enable(wifiBtn, false);
            MainActivity.enable(bleBtn, false);
            return;
        }
        String w, bl;
        if (b.me && live.meNow != null && live.meNow.optJSONObject("radio_off") != null) {
            JSONObject ro = live.meNow.optJSONObject("radio_off");
            w = ro.optInt("wifi") > 0 ? "off, back in " + GroupSet.duration(ro.optInt("wifi") * 1000L) : "on";
            bl = ro.optInt("ble") > 0 ? "off, back in " + GroupSet.duration(ro.optInt("ble") * 1000L) : "on";
        } else {
            w = b.wifiOff ? "off for a time" : "on";
            bl = b.bleTimed ? "off for a time" : "on";
        }
        offLine.setText("Wi-Fi " + w + " · Bluetooth " + bl);
        wifiBtn.setText(b.wifiOff ? "Turn Wi-Fi back on" : "Turn Wi-Fi off for a time");
        bleBtn.setText(b.bleTimed ? "Turn Bluetooth back on" : "Turn Bluetooth off for a time");
    }

    private void pickOff(String one, String radio, String why) {
        String[] names = new String[GroupLive.KEEP_MIN.length];
        int at = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = GroupSet.duration(GroupLive.KEEP_MIN[i] * 60000L);
            if (GroupLive.KEEP_MIN[i] == 60) at = i;
        }
        final int[] pick = {at};
        String what = radio.equals("wifi") ? "Wi-Fi" : "Bluetooth";
        new android.app.AlertDialog.Builder(a).setTitle("Turn " + what + " off for")
                .setSingleChoiceItems(names, at, (d, w) -> pick[0] = w)
                .setPositiveButton("Next", (d, w) -> a.confirm("Turn " + boardName(one) + "'s " + what + " off for " + names[pick[0]] + "?", why,
                        () -> radioOff(one, radio, GroupLive.KEEP_MIN[pick[0]] * 60, names[pick[0]])))
                .setNegativeButton("Cancel", null).show();
    }

    private void radioOff(String one, String radio, int secs, String forWhat) {
        String what = radio.equals("wifi") ? "Wi-Fi" : "Bluetooth";
        offLine.setText(secs > 0 ? "Asking it to turn " + what + " off…" : "Asking it to turn " + what + " back on…");
        a.bg.execute(() -> {
            String e = null, ok = null;
            try {
                JSONObject q = new JSONObject().put("cmd", "radio_off").put("radio", radio).put("secs", secs);
                if (!one.equalsIgnoreCase(a.info.optString("node"))) q.put("node", one);
                JSONObject r = a.node.send(q, 3000);
                if (r == null) e = "No answer from the board you're connected to.";
                else if (!r.optBoolean("ok")) e = r.optString("error").equals("unknown command")
                        ? "Update this board's firmware to " + Radios.OFF_FW + " or newer to turn radios off for a time." : cap(r.optString("error")) + ".";
                else ok = r.has("asked") ? "Asked. It shows here as " + (secs > 0 ? "off" : "on") + " once " + boardName(one) + " says so."
                        : what + (secs > 0 ? " off for " + forWhat + "." : " back on.");
            } catch (Exception x) { e = "Couldn't reach the board: " + x.getMessage(); }
            final String fe = e, fo = ok;
            a.runOnUiThread(() -> { if (fe != null) a.failed(fe); else a.toastPage(fo); });
        });
    }

    // ================= LoRa settings for the whole group (item 32, firmware 0.37.0) =================

    private void pickLora(JSONObject lo) {
        String fw = a.info.optString("fw");
        if (Fw.parse(fw) != null && Fw.compare(fw, Radios.OFF_FW) < 0) {
            a.failed("Update this board's firmware to " + Radios.OFF_FW + " or newer to change LoRa settings from here.");
            return;
        }
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(20 * a.dp, 8 * a.dp, 20 * a.dp, 0);
        final android.widget.EditText freq = a.edit(box, String.format(Locale.ROOT, "%.3f", lo == null ? 917.0 : lo.optDouble("freq", 917.0)), "Frequency, MHz");
        final android.widget.EditText sf = a.edit(box, String.valueOf(lo == null ? 9 : lo.optInt("sf", 9)), "Spreading factor, 7 to 12");
        final android.widget.EditText pw = a.edit(box, String.valueOf(lo == null ? 14 : lo.optInt("power", 14)), "Power, dBm");
        TextView t = a.text(box, Radios.LORA_NOTE, 12, false);
        t.setTextColor(Cine.DIM);
        new android.app.AlertDialog.Builder(a).setTitle("LoRa for the whole group").setView(box)
                .setPositiveButton("Change", (d, w) -> {
                    String p = Radios.loraProblem(freq.getText().toString(), sf.getText().toString(), pw.getText().toString());
                    if (p != null) { a.failed(p); return; }
                    sendLora(Double.parseDouble(freq.getText().toString().trim()), Integer.parseInt(sf.getText().toString().trim()),
                            Integer.parseInt(pw.getText().toString().trim()));
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void sendLora(double f, int sf, int p) {
        if (moving) return;
        moving = true;
        Toast("Asking every board…");
        a.bg.execute(() -> {
            String err = null, done = null;
            Map<String, String> names = names();
            try {
                JSONObject r = a.node.send(new JSONObject().put("cmd", "lora").put("freq", f).put("sf", sf).put("power", p), 3000);
                if (r == null) err = "No answer from the board you're connected to. Nothing changed.";
                else if (!r.optBoolean("ok")) err = r.has("old") ? Radios.oldLoraWords(r.optJSONArray("old"), names) : cap(r.optString("error")) + ". Nothing changed.";
                else if (r.optBoolean("nothing")) err = "Every board is already set that way.";
                else {
                    JSONObject stat = null;
                    long until = System.currentTimeMillis() + r.optLong("in_ms", 8000) + 4000;
                    while (System.currentTimeMillis() < until) {
                        Thread.sleep(500);
                        JSONObject s = a.node.send(new JSONObject().put("cmd", "radiostat"), 2500);
                        if (s == null) continue;
                        stat = s;
                        if (!s.optString("state").equals("asking")) break;
                    }
                    if (stat == null) err = "Lost touch with the board you're connected to. Open Radio again to see where things stand.";
                    else {
                        String head = Radios.result(stat, "every board that answered has the new LoRa settings");
                        List<String> lines = Radios.after(stat, names);
                        done = (head == null ? "Still waiting for the board to say how it went." : head) + (lines.isEmpty() ? "" : "\n" + String.join("\n", lines));
                        if ("switched".equals(stat.optString("state"))) {
                            JSONObject g = group();
                            if (g != null) {
                                g.put("lora", new JSONObject().put("freq", f).put("sf", sf).put("power", p));
                                a.store.putGroup(g);
                                a.backupSoon();
                            }
                            JSONObject cfg = a.info.optJSONObject("config");
                            if (cfg != null) cfg.put("lora", new JSONObject().put("freq", f).put("sf", sf).put("power", p));
                        }
                    }
                }
            } catch (Exception e) { err = "Couldn't reach the board: " + e.getMessage(); }
            final String fe = err, fd = done;
            a.runOnUiThread(() -> {
                moving = false;
                if (fe != null) a.failed(fe);
                else { new RadioPage(a, node).show(); a.toastPage(fd); }
            });
        });
    }

    private void Toast(String s) { a.toastPage(s); }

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
        findBtn = a.button(c, "Find quietest channel", v -> { if (!moving) new ChannelPage(a, node).show(); });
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
        drawPower();
        drawOff();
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
        if (!canMove()) return;
        String[] names = new String[Radios.CHANNEL_MAX];
        for (int i = 0; i < names.length; i++) names[i] = "Channel " + (i + 1) + (i + 1 == now ? " (now)" : "");
        new android.app.AlertDialog.Builder(a).setTitle("Move every board to")
                .setSingleChoiceItems(names, now - 1, (d, w) -> {
                    d.dismiss();
                    if (w + 1 != now) askChannel(now, w + 1);
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** "Move to channel N?", then the whole-group change. Also from the quietest-channel check. */
    void askChannel(int now, int to) {
        if (!canMove()) return;
        JSONObject g = group();
        new android.app.AlertDialog.Builder(a).setTitle("Move to channel " + to + "?")
                .setMessage(Radios.channelAsk(g.optString("name"), now, to))
                .setPositiveButton("Move", (d2, w2) -> send(to, null)).setNegativeButton("Cancel", null).show();
    }

    /** False (and says why) when a board in the group couldn't follow a channel change. */
    private boolean canMove() {
        String p = fwProblem();
        if (p != null) { a.failed(p); return false; }
        JSONObject g = group();
        List<String> notReady = Radios.notReady(g);
        notReady.remove(meName(g));   // the connected board was just checked above (and checks itself)
        if (!notReady.isEmpty()) {
            new android.app.AlertDialog.Builder(a).setTitle("Update these boards first")
                    .setMessage("A channel change needs firmware " + Radios.FW + " or newer on every board in the group, or a board could be left on the old channel:\n\n"
                            + String.join("\n", notReady))
                    .setPositiveButton("OK", null).show();
            return false;
        }
        return true;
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
        if (findBtn != null) MainActivity.enable(findBtn, on);
        if (lrBtn != null) MainActivity.enable(lrBtn, on);
    }

    private Map<String, String> names() { return names(a); }

    /** The connected board's group: node (lower case) to name. */
    static Map<String, String> names(MainActivity a) {
        Map<String, String> m = new HashMap<>();
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (!b.optString("name").isEmpty()) m.put(b.optString("node").toLowerCase(Locale.ROOT), b.optString("name"));
        }
        return m;
    }

    private static String cap(String s) { return s.isEmpty() ? "It said no" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}
