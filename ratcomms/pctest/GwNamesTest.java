package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** What a gateway is told about its site (item 53): names only, the right boards, the right time zone. */
public class GwNamesTest {
    static final String TX = "0000a001", TX2 = "0000a002", RX = "0000b001", RX2 = "0000b002", GW = "0000c001";
    static void same(Object want, Object got, String what) { if (!want.equals(got)) throw new AssertionError(what + ": wanted " + want + ", got " + got); }

    static JSONObject board(String node, String name, String role, String side, String type, String... io) throws Exception {
        JSONArray l = new JSONArray();
        for (int i = 0; i < io.length; i++) l.put(new JSONObject().put("ch", i + 1).put("name", io[i]).put("pin", 4 + i));
        JSONObject b = new JSONObject().put("node", node).put("name", name).put("role", role).put("fw", "ratcomms 0.43.0");
        if (side != null) b.put("setup", new JSONObject().put("side", side).put("type", type).put("tx", side.equals("rx") ? TX : "")).put(side.equals("tx") ? "inputs" : "outputs", l);
        return b;
    }

    static JSONObject group() throws Exception {
        JSONObject gw = board(GW, "Gateway", "Gateway", null, null).put("listens", new JSONArray(Arrays.asList(TX)));
        return new JSONObject().put("id", "cc490176").put("name", "Front gate").put("sep", true).put("key", "SEALED")
                .put("boards", new JSONArray(Arrays.asList(
                        board(TX, "Gate TX", "Sender", "tx", "gate", "Open button", "Close button"),
                        board(TX2, "Back TX", "Sender", "tx", "gate", "Back button"),
                        board(RX, "Gate RX", "Receiver", "rx", "gate", "Gate motor").put("listens", new JSONArray(Arrays.asList(TX))),
                        board(RX2, "Siren RX", "Receiver", "rx", "alarm", "Siren").put("listens", new JSONArray(Arrays.asList(TX2, TX))), gw)));
    }

    public static void main(String[] x) throws Exception {
        JSONObject g = group(), gw = Groups.board(g, GW);
        same("2 TX, 2 RX, 1 gateway", Groups.contents(g), "listed as a gateway");
JSONObject without = group();
        JSONArray four = new JSONArray();
        for (int i = 0; i < 4; i++) four.put(without.getJSONArray("boards").get(i));
        without.put("boards", four);
        same(Groups.warnings(without), Groups.warnings(g), "a gateway adds no warnings");
        JSONObject only = new JSONObject().put("boards", new JSONArray(Arrays.asList(Groups.board(g, TX), gw)));
        same(Arrays.asList("No RX paired"), Groups.warnings(only), "a gateway never counts as an RX");
        assert Groups.tx(g).optString("node").equals(TX);

        // Who can add one, and what the others are told.
        same("Set up your TX first", GwNames.cant(null, TX, "ratcomms 0.43.0"), "no group");
        assert GwNames.cant(g, TX, "ratcomms 0.43.0") == null;
        same("Connect to the TX first", GwNames.cant(g, RX, "ratcomms 0.43.0"), "on an RX");
        assert GwNames.cant(g, GW, "ratcomms 0.43.0").startsWith("This is a gateway");
        assert GwNames.cant(g, TX, "ratcomms 0.42.0").contains("0.43.0");
        assert GwNames.cant(new JSONObject(g.toString()).put("encrypt", false), TX, "ratcomms 0.43.0").contains("isn't encrypted");
        JSONObject shared = new JSONObject(g.toString());
        shared.remove("sep");
        assert GwNames.cant(shared, TX, "ratcomms 0.43.0").contains("security upgrade");

        // Names: its TX and that TX's RXs, not a TX it wasn't told to hear.
        JSONObject n = GwNames.names(g, gw, "UTC0");
        Set<String> who = new HashSet<>();
        JSONArray bs = n.getJSONArray("boards");
        for (int i = 0; i < bs.length(); i++) who.add(bs.getJSONObject(i).getString("node"));
        same(new HashSet<>(Arrays.asList(TX, RX, RX2)), who, "boards it's told about");
        same("Close button", bs.getJSONObject(0).getJSONObject("in").getString("2"), "input name");
        same("Gate motor", bs.getJSONObject(1).getJSONObject("out").getString("1"), "output name");
        same(1, bs.getJSONObject(2).getInt("alarm_out"), "a siren starts as an alarm");
        assert !bs.getJSONObject(1).has("alarm_out");
        gw.put("alarms", new JSONArray(Arrays.asList(TX + ":in:2")));
        bs = GwNames.names(g, gw, "UTC0").getJSONArray("boards");
        same(2, bs.getJSONObject(0).getInt("alarm_in"), "ticked");
        assert !bs.getJSONObject(2).has("alarm_out") : "unticked stays unticked";
        same(5, GwNames.points(g, gw).size() + 1, "points to tick");
        String all = GwNames.names(g, gw, "UTC0").toString();
        for (String bad : new String[]{"SEALED", "key", "pin", "master", "sig"}) assert !all.contains(bad) : bad;
        assert GwNames.sig(GwNames.names(g, gw, "UTC0")).equals(GwNames.sig(GwNames.names(g, gw, "UTC0")));

        // Its own settings: one key per TX, never the shared one, nothing to switch.
        JSONObject sec = new JSONObject(), keys = Keys.forBoard(sec, g, GW, new HashSet<>(Arrays.asList(TX)), false);
        JSONObject c = GwNames.config(g, keys, "Gateway", 38, "plain");
        assert !c.has("key") && c.getString("role").equals("GW") && c.getJSONArray("outputs").length() == 0;
        same(1, c.getJSONObject("keys").getJSONArray("peers").length(), "one TX, one key");
        same(Keys.derive(Keys.rec(sec, TX).getString("m"), "cc490176", GW), c.getJSONObject("keys").getJSONArray("peers").getJSONObject(0).getString("key"), "the key its TX works out too");
        assert Keys.partners(g, TX, new HashSet<>()).contains(GW) : "the TX keeps it when it's saved again";

        // Time zones, as POSIX. The board's own tests use the same Melbourne one.
        Instant t = Instant.parse("2026-12-22T08:00:00Z");
        same("<+10>-10<+11>,M10.1.0,M4.1.0/3", GwNames.tz(ZoneId.of("Australia/Melbourne"), t), "Melbourne");
        same("<+12>-12<+13>,M9.5.0,M4.1.0/3", GwNames.tz(ZoneId.of("Pacific/Auckland"), t), "Auckland");
        same("<-05>5<-04>,M3.2.0,M11.1.0", GwNames.tz(ZoneId.of("America/New_York"), t), "New York");
        same("<+00>0<+01>,M3.5.0/1,M10.5.0", GwNames.tz(ZoneId.of("Europe/London"), t), "London");
        same("<+10>-10", GwNames.tz(ZoneId.of("Australia/Brisbane"), t), "Brisbane");
        same("<+0930>-9:30<+1030>,M10.1.0,M4.1.0/3", GwNames.tz(ZoneId.of("Australia/Adelaide"), t), "Adelaide");
        same("<+1030>-10:30<+11>-11,M10.1.0,M4.1.0", GwNames.tz(ZoneId.of("Australia/Lord_Howe"), t), "Lord Howe");

        // The page's password: worked out as the page does (the same numbers as firmware/test/test_page.js).
        assert GwNames.passwordProblem("short") != null && GwNames.passwordProblem("long enough") == null;
        assert GwNames.hostProblem("rat gw") != null && GwNames.hostProblem("-a") != null && GwNames.hostProblem("gate-2") == null;
        javax.crypto.SecretKeyFactory f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        String salt = "000102030405060708090a0b0c0d0e0f";
        same(Keys.hex(f.generateSecret(new javax.crypto.spec.PBEKeySpec("correct horse".toCharArray(), Keys.unhex(salt), 4000, 256)).getEncoded()),
                GwNames.pageKey("correct horse", salt), "page key");

        List<String> m = Screens.boardMenu(true, true, false, true, false, true);
        same(m.indexOf(Screens.LOAD) + 1, m.indexOf(Screens.ADD_GATEWAY), "after Load a setup");
        assert !Screens.boardMenu(true, true, false, true, false, false).contains(Screens.ADD_GATEWAY);
        List<String> p = Screens.gateway(true, false, true);
        same(Screens.GATEWAY, p.get(0), "its own page first");
        assert !p.contains(Screens.TEST_OUTPUTS);
    }
}
