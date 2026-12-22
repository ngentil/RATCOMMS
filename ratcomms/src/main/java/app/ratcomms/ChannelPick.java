package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the boards' channel check means (firmware 0.41.0, {"cmd":"chanstat"}): each board gives every channel 0 (quiet) to 100
 * (busy). A channel is only as good as it is at its worst end, so that's the number that counts. No Android (pctest).
 */
final class ChannelPick {
    private ChannelPick() {}

    static final String FW = "0.41.0";
    static final int N = Radios.CHANNEL_MAX;
    static final int CLEARLY = 15;   // this much quieter before a move is worth suggesting: about one strong network less

    static final String NOTE = "A snapshot of right now: it can be busier at another time of day. Boards hear Wi-Fi, but can't reliably hear "
            + "Bluetooth, microwave ovens or other radios on the same band. LoRa isn't part of this.";

    /** The worst board's number for each channel (index 0 = channel 1), or null when no board finished its check. */
    static int[] worst(JSONObject stat) {
        int[] w = null;
        JSONArray bs = stat == null ? null : stat.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONArray b = done(bs.optJSONObject(i));
            if (b == null) continue;
            if (w == null) w = new int[N];
            for (int c = 0; c < N; c++) w[c] = Math.max(w[c], b.optInt(c));
        }
        return w;
    }

    private static JSONArray done(JSONObject board) {
        JSONArray b = board == null || !"done".equals(board.optString("state")) ? null : board.optJSONArray("busy");
        return b == null || b.length() < N ? null : b;
    }

    /** The most networks any board heard on each channel. */
    static int[] networks(JSONObject stat) {
        int[] n = new int[N];
        JSONArray bs = stat == null ? null : stat.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            if (done(bs.optJSONObject(i)) == null) continue;
            JSONArray k = bs.optJSONObject(i).optJSONArray("nets");
            for (int c = 0; k != null && c < N && c < k.length(); c++) n[c] = Math.max(n[c], k.optInt(c));
        }
        return n;
    }

    /** The quietest channel. A tie goes to the one the group is on, then to the one with quieter neighbours, then the lowest. */
    static int best(int[] worst, int now) {
        int b = 0;
        for (int c = 1; c < N; c++) {
            if (worst[c] < worst[b] || (worst[c] == worst[b] && b + 1 != now && (c + 1 == now || around(worst, c) < around(worst, b)))) b = c;
        }
        return b + 1;
    }

    private static int around(int[] w, int c) {
        int s = 0, n = 0;
        for (int i = Math.max(0, c - 2); i <= Math.min(N - 1, c + 2); i++) { s += w[i]; n++; }
        return s * 10 / n;
    }

    /** The channel to suggest moving to, or 0 when the one it's on is good enough. */
    static int suggest(int[] worst, int now) {
        if (worst == null || now < 1 || now > N) return 0;
        int b = best(worst, now);
        return b != now && worst[now - 1] - worst[b - 1] >= CLEARLY ? b : 0;
    }

    static String headline(int[] worst, int now) {
        int s = suggest(worst, now);
        if (s > 0) return "Channel " + s + " is clearly quieter than channel " + now;
        if (best(worst, now) == now) return "You're already on a good channel";
        return "You're already on a good channel. Channel " + best(worst, now) + " is only slightly quieter";
    }

    static String word(int busy) {
        return busy < 15 ? "quiet" : busy < 35 ? "some traffic" : busy < 60 ? "busy" : "very busy";
    }

    /** Boards that aren't in the result, and why, one line each. known = every board the phone has in the group: node (lower case) to name. */
    static List<String> leftOut(JSONObject stat, Map<String, String> known) {
        List<String> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        JSONArray bs = stat == null ? null : stat.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            String id = b.optString("node").toLowerCase(Locale.ROOT), nm = name(id, known);
            seen.add(id);
            switch (b.optString("state")) {
                case "done": break;
                case "busy": out.add(nm + ": busy with something else"); break;
                case "stopped": out.add(nm + ": stopped, because a switch was used or its radio was needed"); break;
                case "waiting": case "checking": out.add(nm + ": didn't finish"); break;
                default: out.add(nm + ": didn't answer. It may be out of range, or need firmware " + FW + " or newer"); break;
            }
        }
        if (known != null) for (Map.Entry<String, String> e : known.entrySet())
            if (!seen.contains(e.getKey())) out.add(e.getValue() + ": not heard right now");
        return out;
    }

    /** What's happening while it runs. */
    static String progress(JSONObject stat, Map<String, String> known) {
        JSONArray bs = stat == null ? null : stat.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            if (!"checking".equals(b.optString("state"))) continue;
            return name(b.optString("node").toLowerCase(Locale.ROOT), known) + " is listening on every channel… (board " + (i + 1) + " of " + bs.length()
                    + (i == 0 ? ", " + stat.optInt("percent") + "%" : "") + ")";
        }
        return "Listening…";
    }

    private static String name(String node, Map<String, String> known) {
        String n = known == null ? null : known.get(node);
        return n == null || n.isEmpty() ? "Board " + node : n;
    }
}
