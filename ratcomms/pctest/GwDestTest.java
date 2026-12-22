package app.ratcomms;

import org.json.JSONObject;

import java.time.ZoneId;
import java.util.Arrays;

/** "Where the log goes": what's typed, what's said, and that keys stay out of the app's log. */
public class GwDestTest {
    static void same(Object want, Object got) { if (want == null ? got != null : !want.equals(got)) throw new AssertionError("wanted " + want + ", got " + got); }

    public static void main(String[] x) throws Exception {
        same("acme/site-logs", GwDest.repo("acme/site-logs"));
        same("acme/site-logs", GwDest.repo(" https://github.com/acme/site-logs.git "));
        same("acme/logs", GwDest.repo("github.com/acme/logs/tree/main"));
        for (String b : new String[]{"", "logs", "https://evil.com/a/b", "a/..", "a b/c"}) same(null, GwDest.repo(b));
        same("https://192.168.1.20:8443", GwDest.server("192.168.1.20:8443/"));
        same("https://logs.example.com", GwDest.server("https://logs.example.com"));
        same(null, GwDest.server("http://192.168.1.20"));
        same(null, GwDest.server("https://a/b?c"));

        ZoneId z = ZoneId.of("Australia/Melbourne");
        long utc = 1766390531;   // 7:02:11 pm there
        JSONObject d = new JSONObject().put("kind", "github").put("state", "ok").put("last", utc - 300).put("waiting", 4).put("next_s", 600);
        same(Arrays.asList("Connected", "Last sent 5 minutes ago", "4 things waiting. Next send at 7:12 pm"), GwDest.lines(d, utc, z));
        assert GwDest.sendNow(d, utc, z).startsWith("Next send at 7:12 pm");
        same("Sending.", GwDest.sendNow(d.put("next_s", 0), utc, z));
        same(Arrays.asList("This repo is public: make it private first"), GwDest.lines(new JSONObject().put("kind", "github").put("state", "fault").put("msg", "This repo is public: make it private first"), utc, z));
        same("AB:CD", GwDest.fingerprint("abcd"));
        same(4, GwDest.fingerprint(Keys.random32()).split("\n").length);
        assert GwDest.codeProblem("13", "1") != null && GwDest.codeProblem("130", "x") != null && GwDest.codeProblem("130", "7") == null;

        // Keys stay out of the app's own log, by cable and inside a signed Bluetooth command.
        String c = new JSONObject().put("cmd", "gw_dest").put("secret", "github_pat_11ABC_xyz-9").put("to", "acme/logs").toString();
        assert !Trace.mask(c).contains("github_pat") && Trace.mask(c).contains("acme/logs") : Trace.mask(c);
        String b = new JSONObject().put("auth", "0011223344").put("c", c).toString();
        assert !Trace.mask(b).contains("github_pat") : Trace.mask(b);
        String p = new JSONObject().put("cmd", "gw_page").put("k", Keys.random32()).toString();
        assert Trace.mask(p).equals("{\"cmd\":\"gw_page\",\"k\":\"••••\"}") : Trace.mask(p);
    }
}
