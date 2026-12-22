package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.zone.ZoneOffsetTransitionRule;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * What a gateway (RatGW, item 53, firmware 0.43.0) is told about its site: names only, never a key, a PIN or a switch sequence.
 * Also its time zone, and the key its status page checks passwords with. No Android here, so it's tested on the PC.
 */
final class GwNames {
    static final String FW = "0.43.0";
    static final int ITER = 4000, MIN_PASSWORD = 8;

    private GwNames() {}

    static boolean is(JSONObject board) { return board != null && "Gateway".equals(board.optString("role")); }

    /** The gateways in a group. */
    static List<JSONObject> all(JSONObject g) {
        List<JSONObject> out = new ArrayList<>();
        JSONArray b = Groups.boards(g);
        for (int i = 0; i < b.length(); i++) if (is(b.optJSONObject(i))) out.add(b.optJSONObject(i));
        return out;
    }

    /**
     * Null when a gateway can be added from this board, else what to do first. g: the board's group on this phone, or null.
     * fw: the connected board's firmware.
     */
    static String cant(JSONObject g, String node, String fw) {
        JSONObject b = g == null ? null : Groups.board(g, node);
        if (b == null) return "Set up your TX first";
        if (is(b)) return "This is a gateway. Connect to the TX to add another";
        if (!Groups.isTx(b)) return Groups.tx(g) == null ? "Set up your TX first" : "Connect to the TX first";
        if (!g.optBoolean("encrypt", true)) return "This job isn't encrypted, and a gateway only joins one that is";
        if (!Keys.separate(g)) return "Do the security upgrade first, under Security. A gateway is on the network, so it never gets the key every board shares";
        if (Fw.older(fw, FW)) return "Update this TX's firmware first. It needs " + FW + " or newer";
        return null;
    }

    /** Settings for the gateway itself. keys: from Keys.forBoard. */
    static JSONObject config(JSONObject g, JSONObject keys, String name, int ledPin, String ledType) throws Exception {
        JSONObject c = new JSONObject().put("name", name).put("role", "GW").put("group", g.getString("id")).put("keys", keys)
                .put("channel", g.optInt("channel", 1)).put("encrypt", true).put("link", "espnow")
                .put("led", new JSONObject().put("pin", ledPin).put("type", ledType).put("active_low", false))
                .put("inputs", new JSONArray()).put("outputs", new JSONArray()).put("map", new JSONArray());
        if (GroupSet.missingSet(g)) c.put("missing_min", GroupSet.missing(g));
        if (GroupSet.lrSet(g)) c.put("lr", GroupSet.lr(g));
        return c;
    }

    /** One line per input or output, for the alarm list: {"node","dir":"in"/"out","ch","name","board"}. */
    static List<JSONObject> points(JSONObject g, JSONObject gw) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject b : heard(g, gw)) for (int o = 0; o < 2; o++) {
            JSONArray l = b.optJSONArray(o == 0 ? "inputs" : "outputs");
            for (int i = 0; l != null && i < l.length(); i++) {
                JSONObject x = l.optJSONObject(i);
                out.add(new JSONObject().put("node", b.optString("node")).put("dir", o == 0 ? "in" : "out").put("ch", x.optInt("ch"))
                        .put("name", x.optString("name")).put("board", b.optString("name")));
            }
        }
        return out;
    }

    static String id(JSONObject p) { return p.optString("node") + ":" + p.optString("dir") + ":" + p.optInt("ch"); }

    /** The TXs it hears, then every RX that answers one of them. */
    static List<JSONObject> heard(JSONObject g, JSONObject gw) {
        Set<String> tx = new LinkedHashSet<>();
        JSONArray l = gw.optJSONArray("listens");
        for (int i = 0; l != null && i < l.length(); i++) tx.add(l.optString(i));
        List<JSONObject> out = new ArrayList<>();
        JSONArray b = Groups.boards(g);
        for (String t : tx) if (Groups.board(g, t) != null) out.add(Groups.board(g, t));
        for (int i = 0; i < b.length(); i++) {
            JSONObject x = b.optJSONObject(i);
            if (is(x) || tx.contains(x.optString("node"))) continue;
            for (String t : Keys.listens(g, x.optString("node"))) if (tx.contains(t)) { out.add(x); break; }
        }
        return out;
    }

    /** The "gw_names" command. Alarm ticks are kept on the gateway's record ("alarms"); an alarm job's outputs start ticked. */
    static JSONObject names(JSONObject g, JSONObject gw, String tz) throws Exception {
        Set<String> al = alarms(g, gw);
        JSONArray bs = new JSONArray();
        for (JSONObject b : heard(g, gw)) {
            JSONObject x = new JSONObject().put("node", b.getString("node")).put("name", b.optString("name"));
            for (int o = 0; o < 2; o++) {
                JSONArray l = b.optJSONArray(o == 0 ? "inputs" : "outputs");
                JSONObject m = new JSONObject();
                int mask = 0;
                for (int i = 0; l != null && i < l.length(); i++) {
                    int ch = l.optJSONObject(i).optInt("ch");
                    if (ch < 1 || ch > 16) continue;
                    m.put(String.valueOf(ch), l.optJSONObject(i).optString("name"));
                    if (al.contains(b.optString("node") + (o == 0 ? ":in:" : ":out:") + ch)) mask |= 1 << (ch - 1);
                }
                x.put(o == 0 ? "in" : "out", m);
                if (mask != 0) x.put(o == 0 ? "alarm_in" : "alarm_out", mask);
            }
            JSONObject conf = b.optJSONObject("conf");
            JSONArray an = conf == null ? null : conf.optJSONArray("analog"), rd = new JSONArray();
            for (int i = 0; an != null && i < an.length(); i++)
                rd.put(new JSONObject().put("ch", an.optJSONObject(i).optInt("ch")).put("name", an.optJSONObject(i).optString("name")).put("unit", an.optJSONObject(i).optString("unit")));
            if (rd.length() > 0) x.put("readings", rd);
            bs.put(x);
        }
        String site = g.optString("name");
        return new JSONObject().put("site", site.length() > 40 ? site.substring(0, 40) : site).put("tz", tz).put("boards", bs);
    }

    static Set<String> alarms(JSONObject g, JSONObject gw) {
        Set<String> out = new LinkedHashSet<>();
        JSONArray a = gw.optJSONArray("alarms");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
            return out;
        }
        for (JSONObject b : heard(g, gw)) {
            JSONObject st = b.optJSONObject("setup");
            JSONArray l = b.optJSONArray("outputs");
            if (st == null || !"alarm".equals(st.optString("type"))) continue;
            for (int i = 0; l != null && i < l.length(); i++) out.add(b.optString("node") + ":out:" + l.optJSONObject(i).optInt("ch"));
        }
        return out;
    }

    // ---------- time zone ----------

    private static String off(int sec) {   // POSIX counts the other way: Sydney is -10
        int s = Math.abs(sec), h = s / 3600, m = s / 60 % 60;
        return (sec > 0 ? "-" : "") + h + (m == 0 ? "" : ":" + (m < 10 ? "0" : "") + m);
    }

    private static String nm(int sec) {
        int s = Math.abs(sec), h = s / 3600, m = s / 60 % 60;
        return "<" + (sec < 0 ? "-" : "+") + (h < 10 ? "0" : "") + h + (m == 0 ? "" : (m < 10 ? "0" : "") + m) + ">";
    }

    private static String rule(ZoneOffsetTransitionRule r) {
        int day = r.getDayOfMonthIndicator(), week = day < 0 || day >= r.getMonth().maxLength() - 6 ? 5 : (day - 1) / 7 + 1;
        DayOfWeek d = r.getDayOfWeek();
        int sec = r.getLocalTime().toSecondOfDay() + (r.isMidnightEndOfDay() ? 86400 : 0);
        ZoneOffset std = r.getStandardOffset(), before = r.getOffsetBefore();
        // POSIX wants the clock's own time just before the change.
        if (r.getTimeDefinition() == ZoneOffsetTransitionRule.TimeDefinition.UTC) sec += before.getTotalSeconds();
        else if (r.getTimeDefinition() == ZoneOffsetTransitionRule.TimeDefinition.STANDARD) sec += before.getTotalSeconds() - std.getTotalSeconds();
        int h = sec / 3600, m = sec / 60 % 60;
        String t = h == 2 && m == 0 ? "" : "/" + h + (m == 0 ? "" : ":" + (m < 10 ? "0" : "") + m);
        return "M" + r.getMonth().getValue() + "." + week + "." + (d == null ? 0 : d.getValue() % 7) + t;
    }

    /** This phone's time zone in the short form the gateway understands, with its daylight saving. */
    static String tz(ZoneId zone, java.time.Instant now) {
        ZoneRules z = zone.getRules();
        List<ZoneOffsetTransitionRule> rs = z.getTransitionRules();
        int std = z.getStandardOffset(now).getTotalSeconds();
        if (rs.size() != 2) {
            int o = z.getOffset(now).getTotalSeconds();
            return nm(o) + off(o);
        }
        ZoneOffsetTransitionRule a = rs.get(0), b = rs.get(1);
        ZoneOffsetTransitionRule start = a.getOffsetAfter().getTotalSeconds() > a.getOffsetBefore().getTotalSeconds() ? a : b, end = start == a ? b : a;
        int dst = start.getOffsetAfter().getTotalSeconds();
        std = end.getOffsetAfter().getTotalSeconds();
        return nm(std) + off(std) + nm(dst) + (dst == std + 3600 ? "" : off(dst)) + "," + rule(start) + "," + rule(end);
    }

    // ---------- the status page ----------

    static String passwordProblem(String p) {
        return p.length() < MIN_PASSWORD ? "Use at least " + MIN_PASSWORD + " characters." : p.length() > 64 ? "Use 64 characters or fewer." : null;
    }

    static String hostProblem(String h) {
        return h.matches("[a-z0-9][a-z0-9-]{0,23}") ? null : "Use small letters, digits and dashes, up to 24.";
    }

    /** The password never goes to the board: only this, worked out from it (PBKDF2-HMAC-SHA256, as the page itself does). */
    static String pageKey(String password, String saltHex) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(password.getBytes("UTF-8"), "HmacSHA256"));
        m.update(Keys.unhex(saltHex));
        byte[] u = m.doFinal(new byte[]{0, 0, 0, 1}), o = u.clone();
        for (int i = 1; i < ITER; i++) {
            u = m.doFinal(u);
            for (int k = 0; k < 32; k++) o[k] ^= u[k];
        }
        return Keys.hex(o);
    }

    /** Changes when the names do, so they're sent again only when needed. */
    static String sig(JSONObject names) throws Exception {
        return Keys.hex(MessageDigest.getInstance("SHA-256").digest(names.toString().getBytes("UTF-8"))).substring(0, 16);
    }
}
