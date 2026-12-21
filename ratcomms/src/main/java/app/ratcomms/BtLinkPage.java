package app.ratcomms;

import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The Bluetooth link between boards (item 30, firmware 0.37.0), for the board you're connected to: a trial beside
 * normal wireless, LoRa and cable, opt-in only. Bluetooth 5's long range mode (Coded PHY) between the boards, with our
 * own encryption and keys unchanged. While it runs, phones can't connect to the board by Bluetooth: USB, or the
 * Interrupt Bluetooth comms sequence, lets one in. It's saved now and starts at the next power-up, so a phone that's
 * setting it up stays connected until "Reboot now". Reached from the Radio menu and the RX setup's link step.
 */
final class BtLinkPage extends LivePage {
    static final String FW = "0.37.0";
    /** Said before it's picked (Nathan's words, 19 Dec 2026). */
    static final String WARNING = "Phones can't connect to these boards by Bluetooth any more. You'll need the USB cable, or your Interrupt Bluetooth comms sequence, to change or check them.";

    BtLinkPage(MainActivity a) { super(a); }

    /** The board's firmware can run the Bluetooth link. */
    static boolean can(JSONObject info) {
        JSONObject b = info == null ? null : info.optJSONObject("btlink");
        return b != null && b.optBoolean("can");
    }

    /** Why this board can't use the Bluetooth link (null = it can): its firmware, or what it runs. */
    static String notHere(JSONObject info, JSONObject group) {
        if (!can(info)) return "Update this board's firmware to " + FW + " or newer to use the Bluetooth link.";
        JSONObject rec = group == null ? null : Store.boardIn(group, info.optString("node"));
        JSONObject st = rec == null ? null : rec.optJSONObject("setup");
        String type = st == null ? "" : st.optString("type");
        if (Job.vehicle(type) || info.optInt("phones") > 0)
            return "Not on a vehicle: paired phones and Ratwire Ride need Bluetooth to reach it.";
        String why = runs(st);
        if (why != null) return why;
        return null;
    }

    /** A starter or brake lights on this board, or the RX boards of this TX: same rule as LoRa, until it's proven. */
    static String runs(JSONObject setup) {
        if (setup == null) return null;
        JSONArray l = setup.optJSONArray("tx".equals(setup.optString("side")) ? "inputs" : "outputs");
        for (int i = 0; l != null && i < l.length(); i++) {
            JSONObject x = l.optJSONObject(i);
            String id = x.optString("id"), name = x.optString("name");
            boolean crank = Job.Out.make(id, name).crank() || name.toLowerCase().matches(".*(starter|crank).*");
            if (crank) return "Not for a starter: like LoRa, it waits until its delay and cut-off are proven.";
            if (Job.brake(id, name)) return "Not for brake lights: like LoRa, they stay off it until it's proven.";
        }
        return null;
    }

    /** Other boards in the group whose firmware can't use it, by name (they say so in their check-ins). */
    static List<String> oldPartners(JSONObject partners, JSONObject group) {
        List<String> out = new ArrayList<>();
        JSONArray ps = partners == null ? null : partners.optJSONArray("partners");
        for (int i = 0; ps != null && i < ps.length(); i++) {
            JSONObject x = ps.optJSONObject(i);
            if (x.optBoolean("btlink")) continue;
            JSONObject rec = group == null ? null : Store.boardIn(group, x.optString("node"));
            if (rec == null) continue;   // not one of this group's boards on this phone
            out.add(rec.optString("name", "Board " + LinkTest.shortId(x.optString("node"))));
        }
        return out;
    }

    /** One line for the board page and Nearby: where it stands. */
    static String line(JSONObject info) {
        JSONObject b = info == null ? null : info.optJSONObject("btlink");
        if (b == null || !b.optBoolean("set") && !b.optBoolean("on")) return null;
        if (b.optBoolean("restart")) return b.optBoolean("set") ? "Bluetooth link: restart to finish" : "Back to normal Bluetooth: restart to finish";
        if (b.has("paused_ms")) return "Bluetooth link paused for " + GroupSet.duration(b.optLong("paused_ms"));
        return "Bluetooth link: USB or interrupt sequence only";
    }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title("Bluetooth link");
        JSONObject info = a.info, b = info.optJSONObject("btlink");
        JSONObject g = a.store.groupOf(info.optString("node"));
        dim(a.page, "A trial: Bluetooth's long range mode between the boards, beside normal wireless, LoRa and cable. "
                + "It hears weaker signals than normal wireless but is slower. Same encryption and keys as now.");
        if (b == null) {
            warn("Update this board's firmware to " + FW + " or newer to use the Bluetooth link.");
            a.back(() -> new RadioPage(a, info.optString("node")).show());
            return;
        }
        LinearLayout c = a.card();
        final TextView state = a.text(c, words(b), 15, true);
        if (b.optBoolean("on")) {
            a.pair(c, "Frames sent", String.valueOf(b.optInt("tx")));
            a.pair(c, "Frames heard", String.valueOf(b.optInt("rx")));
            if (!b.optBoolean("linked_once")) dim(c, "Until the boards have linked this way once, phone Bluetooth still opens after a power-up if the partner hasn't answered within 5 minutes.");
        }
        boolean set = b.optBoolean("set");
        if (b.optBoolean("restart")) {
            dim(c, "Saved. It starts when the board restarts. Until then the board stays exactly as it was.");
            a.mainButton(a.page, "Reboot now", v -> reboot(set));
        }
        if (b.has("paused_ms")) {
            dim(c, "Paused by the Interrupt Bluetooth comms sequence. Switches do nothing on the RX and its outputs are at their lost-link setting until the link comes back.");
            a.mainButton(a.page, "Resume link", v -> resume());
        }
        if (!set) {
            String no = notHere(info, g);
            if (no != null) warn(no);
            else a.button(a.page, "Use the Bluetooth link", v -> turnOn());
        } else if (!b.optBoolean("restart")) {
            a.button(a.page, "Go back to normal Bluetooth", v -> a.confirm("Go back to normal Bluetooth?",
                    "Saved now, and it starts when the board restarts. Change the other board back too, or they lose each other.", () -> send(false)));
        }
        if (set) {
            dim(a.page, ComboPage.hasBtInt(info) ? "Interrupt Bluetooth comms sequence: recorded." : "No Interrupt Bluetooth comms sequence yet, so it's the USB cable only.");
            a.button(a.page, ComboPage.hasBtInt(info) ? "Change the interrupt sequence" : "Record an interrupt sequence", v -> new ComboPage(a).show());
        }
        a.back(() -> new RadioPage(a, info.optString("node")).show());
        work(() -> {
            while (running) {
                for (int i = 0; i < 30 && running; i++) sleep(100);
                try {
                    JSONObject inf = a.node.info(1);
                    if (inf != null && inf.optJSONObject("btlink") != null) {
                        a.info = inf;
                        final String w = words(inf.optJSONObject("btlink"));
                        ui.post(() -> { if (a.live == this) state.setText(w); });
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    static String words(JSONObject b) {
        if (b.optBoolean("on")) return b.has("paused_ms") ? "Running, paused for " + GroupSet.duration(b.optLong("paused_ms")) : "Running between the boards";
        if (b.optBoolean("set")) return "Saved, starts at the next power-up";
        if (b.optBoolean("restart")) return "Back to normal Bluetooth at the next power-up";
        return "Not used. Normal wireless, LoRa or cable as set up.";
    }

    private void turnOn() {
        a.bg.execute(() -> {
            List<String> old = new ArrayList<>();
            try {
                JSONObject p = a.node.send(new JSONObject().put("cmd", "partners"), 2500);
                old = oldPartners(p, a.store.groupOf(a.info.optString("node")));
            } catch (Exception ignored) {}
            final List<String> fo = old;
            a.runOnUiThread(() -> {
                if (!fo.isEmpty()) {
                    a.failed("Update the firmware on " + String.join(", ", fo) + " to " + FW + " or newer first: it can't use the Bluetooth link.");
                    return;
                }
                a.confirm("Use the Bluetooth link?", WARNING + "\n\nIt's saved now and starts when the board restarts. Set up the other board the same way.", () -> send(true));
            });
        });
    }

    private void send(boolean on) {
        a.stopLive();
        a.busy = true;
        a.progressPage("Saving", "Sending to the board…");
        a.bg.execute(() -> {
            String err = null;
            try {
                JSONObject r = a.node.send(new JSONObject().put("cmd", "set").put("bt", on), 4000);
                if (r == null) err = "No answer from the board.";
                else if (!r.optBoolean("ok")) err = r.optString("error", "The board said no.");
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
                if (err == null) mark(on);
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                show();
                if (fe != null) a.failed("Didn't save: " + fe);
            });
        });
    }

    /** The phone keeps the board in its group, marked "don't connect by Bluetooth" while it's on the link. */
    private void mark(boolean on) {
        try {
            String me = a.info.optString("node");
            JSONObject g = a.store.groupOf(me), rec = g == null ? null : Store.boardIn(g, me);
            if (rec == null) return;
            rec.put("bt_link", on);
            a.store.putBoard(g.optString("id"), rec);
            a.backupSoon();
        } catch (Exception ignored) {}
    }

    private void reboot(boolean set) {
        a.restartThis(set ? "Restarting onto the Bluetooth link. Phones can't connect to it by Bluetooth now. "
                + "Now set up the other board the same way, then check the lights." : "Restarting with normal Bluetooth. Scan again in a few seconds.");
    }

    private void resume() {
        a.bg.execute(() -> {
            String err = null;
            try {
                JSONObject r = a.node.send(new JSONObject().put("cmd", "bt_resume"), 3000);
                if (r == null) err = "No answer from the board.";
                else if (!r.optBoolean("ok")) err = r.optString("error", "The board said no.");
            } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                if (fe != null) { a.failed(fe); return; }
                a.toastPage("Link resumed on this board. Other boards resume by themselves within 10 minutes.");
                if (a.viaBle()) { a.dropBle(); a.home(); }
                else show();
            });
        });
    }

    private void warn(String s) {
        TextView t = a.text(a.page, s, 14, true);
        t.setTextColor(MainActivity.AMBER_TEXT);
    }

    private void dim(LinearLayout p, String t) {
        TextView v = a.text(p, t, 13, false);
        v.setTextColor(Cine.DIM);
        v.setPadding(0, 0, 0, 6 * a.dp);
    }
}
