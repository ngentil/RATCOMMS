package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Several TX boards on one RX (item 56): records, board settings, limits. */
public class TxSetTest {
    static Job.In in(String id, String name, int ch, String type) {
        Job.In i = Job.In.make(id, name);
        i.name = name; i.ch = ch; i.pin = 3 + ch; i.type = type;
        return i;
    }

    static JSONObject tx(String node, String name, String type, Job.In... ins) throws Exception {
        JSONArray l = new JSONArray();
        for (Job.In i : ins) l.put(i.json());
        return new JSONObject().put("node", node).put("name", name).put("role", "Sender")
                .put("setup", new JSONObject().put("v", 1).put("side", "tx").put("type", type).put("inputs", l));
    }

    static Job.Out out(String id, String name, int ch, Integer... by) {
        Job.Out o = Job.Out.make(id, name);
        o.name = name; o.ch = ch; o.pin = 3 + ch; o.by.addAll(Arrays.asList(by));
        return o;
    }

    static JSONObject rx(String node, String name, String main, JSONObject g, List<Job.In> ins, Job.Out... outs) throws Exception {
        JSONArray l = new JSONArray();
        for (Job.Out o : outs) l.put(o.json());
        JSONObject st = new JSONObject().put("v", 1).put("side", "rx").put("type", "own").put("tx", main).put("place", name).put("outputs", l)
                .put("sig", TxSet.signature(Groups.board(g, main).optJSONObject("setup")));
        JSONArray more = TxSet.used(g, Arrays.asList(outs), ins);
        if (more != null) st.put("txs", more);
        return new JSONObject().put("node", node).put("name", name + " RX").put("role", "Receiver").put("setup", st);
    }

    static JSONObject group(JSONObject... bs) throws Exception {
        JSONArray l = new JSONArray();
        for (JSONObject b : bs) l.put(b);
        return new JSONObject().put("id", "a1b2c3d4").put("name", "Doors").put("boards", l);
    }

    static final String A = "aaaa0001", B = "bbbb0001", C = "cccc0001", R = "dddd0001";

    public static void main(String[] args) throws Exception {
        JSONObject ta = tx(A, "Front TX", "own", in("c1", "Front button", 1, "mom"), in("c2", "Light switch", 2, "tog"));
        JSONObject tb = tx(B, "Back TX", "own", in("c3", "Back button", 1, "mom"), in("c4", "Hall switch", 3, "tog"));
        JSONObject tc = tx(C, "Side TX", "own", in("c5", "Side button", 1, "mom"));

        // One TX: exactly what it was. No names added, nothing extra saved, the same settings for the board.
        JSONObject one = group(ta);
        List<Job.In> i1 = TxSet.inputs(one, A, null);
        assert i1.size() == 2 && i1.get(0).ch == 1 && i1.get(0).src.isEmpty() && i1.get(0).full().equals("Front button");
        Job.Out siren = out("x1", "Siren", 1, 1), light = out("x2", "Light", 2, 2);
        JSONObject oldRx = rx(R, "House", A, one, i1, siren, light);
        assert !oldRx.getJSONObject("setup").has("txs");
        assert Job.mapJson(A, Arrays.asList(siren, light), i1).toString().equals(
                "[{\"src\":\"aaaa0001\",\"in\":1,\"out\":1,\"invert\":false,\"mode\":\"follow\",\"ms\":0},{\"src\":\"aaaa0001\",\"in\":2,\"out\":2,\"invert\":false,\"mode\":\"toggle\",\"ms\":0}]")
                : Job.mapJson(A, Arrays.asList(siren, light), i1);
        assert TxSet.problem(Arrays.asList(siren, light), i1, "cable", "0.20.0") == null : "one TX: no new limits";

        // A second TX joins. The RX in use keeps every tick it has, and can now tick the new one's.
        JSONObject two = group(ta, oldRx, tb);
        assert !TxSet.stale(two, oldRx.getJSONObject("setup")) : "a TX that joins doesn't make the RX out of date";
        assert !TxSet.uses(oldRx.getJSONObject("setup"), B) && TxSet.uses(oldRx.getJSONObject("setup"), A);
        assert Groups.warnings(two).toString().contains("Back TX: no RX uses it yet") : Groups.warnings(two);
        List<Job.In> i2 = TxSet.inputs(two, A, oldRx.getJSONObject("setup"));
        assert i2.size() == 4 && i2.get(2).ch == 101 && i2.get(2).src.equals(B) && i2.get(3).ch == 103;
        assert i2.get(0).full().equals("Front button (Front TX)") && i2.get(2).full().equals("Back button (Back TX)");
        siren.by.add(101);
        light.by.add(103);
        String m = Job.mapJson(A, Arrays.asList(siren, light), i2).toString();
        assert m.contains("{\"src\":\"bbbb0001\",\"in\":1,\"out\":1,") && m.contains("{\"src\":\"bbbb0001\",\"in\":3,\"out\":2,") && m.contains("{\"src\":\"aaaa0001\",\"in\":1,\"out\":1,") : m;
        assert Keys.sources(new JSONObject("{\"map\":" + m + "}"), R).equals(new java.util.LinkedHashSet<>(Arrays.asList(A, B))) : "its own key with each TX";
        JSONObject rx2 = rx(R, "House", A, two, i2, siren, light);
        assert rx2.getJSONObject("setup").getJSONArray("txs").length() == 1 && TxSet.of(rx2.getJSONObject("setup")).equals(Arrays.asList(A, B));
        JSONObject g2 = group(ta, tb, rx2);
        assert Groups.warnings(g2).isEmpty() : Groups.warnings(g2);
        assert Groups.contents(g2).equals("2 TX, 1 RX");

        // Three, added before the second in the list: numbers stay with their boards.
        JSONObject g3 = group(ta, tc, tb, rx2);
        Map<String, Integer> sl = TxSet.slots(g3, A, rx2.getJSONObject("setup"));
        assert sl.get(B) == 1 && sl.get(C) == 2 : sl;
        List<Job.In> i3 = TxSet.inputs(g3, A, rx2.getJSONObject("setup"));
        siren.by.add(201);
        assert Job.mapJson(A, Arrays.asList(siren), i3).length() == 3;

        // Changes on any of its TX boards make it out of date; so does one leaving.
        JSONObject tb2 = tx(B, "Back TX", "own", in("c3", "Back button", 1, "tog"), in("c4", "Hall switch", 3, "tog"));
        assert TxSet.stale(group(ta, tb2, rx2), rx2.getJSONObject("setup")) && !TxSet.stale(g2, rx2.getJSONObject("setup"));
        assert TxSet.stale(group(ta, rx2), rx2.getJSONObject("setup"));

        // The first TX leaves: the other becomes the first, its ticks kept, the lost one's gone.
        JSONObject st = new JSONObject(rx2.getJSONObject("setup").toString());
        assert B.equals(TxSet.promote(group(tb, rx2), st)) && !st.has("txs");
        assert st.getJSONArray("outputs").getJSONObject(0).getJSONArray("by").toString().equals("[1]") && st.getJSONArray("outputs").getJSONObject(1).getJSONArray("by").toString().equals("[3]") : st;
        assert TxSet.promote(group(rx2), new JSONObject(rx2.getJSONObject("setup").toString())) == null;
        assert Groups.warnings(group(tb, rx2)).toString().equals("[]") && Groups.warnings(group(rx2)).toString().contains("House RX: No TX paired");

        // A TX that left takes its ticks with it, and its number isn't handed to a new one while it's still written down.
        assert TxSet.slots(group(ta, tc, rx2), A, rx2.getJSONObject("setup")).get(C) == 2;
        Job.Out t = out("x3", "Horn", 3, 1, 101, 5);
        TxSet.tidy(new ArrayList<>(Arrays.asList(t)), TxSet.inputs(group(ta, tc, rx2), A, rx2.getJSONObject("setup")));
        assert t.by.toString().equals("[1, 5]") : t.by;

        // The same input as another RX wrote it.
        JSONObject other = new JSONObject().put("tx", B).put("txs", new JSONArray().put(new JSONObject().put("node", A).put("k", 4)));
        assert TxSet.translate(other, 1, A, sl) == 101 && TxSet.translate(other, 402, A, sl) == 2 && TxSet.translate(other, 501, A, sl) == -1;

        // Limits, said before they're reached.
        assert TxSet.problem(Arrays.asList(siren), i3, "air", "ratcomms 0.41.0").contains("0.42.0");
        assert TxSet.problem(Arrays.asList(siren), i3, "air", "ratcomms 0.42.0") == null;
        assert TxSet.problem(Arrays.asList(siren), i3, "cable", "0.42.0").contains("cable") && TxSet.problem(Arrays.asList(siren), i3, "bt", "0.42.0").contains("trial");
        String crankId = null;
        for (List<String> l : Library.OUT_GROUPS.values()) for (String id : l) if (Job.Out.make(id, null).crank()) crankId = id;
        assert crankId != null;
        assert TxSet.problem(Arrays.asList(out(crankId, "Starter", 1, 1, 101)), i3, "air", "0.42.0").contains("one TX");
        JSONObject[] many = new JSONObject[17];
        for (int i = 0; i < 17; i++) many[i] = tx(String.format("%08x", i + 1), "TX " + i, "own", in("c" + i, "In", 1, "mom"));
        assert TxSet.full(group(many)) != null && TxSet.full(group(Arrays.copyOf(many, 16))) == null;
        List<Job.In> lots = TxSet.inputs(group(many), "00000001", null);
        List<Job.Out> outs = new ArrayList<>();
        for (int o = 1; o <= 3; o++) { Job.Out x = out("y" + o, "Out " + o, o); for (Job.In i : lots) x.by.add(i.ch); outs.add(x); }
        assert Job.problem(outs, lots, "air").contains("51 links") : Job.problem(outs, lots, "air");

        // One arm key for the whole alarm, whichever TX it's on.
        JSONObject al1 = tx(A, "Hall TX", "alarm", in(Job.ARM, "Arm key", 1, "lat"), in("door", "Door", 2, "lat"));
        JSONObject al2 = tx(B, "Shed TX", "alarm", in("door", "Shed door", 1, "lat"));
        JSONObject ag = group(al1, al2);
        assert "Hall TX".equals(TxSet.armElsewhere(ag, B)) && TxSet.armElsewhere(ag, A) == null;
        List<Job.In> ai = TxSet.inputs(ag, B, null);   // an RX whose first TX is the one without the key
        Job.Out s = Job.Out.make("siren", null); s.ch = 1; s.pin = 4; s.by.add(1); s.by.add(102);
        JSONObject arm = Job.armJson(B, Arrays.asList(s), ai);
        assert arm.optString("src").equals(A) && arm.optInt("in") == 1 : arm;

        // Vehicles keep to their one TX.
        JSONObject v = group(tx(A, "Bike TX", "bike", in("c1", "Horn", 1, "mom")), tx(B, "Other TX", "bike", in("c1", "Horn", 1, "mom")));
        assert TxSet.inputs(v, A, null).size() == 1;
        System.out.println("TxSet ok");
    }
}
