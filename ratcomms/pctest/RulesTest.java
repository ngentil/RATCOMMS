package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.TimeZone;

/** The Rules page: rules in words, what needs newer firmware, checks, times, readings and the phone's clock. */
public class RulesTest {
    public static void main(String[] args) throws Exception {
        Rules.Names n = new Rules.Names() {
            public String input(String node, int ch) { return ch == 17 ? "Tank level" : ch == 1 ? "Gate button" : "Input " + ch; }
            public String output(int ch) { return ch == 1 ? "Gate light" : ch == 2 ? "Pump relay" : "Output " + ch; }
            public String unit(String node, int ch) { return "%"; }
        };
        JSONObject plain = new JSONObject().put("src", "aa11bb22").put("in", 1).put("out", 1).put("mode", "pulse").put("ms", 30000).put("gesture", "short");
        assert Rules.words(plain, n).equals("When Gate button is pressed, then Gate light runs for 30 s.") : Rules.words(plain, n);
        assert !Rules.needsNew(plain) : "today's rules run on any firmware";
        assert Rules.tooOld(new JSONArray().put(plain), "ratcomms 0.20.0", "Gate RX") == null;

        JSONObject night = new JSONObject(plain.toString()).put("from", 18 * 60).put("to", 23 * 60);
        assert Rules.words(night, n).equals("When Gate button is pressed, between 6:00 PM and 11:00 PM, then Gate light runs for 30 s.") : Rules.words(night, n);
        assert Rules.needsNew(night);
        String old = Rules.tooOld(new JSONArray().put(plain).put(night), "ratcomms 0.35.0", "Gate RX");
        assert old != null && old.startsWith("Update Gate RX's firmware first. It's on 0.35.0, and needs 0.36.0") : old;
        assert Rules.tooOld(new JSONArray().put(night), "ratcomms 0.36.0", "Gate RX") == null;

        JSONObject held = new JSONObject().put("src", "aa11bb22").put("in", 1).put("out", 2).put("mode", "follow").put("for_ms", 5000)
                .put("req", new JSONArray().put(new JSONObject().put("out", 1).put("want", true)));
        assert Rules.words(held, n).equals("When Gate button is on for 5 s and Gate light is on, then Pump relay comes on.") : Rules.words(held, n);
        assert Rules.needsNew(new JSONObject().put("src", "x").put("in", 1).put("out", 1).put("req", new JSONArray().put(new JSONObject().put("out", 2))));

        JSONObject pump = new JSONObject().put("src", "aa11bb22").put("in", 17).put("out", 2).put("mode", "follow").put("below", true).put("lo", 2000).put("hi", 9000);
        assert Rules.words(pump, n).equals("When Tank level is at or below 20 % (and until it's back at or above 90 %), then Pump relay comes on.") : Rules.words(pump, n);
        assert Rules.problem(pump) == null;
        assert Rules.problem(new JSONObject(pump.toString()).put("lo", 9500)).startsWith("The lower level");
        assert Rules.problem(new JSONObject(pump.toString()).put("gesture", "short")) != null;
        assert Rules.problem(new JSONObject(night.toString()).remove("to") == null ? night : night) == null;
        JSONObject half = new JSONObject(night.toString());
        half.remove("to");
        assert Rules.problem(half).startsWith("Give both times");
        assert Rules.problem(new JSONObject(held.toString()).put("gesture", "short")) != null : "wait plus press: use held";
        assert Rules.problem(new JSONObject().put("in", 20).put("out", 1)) == null : "readings are 17-48";
        assert Rules.problem(new JSONObject().put("in", 49).put("out", 1)) != null;
        JSONArray many = new JSONArray();
        for (int i = 0; i < 41; i++) many.put(plain);
        assert Rules.problem(many).startsWith("At most 40");

        assert Rules.clock(0).equals("12:00 AM") && Rules.clock(12 * 60 + 5).equals("12:05 PM") && Rules.clock(23 * 60 + 59).equals("11:59 PM");
        assert Rules.parseClock("18:30") == 18 * 60 + 30 && Rules.parseClock("6:30 pm") == 18 * 60 + 30 && Rules.parseClock("6 AM") == 360;
        assert Rules.parseClock("12am") == 0 && Rules.parseClock("12 PM") == 720;
        assert Rules.parseClock("25:00") == -1 && Rules.parseClock("13 pm") == -1 && Rules.parseClock("soon") == -1;
        assert Rules.level(1234, "V").equals("12.34 V") && Rules.level(1250, "V").equals("12.5 V") && Rules.level(-50, "").equals("-0.5");
        assert Rules.parseLevel("20") == 2000 && Rules.parseLevel("12,5") == 1250 && Rules.parseLevel("x") == null;
        assert Rules.secs(90000).equals("90 s") && Rules.secs(120000).equals("2 minutes") && Rules.secs(1500).equals("1.5 s");

        // The phone's clock: local seconds since 1 Jan 2020. Sydney is 11 hours ahead in December.
        long ms = java.time.Instant.parse("2026-12-21T07:20:00Z").toEpochMilli();
        long local = Rules.local2020(ms, TimeZone.getTimeZone("Australia/Sydney"));
        assert (local / 60) % 1440 == 18 * 60 + 20 : (local / 60) % 1440;
        assert Rules.clockWords(new JSONObject().put("known", false), true).startsWith("This board doesn't know the time yet");
        assert Rules.clockWords(new JSONObject().put("known", true).put("from", "group").put("minute", 1110), false)
                .equals("This board's clock says 6:30 PM (passed on by another board).");

        JSONObject r = Rules.reading(17, 4, "Tank level", "ma", "%", Rules.shunt(150)[0], 0, Rules.shunt(150)[1], 10000, 100);
        assert r.getInt("mv0") == 600 && r.getInt("mv1") == 3000 && r.getInt("v1") == 10000;
        assert Rules.freeReading(new JSONArray().put(r)) == 18 && Rules.freeReading(null) == 17;
        assert Rules.linkNote(new JSONArray().put(new JSONObject().put("name", "lora").put("value_gap_ms", 0))) != null;
        assert Rules.linkNote(new JSONArray().put(new JSONObject().put("name", "espnow").put("value_gap_ms", 1000))) == null;
        // Board menu: Rules where asked for; no Board profile picker (item 48); Update over Bluetooth when it can (item 33).
        java.util.List<String> m = Screens.boardMenu(true, true, false, true, false);
        assert m.subList(0, 3).equals(java.util.Arrays.asList("Update firmware", "Rules", "Copy this setup")) : m;
        assert !m.contains("Board profile");
        assert Screens.boardMenu(true, true, false).equals(Screens.boardMenu(true, true, false, false, false));
        assert !Screens.boardMenu(false, true, false, true, false).contains("Update firmware") : "Bluetooth, older firmware: USB only";
        assert Screens.boardMenu(false, true, false, true, true).get(0).equals("Update firmware") : "Bluetooth update (item 33)";

        // Schedules (item 46): days as bits, Monday first, in plain words; the board's own checks.
        assert Rules.days(0x7F).equals("every day") && Rules.days(0x1F).equals("Mon to Fri") && Rules.days(0x60).equals("Sat and Sun");
        assert Rules.days(0b10101).equals("Mon, Wed, Fri") : Rules.days(0b10101);
        assert Rules.days(0b1110).equals("Tue to Thu") && Rules.days(0b1000001).equals("Mon and Sun");
        JSONObject sc = Rules.sched(2, 18 * 60, 22 * 60, 0x1F);
        assert Rules.schedWords(sc).equals("On 6:00 PM, off 10:00 PM, Mon to Fri") : Rules.schedWords(sc);
        assert Rules.schedProblem(sc) == null;
        assert Rules.schedProblem(Rules.sched(2, 600, 600, 1)) != null : "on and off the same";
        assert Rules.schedProblem(Rules.sched(2, 600, 700, 0)) != null : "no days";
        assert Rules.schedProblem(Rules.sched(2, 22 * 60, 6 * 60, 0x7F)) == null : "past midnight is fine";

        // The per-output page (item 46): time limit, wait and "while another output" applied to that output's rules only.
        JSONArray map = new JSONArray()
                .put(new JSONObject().put("src", "a1b2c3d4").put("in", 1).put("out", 1).put("mode", "follow"))
                .put(new JSONObject().put("src", "a1b2c3d4").put("in", 2).put("out", 1).put("mode", "toggle").put("gesture", "double"))
                .put(new JSONObject().put("src", "a1b2c3d4").put("in", 3).put("out", 2).put("mode", "follow"));
        JSONArray next = Rules.applyOutput(map, 1, new int[]{18 * 60, 6 * 60}, 3000, new int[]{2, 0});
        assert next.getJSONObject(0).getInt("from") == 18 * 60 && next.getJSONObject(0).optLong("for_ms") == 3000;
        assert !next.getJSONObject(1).has("for_ms") : "a press gesture can't wait";
        assert next.getJSONObject(0).getJSONArray("req").getJSONObject(0).getInt("out") == 2;
        assert !next.getJSONObject(2).has("from") && !next.getJSONObject(2).has("req") : "other outputs untouched";
        assert java.util.Arrays.equals(Rules.limitOf(1, next), new int[]{18 * 60, 6 * 60}) && Rules.waitOf(1, next) == 3000;
        assert java.util.Arrays.equals(Rules.whileOf(1, next), new int[]{2, 0});
        JSONArray back = Rules.applyOutput(next, 1, null, 0, null);
        assert Rules.limitOf(1, back) == null && Rules.waitOf(1, back) == 0 && Rules.whileOf(1, back) == null : "all taken off again";
        assert !Rules.scheduleOnly(1, map) && Rules.scheduleOnly(5, map);
        Rules.Names nm = new Rules.Names() {
            public String input(String node, int ch) { return "Tank level"; }
            public String output(int ch) { return "Pump " + ch; }
            public String unit(String node, int ch) { return "%"; }
        };
        String line = Rules.outputLine(1, next, new JSONArray().put(sc.put("out", 1)), nm);
        assert line.startsWith("Only 6:00 PM to 6:00 AM · After 3 s · While Pump 2 is off") && line.endsWith("Mon to Fri") : line;
        assert Rules.outputLine(3, map, null, nm).equals("No rules: it does what setup says");

        // A reading's level as a rule (item 47): one per output, replaced, and taken off.
        JSONArray lv = Rules.setLevelRule(map, 2, "a1b2c3d4", 17, true, 2000, 3000, null, 0, null);
        assert Rules.hasLevelRule(lv, 2, "A1B2C3D4", 17, true) && !Rules.hasLevelRule(lv, 2, "a1b2c3d4", 17, false);
        lv = Rules.setLevelRule(lv, 2, "a1b2c3d4", 17, false, 7000, 8000, null, 0, null);
        int n2 = 0;
        for (int i = 0; i < lv.length(); i++) if (Rules.reading(lv.getJSONObject(i).getInt("in"))) n2++;
        assert n2 == 1 && Rules.hasLevelRule(lv, 2, "a1b2c3d4", 17, false);
        assert !Rules.hasLevelRule(Rules.setLevelRule(lv, 2, null, 0, false, 0, 0, null, 0, null), 2, "a1b2c3d4", 17, false);
        assert Fw.need("rules").equals(Rules.FW) && Fw.need("time").equals(Rules.FW) && Fw.need("board").equals(Rules.FW);

        // The data files the app carries: presets (Job reads them at start) and board profiles.
        try (java.io.InputStream in = RulesTest.class.getResourceAsStream("/app/ratcomms/boards.json")) {
            assert in != null : "boards.json on the classpath";
            JSONArray ps = new JSONObject(new String(in.readAllBytes(), "UTF-8")).getJSONArray("profiles");
            assert ps.length() >= 10;
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                assert !p.getString("id").isEmpty() && p.has("led") && p.has("forbidden") : p;
            }
        }
        assert Job.known("gate") && Job.known("alarm") && Job.known("pump") && Job.known("bike") : "presets.json loaded";
        System.out.println("RulesTest ok");
    }
}
