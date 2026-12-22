package app.ratcomms;

import org.json.JSONObject;

import java.math.BigInteger;
import java.util.Locale;

/**
 * Saying yes to what an AI asked for at a site (item 57 round B, firmware 0.45.0): the words shown, and exactly what's signed. The gateway checks the
 * signature over the same text, so nobody in between can show one thing and get a yes for another. No Android here, so it's tested on the PC.
 */
final class GwAsk {
    static final String FW = "0.45.0";
    /** Gates, doors, locks and alarms: always the owner's yes. The gateway has the same list, and has the last word (firmware/src/gwctl.cpp). */
    static final String[] MUST = {"gate", "door", "lock", "garage", "barrier", "boom", "strike", "bolt", "shutter", "roller", "hatch", "access", "entry", "exit", "alarm", "siren", "arm"};

    private GwAsk() {}

    static boolean mustAsk(String name) {
        String s = name.toLowerCase(Locale.ROOT);
        for (String w : MUST) {
            if (w.length() > 3 ? s.contains(w) : java.util.regex.Pattern.compile("(?<![a-z])" + w + "(?![a-z])").matcher(s).find()) return true;
        }
        return false;
    }

    private static String line(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) b.append(c < 0x20 || c == 0x7F ? ' ' : c);
        return b.toString();
    }

    /** What the phone signs. The same text as yesCanon() on the gateway. */
    static String text(JSONObject q) {
        return "RatGW yes v1\n" + line(q.optString("gateway")) + "\n" + line(q.optString("nonce")) + "\n" + line(q.optString("board")) + "\n" + line(q.optString("name")) + "\n"
                + (q.optBoolean("on") ? "on" : "off") + "\n" + line(q.optString("who")) + "\n";
    }

    /** A question worth showing: whole, and from the gateway this phone was set up with. */
    static boolean ours(JSONObject q, String gateway) {
        return q != null && gateway.equals(q.optString("gateway")) && q.optString("nonce").matches("[0-9a-f]{32}") && !q.optString("name").isEmpty() && !q.optString("id").isEmpty() && q.has("on");
    }

    static String title(JSONObject q) { return "Switch " + line(q.optString("name")) + (q.optBoolean("on") ? " on?" : " off?"); }

    static String words(JSONObject q, String site) {
        return line(q.optString("who")) + " is asking, for " + line(q.optString("board")) + " at " + site + ".\n\nYour yes counts for this one time only. Check nobody is in the way.";
    }

    /** The phone's public key the way the gateway keeps it: 04, x, y. */
    static String point(BigInteger x, BigInteger y) { return "04" + pad(x) + pad(y); }

    private static String pad(BigInteger v) {
        StringBuilder s = new StringBuilder(v.toString(16));
        while (s.length() < 64) s.insert(0, '0');
        return s.toString();
    }

    static String sha256(String s) throws Exception { return Keys.hex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"))); }
}
