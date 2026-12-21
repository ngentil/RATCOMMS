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
        // Board menu: Rules and Board profile only where asked for; the old three-argument menu is exactly as before.
        java.util.List<String> m = Screens.boardMenu(true, true, false, true, true);
        assert m.subList(0, 4).equals(java.util.Arrays.asList("Update firmware", "Board profile", "Rules", "Copy this setup")) : m;
        assert Screens.boardMenu(true, true, false).equals(Screens.boardMenu(true, true, false, false, false));
        assert !Screens.boardMenu(false, true, false, true, true).contains("Board profile") : "profiles are USB only";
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
