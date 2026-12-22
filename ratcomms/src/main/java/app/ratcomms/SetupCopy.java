package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Copying a setup from one board to another, without Android, so the PC tests can run it: what a pulled
 * setup holds (never a secret, never the identity) and what changes when it's loaded onto another board.
 */
class SetupCopy {
    /** What goes in a pulled setup. Kept here so nothing secret can slip in by accident. */
    static final String[] SECRET = {"key", "codes", "codes_count", "cards", "combos", "group", "keys", "as"};

    static JSONObject make(JSONObject info) throws Exception { return make(info, null); }

    /** With this phone's own notes on the board (what each input is for, timings), so a loaded copy can be edited like the original. */
    static JSONObject make(JSONObject info, JSONObject appSetup) throws Exception {
        JSONObject cfg = new JSONObject(info.optJSONObject("config") == null ? "{}" : info.getJSONObject("config").toString());
        for (String k : SECRET) cfg.remove(k);
        // Ghost Start / Ghost Switch are kept as which pins they guard; the sequence that unlocks them is a combo (gone above).
        JSONObject from = new JSONObject()
                .put("name", cfg.optString("name"))
                .put("board", info.optString("board"))
                .put("fw", info.optString("fw").replace("ratcomms ", ""));
        JSONObject p = new JSONObject()
                .put("ratcomms_setup", 1)
                .put("pulled", new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", java.util.Locale.ROOT).format(new java.util.Date()))
                .put("side", side(cfg))
                .put("from", from)
                .put("config", cfg);
        if (appSetup != null) {
            JSONObject st = new JSONObject(appSetup.toString());
            st.remove("sig");   // tied to the old TX
            p.put("app_setup", st);
        }
        return p;
    }

    /** TX or RX, from the board's own role, or from what it has when the role is missing. */
    static String side(JSONObject cfg) {
        String r = cfg.optString("role");
        if (r.equals("TX") || r.equals("RX") || r.equals("RW") || r.equals("TRX")) return r;
        JSONArray ins = cfg.optJSONArray("inputs");
        return ins != null && ins.length() > 0 ? "TX" : "RX";
    }

    /** True if no secret is anywhere in it. Checked before anything leaves the phone. */
    static boolean clean(JSONObject p) {
        JSONObject cfg = p.optJSONObject("config");
        if (cfg != null) for (String k : SECRET) if (cfg.has(k)) return false;
        return noSecretKeys(p);
    }

    static boolean noSecretKeys(Object o) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                if (k.equals("key") || k.equals("codes") || k.equals("cards") || k.equals("combos")) return false;
                if (!noSecretKeys(j.opt(k))) return false;
            }
        } else if (o instanceof JSONArray) {
            JSONArray x = (JSONArray) o;
            for (int i = 0; i < x.length(); i++) if (!noSecretKeys(x.opt(i))) return false;
        }
        return true;
    }

    /** Everything that belongs to the old board and never to a copy. */
    static JSONObject strip(JSONObject c) {
        for (String k : SECRET) c.remove(k);
        c.remove("pair_lock");   // the pairing lock and Ghost Start are set per board, on its own Security tab
        c.remove("ghost");
        return c;
    }

    /**
     * Moves every input (TX) or output (RX) to the new board's own pins, in the order the app would hand
     * them out, and lists what changed. Returns a problem, or null.
     */
    static String movePins(JSONObject cfg, JSONObject app, Boards.Board to, List<String> moved) throws Exception {
        boolean outs = "RX".equals(side(cfg));
        JSONArray l = cfg.optJSONArray(outs ? "outputs" : "inputs");
        List<Integer> free = Job.pins(to, outs);
        if (l == null) return null;
        if (l.length() > free.size()) return "That setup has " + l.length() + (outs ? " outputs" : " inputs") + " and this board has room for " + free.size() + ".";
        Map<Integer, Integer> byCh = new HashMap<>();
        for (int i = 0; i < l.length(); i++) {
            JSONObject x = l.getJSONObject(i);
            int was = x.optInt("pin"), now = free.get(i);
            byCh.put(x.optInt("ch"), now);
            x.put("pin", now);
            if (now >= 100 && !outs && "down".equals(x.optString("pull"))) {
                x.put("pull", "up");   // expander pins only pull up
                x.put("active_low", !x.optBoolean("active_low"));
            }
            moved.add(x.optString("name") + ": " + (was < 0 ? "none" : "" + was) + " → " + to.label(now));
        }
        JSONArray al = app == null ? null : app.optJSONArray(outs ? "outputs" : "inputs");
        for (int i = 0; al != null && i < al.length(); i++) {
            JSONObject x = al.getJSONObject(i);
            Integer p = byCh.get(x.optInt("ch"));
            if (p != null) x.put("pin", p);
        }
        int[] cable = Job.cable(to);
        if (cfg.has("wired")) {
            if (cable == null) {
                if ("none".equals(cfg.optString("link"))) return "That setup talks over a cable, and this board has no pins to spare for one.";
                cfg.remove("wired");
            } else cfg.getJSONObject("wired").put("tx", cable[0]).put("rx", cable[1]);
        }
        if (app != null && app.has("cable")) {
            if (cable == null) app.remove("cable");
            else app.put("cable", new JSONObject().put("tx", cable[0]).put("rx", cable[1]));
        }
        return null;
    }

    /** Points every rule, starter interlock and arm switch at the new TX. */
    static void retarget(Object o, String tx) throws Exception {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            if (j.has("src")) j.put("src", tx);
            for (java.util.Iterator<String> it = j.keys(); it.hasNext(); ) retarget(j.opt(it.next()), tx);
        } else if (o instanceof JSONArray) {
            JSONArray x = (JSONArray) o;
            for (int i = 0; i < x.length(); i++) retarget(x.opt(i), tx);
        }
    }

    /**
     * An RX copy that listened to several TX boards (item 56): only its first TX's links come across, because the copy goes to
     * one new TX. Returns how many links were left behind. Do this before retarget.
     */
    static int firstTxOnly(JSONObject cfg, JSONObject app) throws Exception {
        JSONArray map = cfg.optJSONArray("map"), keep = new JSONArray();
        String first = app == null ? "" : app.optString("tx");
        if (first.isEmpty() && map != null && map.length() > 0) first = map.getJSONObject(0).optString("src");
        int gone = 0;
        for (int i = 0; map != null && i < map.length(); i++) {
            JSONObject m = map.getJSONObject(i);
            boolean ok = first.equals(m.optString("src"));
            JSONArray q = m.optJSONArray("req");
            for (int k = 0; q != null && k < q.length(); k++) ok &= !q.getJSONObject(k).has("src") || first.equals(q.getJSONObject(k).optString("src"));
            if (ok) keep.put(m); else gone++;
        }
        if (gone > 0) cfg.put("map", keep);
        JSONObject arm = cfg.optJSONObject("arm");
        if (arm != null && !first.equals(arm.optString("src"))) cfg.remove("arm");
        if (app == null) return gone;
        app.remove("txs");
        JSONArray os = app.optJSONArray("outputs");
        for (int i = 0; os != null && i < os.length(); i++) {
            JSONArray by = os.getJSONObject(i).optJSONArray("by"), nb = new JSONArray();
            for (int k = 0; by != null && k < by.length(); k++) if (TxSet.slot(by.optInt(k)) == 0) nb.put(by.optInt(k));
            if (by != null) os.getJSONObject(i).put("by", nb);
        }
        return gone;
    }

    /** TX input channels the RX listens to that the TX doesn't have (by its record on this phone). */
    static List<Integer> missing(JSONObject cfg, JSONObject txRec) {
        List<Integer> m = new ArrayList<>();
        JSONObject st = txRec == null ? null : txRec.optJSONObject("setup");
        JSONArray ins = st == null ? null : st.optJSONArray("inputs");
        if (ins == null) return m;
        java.util.Set<Integer> have = new java.util.HashSet<>();
        for (int i = 0; i < ins.length(); i++) have.add(ins.optJSONObject(i).optInt("ch"));
        JSONArray map = cfg.optJSONArray("map");
        for (int i = 0; map != null && i < map.length(); i++) {
            int ch = map.optJSONObject(i).optInt("in");
            if (!have.contains(ch) && !m.contains(ch)) m.add(ch);
        }
        return m;
    }
}
