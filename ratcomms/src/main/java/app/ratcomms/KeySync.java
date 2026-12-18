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
        if (group == null ? !encrypt : !on(group)) return null;
        if (Keys.fwOk(info.optString("fw"))) return null;
        String fw = info.optString("fw").replace("ratcomms ", "");
        return "This job gives each TX and RX their own keys, which needs firmware " + Keys.MIN_FW + " or newer. This board has "
                + (fw.isEmpty() ? "older firmware" : fw) + ". Update its firmware first, then save again.";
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
        if (r == null) throw new Exception("The board didn't answer when given its own keys.");
        if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The board refused its own keys."));
        record.put("keys", true);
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
