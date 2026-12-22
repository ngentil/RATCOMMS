package app.ratcomms;

import android.os.Build;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Letting an AI ask for outputs (item 57 round B), at the site only. On a gateway: which outputs, whose phone says yes, on or off. On a TX: whether
 * its gateway may ask it at all. Off by default on both, and neither can be turned on from a server.
 */
final class ControlPage extends LivePage {
    static final String ROW = "Control by AI";
    private JSONObject s;
    private String note;
    private final boolean gw;

    ControlPage(MainActivity a) { super(a); gw = GatewayPage.here(a); }

    /** On a TX's Board menu: when its group has a gateway, and never on a vehicle. */
    static boolean onTx(MainActivity a) {
        JSONObject g = a.info == null ? null : a.store.groupOf(a.info.optString("node")), b = g == null ? null : Store.boardIn(g, a.info.optString("node"));
        return b != null && Groups.isTx(b) && !GroupSet.vehicle(g) && !GwNames.all(g).isEmpty();
    }

    @Override void build() {
        s = null;
        draw();
        if (Fw.older(a.info.optString("fw"), GwAsk.FW)) { note = "Update this board's firmware to " + GwAsk.FW + " or newer first."; draw(); return; }
        send(q());
    }

    private JSONObject q() {
        try { return new JSONObject().put("cmd", gw ? "gw_control" : "ctl"); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private void send(JSONObject q) {
        a.bg.execute(() -> {
            JSONObject r = null;
            try { r = a.node.send(q, 5000); } catch (Exception ignored) {}
            final JSONObject fr = r;
            a.runOnUiThread(() -> {
                if (a.live != this) return;
                if (fr == null) note = "The board didn't answer.";
                else if (!fr.optBoolean("ok")) note = fr.optString("error");
                else { s = fr; note = null; }
                draw();
            });
        });
    }

    private void draw() {
        a.page.removeAllViews();
        a.title(ROW);
        a.back(gw ? () -> new GatewayPage(a).show() : () -> new BoardHome(a, BoardHome.BOARD).show());
        if (note != null) a.text(a.page, note, 15, true).setTextColor(MainActivity.AMBER_TEXT);
        if (s == null) { if (note == null) a.text(a.page, "Asking the board…", 15, false); return; }
        if (gw) gateway(); else tx();
    }

    private void tx() {
        a.text(a.page, "A gateway can ask this TX to switch outputs on its RX boards, for an AI you've let in. Every rule, interlock, auto-off and switch sequence still counts, and using a switch takes over again.", 15, false);
        final JSONObject g = a.store.groupOf(a.info.optString("node"));
        JSONArray l = s.optJSONArray("gateways");
        for (int i = 0; l != null && i < l.length(); i++) {
            final JSONObject x = l.optJSONObject(i);
            JSONObject b = g == null ? null : Store.boardIn(g, x.optString("node"));
            final String name = b == null ? "Gateway " + x.optString("node") : b.optString("name");
            final boolean on = x.optBoolean("control");
            LinearLayout c = a.card();
            a.text(c, name, 17, true);
            a.text(c, on ? "May ask this TX to switch outputs." : "May not ask for anything. It only listens.", 15, false);
            if (on) a.button(c, "Turn it off", v -> set(x, false));
            else a.mainButton(c, "Allow it", v -> a.confirm("Let " + name + " ask this TX to switch outputs?",
                    "The gateway still only passes on what's on its own list, and asks your phone first for gates, doors and locks.", () -> set(x, true)));
        }
        if (l == null || l.length() == 0) a.text(a.page, "This TX hasn't heard its gateway yet. Is the gateway on?", 15, true);
    }

    private void set(JSONObject x, boolean on) {
        try { send(q().put("node", x.optString("node")).put("on", on)); } catch (Exception ignored) {}
    }

    private void gateway() {
        final String node = a.info.optString("node");
        final JSONObject g = a.store.groupOf(node), me = g == null ? null : Store.boardIn(g, node);
        final boolean on = s.optBoolean("on");
        LinearLayout c = a.card();
        a.text(c, on ? "On" : "Off", 20, true).setTextColor(on ? MainActivity.AMBER_TEXT : 0xFF7FD08A);
        a.text(c, on ? "An AI you've given a control login on your server can ask for the outputs below, and nothing else."
                : "An AI can only look. To let it switch things: pick the outputs, set up your phone to say yes, then turn it on.", 15, false);
        if (on) a.button(c, "Turn it off", v -> { try { send(q().put("on", false)); } catch (Exception ignored) {} });

        LinearLayout o = a.card();
        a.text(o, "1. Outputs it may ask for", 17, true);
        final JSONArray items = s.optJSONArray("items");
        if (items == null || items.length() == 0) a.text(o, "None.", 15, false);
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject x = items.optJSONObject(i);
            a.pair(o, name(g, me, x), x.optBoolean("ask") ? "Asks you each time" : "Straight away");
        }
        if (me != null) a.button(o, "Choose", v -> choose(g, me, items));
        else a.text(o, "This phone doesn't have this gateway in a group.", 14, false);

        LinearLayout p = a.card();
        a.text(p, "2. Your phone says yes", 17, true);
        final JSONArray ow = s.optJSONArray("owners");
        a.text(p, ow == null || ow.length() == 0 ? "No phone yet. Without one, gates, doors and locks are always refused."
                : "Gates, doors and locks need a yes on one of these phones, with its fingerprint or screen lock, each time. No answer in 60 seconds means no.", 15, false);
        for (int i = 0; ow != null && i < ow.length(); i++) {
            final String n = ow.optString(i);
            a.button(p, "Remove " + n, v -> { try { if (n.equals(phoneName())) a.owner.forget(node); send(q().put("owner_remove", n)); } catch (Exception ignored) {} });
        }
        a.button(p, "Set up this phone", v -> enrol(g, node));
        a.text(p, "It asks while the Ratcomms app is open and can reach your server.", 13, false).setTextColor(Cine.DIM);

        if (!on) a.mainButton(a.page, "3. Turn it on", v -> {
            if (items == null || items.length() == 0) { a.toastPage("Pick at least one output first."); return; }
            a.confirm("Let an AI ask for these outputs?", "Real things will move. Try it on a light on the bench first. Then connect to the TX and allow it there too, under Board, " + ROW + ".",
                    () -> { try { send(q().put("on", true)); } catch (Exception ignored) {} });
        });
        else a.text(a.page, "It also has to be allowed on the TX: connect to the TX, then Board, " + ROW + ".", 15, true);
    }

    private static String phoneName() { return Build.MODEL == null || Build.MODEL.isEmpty() ? "Phone" : Build.MODEL; }

    private static String name(JSONObject g, JSONObject me, JSONObject x) {
        try {
            for (JSONObject p : GwNames.points(g, me))
                if (p.optString("dir").equals("out") && p.optString("node").equals(x.optString("node")) && p.optInt("ch") == x.optInt("ch")) return p.optString("name") + " (" + p.optString("board") + ")";
        } catch (Exception ignored) {}
        return "Output " + x.optInt("ch");
    }

    private void choose(JSONObject g, JSONObject me, JSONArray had) {
        a.page.removeAllViews();
        a.title("Outputs it may ask for");
        a.text(a.page, "Tick only what you'd be happy to have switched while nobody is there. New ones ask you each time.", 15, false);
        final List<JSONObject> ps = new ArrayList<>();
        final List<CheckBox> may = new ArrayList<>(), now = new ArrayList<>();
        try {
            for (JSONObject p : GwNames.points(g, me)) {
                if (!p.optString("dir").equals("out")) continue;
                boolean on = false, ask = true;
                for (int i = 0; had != null && i < had.length(); i++) {
                    JSONObject x = had.optJSONObject(i);
                    if (x.optString("node").equals(p.optString("node")) && x.optInt("ch") == p.optInt("ch")) { on = true; ask = x.optBoolean("ask", true); }
                }
                LinearLayout c = a.card();
                may.add(a.check(c, p.optString("name") + " (" + p.optString("board") + ")", on));
                if (GwAsk.mustAsk(p.optString("name")) || GwAsk.mustAsk(p.optString("board"))) {
                    a.text(c, "Always asks you first.", 14, false).setTextColor(Cine.DIM);
                    now.add(null);
                } else now.add(a.check(c, "Straight away, without asking me (lights)", !ask));
                ps.add(p);
            }
        } catch (Exception e) { a.text(a.page, "Couldn't read the job: " + e.getMessage(), 14, false); }
        if (ps.isEmpty()) a.text(a.page, "There are no outputs in this job yet.", 15, true);
        a.mainButton(a.page, "Save", v -> {
            try {
                JSONArray n = new JSONArray();
                for (int i = 0; i < ps.size(); i++) if (may.get(i).isChecked())
                    n.put(new JSONObject().put("node", ps.get(i).optString("node")).put("ch", ps.get(i).optInt("ch")).put("ask", now.get(i) == null || !now.get(i).isChecked()));
                send(q().put("items", n));
            } catch (Exception e) { a.toastPage("Couldn't save that."); }
        });
        a.back(this::draw);
    }

    /** Gives the gateway this phone's public key, and keeps where to look for its questions. The key itself never leaves the phone. */
    private void enrol(JSONObject g, String node) {
        if (!OwnerPhone.locked(a)) { a.toastPage("Set a screen lock on this phone first (fingerprint, PIN or pattern)."); return; }
        a.bg.execute(() -> {
            String err = null;
            JSONObject r = null;
            try {
                JSONObject st = a.node.cmd("gw", 3000);
                JSONArray ds = st == null ? null : st.optJSONArray("dests");
                JSONObject srv = null;
                for (int i = 0; ds != null && i < ds.length(); i++) if (ds.optJSONObject(i).optString("kind").equals("server") && !ds.optJSONObject(i).optBoolean("daily")) srv = ds.optJSONObject(i);
                if (srv == null) throw new Exception("Add your server first, under Where the log goes. The question reaches this phone through it.");
                String token = "op_" + Keys.random32();
                r = a.node.send(q().put("owner", new JSONObject().put("name", phoneName()).put("pub", OwnerPhone.point()).put("token", GwAsk.sha256(token))), 5000);
                if (r == null) throw new Exception("The gateway didn't answer.");
                if (!r.optBoolean("ok")) throw new Exception(r.optString("error"));
                a.owner.add(new JSONObject().put("gw", node).put("site", g == null ? "the site" : g.optString("name")).put("to", srv.optString("to")).put("pin", srv.optString("pin")).put("token", token));
            } catch (Exception e) { err = e.getMessage() == null ? "It didn't work." : e.getMessage(); }
            final String fe = err;
            final JSONObject fr = r;
            a.runOnUiThread(() -> {
                if (a.live != this) return;
                if (fe != null) { a.toastPage(fe); return; }
                s = fr;
                note = null;
                draw();
                a.toastPage("This phone can say yes now.");
            });
        });
    }
}
