package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;

/** Home screen groups: contents, warnings, empty groups, repeated names, groups left behind by a move. */
public class GroupsTest {
    static int fails = 0;
    static void check(boolean ok, String what) { if (!ok) { fails++; System.out.println("FAIL " + what); } }
    static void same(Object want, Object got, String what) { check(want.equals(got), what + ": want [" + want + "] got [" + got + "]"); }

    static JSONObject board(String node, String name, String side, String type, String tx) throws Exception {
        JSONObject st = new JSONObject().put("side", side).put("type", type);
        if (tx != null) st.put("tx", tx);
        return new JSONObject().put("node", node).put("name", name).put("role", side.equals("tx") ? "Sender" : "Receiver").put("setup", st);
    }

    static JSONObject group(String id, String name, JSONObject... boards) throws Exception {
        JSONArray b = new JSONArray();
        for (JSONObject x : boards) b.put(x);
        return new JSONObject().put("id", id).put("name", name).put("boards", b);
    }

    public static void main(String[] a) throws Exception {
        JSONObject gate = group("g1", "Gate or door", board("n1", "Gate TX", "tx", "gate", null), board("n2", "Gate RX", "rx", "gate", "n1"));
        same("1 TX, 1 RX", Groups.contents(gate), "contents");
        same(0, Groups.warnings(gate).size(), "paired group has no warning");
        check(Groups.cardsUseful(gate), "gates can use cards");

        JSONObject bike = group("g2", "Motorcycle", board("n3", "Bike TX", "tx", "bike", null));
        same(Collections.singletonList("No RX paired"), Groups.warnings(bike), "TX alone");
        check(!Groups.cardsUseful(bike), "vehicles never get cards");
        check(!Groups.showCards(bike), "no cards row on a vehicle");

        JSONObject orphan = group("g3", "Pump", board("n4", "Pump RX", "rx", "pump", "n9"));
        same(Collections.singletonList("Pump RX: No TX paired"), Groups.warnings(orphan), "RX without its TX");

        JSONObject empty = group("g4", "Motorcycle");
        JSONObject emptyCards = group("g5", "Old gate");
        emptyCards.put("cards", new JSONArray().put(new JSONObject().put("uid", "AABBCC").put("name", "Dave")));
        check(Groups.clearable(empty), "empty group can be cleared");
        check(!Groups.clearable(emptyCards), "never clear a group with cards");
        check(Groups.showCards(group("g6", "Bike 2", board("n7", "x", "tx", "bike", null)).put("cards", emptyCards.optJSONArray("cards"))), "saved cards always show");

        JSONArray gs = new JSONArray().put(gate).put(bike).put(orphan).put(empty).put(emptyCards);
        same(1, Groups.clearableCount(gs), "one clearable");
        same(4, Groups.withoutEmpty(gs).length(), "clear keeps the rest");

        // Repeated names: the second Motorcycle becomes Motorcycle 2.
        JSONArray two = new JSONArray().put(group("a", "Motorcycle")).put(group("b", "Motorcycle")).put(group("c", "motorcycle"));
        check(Groups.numberRepeats(two), "repeats changed");
        same("Motorcycle", two.optJSONObject(0).optString("name"), "first keeps its name");
        same("Motorcycle 2", two.optJSONObject(1).optString("name"), "second numbered");
        same("motorcycle 3", two.optJSONObject(2).optString("name"), "third numbered");
        check(!Groups.numberRepeats(two), "no change second time");
        same("Motorcycle 4", Groups.uniqueName(two, "Motorcycle", null), "new group takes the next number");
        same("Motorcycle 2", Groups.uniqueName(two, "Motorcycle 2", "b"), "a group keeps its own name");
        same("Group", Groups.uniqueName(new JSONArray(), "  ", null), "blank name");

        // A board moved out: its old group goes if it's now empty, unless it has cards or it's where the board went.
        JSONArray moved = new JSONArray().put(group("x", "Old")).put(group("y", "New", board("n1", "TX", "tx", "gate", null)))
                .put(emptyCards).put(group("z", "Untouched"));
        JSONArray left = Groups.dropLeftBehind(moved, new java.util.HashSet<>(java.util.Arrays.asList("x", "g5")), "y");
        same(3, left.length(), "only the emptied group goes");
        same("y", left.optJSONObject(0).optString("id"), "target stays");
        same("g5", left.optJSONObject(1).optString("id"), "group with cards stays");
        same("z", left.optJSONObject(2).optString("id"), "groups it never left stay, even empty");
        same(1, Groups.dropLeftBehind(new JSONArray().put(group("y", "New")), Collections.singleton("y"), "y").length(), "never drop the target");

        // Older boards from the detailed setup.
        JSONObject old = group("o", "Old", new JSONObject().put("node", "n8").put("name", "Reader").put("role", "Transceiver"),
                new JSONObject().put("node", "n9").put("name", "Ute").put("role", "Vehicle"));
        same("1 TRX, 1 Ratwire", Groups.contents(old), "older roles");
        check(Groups.cardsUseful(old), "older card reader setups can use cards");

        if (fails > 0) { System.out.println(fails + " failed"); System.exit(1); }
        System.out.println("GroupsTest ok");
    }
}
