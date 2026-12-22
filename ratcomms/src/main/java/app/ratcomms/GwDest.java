package app.ratcomms;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Words and checks for "Where the log goes" (item 53 round B, firmware 0.44.0). No Android here, so it's tested on the PC. */
final class GwDest {
    static final String FW = "0.44.0";

    private GwDest() {}

    /** "name/repo" out of what was typed or pasted, or null. The gateway checks it again. */
    static String repo(String in) {
        String s = in.trim().replaceFirst("^(https?://)?(www\\.)?github\\.com/", "").replaceFirst("/+$", "").replaceFirst("\\.git$", "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([A-Za-z0-9-]+)/([A-Za-z0-9._-]+)(/.*)?").matcher(s);
        return m.matches() && !m.group(2).matches("\\.{1,2}") ? m.group(1) + "/" + m.group(2) : null;
    }

    /** The server's address with https:// put in front if it was left out, or null. */
    static String server(String in) {
        String s = in.trim().replaceFirst("/+$", "");
        if (!s.contains("://")) s = "https://" + s;
        return s.matches("https://[A-Za-z0-9.-]+(:\\d{1,5})?") ? s : null;
    }

    static String title(JSONObject d) {
        switch (d.optString("kind")) {
            case "server": return "Your server";
            case "github": return "GitHub";
            default: return "Alarm receiver";
        }
    }

    static boolean good(JSONObject d) { return "ok".equals(d.optString("state")); }

    private static String clock(long utc, ZoneId z) { return DateTimeFormatter.ofPattern("h:mm a", Locale.ROOT).withZone(z).format(Instant.ofEpochSecond(utc)).toLowerCase(Locale.ROOT); }

    static String ago(long s) {
        return s < 5 ? "just now" : s < 120 ? s + " seconds ago" : s < 7200 ? s / 60 + " minutes ago" : s < 172800 ? s / 3600 + " hours ago" : s / 86400 + " days ago";
    }

    /** How it's going, one plain line each: the state, when it last sent, what's waiting. utc: the gateway's own clock. */
    static List<String> lines(JSONObject d, long utc, ZoneId z) {
        List<String> l = new ArrayList<>();
        String st = d.optString("state"), msg = d.optString("msg"), kind = d.optString("kind");
        if (st.equals("ok")) l.add("Connected");
        else l.add(!msg.isEmpty() ? msg : st.equals("waiting") ? "Waiting for the network" : "Connecting…");
        long last = d.optLong("last"), wait = d.optLong("waiting"), next = d.optLong("next_s");
        if (last > 0 && utc >= last) l.add((kind.equals("alarm") ? "Last answered " : "Last sent ") + ago(utc - last));
        if (!kind.equals("alarm") && wait > 0) {
            String w = wait + (wait == 1 ? " thing" : " things") + " waiting";
            if (kind.equals("github") && next > 0 && utc > 0) w += ". Next send at " + clock(utc + next + 30, z);
            else if (d.optBoolean("daily")) w += ". Next send at 3 am";
            l.add(w);
        }
        return l;
    }

    /** What Send now says. */
    static String sendNow(JSONObject d, long utc, ZoneId z) {
        long next = d.optLong("next_s");
        if ("github".equals(d.optString("kind")) && next > 0) return utc > 0 ? "Next send at " + clock(utc + next + 30, z) + ". GitHub gets one send every 15 minutes at most." : "It goes within 15 minutes.";
        return "Sending.";
    }

    /** "AB:CD:…" in rows that are easy to compare. */
    static String fingerprint(String hex) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < hex.length(); i += 2) b.append(i == 0 ? "" : i % 16 == 0 ? "\n" : ":").append(hex, i, i + 2);
        return b.toString().toUpperCase(Locale.ROOT);
    }

    /** The steps behind "How do I get a key?". */
    static final String[] GITHUB_STEPS = {
            "Make the repository first, and make it Private. One for each client.",
            "Tap the button below. It opens GitHub's page for a new fine-grained token (that's its name for a key).",
            "Resource owner: pick yourself, or the organization that owns the repository.",
            "Expiration: as long as it allows. The gateway tells you when it runs out.",
            "Repository access: Only select repositories, then pick that one.",
            "Permissions, Repository permissions, Contents: Read and write. Nothing else.",
            "Tap Generate token and copy it. GitHub shows it once.",
            "If an organization owns the repository, one of its owners may have to approve the key first: in the organization's Settings, Personal access tokens, Pending requests."};
    static final String GITHUB_URL = "https://github.com/settings/personal-access-tokens/new";
    static final String[] SERVER_STEPS = {
            "On the server's page, sign in and open Set up.",
            "Under Add a gateway, type the site's name.",
            "It shows the address and the key. The key is shown once."};

    static String codeProblem(String code, String zone) {
        return !code.matches("[1-9]\\d{2}") ? "An alarm code is 3 digits, like 130." : !zone.matches("\\d{1,3}") ? "A zone is a number, 0 to 999." : null;
    }
}
