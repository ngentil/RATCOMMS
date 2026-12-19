package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Settings that belong to a whole group and live on every board in it: the missing partner alert (firmware 0.29.0).
 * The phone keeps the group's choice; each board record keeps what that board was last given ("missing_applied"),
 * so the group page can list the boards still to update. Plain Java (no Android), so it's tested on the PC.
 */
final class GroupSet {
    private GroupSet() {}

    /** Choices for the alert, in minutes (0 = off). */
    static final int[] MISSING_CHOICES = {0, 1, 5, 15, 30, 60, 120};

    /** Any vehicle board in it: boards there are often powered separately, so the alert starts off. */
    static boolean vehicle(JSONObject g) {
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            JSONObject st = b == null ? null : b.optJSONObject("setup");
            if (st != null ? Job.vehicle(st.optString("type")) : b != null && "Vehicle".equals(b.optString("role"))) return true;
        }
        return false;
    }

    static int missingDefault(JSONObject g) { return vehicle(g) ? 0 : 15; }

    /** Changed from the default on this phone. */
    static boolean missingSet(JSONObject g) { return g != null && g.has("missing_min"); }

    /** Minutes, 0 = off. */
    static int missing(JSONObject g) { return missingSet(g) ? g.optInt("missing_min") : missingDefault(g); }

    static void setMissing(JSONObject g, int min) throws Exception {
        if (min < 0 || min > 120) throw new IllegalArgumentException("0 to 120 minutes");
        g.put("missing_min", min);
    }

    /** "Off", "After 15 minutes", "After 1 hour". */
    static String missingWords(int min) { return min <= 0 ? "Off" : "After " + duration(min * 60000L); }

    /** "1 minute", "22 minutes", "1 hour 5 minutes", "2 hours". */
    static String duration(long ms) {
        long m = Math.max(0, ms / 60000);
        if (m < 60) return m + (m == 1 ? " minute" : " minutes");
        long h = m / 60, r = m % 60;
        String hs = h + (h == 1 ? " hour" : " hours");
        return r == 0 ? hs : hs + " " + r + (r == 1 ? " minute" : " minutes");
    }

    /** What the app says about one missing board. */
    static String missingLine(String name, long ms, boolean never) {
        return never ? name + " hasn't come back since the power cut, " + duration(ms)
                : name + " went quiet " + duration(ms) + " ago and hasn't come back";
    }

    /** Boards whose setting differs from the group's choice: they still need a visit. Only once the group was changed. */
    static List<String> stillToUpdate(JSONObject g) {
        List<String> out = new ArrayList<>();
        if (!missingSet(g)) return out;
        int want = missing(g);
        JSONArray bs = g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (b == null || (b.has("missing_applied") && b.optInt("missing_applied") == want)) continue;
            String fw = b.optString("fw");
            if (!fw.isEmpty() && Fw.older(fw, Fw.MISSING)) continue;   // listed under older firmware instead
            out.add(b.optString("name", b.optString("node")));
        }
        return out;
    }

    /** Boards the phone knows are on firmware too old for the alert. */
    static List<String> tooOld(JSONObject g, String need) {
        List<String> out = new ArrayList<>();
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String fw = b == null ? "" : b.optString("fw");
            if (!fw.isEmpty() && Fw.older(fw, need)) out.add(b.optString("name", b.optString("node")));
        }
        return out;
    }

    // ================= ESP-NOW long range mode (firmware 0.31.0) =================

    static final String LR_FW = "0.31.0";

    static boolean lr(JSONObject g) { return g != null && g.optBoolean("lr"); }
    static boolean lrSet(JSONObject g) { return g != null && g.has("lr"); }

    static void setLr(JSONObject g, boolean on) throws Exception { g.put("lr", on); }

    /** Why this group can't have it at all, or null. */
    static String lrNotHere(JSONObject g) {
        if (vehicle(g)) return "Not on vehicles: the starter cut-off and brake priority were timed for normal speed.";
        if ("lora".equals(g.optString("link"))) return "This group uses LoRa only, so it doesn't send over normal wireless.";
        return null;
    }

    /** Boards that can't hear long range yet, by name: older firmware, or firmware this phone hasn't seen yet. */
    static List<String> lrNotReady(JSONObject g) {
        List<String> out = new ArrayList<>();
        JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (b == null) continue;
            String fw = b.optString("fw"), name = b.optString("name", b.optString("node"));
            if (fw.isEmpty()) out.add(name + " (firmware not checked yet: open its page)");
            else if (Fw.older(fw, LR_FW)) out.add(name + " (firmware " + fw.replace("ratcomms ", "") + ")");
        }
        return out;
    }

    /** Boards still sending in the other mode than the group's choice. Only once it was changed. */
    static List<String> lrStillToUpdate(JSONObject g) {
        List<String> out = new ArrayList<>();
        if (!lrSet(g)) return out;
        boolean want = lr(g);
        JSONArray bs = g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (b == null || (b.has("lr_applied") && b.optBoolean("lr_applied") == want)) continue;
            out.add(b.optString("name", b.optString("node")));
        }
        return out;
    }

    static String lrWords(boolean on) { return on ? "On: slower, and hears weaker signals" : "Off: normal speed"; }

    /** Why a board with long range set keeps sending at normal speed (the board's "blocked"), in words. */
    static String lrBlockedWords(String why) {
        switch (why == null ? "" : why) {
            case "vehicle": return "it's on a vehicle";
            case "hold-to-run output": return "it runs a hold-to-run output, like a starter or winch";
            case "hold-to-run input": return "it sends a hold-to-run input, like a starter button";
            case "brake input": return "it sends the brake";
            default: return why;
        }
    }

    /** "22 minutes ago" style age of a report, for the group page. */
    static String ago(long ms) { return ms < 60000 ? "just now" : duration(ms) + " ago"; }

    static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
