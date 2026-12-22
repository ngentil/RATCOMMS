package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Separate keys (firmware 0.28.0): each pair of boards that talk shares its own key, so a key read off one board
 * opens nothing for another. The board that sends (the TX) holds a master key and works each receiver's key out
 * from it; each receiver is given only its own. Every board also gets its own Bluetooth key.
 *
 * The phone keeps them in the group's sealed "sec" (see Store): {"b": {node: {"m": master, "b": bluetooth,
 * "p": {partner: key}}}}. "p" holds fresh keys given out when a dead board was replaced; they win over the
 * worked-out ones. Plain Java (no Android), so it's tested on the PC.
 */
final class Keys {
    static final String MIN_FW = "0.28.0";
    private static final SecureRandom RNG = new SecureRandom();

    private Keys() {}

    /** Firmware that knows separate keys. */
    static boolean fwOk(String fw) {
        String v = fw == null ? "" : fw.replace("ratcomms ", "").trim();
        return !v.isEmpty() && !Fw.older(v, MIN_FW);
    }

    static String random32() {
        byte[] b = new byte[32];
        RNG.nextBytes(b);
        return hex(b);
    }

    /** The key a TX with this master shares with one receiver: HMAC-SHA256(master, "ratcomms pair v1" || group || node). */
    static String derive(String masterHex, String groupHex, String nodeHex) {
        try {
            byte[] label = "ratcomms pair v1".getBytes(StandardCharsets.US_ASCII), g = unhex(groupHex), n = unhex(nodeHex);
            if (g.length != 4 || n.length != 4) throw new IllegalArgumentException("group and node are 4 bytes");
            byte[] msg = new byte[label.length + 8];
            System.arraycopy(label, 0, msg, 0, label.length);
            System.arraycopy(g, 0, msg, label.length, 4);
            System.arraycopy(n, 0, msg, label.length + 4, 4);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(unhex(masterHex), "HmacSHA256"));
            return hex(mac.doFinal(msg));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- who talks to whom ----------

    /** Every other board a board's setup reads: each "src" anywhere in it (map, arm, conditions, sequences). */
    static Set<String> sources(JSONObject conf, String me) {
        Set<String> out = new LinkedHashSet<>();
        walk(conf, out);
        out.remove(me);
        out.remove("");
        return out;
    }

    private static void walk(Object o, Set<String> out) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = j.opt(k);
                if (k.equals("src") && v instanceof String && ((String) v).matches("[0-9a-f]{8}")) out.add((String) v);
                else walk(v, out);
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) walk(a.opt(i), out);
        }
    }

    /** The boards this board listens to, as the phone recorded it. Older records: the TX in its setup. */
    static Set<String> listens(JSONObject group, String node) {
        Set<String> out = new LinkedHashSet<>();
        JSONObject b = boardIn(group, node);
        if (b == null) return out;
        JSONArray l = b.optJSONArray("listens");
        if (l != null) {
            for (int i = 0; i < l.length(); i++) out.add(l.optString(i));
        } else {
            JSONObject st = b.optJSONObject("setup");
            if (st != null && st.optString("tx").matches("[0-9a-f]{8}")) { for (String t : TxSet.of(st)) if (t.matches("[0-9a-f]{8}")) out.add(t); }
            else if (st == null && "Receiver".equals(b.optString("role"))) {   // the oldest records: every sender in the group
                JSONArray bs = group.optJSONArray("boards");
                for (int i = 0; bs != null && i < bs.length(); i++)
                    if ("Sender".equals(bs.optJSONObject(i).optString("role"))) out.add(bs.optJSONObject(i).optString("node"));
            }
        }
        out.remove(node);
        return out;
    }

    /** Every board this one shares a key with: the ones it listens to and the ones that listen to it. */
    static Set<String> partners(JSONObject group, String node, Set<String> mine) {
        Set<String> out = new LinkedHashSet<>(mine);
        JSONArray bs = group.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            String o = bs.optJSONObject(i).optString("node");
            if (!o.equals(node) && listens(group, o).contains(node)) out.add(o);
        }
        out.remove(node);
        return out;
    }

    /** Which of a pair works the key out from its master: the one the other listens to (the TX); both, the lower id. */
    static String owner(String a, String b, boolean aListensB, boolean bListensA) {
        if (aListensB && !bListensA) return b;
        if (bListensA && !aListensB) return a;
        return a.compareTo(b) < 0 ? a : b;
    }

    // ---------- the phone's copy ----------

    /** A board's own record in sec, made (master and Bluetooth key) if it isn't there yet. */
    static JSONObject rec(JSONObject sec, String node) throws Exception {
        JSONObject b = sec.optJSONObject("b");
        if (b == null) { b = new JSONObject(); sec.put("b", b); }
        JSONObject r = b.optJSONObject(node);
        if (r == null) {
            r = new JSONObject().put("m", random32()).put("b", random32()).put("p", new JSONObject());
            b.put(node, r);
        }
        if (r.optJSONObject("p") == null) r.put("p", new JSONObject());
        return r;
    }

    /** The key `owner` and `other` share. */
    static String pairKey(JSONObject sec, String group, String owner, String other) throws Exception {
        JSONObject r = rec(sec, owner);
        String fresh = r.getJSONObject("p").optString(other, "");
        return fresh.isEmpty() ? derive(r.getString("m"), group, other) : fresh;
    }

    /** Bluetooth key of a board, or null if the phone never gave it one. */
    static String bleKey(JSONObject sec, String node) {
        JSONObject b = sec == null ? null : sec.optJSONObject("b");
        JSONObject r = b == null ? null : b.optJSONObject(node);
        String k = r == null ? "" : r.optString("b", "");
        return k.isEmpty() ? null : k;
    }

    /**
     * What the board's "keys" command gets: its master and Bluetooth key, and one line per partner (the
     * partner's key worked out on the board itself where it's the owner). `old`: keep the shared group key
     * too, while boards in the job haven't moved yet. Never logged or shown.
     */
    static JSONObject forBoard(JSONObject sec, JSONObject group, String node, Set<String> mine, boolean old) throws Exception {
        String gid = group.getString("id");
        JSONObject r = rec(sec, node);
        JSONArray peers = new JSONArray();
        Set<String> skip = pending(group, node);
        for (String p : partners(group, node, mine)) {
            if (skip.contains(p)) continue;
            boolean iListen = mine.contains(p), theyListen = listens(group, p).contains(node);
            String own = owner(node, p, iListen, theyListen);
            JSONObject x = new JSONObject().put("node", p);
            if (own.equals(node)) {
                String fresh = r.getJSONObject("p").optString(p, "");
                if (!fresh.isEmpty()) x.put("key", fresh);
            } else {
                x.put("key", pairKey(sec, gid, p, node));
            }
            peers.put(x);
        }
        return new JSONObject().put("master", r.getString("m")).put("ble", r.getString("b")).put("old", old).put("peers", peers);
    }

    // ---------- moving an old group ----------

    /** Boards in the group that haven't had their own keys yet. */
    static Set<String> unmoved(JSONObject group) {
        Set<String> out = new LinkedHashSet<>();
        JSONArray bs = group.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++)
            if (!bs.optJSONObject(i).optBoolean("keys")) out.add(bs.optJSONObject(i).optString("node"));
        return out;
    }

    /** Boards still to do if the upgrade is started (or carried on): none when the job isn't encrypted. */
    static Set<String> toUpgrade(JSONObject group) {
        return group == null || !group.optBoolean("encrypt", true) ? new LinkedHashSet<>() : unmoved(group);
    }

    /** Stops an upgrade that was started: only the reminder goes, no key does. False if none was under way. */
    static boolean cancelMove(JSONObject group) {
        if (!group.optBoolean("moving")) return false;
        group.remove("moving");
        return true;
    }

    /** What "Cancel upgrade" asks, in plain words. done = names of the boards that already have their own key. */
    static String cancelWords(java.util.List<String> done) {
        return "The boards keep working as they are now, on the key they all share, so one stolen board could still be used to control the others."
                + (done.isEmpty() ? "" : " Already done: " + String.join(", ", done) + ". " + (done.size() == 1 ? "It keeps its own key and still works" : "They keep their own keys and still work")
                + " with the rest.") + " You can upgrade later from the Security page.";
    }

    /** The group uses separate keys (made by this app, or every board moved). */
    static boolean separate(JSONObject group) { return group.optBoolean("sep"); }

    /** Moving was started but some boards still have only the shared group key. */
    static boolean halfMoved(JSONObject group) {
        return group.optBoolean("moving") && !unmoved(group).isEmpty();
    }

    // ---------- replacing a dead board ----------

    /** The survivors still to visit for a swap that's under way (they get no key for the new board until then). */
    static Set<String> pending(JSONObject group, String node) {
        Set<String> out = new LinkedHashSet<>();
        JSONObject sw = group.optJSONObject("swap");
        if (sw == null || !node.equals(sw.optString("dead"))) return out;
        JSONArray p = sw.optJSONArray("pending");
        for (int i = 0; p != null && i < p.length(); i++) out.add(p.optString(i));
        return out;
    }

    /** Starts replacing `dead`: it gets a fresh master and Bluetooth key, and the old fresh keys go. */
    static void swapStart(JSONObject sec, JSONObject group, String dead, Set<String> survivors) throws Exception {
        JSONObject b = sec.optJSONObject("b");
        if (b == null) { b = new JSONObject(); sec.put("b", b); }
        // Kept (sealed with the rest) until the first board is visited, so stopping before then puts everything back.
        JSONObject was = new JSONObject(), others = new JSONObject();
        if (b.optJSONObject(dead) != null) was.put("rec", b.getJSONObject(dead));
        b.put(dead, new JSONObject().put("m", random32()).put("b", random32()).put("p", new JSONObject()));
        // Fresh keys other boards were given for the dead one stop counting too.
        for (Iterator<String> it = b.keys(); it.hasNext(); ) {
            String n = it.next();
            JSONObject r = b.optJSONObject(n);
            JSONObject p = r == null ? null : r.optJSONObject("p");
            if (p == null || !p.has(dead)) continue;
            others.put(n, p.getString(dead));
            p.remove(dead);
        }
        sec.put("was", was.put("p", others));
        JSONArray pend = new JSONArray();
        for (String s : survivors) pend.put(s);
        group.put("swap", new JSONObject().put("dead", dead).put("pending", pend).put("floor", "0"));
    }

    /** Stops a swap before any board was visited: the phone's keys go back to what the boards still hold. */
    static void swapCancel(JSONObject sec, JSONObject group) throws Exception {
        JSONObject sw = group.optJSONObject("swap"), was = sec.optJSONObject("was"), b = sec.optJSONObject("b");
        group.remove("swap");
        sec.remove("was");
        if (sw == null || was == null || b == null) return;
        String dead = sw.getString("dead");
        if (was.optJSONObject("rec") != null) b.put(dead, was.getJSONObject("rec")); else b.remove(dead);
        JSONObject p = was.optJSONObject("p");
        if (p != null) for (Iterator<String> it = p.keys(); it.hasNext(); ) {
            String n = it.next();
            rec(sec, n).getJSONObject("p").put(dead, p.getString(n));
        }
    }

    /** A survivor took the fresh key for the dead board's place. `floor`: its messages must start above this. */
    static void swapVisited(JSONObject sec, JSONObject group, String survivor, String fresh, String floor) throws Exception {
        JSONObject sw = group.getJSONObject("swap");
        String dead = sw.getString("dead");
        boolean sListens = listens(group, survivor).contains(dead), dListens = listens(group, dead).contains(survivor);
        String own = owner(survivor, dead, sListens, dListens);
        String other = own.equals(survivor) ? dead : survivor;
        rec(sec, own).getJSONObject("p").put(other, fresh);
        sec.remove("was");   // no going back now
        JSONArray p = sw.optJSONArray("pending"), np = new JSONArray();
        for (int i = 0; p != null && i < p.length(); i++) if (!survivor.equals(p.optString(i))) np.put(p.optString(i));
        sw.put("pending", np);
        if (bigger(floor, sw.optString("floor", "0"))) sw.put("floor", floor);
    }

    /** Where the new board's message counter starts: above every survivor's floor, with room to spare. */
    static String counterFrom(JSONObject group) {
        JSONObject sw = group.optJSONObject("swap");
        java.math.BigInteger f = new java.math.BigInteger(sw == null ? "0" : sw.optString("floor", "0"));
        return f.add(java.math.BigInteger.valueOf(1L << 20)).toString();
    }

    private static boolean bigger(String a, String b) {
        try { return new java.math.BigInteger(a).compareTo(new java.math.BigInteger(b)) > 0; } catch (Exception e) { return false; }
    }

    private static JSONObject boardIn(JSONObject g, String node) {   // Store.boardIn without Android
        JSONArray b = g.optJSONArray("boards");
        for (int i = 0; b != null && i < b.length(); i++) if (node.equals(b.optJSONObject(i).optString("node"))) return b.optJSONObject(i);
        return null;
    }

    // ---------- hex ----------

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }

    static byte[] unhex(String s) {
        if (s == null || s.length() % 2 != 0) throw new IllegalArgumentException("bad hex");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
