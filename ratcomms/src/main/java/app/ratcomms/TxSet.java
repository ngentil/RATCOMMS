package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Several TX boards working the same RX (item 56). An RX's record names its first TX in "tx", as it always has, with that
 * TX's input numbers in each output's "by". Every other TX it uses is in "txs" ({node, k, sig}), and its inputs are written
 * as k * 100 + the input number, so records and board settings of a job with one TX are exactly what they were before.
 * Not on vehicle jobs. No Android (pctest).
 */
final class TxSet {
    private TxSet() {}

    static final int KEY = 100;
    static final int MAX_OTHERS = 16;       // boards one board can work with (firmware tables); a gateway counts as one
    static final String FW = "0.42.0";      // an RX that hears several TX boards: each one's lost link counts on its own

    static int real(int key) { return key % KEY; }
    static int slot(int key) { return key / KEY; }

    static boolean isTx(JSONObject b) {
        JSONObject st = b == null ? null : b.optJSONObject("setup");
        return st != null && "tx".equals(st.optString("side"));
    }

    /** The TX boards of a job, in the order they were added. */
    static List<JSONObject> all(JSONObject group) {
        List<JSONObject> r = new ArrayList<>();
        JSONArray bs = group == null ? null : group.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) if (isTx(bs.optJSONObject(i))) r.add(bs.optJSONObject(i));
        return r;
    }

    private static List<Job.In> read(JSONObject tx) {
        List<Job.In> r = new ArrayList<>();
        JSONArray l = tx.optJSONObject("setup").optJSONArray("inputs");
        for (int i = 0; l != null && i < l.length(); i++) r.add(Job.In.from(l.optJSONObject(i)));
        return r;
    }

    /**
     * Every input an RX can pick from: its first TX's as they are, then the others' under their own keys. rx = the RX's saved
     * setup (null = a new one): a TX it already uses keeps its number. Vehicles only have their one TX.
     */
    static List<Job.In> inputs(JSONObject group, String mainTx, JSONObject rx) {
        List<Job.In> r = new ArrayList<>();
        List<JSONObject> txs = all(group);
        boolean many = false;
        for (JSONObject b : txs) if (!mainTx.equals(b.optString("node"))) many = true;
        for (JSONObject b : txs)
            if (mainTx.equals(b.optString("node"))) {
                if (Job.vehicle(b.optJSONObject("setup").optString("type"))) many = false;
                for (Job.In i : read(b)) { if (many) i.from = b.optString("name"); r.add(i); }
            }
        if (!many) return r;
        Map<String, Integer> k = slots(group, mainTx, rx);
        for (JSONObject b : txs) {
            Integer s = k.get(b.optString("node"));
            if (s == null) continue;
            for (Job.In i : read(b)) {
                i.src = b.optString("node");
                i.from = b.optString("name");
                i.ch += s * KEY;
                r.add(i);
            }
        }
        return r;
    }

    /** node -> its number, for every TX but the first. */
    static Map<String, Integer> slots(JSONObject group, String mainTx, JSONObject rx) {
        Map<String, Integer> m = new LinkedHashMap<>();
        Set<Integer> used = new LinkedHashSet<>();
        JSONArray had = rx == null ? null : rx.optJSONArray("txs");
        for (int i = 0; had != null && i < had.length(); i++) used.add(had.optJSONObject(i).optInt("k"));   // a TX that's gone keeps its number: no one else gets its ticks
        for (JSONObject b : all(group)) {
            String n = b.optString("node");
            if (n.equals(mainTx)) continue;
            int k = 0;
            for (int i = 0; had != null && i < had.length(); i++) if (n.equals(had.optJSONObject(i).optString("node"))) k = had.optJSONObject(i).optInt("k");
            if (k == 0) { k = 1; while (used.contains(k)) k++; }
            used.add(k);
            m.put(n, k);
        }
        return m;
    }

    /** The other TX boards these outputs answer to, as saved in the RX's record: [{node, k, sig}], or null when there's only the first. */
    static JSONArray used(JSONObject group, List<Job.Out> outs, List<Job.In> ins) throws Exception {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Job.In i : ins) if (!i.src.isEmpty()) for (Job.Out o : outs) if (o.by.contains(i.ch)) m.put(i.src, slot(i.ch));
        if (m.isEmpty()) return null;
        JSONArray a = new JSONArray();
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            JSONObject b = Groups.board(group, e.getKey());
            a.put(new JSONObject().put("node", e.getKey()).put("k", e.getValue()).put("sig", signature(b == null ? null : b.optJSONObject("setup"))));
        }
        return a;
    }

    /** Every TX an RX's saved setup answers to, its first one first. */
    static List<String> of(JSONObject rxSetup) {
        List<String> r = new ArrayList<>();
        if (rxSetup == null) return r;
        if (!rxSetup.optString("tx").isEmpty()) r.add(rxSetup.optString("tx"));
        JSONArray t = rxSetup.optJSONArray("txs");
        for (int i = 0; t != null && i < t.length(); i++) r.add(t.optJSONObject(i).optString("node"));
        return r;
    }

    /** Some output of this RX is set off by an input of that TX. */
    static boolean uses(JSONObject rxSetup, String tx) {
        if (rxSetup == null) return false;
        int k = -1;
        if (tx.equals(rxSetup.optString("tx"))) k = 0;
        JSONArray t = rxSetup.optJSONArray("txs"), os = rxSetup.optJSONArray("outputs");
        for (int i = 0; t != null && i < t.length(); i++) if (tx.equals(t.optJSONObject(i).optString("node"))) k = t.optJSONObject(i).optInt("k");
        if (k < 0) return false;
        for (int i = 0; os != null && i < os.length(); i++) {
            JSONArray by = os.optJSONObject(i).optJSONArray("by");
            for (int j = 0; by != null && j < by.length(); j++) if (slot(by.optInt(j)) == k) return true;
        }
        return false;
    }

    /** What an RX needs to know about a TX: if this changes, the RX has to be saved again. */
    static String signature(JSONObject txSetup) {
        StringBuilder s = new StringBuilder();
        JSONArray l = txSetup == null ? null : txSetup.optJSONArray("inputs");
        for (int i = 0; l != null && i < l.length(); i++) {
            JSONObject x = l.optJSONObject(i);
            s.append(x.optInt("ch")).append(x.optString("type")).append(x.optDouble("sec")).append(x.optBoolean("always"));
            if (Job.ARM.equals(x.optString("id"))) s.append(x.optDouble("exit")).append('/').append(x.optDouble("entry"));
            s.append(';');
        }
        return s.toString();
    }

    /** True if this RX was saved before one of its TX boards' inputs changed, or one of them left the job. */
    static boolean stale(JSONObject group, JSONObject rxSetup) {
        JSONObject tx = Groups.board(group, rxSetup.optString("tx"));
        if (tx == null || !signature(tx.optJSONObject("setup")).equals(rxSetup.optString("sig"))) return true;
        JSONArray t = rxSetup.optJSONArray("txs");
        for (int i = 0; t != null && i < t.length(); i++) {
            JSONObject x = t.optJSONObject(i), b = Groups.board(group, x.optString("node"));
            if (b == null || !signature(b.optJSONObject("setup")).equals(x.optString("sig"))) return true;
        }
        return false;
    }

    /**
     * An RX whose first TX has left the job, but another is still there: that one becomes its first, keeping every tick on
     * its inputs. The lost TX's ticks go. Returns the new first TX, or null if there's none. Changes the copy it's given.
     */
    static String promote(JSONObject group, JSONObject rxSetup) throws Exception {
        JSONArray t = rxSetup.optJSONArray("txs"), os = rxSetup.optJSONArray("outputs"), rest = new JSONArray();
        String node = null;
        int k = 0;
        for (int i = 0; t != null && i < t.length(); i++) {
            JSONObject x = t.getJSONObject(i);
            if (node == null && Groups.board(group, x.optString("node")) != null) { node = x.optString("node"); k = x.optInt("k"); }
            else rest.put(x);
        }
        if (node == null) return null;
        for (int i = 0; os != null && i < os.length(); i++) {
            JSONArray by = os.getJSONObject(i).optJSONArray("by"), nb = new JSONArray();
            for (int j = 0; by != null && j < by.length(); j++) {
                int c = by.optInt(j);
                if (slot(c) == 0) continue;
                nb.put(slot(c) == k ? real(c) : c);
            }
            os.getJSONObject(i).put("by", nb);
        }
        rxSetup.put("tx", node);
        if (rest.length() > 0) rxSetup.put("txs", rest); else rxSetup.remove("txs");
        return node;
    }

    /** Another RX's tick, as this RX would write it: the same input of the same TX. -1 when this RX can't see that TX. */
    static int translate(JSONObject otherRx, int key, String mainTx, Map<String, Integer> slots) {
        String node = slot(key) == 0 ? otherRx.optString("tx") : "";
        JSONArray t = otherRx.optJSONArray("txs");
        for (int i = 0; node.isEmpty() && t != null && i < t.length(); i++) if (t.optJSONObject(i).optInt("k") == slot(key)) node = t.optJSONObject(i).optString("node");
        if (node.equals(mainTx)) return real(key);
        Integer s = slots.get(node);
        return s == null ? -1 : s * KEY + real(key);
    }

    /** Forgets ticks on TX boards that have left the job, so a board added later never inherits them. */
    static void tidy(List<Job.Out> outs, List<Job.In> ins) {
        Set<Integer> have = new LinkedHashSet<>();
        for (Job.In i : ins) have.add(i.ch);
        for (Job.Out o : outs) {
            List<Integer> keep = new ArrayList<>();
            for (int c : o.by) if (c < KEY || have.contains(c)) keep.add(c);
            o.by.clear();
            o.by.addAll(keep);
        }
    }

    // ---------- limits, said before they're reached ----------

    /** Why another board can't join this job, or null. */
    static String full(JSONObject group) {
        int n = Groups.boards(group).length();
        return n <= MAX_OTHERS ? null : group.optString("name") + " has " + n + " boards. A board works with up to " + MAX_OTHERS + " others, so there's no room for one more. Start a new job, or take a board out first.";
    }

    /** What's wrong with an RX's mix of TX boards, or null. fw = the RX's firmware. */
    static String problem(List<Job.Out> outs, List<Job.In> ins, String link, String fw) {
        Set<String> all = new LinkedHashSet<>();
        String other = "";
        for (Job.Out o : outs) {
            Set<String> src = new LinkedHashSet<>();
            for (Job.In i : ins) if (o.by.contains(i.ch)) { src.add(i.src); if (!i.src.isEmpty()) other = i.from; }
            all.addAll(src);
            if (o.crank() && src.size() > 1) return "The " + o.name.toLowerCase() + " can only be worked from one TX. Untick the others.";
        }
        all.remove("");
        if (all.isEmpty()) return null;
        if ("cable".equals(link)) return "A cable only reaches one TX, and this RX also answers " + other + ". Pick cable and wireless, or just wireless.";
        if ("bt".equals(link)) return "The Bluetooth link is a trial between two boards, and this RX also answers " + other + ". Pick normal wireless.";
        if (Fw.parse(fw) != null && Fw.older(fw, FW)) return "To answer more than one TX, this RX needs firmware " + FW + " or newer. Update it first (Board menu), then save again.";
        return null;
    }

    /** The other TX that already has this alarm's arm key, or null. One arm key works the whole alarm. */
    static String armElsewhere(JSONObject group, String me) {
        for (JSONObject b : all(group)) if (!me.equals(b.optString("node"))) for (Job.In i : read(b)) if (i.arm()) return b.optString("name");
        return null;
    }
}
