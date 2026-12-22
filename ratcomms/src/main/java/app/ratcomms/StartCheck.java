package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The start-up check (firmware 0.30.0): how long the board's pin 0 took to rise at its last power-up. Slow means it
 * may start in install mode after a power cut. There's no pass or fail limit yet: the number is shown and logged on
 * every connect, so a limit can be set once there are readings from boards that do and don't get stuck.
 * Plain Java (no Android), so it's tested on the PC.
 */
final class StartCheck {
    private StartCheck() {}

    static final String MIN_FW = "0.30.0";
    static final int KEEP = 30;   // readings kept per board

    /** What the board said, in words. */
    /** Why a board was away, once it's back after starting again (firmware 0.40.0 says; before that nobody knows for sure). */
    static String startedBy(String why) {
        switch (why == null ? "" : why) {
            case "power": return "lost power";
            case "brownout": return "its supply voltage dipped";
            case "crash": return "crashed and restarted";
            case "froze": return "froze and restarted itself";
            case "restart": return "was restarted";
            case "reset pin": return "its reset button was pressed";
            default: return "lost power or restarted";
        }
    }

    /** A saved crash report in words, for the board's details. "" when there is none. */
    static String crashWords(JSONObject r) {
        if (r == null || !r.optBoolean("saved")) return "";
        return "task " + r.optString("task") + ", at " + r.optString("pc") + ", cause " + r.optInt("cause") + ", address " + r.optString("addr")
                + ", firmware " + r.optString("elf") + ", calls " + r.optString("calls") + (r.optBoolean("cut") ? " (cut short)" : "")
                + (r.optString("doing").isEmpty() ? "" : ", last doing: " + r.optString("doing"));
    }

    static String words(JSONObject boot0) {
        if (boot0 == null) return "Update the firmware";
        switch (boot0.optString("state")) {
            case "ok": return "Pin 0 rose in " + time(boot0.optLong("us", 0));
            case "slow": return "Pin 0 was still low after " + time(boot0.optLong("us", 0));
            case "held": return "Not measured: BOOT was held down at power-up";
            case "used": return "Not measured: pin 0 is used by this board's setup";
            case "other": return "Not on this board: its BOOT button isn't pin 0";
            default: return "Not measured";
        }
    }

    /** "85 µs", "1.2 ms". */
    static String time(long us) {
        if (us < 1000) return us + " µs";
        return String.format(java.util.Locale.ROOT, "%.1f ms", us / 1000.0);
    }

    static final String HINT = "A hint only, with no pass or fail yet. If pin 0 rises slowly, the board may start in install mode after a power cut. "
            + "A 10k resistor from pin 0 to 3.3 V should fix that. It can't see a slow power supply, or a board that never starts.";

    /** Adds this power-up's reading to the board record's log, once per power-up. True if it was new. */
    static boolean log(JSONObject record, JSONObject boot0, String fw, long now) throws Exception {
        if (record == null || boot0 == null || !boot0.has("boot")) return false;
        String st = boot0.optString("state");
        if (!st.equals("ok") && !st.equals("slow")) return false;
        JSONArray l = record.optJSONArray("boot0_log");
        if (l == null) l = new JSONArray();
        long boot = boot0.optLong("boot", 0);
        for (int i = 0; i < l.length(); i++) if (l.optJSONObject(i).optLong("boot", -1) == boot) return false;
        l.put(new JSONObject().put("boot", boot).put("us", boot0.optLong("us", 0)).put("slow", st.equals("slow")).put("fw", fw).put("at", now));
        JSONArray kept = new JSONArray();
        for (int i = Math.max(0, l.length() - KEEP); i < l.length(); i++) kept.put(l.get(i));
        record.put("boot0_log", kept);
        return true;
    }

    /** Earlier power-ups' readings, newest first, up to `max`: "90 µs, 84 µs". Empty if none. */
    static String earlier(JSONObject record, long thisBoot, int max) {
        JSONArray l = record == null ? null : record.optJSONArray("boot0_log");
        StringBuilder s = new StringBuilder();
        int n = 0;
        for (int i = l == null ? -1 : l.length() - 1; i >= 0 && n < max; i--) {
            JSONObject x = l.optJSONObject(i);
            if (x.optLong("boot", 0) == thisBoot) continue;
            if (s.length() > 0) s.append(", ");
            s.append(x.optBoolean("slow") ? "over " : "").append(time(x.optLong("us", 0)));
            n++;
        }
        return s.toString();
    }
}
