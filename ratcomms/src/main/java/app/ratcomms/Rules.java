package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The Rules page's logic (agreed 21 Dec 2026, firmware 0.36.0): a board's wiring map shown and changed as rules,
 * "When [input] [is on, pressed, held, pressed 3 times] and [conditions], then [output] [on, pulse, toggle, flash]
 * for [time]". Presets already write their rules through the setup flow; this only reads and edits them.
 * No Android, so the PC tests check it (pctest/RulesTest).
 *
 * Simple on purpose: at most 40 rules a board, no nesting, no variables, no scripting.
 */
final class Rules {
    private Rules() {}

    /** Firmware that understands held-for, time of day, readings, "while output N is on" and the input sequence. */
    static final String FW = "0.36.0";
    static final int MAX = 40;

    /** What the output does, as the firmware calls it, and in words. Vehicle-only modes aren't offered here. */
    static final String[] ACTIONS = {"follow", "pulse", "toggle", "flash"};
    static final String[] ACTION_NAMES = {"On while the input is", "Runs for a set time", "Press on, press off", "Flashes"};
    /** How the input is used: plain, or a press gesture. */
    static final String[] STATES = {"", "short", "long", "multi"};
    static final String[] STATE_NAMES = {"is on", "is pressed", "is held", "is pressed a few times"};

    /** Readings are value channels 17-48, never in the 16-bit input masks. */
    static final int VALUE_FIRST = 17, VALUE_LAST = 48;

    static boolean reading(int ch) { return ch >= VALUE_FIRST && ch <= VALUE_LAST; }

    /** Names for the words: inputs by board and channel, outputs on this board, readings with their unit. */
    interface Names {
        String input(String node, int ch);
        String output(int ch);
        String unit(String node, int ch);
    }

    /** The entry needs firmware 0.36.0: older firmware would skip what it doesn't know and run the rule without it. */
    static boolean needsNew(JSONObject e) {
        if (e == null) return false;
        if (e.optLong("for_ms") > 0 || e.has("from") || e.has("to") || reading(e.optInt("in"))) return true;
        JSONArray rq = e.optJSONArray("req");
        for (int i = 0; rq != null && i < rq.length(); i++) if (rq.optJSONObject(i).optInt("out") > 0) return true;
        return false;
    }

    /** Null when the board can run these rules, else why not, naming the board to update. */
    static String tooOld(JSONArray map, String fw, String board) {
        boolean need = false;
        for (int i = 0; map != null && i < map.length(); i++) need |= needsNew(map.optJSONObject(i));
        if (!need) return null;
        if (Fw.parse(fw) != null && Fw.compare(fw, FW) >= 0) return null;
        String on = Fw.parse(fw) == null ? "an unknown version" : fw.replace("ratcomms ", "");
        return "Update " + board + "'s firmware first. It's on " + on + ", and needs " + FW
                + " or newer for held-for times, time of day, readings and \"while an output is on\". Older firmware would run the rule without them.";
    }

    /** What's wrong with one rule, the same checks the board makes, or null. */
    static String problem(JSONObject e) {
        int in = e.optInt("in"), out = e.optInt("out");
        boolean val = reading(in);
        if (in < 1 || (in > 16 && !val)) return "Pick an input.";
        if (out < 1 || out > 16) return "Pick an output.";
        if (e.has("from") != e.has("to")) return "Give both times, from and to.";
        if (e.has("from") && (e.optInt("from") < 0 || e.optInt("from") > 1439 || e.optInt("to") < 0 || e.optInt("to") > 1439)) return "Times must be within one day.";
        if (val && e.optInt("lo") > e.optInt("hi")) return "The lower level must be below the upper one.";
        if (val && !e.optString("gesture").isEmpty()) return "A reading can't be pressed.";
        if (e.optLong("for_ms") > 0 && !e.optString("gesture").isEmpty()) return "Use \"is held\" instead of a wait with a press.";
        if (e.optLong("for_ms") > 86400000L) return "Wait at most a day.";
        if (e.optString("gesture").equals("multi") && (e.optInt("presses", 2) < 2 || e.optInt("presses", 2) > 9)) return "Presses must be 2 to 9.";
        if (e.optBoolean("armed") && needsNew(e)) return "An alarm rule can't wait, have a time of day or use a reading.";
        return null;
    }

    /** Problems with the whole list, or null. */
    static String problem(JSONArray map) {
        if (map != null && map.length() > MAX) return "At most " + MAX + " rules on one board.";
        for (int i = 0; map != null && i < map.length(); i++) {
            String p = problem(map.optJSONObject(i));
            if (p != null) return "Rule " + (i + 1) + ": " + p;
        }
        return null;
    }

    // ---------------- words ----------------

    /** "When Gate button is pressed and Gate closed is on, between 6:00 PM and 11:00 PM, then Gate light runs for 30 s." */
    static String words(JSONObject e, Names n) {
        StringBuilder s = new StringBuilder("When ");
        String src = e.optString("src");
        int in = e.optInt("in");
        if (reading(in)) {
            String unit = n.unit(src, in);
            boolean below = e.optBoolean("below");
            s.append(n.input(src, in)).append(below ? " is at or below " : " is at or above ")
                    .append(level(below ? e.optInt("lo") : e.optInt("hi"), unit))
                    .append(" (and until it's back ").append(below ? "at or above " : "at or below ")
                    .append(level(below ? e.optInt("hi") : e.optInt("lo"), unit)).append(")");
        } else {
            s.append(n.input(src, in)).append(" ").append(state(e));
        }
        long hold = e.optLong("for_ms");
        if (hold > 0) s.append(" for ").append(secs(hold));
        List<String> cond = new ArrayList<>();
        JSONArray rq = e.optJSONArray("req");
        for (int i = 0; rq != null && i < rq.length(); i++) {
            JSONObject c = rq.optJSONObject(i);
            boolean want = c.optBoolean("want", true);
            String what = c.optInt("out") > 0 ? n.output(c.optInt("out")) : n.input(c.optString("src"), c.optInt("in"));
            cond.add((c.optBoolean("any") ? "either " : "") + what + (want ? " is on" : " is off"));
        }
        if (!cond.isEmpty()) s.append(" and ").append(String.join(" and ", cond));
        if (e.has("from") && e.has("to")) s.append(", between ").append(clock(e.optInt("from"))).append(" and ").append(clock(e.optInt("to")));
        s.append(", then ").append(n.output(e.optInt("out"))).append(" ").append(action(e)).append(".");
        return s.toString();
    }

    static String state(JSONObject e) {
        String g = e.optString("gesture");
        String w = g.equals("short") ? "is pressed" : g.equals("long") ? "is held" : g.equals("multi") ? "is pressed " + e.optInt("presses", 2) + " times"
                : e.optBoolean("invert") ? "is off" : "is on";
        return w;
    }

    static String action(JSONObject e) {
        String m = e.optString("mode", "follow");
        long ms = e.optLong("ms");
        switch (m) {
            case "pulse": return "runs for " + secs(ms);
            case "toggle": return e.optLong("off_ms") > 0 ? "switches on or off (off by itself after " + secs(e.optLong("off_ms")) + ")" : "switches on or off";
            case "flash": return "flashes" + (e.optLong("cancel_ms") > 0 ? " for " + secs(e.optLong("cancel_ms")) : "");
            case "flash_hold": return "flashes while it's on";
            case "brake": return "comes on (brake light)";
            case "level": return "steps up a level";
            case "delay_off": return "comes on, and stays on " + secs(ms) + " after";
            default: return e.optLong("off_ms") > 0 ? "comes on (at most " + secs(e.optLong("off_ms")) + ")" : "comes on";
        }
    }

    /** A reading in hundredths, with its unit: 2000 -> "20 %", 1234 -> "12.34 V". */
    static String level(int hundredths, String unit) {
        String v = hundredths % 100 == 0 ? String.valueOf(hundredths / 100)
                : String.format(Locale.US, "%.2f", hundredths / 100.0).replaceAll("0$", "");
        return v + (unit == null || unit.isEmpty() ? "" : (unit.equals("%") ? " %" : " " + unit));
    }

    /** "1.5" or "20" typed in by hand -> hundredths. Null when it isn't a number. */
    static Integer parseLevel(String s) {
        try {
            double d = Double.parseDouble(s.trim().replace(',', '.'));
            if (Math.abs(d) > 20000000) return null;
            return (int) Math.round(d * 100);
        } catch (Exception ex) { return null; }
    }

    /** Minutes since midnight -> "6:30 PM". */
    static String clock(int min) {
        int h = (min / 60) % 24, m = min % 60;
        return (h % 12 == 0 ? 12 : h % 12) + ":" + (m < 10 ? "0" : "") + m + (h < 12 ? " AM" : " PM");
    }

    /** "18:30", "6:30 pm", "6 PM" -> minutes since midnight, -1 when it isn't a time. */
    static int parseClock(String s) {
        java.util.regex.Matcher x = java.util.regex.Pattern.compile("^\\s*(\\d{1,2})(?::(\\d{2}))?\\s*([aApP][mM]?)?\\s*$").matcher(s == null ? "" : s);
        if (!x.find()) return -1;
        int h = Integer.parseInt(x.group(1)), m = x.group(2) == null ? 0 : Integer.parseInt(x.group(2));
        String ap = x.group(3) == null ? "" : x.group(3).toLowerCase(Locale.US);
        if (m > 59) return -1;
        if (!ap.isEmpty()) {
            if (h < 1 || h > 12) return -1;
            h = h % 12 + (ap.startsWith("p") ? 12 : 0);
        } else if (h > 23) return -1;
        return h * 60 + m;
    }

    static String secs(long ms) {
        if (ms % 3600000 == 0 && ms >= 3600000) return ms / 3600000 + (ms == 3600000 ? " hour" : " hours");
        if (ms % 60000 == 0 && ms >= 60000) return ms / 60000 + (ms == 60000 ? " minute" : " minutes");
        if (ms % 1000 == 0) return ms / 1000 + " s";
        return String.format(Locale.US, "%.1f s", ms / 1000.0);
    }

    // ---------------- the clock ----------------

    /** Seconds since 1 Jan 2020, local time: what the phone gives a board's clock ({"cmd":"time","local":...}). */
    static long local2020(long ms, TimeZone tz) {
        return (ms + tz.getOffset(ms)) / 1000 - 1577836800L;
    }

    /** What the Rules page says about the board's clock, from info's "time". */
    static String clockWords(JSONObject time, boolean waiting) {
        if (time == null) return "This board's firmware has no clock. Update it for time of day rules.";
        if (!time.optBoolean("known"))
            return "This board doesn't know the time yet. Time of day rules wait until a phone connects or another board of the group passes it on.";
        String from = time.optString("from").equals("phone") ? "set by this phone" : "passed on by another board";
        return "This board's clock says " + clock(time.optInt("minute")) + " (" + from + ").";
    }

    // ---------------- readings ----------------

    /**
     * A reading's settings for the board, from two calibration points: what the pin measures (mV) and what that
     * means (hundredths of the unit). A 4-20 mA sensor across a shunt resistor gives 4 mA x ohms at its bottom.
     */
    static JSONObject reading(int ch, int pin, String name, String kind, String unit, int mv0, int v0, int mv1, int v1, int step) throws Exception {
        return new JSONObject().put("ch", ch).put("pin", pin).put("name", name).put("kind", kind).put("unit", unit)
                .put("mv0", mv0).put("v0", v0).put("mv1", mv1).put("v1", v1).put("step", step);
    }

    /** The usual calibration for a 4-20 mA sensor read across a shunt resistor: {mv at 4 mA, mv at 20 mA}. */
    static int[] shunt(int ohms) { return new int[]{4 * ohms, 20 * ohms}; }

    /** The next free reading channel on a board. 0 = none left. */
    static int freeReading(JSONArray analog) {
        for (int ch = VALUE_FIRST; ch <= VALUE_FIRST + 7; ch++) {
            boolean used = false;
            for (int i = 0; analog != null && i < analog.length(); i++) used |= analog.optJSONObject(i).optInt("ch") == ch;
            if (!used) return ch;
        }
        return 0;
    }

    /** What the links in info say about readings: null when they can carry them as they move. */
    static String linkNote(JSONArray links) {
        if (links == null || links.length() == 0) return null;
        for (int i = 0; i < links.length(); i++) if (links.optJSONObject(i).optInt("value_gap_ms") > 0) return null;
        return "Over LoRa alone, readings arrive with each check-in, about once a minute, so rules on them act slowly.";
    }
}
