package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashSet;
import java.util.Set;

/** Separate keys on the phone: the same keys as the board works out, given to the right boards only. */
public class KeysTest {
    static int bad = 0;
    static void check(boolean c, String what) { if (!c) { System.out.println("FAIL " + what); bad++; } }

    static Set<String> set(String... s) { Set<String> o = new LinkedHashSet<>(); for (String x : s) o.add(x); return o; }

    static JSONObject board(String node, String side, String tx) throws Exception {
        JSONObject st = new JSONObject().put("side", side);
        if (tx != null) st.put("tx", tx);
        return new JSONObject().put("node", node).put("name", node).put("setup", st);
    }

    static JSONObject peer(JSONObject keys, String node) {
        JSONArray p = keys.optJSONArray("peers");
        for (int i = 0; p != null && i < p.length(); i++) if (node.equals(p.optJSONObject(i).optString("node"))) return p.optJSONObject(i);
        return null;
    }

    /** The key board `me` uses with `p`, as the firmware works it out from its keys. */
    static String used(JSONObject keys, String group, String p) {
        JSONObject x = peer(keys, p);
        if (x != null && x.has("key")) return x.optString("key");
        return Keys.derive(keys.optString("master"), group, p);
    }

    public static void main(String[] args) throws Exception {
        // Same answer as the firmware (test_pairs.cpp, and Python's hmac).
        check(Keys.derive("0000000000000000000000000000000000000000000000000000000000000000", "01020304", "0a0b0c0d")
                .equals("1f00a7c6c05cf74c8b77e133b06d7bbc2d4e4e9efef2ad5cab571c99633f445e"), "derive matches the firmware");
        check(Keys.fwOk("ratcomms 0.28.0") && Keys.fwOk("0.29.1") && !Keys.fwOk("ratcomms 0.27.0") && !Keys.fwOk(""), "firmware check");

        // Sources: every src in a setup, but not itself.
        JSONObject conf = new JSONObject("{\"map\":[{\"src\":\"aaaa0001\",\"in\":1},{\"src\":\"aaaa0001\",\"in\":2}],\"arm\":{\"src\":\"aaaa0002\"},"
                + "\"combos\":{\"pair\":{\"steps\":[{\"src\":\"bbbb0001\"}]}},\"name\":\"x\"}");
        check(Keys.sources(conf, "bbbb0001").equals(set("aaaa0001", "aaaa0002")), "sources found");

        // A job: one TX, two RX boards.
        String G = "a1b2c3d4", TX = "aaaa0001", R1 = "bbbb0001", R2 = "bbbb0002";
        JSONObject g = new JSONObject().put("id", G).put("sep", true).put("boards", new JSONArray()
                .put(board(TX, "tx", null)).put(board(R1, "rx", TX)).put(board(R2, "rx", TX)));
        JSONObject sec = new JSONObject();
        JSONObject kt = Keys.forBoard(sec, g, TX, set(), false);
        JSONObject k1 = Keys.forBoard(sec, g, R1, set(TX), false);
        JSONObject k2 = Keys.forBoard(sec, g, R2, set(TX), false);
        check(peer(kt, R1) != null && peer(kt, R2) != null && !peer(kt, R1).has("key"), "the TX lists both RXs and works their keys out");
        check(used(kt, G, R1).equals(used(k1, G, TX)), "TX and RX1 share a key");
        check(used(kt, G, R2).equals(used(k2, G, TX)), "TX and RX2 share a key");
        check(!used(k1, G, TX).equals(used(k2, G, TX)), "the two RXs have different keys");
        check(peer(k1, R2) == null, "an RX gets no key for the other RX");
        check(!k1.optString("ble").equals(k2.optString("ble")) && !k1.optString("ble").equals(kt.optString("ble")), "each board its own Bluetooth key");
        check(!k1.optString("master").equals(kt.optString("master")), "an RX never gets the TX's master");
        check(Keys.bleKey(sec, R1).equals(k1.optString("ble")), "the phone signs with that board's Bluetooth key");
        check(!kt.optBoolean("old"), "a new job doesn't keep the shared key");

        // Two-way boards: the lower id works the key out, the other gets it given.
        String A = "cccc0001", B = "cccc0002";
        JSONObject tw = new JSONObject().put("id", G).put("boards", new JSONArray()
                .put(new JSONObject().put("node", A).put("listens", new JSONArray().put(B)))
                .put(new JSONObject().put("node", B).put("listens", new JSONArray().put(A))));
        JSONObject s2 = new JSONObject();
        JSONObject ka = Keys.forBoard(s2, tw, A, set(B), true), kb = Keys.forBoard(s2, tw, B, set(A), true);
        check(used(ka, G, B).equals(used(kb, G, A)), "two-way boards share one key");
        check(!peer(ka, B).has("key") && peer(kb, A).has("key"), "the lower id is the owner");
        check(ka.optBoolean("old"), "old kept while moving");

        // Moving an old group: what's left to move.
        JSONObject old = new JSONObject().put("id", G).put("moving", true).put("boards", new JSONArray()
                .put(board(TX, "tx", null).put("keys", true)).put(board(R1, "rx", TX)));
        check(Keys.unmoved(old).equals(set(R1)) && Keys.halfMoved(old), "half-moved job is noticed");
        old.getJSONArray("boards").getJSONObject(1).put("keys", true);
        check(!Keys.halfMoved(old), "fully moved");

        // Cancel upgrade: opening the page starts nothing, cancelling takes no key away, and it can be started again.
        JSONObject up = new JSONObject().put("id", G).put("boards", new JSONArray().put(board(TX, "tx", null)).put(board(R1, "rx", TX)));
        check(Keys.toUpgrade(up).equals(set(TX, R1)) && !up.has("moving"), "looking at what's to do changes nothing");
        check(!Keys.cancelMove(up), "nothing to cancel yet");
        up.put("moving", true);
        String before = up.getJSONArray("boards").toString();
        check(Keys.cancelMove(up) && !Keys.halfMoved(up) && !Keys.separate(up), "none done: the reminder goes");
        check(up.getJSONArray("boards").toString().equals(before), "the boards' records don't change");
        check(Keys.toUpgrade(up).equals(set(TX, R1)), "it can be started again");
        JSONObject s3 = new JSONObject();
        up.put("moving", true);
        JSONObject given = Keys.forBoard(s3, up, TX, set(), up.optBoolean("moving"));
        up.getJSONArray("boards").getJSONObject(0).put("keys", true);
        String sealed = s3.toString();
        check(Keys.cancelMove(up) && given.optBoolean("old"), "one of two done: the done one still has the shared key too");
        check(s3.toString().equals(sealed), "the phone keeps its copy of the keys");
        check(Keys.toUpgrade(up).equals(set(R1)), "started again, only the other one is left");
        up.put("moving", true);
        JSONObject second = Keys.forBoard(s3, up, R1, set(TX), true);
        check(used(second, G, TX).equals(used(given, G, R1)), "and it still pairs with the one done before");
        check(Keys.toUpgrade(new JSONObject(up.toString()).put("encrypt", false)).isEmpty(), "not encrypted: nothing to upgrade");
        check(!Keys.cancelWords(new java.util.ArrayList<>()).contains("Already done") && Keys.cancelWords(java.util.Arrays.asList("Gate TX")).contains("Already done: Gate TX. It keeps"), "cancel words");

        // Replace a dead RX from its TX: the TX gives the new RX a fresh key; RX2 is untouched.
        String oldR1 = used(k1, G, TX);
        Keys.swapStart(sec, g, R1, set(TX));
        check(Keys.pending(g, R1).equals(set(TX)), "the TX still to visit");
        String fresh = Keys.random32();
        Keys.swapVisited(sec, g, TX, fresh, "500");
        JSONObject nk1 = Keys.forBoard(sec, g, R1, set(TX), false), nkt = Keys.forBoard(sec, g, TX, set(), false);
        check(used(nk1, G, TX).equals(fresh) && used(nkt, G, R1).equals(fresh), "new RX1 and the TX share the fresh key");
        check(!fresh.equals(oldR1), "the old RX1's key is no longer used");
        check(used(nkt, G, R2).equals(used(k2, G, TX)), "RX2 keeps working as it was");
        check(Keys.counterFrom(g).equals(String.valueOf(500L + (1L << 20))), "the new board starts above the floor");

        // Stopped before any board was visited: the phone's keys are what the boards still hold.
        g.remove("swap");
        String had = sec.getJSONObject("b").toString();
        for (String dd : new String[]{TX, R1}) {
            Keys.swapStart(sec, g, dd, dd.equals(TX) ? set(R1, R2) : set(TX));
            check(!sec.getJSONObject("b").toString().equals(had), "a swap makes new keys for " + dd);
            Keys.swapCancel(sec, g);
            check(!g.has("swap") && !sec.has("was"), "nothing left of a stopped swap");
            check(used(Keys.forBoard(sec, g, TX, set(), false), G, R1).equals(fresh), "stopping keeps RX1's key");
            check(used(Keys.forBoard(sec, g, R2, set(TX), false), G, TX).equals(used(k2, G, TX)), "stopping keeps RX2's key");
            check(Keys.forBoard(sec, g, TX, set(), false).optString("ble").equals(kt.optString("ble")), "stopping keeps the Bluetooth key");
        }

        // Replace a dead TX, visiting each RX: until an RX is visited the new TX gets no key for it.
        g.remove("swap");
        Keys.swapStart(sec, g, TX, set(R1, R2));
        String f1 = Keys.random32(), f2 = Keys.random32();
        Keys.swapVisited(sec, g, R1, f1, "900");
        JSONObject half = Keys.forBoard(sec, g, TX, set(), false);
        check(peer(half, R1) != null && peer(half, R1).optString("key").equals(f1), "visited RX1: fresh key");
        check(peer(half, R2) == null, "RX2 not visited yet: no key for it");
        check(!half.optString("master").equals(kt.optString("master")), "the new TX has a fresh master");
        Keys.swapVisited(sec, g, R2, f2, "800");
        JSONObject full = Keys.forBoard(sec, g, TX, set(), false);
        check(used(full, G, R2).equals(f2) && Keys.pending(g, TX).isEmpty(), "every RX visited");
        check(Keys.counterFrom(g).equals(String.valueOf(900L + (1L << 20))), "floor is the highest one");
        // Saving RX2 again later gives it the fresh key, not the one worked out from the dead TX's master.
        check(used(Keys.forBoard(sec, g, R2, set(TX), false), G, TX).equals(f2), "RX2 keeps the fresh key");

        // Backups: an old one restores as it was, a new one keeps the keys beside the groups.
        JSONObject v1 = new JSONObject("{\"v\":1,\"groups\":[{\"id\":\"a1b2c3d4\",\"key\":\"00\",\"sep\":true}]}");
        JSONObject r1 = BackupFormat.read(v1);
        check(!r1.getJSONObject("secrets").keys().hasNext() && !r1.getJSONArray("groups").getJSONObject(0).has("sep"), "version 1 restores as an old group");
        JSONObject mine = new JSONObject().put(G, sec);
        JSONObject v2 = BackupFormat.make(new JSONArray().put(new JSONObject().put("id", G).put("key", "00").put("sep", true)), mine, 1);
        JSONObject r2 = BackupFormat.read(new JSONObject(v2.toString()));
        check(r2.getJSONObject("secrets").has(G) && r2.getJSONArray("groups").getJSONObject(0).optBoolean("sep"), "version 2 keeps the keys");
        check(!r2.getJSONArray("groups").getJSONObject(0).has("sec"), "keys never inside a group");
        boolean refused = false;
        try { BackupFormat.read(new JSONObject("{\"v\":3,\"groups\":[]}")); } catch (Exception e) { refused = true; }
        check(refused, "a newer backup is refused, not half read");

        // Keys and sequences never reach the installer log.
        String sent = new JSONObject().put("cmd", "keys").put("keys", kt).toString();
        String logged = Trace.mask(sent);
        check(!logged.contains(kt.optString("master")) && !logged.contains(kt.optString("ble")), "keys masked in the log");
        String seq = "{\"cmd\":\"swap_check\",\"dead\":\"aaaa0001\",\"steps\":[{\"src\":\"aaaa0001\",\"in\":2,\"presses\":3}]}";
        check(!Trace.mask(seq).contains("presses"), "sequence masked in the log");
        check(!Trace.mask(new JSONObject().put("cmd", "swap_in").put("key", fresh).toString()).contains(fresh), "fresh key masked");

        if (bad > 0) throw new AssertionError(bad + " key check(s) failed");
        System.out.println("keys: all good");
    }
}
