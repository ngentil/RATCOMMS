package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

/** What the Outputs page says about each output: what switched it on last, and how often. No Android (pctest). */
final class OutWords {
    static final String FW = "0.46.0";   // boards older than this can't say what switched an output

    private OutWords() {}

    /** One output in a board's "status" answer, or null. */
    static JSONObject find(JSONObject status, int ch) {
        JSONArray l = status == null ? null : status.optJSONArray("outputs");
        for (int i = 0; l != null && i < l.length(); i++) if (l.optJSONObject(i).optInt("ch") == ch) return l.optJSONObject(i);
        return null;
    }

    /** "Open button (Back door TX)", "This phone", ... or "" when the board doesn't know. g: the board's group on this phone. */
    static String by(JSONObject o, JSONObject g) {
        switch (o.optString("by")) {
            case "app": return "Tapped in the app";
            case "time": return "Its schedule";
            case "ai": return "An AI, through the gateway";
            case "input": break;
            default: return "";
        }
        String node = o.optString("node");
        JSONObject b = g == null ? null : Groups.board(g, node);
        if (b == null) return "Input " + o.optInt("in") + " (board " + node + ")";
        JSONArray l = b.optJSONArray("inputs");
        for (int i = 0; l != null && i < l.length(); i++) {
            JSONObject x = l.optJSONObject(i);
            if (x.optInt("ch") == o.optInt("in") && !x.optString("name").isEmpty()) return x.optString("name") + " (" + b.optString("name") + ")";
        }
        return "Input " + o.optInt("in") + " (" + b.optString("name") + ")";
    }

    /** The line under an output's name. when: the clock time it last came on, already in words. */
    static String line(JSONObject o, JSONObject g, String when) {
        int n = o.optInt("n");
        if (n == 0) return "Not switched since power-up";
        String by = by(o, g);
        return "Last on: " + (by.isEmpty() ? "" : by + ", ") + when + "\nSwitched on " + (n == 1 ? "once" : n + " times") + " since power-up";
    }
}
