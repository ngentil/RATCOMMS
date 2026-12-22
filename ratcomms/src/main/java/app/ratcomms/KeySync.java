package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Set;

/**
 * Gives a board its own keys (see Keys) right after its setup is saved. Only over the USB cable, or Bluetooth while
 * claiming a new board: the board refuses keys over Bluetooth service mode. Keys never go in a log, a toast or an export.
 */
final class KeySync {
    private KeySync() {}

    /** True when boards in this group get keys of their own. */
    static boolean on(JSONObject group) {
        return group != null && group.optBoolean("encrypt", true) && (Keys.separate(group) || group.optBoolean("moving"));
    }

    /**
     * Before sending a setup: a message when the board's firmware is too old for this group, or null. `group` null
     * means a new group is about to be made, with separate keys when `encrypt` is on.
     */
    static String check(MainActivity a, JSONObject group, boolean encrypt) {
        JSONObject info = a.info;
        if (info == null || (a.viaBle() && !a.node.claiming())) return null;
        // A group in long range mode: a board that can't hear it would miss everything (firmware 0.31.0).
        String lr = group != null && GroupSet.lr(group) && Fw.older(info.optString("fw"), GroupSet.LR_FW)
                ? "This group uses long range mode, which needs firmware " + GroupSet.LR_FW + " or newer. This board has "
                  + info.optString("fw").replace("ratcomms ", "") + ". Update its firmware first, then save again." : null;
        if (group == null ? !encrypt : !on(group)) return lr;
        if (Keys.fwOk(info.optString("fw"))) return lr;
        String fw = info.optString("fw").replace("ratcomms ", "");
        return "In this job each board keeps its own key, and this board's firmware is too old for that (it has "
                + (fw.isEmpty() ? "older firmware" : fw) + ", it needs " + Keys.MIN_FW + " or newer). Update its firmware first, then try again.";
    }

    /**
     * After the board took its setup: gives it its keys and marks its record. `record` is the board's record about to
     * be saved; `more` is a board it listens to that isn't in the setup yet (an RX's TX), or "". Saves the keys first.
     */
    static void give(MainActivity a, String groupId, String node, JSONObject conf, JSONObject record, String more) throws Exception {
        JSONObject group = a.store.group(groupId);
        if (!on(group)) return;
        if (a.viaBle() && !a.node.claiming()) return;   // service mode keeps the keys it has
        Set<String> mine = Keys.sources(conf, node);
        JSONObject st = record.optJSONObject("setup");
        String tx = st == null ? "" : st.optString("tx", "");
        if (!tx.isEmpty() && !tx.equals(node)) mine.add(tx);
        if (more != null && !more.isEmpty() && !more.equals(node)) mine.add(more);
        record.put("listens", new JSONArray(mine));
        // The group as it will be once this record is saved, so the board is listed for its partners.
        JSONArray b = group.optJSONArray("boards"), nb = new JSONArray();
        for (int i = 0; b != null && i < b.length(); i++) if (!node.equals(b.optJSONObject(i).optString("node"))) nb.put(b.get(i));
        nb.put(record);
        group.put("boards", nb);
        JSONObject sec = a.store.sec(group);
        JSONObject k = Keys.forBoard(sec, group, node, mine, group.optBoolean("moving"));
        a.store.putSec(groupId, sec);   // before the board has them, so a lost reply never leaves keys only on the board
        JSONObject r = a.node.send(new JSONObject().put("cmd", "keys").put("keys", k), 5000);
        if (r == null) throw new Exception("The board didn't answer when given its new key.");
        if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The board refused its new key."));
        record.put("keys", true);
        record.put("conf", copyConf(conf));   // so a dead board can be replaced (SwapPage): nothing secret in it
    }

    /** The board's setup without anything secret: keys, keypad codes, cards, switch sequences. */
    static JSONObject copyConf(JSONObject conf) throws Exception {
        JSONObject c = new JSONObject(conf.toString());
        boolean cards = c.has("cards"), codes = c.has("codes") || c.optInt("codes_count") > 0;
        for (String k : SetupCopy.SECRET) c.remove(k);
        if (cards) c.put("had_cards", true);
        if (codes) c.put("had_codes", true);
        return c;
    }

    /**
     * Moves one board of an old group (or one that missed its keys) to its own keys without changing its setup.
     * `cfg` is the setup the board reported. Runs off the UI thread. Returns null, or why it couldn't.
     */
    static String move(MainActivity a, String groupId, String node, JSONObject cfg) {
        try {
            JSONObject g = a.store.group(groupId);
            JSONObject rec = g == null ? null : Store.boardIn(g, node);
            if (rec == null) return "This phone doesn't have this board in a group.";
            if (a.viaBle() && !a.node.claiming()) return "Giving a board its own key needs the USB cable.";
            String ck = check(a, g, true);
            if (ck != null) return ck;
            give(a, groupId, node, cfg == null ? new JSONObject() : cfg, rec, "");
            a.store.putBoard(groupId, rec);
            finishMove(a.store, groupId);
            a.backupSoon();
            return null;
        } catch (Exception e) {
            return e.getMessage() == null ? "It didn't work." : e.getMessage();
        }
    }

    /** Starts moving an old group: boards keep the shared key too until every one of them has its own. */
    static void startMove(Store store, String groupId) throws Exception {
        JSONObject g = store.group(groupId);
        if (g == null || Keys.separate(g) || !g.optBoolean("encrypt", true)) return;
        g.put("moving", true);
        store.putGroup(g);
    }

    /**
     * "Cancel upgrade": the reminder goes and the boards stay as they are. Nothing is sent. A board that already has its own
     * key keeps it and the shared one, so every board still understands every other; the phone's copies stay too, and
     * starting again later carries on from there.
     */
    static void cancelMove(Store store, String groupId) throws Exception {
        JSONObject g = store.group(groupId);
        if (g == null || !Keys.cancelMove(g)) return;
        store.putGroup(g);
    }

    /** The names of the boards in a group still to move, or an empty list. */
    static java.util.List<String> stillToMove(JSONObject g) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (g == null || !g.optBoolean("moving")) return out;
        for (String n : Keys.unmoved(g)) {
            JSONObject b = Store.boardIn(g, n);
            String nm = b == null ? "" : b.optString("name");
            out.add(nm.isEmpty() ? "Board " + n : nm);
        }
        return out;
    }

    /** After a board was saved: an old group whose boards have all moved becomes a separate-keys group. */
    static void finishMove(Store store, String groupId) {
        try {
            JSONObject g = store.group(groupId);
            if (g == null || !g.optBoolean("moving") || !Keys.unmoved(g).isEmpty()) return;
            g.remove("moving");
            g.put("sep", true);
            store.putGroup(g);
        } catch (Exception ignored) {}
    }
}
