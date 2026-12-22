package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * How groups are shown and tidied on the home screen: what's in each, what's missing, empty groups, repeated names.
 * Groups and their names live only on this phone (boards only know the group id), so tidying never touches a board.
 * No Android here, so it's tested on the PC (ratcomms/pctest).
 */
final class Groups {
    private Groups() {}

    static boolean isTx(JSONObject b) {
        JSONObject st = b.optJSONObject("setup");
        return st != null ? "tx".equals(st.optString("side")) : "Sender".equals(b.optString("role"));
    }

    static boolean isRx(JSONObject b) {
        JSONObject st = b.optJSONObject("setup");
        return st != null ? "rx".equals(st.optString("side")) : "Receiver".equals(b.optString("role"));
    }

    static JSONArray boards(JSONObject g) {
        JSONArray b = g.optJSONArray("boards");
        return b == null ? new JSONArray() : b;
    }

    static int cardCount(JSONObject g) {
        JSONArray c = g.optJSONArray("cards");
        return c == null ? 0 : c.length();
    }

    static boolean empty(JSONObject g) { return boards(g).length() == 0; }

    /** An empty group the app may clear: never one with access cards saved. */
    static boolean clearable(JSONObject g) { return empty(g) && cardCount(g) == 0; }

    /** What's in it, like "1 TX, 1 RX". */
    static String contents(JSONObject g) {
        JSONArray b = boards(g);
        if (b.length() == 0) return "No boards";
        int tx = 0, rx = 0, trx = 0, vehicle = 0, gw = 0, other = 0;
        for (int i = 0; i < b.length(); i++) {
            JSONObject x = b.optJSONObject(i);
            if (isTx(x)) tx++;
            else if (isRx(x)) rx++;
            else if ("Transceiver".equals(x.optString("role"))) trx++;
            else if ("Vehicle".equals(x.optString("role"))) vehicle++;
            else if ("Gateway".equals(x.optString("role"))) gw++;
            else other++;
        }
        List<String> p = new ArrayList<>();
        if (tx > 0) p.add(tx + " TX");
        if (rx > 0) p.add(rx + " RX");
        if (trx > 0) p.add(trx + " TRX");
        if (vehicle > 0) p.add(vehicle + " Ratwire");
        if (gw > 0) p.add(gw + (gw == 1 ? " gateway" : " gateways"));
        if (other > 0) p.add(other + (other == 1 ? " board" : " boards"));
        return String.join(", ", p);
    }

    /** The board with this node id in the group, or null. */
    static JSONObject board(JSONObject g, String node) {
        JSONArray b = boards(g);
        for (int i = 0; i < b.length(); i++) if (node.equals(b.optJSONObject(i).optString("node"))) return b.optJSONObject(i);
        return null;
    }

    /** The first TX in the group, or null. */
    static JSONObject tx(JSONObject g) {
        JSONArray b = boards(g);
        for (int i = 0; i < b.length(); i++) if (isTx(b.optJSONObject(i))) return b.optJSONObject(i);
        return null;
    }

    /** What's missing: "No RX paired" on a TX with no RX, or "<RX>: No TX paired" on an RX whose TX isn't in this group. */
    static List<String> warnings(JSONObject g) {
        List<String> out = new ArrayList<>();
        JSONArray b = boards(g);
        JSONObject tx = tx(g);
        int rx = 0;
        List<String> lost = new ArrayList<>();
        for (int k = 0; k < b.length(); k++) {
            JSONObject x = b.optJSONObject(k), st = x.optJSONObject("setup");
            if (!isRx(x)) continue;
            rx++;
            if (st == null) continue;
            boolean any = false;
            for (String t : TxSet.of(st)) any |= board(g, t) != null;
            if (!any) lost.add(x.optString("name"));
        }
        if (tx == null && rx > 0 && lost.isEmpty()) for (int k = 0; k < b.length(); k++) {
            JSONObject x = b.optJSONObject(k);
            if (isRx(x)) lost.add(x.optString("name"));
        }
        if (tx != null && rx == 0) out.add("No RX paired");
        for (String n : lost) out.add(n + ": No TX paired");
        // Several TX boards (item 56): one that no RX answers yet does nothing.
        List<JSONObject> txs = TxSet.all(g);
        if (rx > 0 && txs.size() > 1) for (JSONObject t : txs) {
            boolean used = false;
            for (int k = 0; k < b.length(); k++) {
                JSONObject st = b.optJSONObject(k).optJSONObject("setup");
                used |= isRx(b.optJSONObject(k)) && (st == null || TxSet.uses(st, t.optString("node")));
            }
            if (!used) out.add(t.optString("name") + ": no RX uses it yet. Open an RX's setup and tick its inputs");
        }
        return out;
    }

    /** True when this group's job can use access cards: gates, doors, alarms, card readers. Never vehicles. */
    static boolean cardsUseful(JSONObject g) {
        JSONArray b = boards(g);
        for (int i = 0; i < b.length(); i++) {
            JSONObject x = b.optJSONObject(i), st = x.optJSONObject("setup");
            if (st != null) {
                String t = st.optString("type");
                if (t.equals("gate") || t.equals("alarm") || t.equals("own")) return true;
            } else if (!"Vehicle".equals(x.optString("role")) && !x.optString("role").isEmpty()) return true;   // older detailed setups, card readers among them
        }
        return false;
    }

    /** Show the access cards row: the job can use them, or some are saved already. */
    static boolean showCards(JSONObject g) { return cardsUseful(g) || cardCount(g) > 0; }

    /** A name no other group has: the name itself, or the name with the next number ("Motorcycle 2"). */
    static String uniqueName(JSONArray gs, String name, String selfId) {
        String base = name == null || name.trim().isEmpty() ? "Group" : name.trim();
        Set<String> taken = new HashSet<>();
        for (int i = 0; i < gs.length(); i++) {
            JSONObject x = gs.optJSONObject(i);
            if (selfId != null && selfId.equals(x.optString("id"))) continue;
            taken.add(x.optString("name").trim().toLowerCase());
        }
        if (!taken.contains(base.toLowerCase())) return base;
        for (int n = 2; ; n++) if (!taken.contains((base + " " + n).toLowerCase())) return base + " " + n;
    }

    /** Numbers groups that share a name, in list order: the first keeps it, the next is "Motorcycle 2". True if any changed. */
    static boolean numberRepeats(JSONArray gs) throws Exception {
        boolean changed = false;
        JSONArray seen = new JSONArray();
        for (int i = 0; i < gs.length(); i++) {
            JSONObject g = gs.getJSONObject(i);
            String n = uniqueName(seen, g.optString("name"), null);
            if (!n.equals(g.optString("name"))) { g.put("name", n); changed = true; }
            seen.put(g);
        }
        return changed;
    }

    /** How many empty groups the app may clear. */
    static int clearableCount(JSONArray gs) {
        int n = 0;
        for (int i = 0; i < gs.length(); i++) if (clearable(gs.optJSONObject(i))) n++;
        return n;
    }

    /** The groups left after clearing the empty ones. Groups with access cards always stay. */
    static JSONArray withoutEmpty(JSONArray gs) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < gs.length(); i++) if (!clearable(gs.optJSONObject(i))) out.put(gs.optJSONObject(i));
        return out;
    }

    /**
     * After a board moved: takes away the groups it left that now have no boards. Only those it left, never the one it
     * went to, and never one with access cards saved.
     */
    static JSONArray dropLeftBehind(JSONArray gs, Set<String> left, String into) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < gs.length(); i++) {
            JSONObject g = gs.optJSONObject(i);
            String id = g.optString("id");
            if (left.contains(id) && !id.equals(into) && clearable(g)) continue;
            out.put(g);
        }
        return out;
    }
}
