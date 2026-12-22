package app.ratcomms;

import android.widget.CheckBox;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * "Add a gateway" (item 53, firmware 0.43.0), from the TX's Board menu: unplug the TX, power it on its own, plug in the gateway, and it's
 * paired. No outputs step: it has none. Built, not tested on the real gateway board yet (Dec 2026).
 */
final class AddGateway extends LivePage implements MainActivity.Guide {
    private final String gid, tx;
    private String wrong, done;   // done: the gateway's node once it's saved
    private boolean off;

    AddGateway(MainActivity a, String gid, String tx) {
        super(a);
        this.gid = gid;
        this.tx = tx;
    }

    void open() {
        a.guide = this;
        show();
    }

    @Override public void unplugged() { wrong = null; if (done == null) off = true; show(); }

    @Override public void arrived() {
        String node = a.info.optString("node");
        if (done != null || node.equals(tx)) { wrong = off && node.equals(tx) ? "That's the TX. Unplug it and plug in the gateway." : null; show(); return; }
        Boards.Board bd = Boards.byId(a.info.optString("board"));
        JSONObject in = a.store.groupOf(node);
        if (bd == null || !bd.gateway) wrong = "That board has no network port, so it can't be a gateway. Plug in the gateway board.";
        else if (Fw.older(a.info.optString("fw"), GwNames.FW)) wrong = "Update the gateway's firmware to " + GwNames.FW + " or newer first.";
        else if (in != null && !in.optString("id").equals(gid)) wrong = "That gateway is already in " + in.optString("name") + ". Wipe it first, under Board.";
        else { save(node, bd, one(tx)); return; }
        show();
    }

    private static Set<String> one(String s) { Set<String> o = new LinkedHashSet<>(); o.add(s); return o; }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        final JSONObject g = a.store.group(gid);
        if (g == null) { finish(); return; }
        a.title("Add a gateway");
        if (done != null) { another(g); return; }
        JSONObject t = Store.boardIn(g, tx);
        a.text(a.page, "It joins " + (t == null ? "the TX" : t.optString("name")) + ", writes down what happens in " + g.optString("name") + ", and shows it on a page anyone with the password can read.", 15, false);
        if (wrong != null) a.text(a.page, wrong, 16, true).setTextColor(MainActivity.AMBER_TEXT);
        boolean txIn = a.port != null && a.info != null && tx.equals(a.info.optString("node"));
        a.text(a.page, txIn ? "Unplug the TX." : "Plug in the gateway.", 24, true);
        a.text(a.page, txIn ? "Give it its own power, then plug in the gateway. This moves on by itself."
                : "Leave the TX powered. If the gateway is new, " + Product.NAME + " gets installed on it first: pick " + gwName() + ".", 14, false).setTextColor(Cine.DIM);
        a.back("Cancel", this::finish);
    }

    private static String gwName() {
        for (Boards.Board b : Boards.ALL) if (b.gateway) return b.shown();
        return "the gateway board";
    }

    /** Saved: the other TXs of the job, if there are any, then its own page. */
    private void another(JSONObject g) {
        final JSONObject gw = Store.boardIn(g, done);
        a.text(a.page, "The gateway is paired.", 24, true);
        final Map<String, CheckBox> t = new LinkedHashMap<>();
        for (JSONObject x : TxSet.all(g)) if (!x.optString("node").equals(tx) && gw != null) {
            if (t.isEmpty()) a.text(a.page, "Should it hear another TX too?", 17, true);
            t.put(x.optString("node"), a.check(a.page, x.optString("name"), Keys.listens(g, done).contains(x.optString("node"))));
        }
        a.mainButton(a.page, "Next", v -> {
            Set<String> l = one(tx);
            for (Map.Entry<String, CheckBox> e : t.entrySet()) if (e.getValue().isChecked()) l.add(e.getKey());
            final Boards.Board bd = Boards.byId(a.info == null ? "" : a.info.optString("board"));
            if (l.equals(Keys.listens(g, done)) || bd == null) { a.guide = null; new GatewayPage(a).show(); }
            else { final String n = done; done = null; save(n, bd, l); }
        });
        a.back("Finish", this::finish);
    }

    private void finish() {
        a.guide = null;
        stop();
        if (a.port != null && a.info != null) a.boardPage(); else a.home();
    }

    private void save(String node, Boards.Board bd, Set<String> listens) {
        a.stopLive();
        a.busy = true;
        final Sequence sq = new Sequence(a, "Saving the gateway");
        a.bg.execute(() -> {
            String err = null;
            try {
                JSONObject g = a.store.group(gid), old = Store.boardIn(g, node);
                int n = GwNames.all(g).size();
                String name = old != null ? old.optString("name") : n == 0 ? "Gateway" : "Gateway " + (n + 1);
                JSONObject rec = new JSONObject().put("node", node).put("name", name).put("role", "Gateway").put("board", bd.id)
                        .put("inputs", new JSONArray()).put("outputs", new JSONArray()).put("listens", new JSONArray(listens)).put("updated", System.currentTimeMillis());
                if (old != null && old.has("alarms")) rec.put("alarms", old.get("alarms"));
                a.store.putBoard(gid, rec);
                g = a.store.group(gid);
                JSONObject sec = a.store.sec(g);
                JSONObject keys = Keys.forBoard(sec, g, node, listens, false);
                a.store.putSec(gid, sec);
                sq.step("Sending the settings", 30);
                JSONObject r = a.node.send(new JSONObject().put("cmd", "config").put("config", GwNames.config(g, keys, name, bd.ledPin, bd.ledType)), 5000);
                if (r == null) throw new Exception("The board didn't answer.");
                if (!r.optBoolean("ok")) {
                    if (old == null) a.store.removeBoard(node);
                    throw new Exception(r.optString("error", "The board refused the settings."));
                }
                sq.done("its own key with each TX");
                rec.put("keys", true);
                a.store.putBoard(gid, rec);
                sq.step("Telling it the names", 55);
                String e = GatewayPage.sendNames(a, gid, node);
                if (e != null) sq.note(e); else sq.done("names sent. No keys, PINs or sequences go with them");
                a.backupSoon();
                sq.step("Listening for the TX", 75);
                boolean heard = false;
                long end = System.currentTimeMillis() + 12000;
                while (!heard && System.currentTimeMillis() < end) {
                    JSONObject s = a.node.cmd("gw", 1500);
                    JSONArray bs = s == null ? null : s.optJSONArray("boards");
                    for (int i = 0; bs != null && i < bs.length(); i++) heard |= tx.equals(bs.optJSONObject(i).optString("node")) && bs.optJSONObject(i).optBoolean("up");
                    if (!heard) Thread.sleep(500);
                }
                if (heard) sq.done("it can hear the TX"); else sq.note("can't hear the TX yet (is it powered?)");
                JSONObject inf = a.node.info(3);
                if (inf != null) a.info = inf;
                sq.step("Done", 100);
            } catch (Exception e) { err = e.getMessage() == null ? "It didn't work." : e.getMessage(); }
            final String fe = err;
            if (fe != null) sq.note(fe);
            sq.finish(() -> {
                a.busy = false;
                if (fe != null) { wrong = "Didn't save: " + fe; off = true; } else done = node;
                a.guide = this;
                show();
            });
        });
    }
}
