package app.ratcomms;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Installer mode's terminal: every byte-level thing the app does with a module, as text lines.
 * Records only while installer mode is on. Secrets (keys, PINs, signatures) are masked before
 * anything is stored, so a log is safe to share or show on camera.
 */
final class Trace {
    private Trace() {}

    interface Listener { void onLine(String line); }

    static volatile boolean on = false;
    private static final StringBuilder all = new StringBuilder();
    private static final List<Listener> listeners = new ArrayList<>();
    private static final SimpleDateFormat T = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);
    private static final int MAX = 4 * 1024 * 1024;   // keep the last ~4 MB of a session

    private static final Pattern KEY = Pattern.compile("\"(key|master|ble)\"\\s*:\\s*\"[0-9a-fA-F]{8,}\"");
    private static final Pattern STEPS = Pattern.compile("\"steps\"\\s*:\\s*\\[[^\\]]*\\]");   // a pairing or ghost sequence
    private static final Pattern CODES = Pattern.compile("\"codes\"\\s*:\\s*\\[[^\\]]*\\]");
    private static final Pattern CARDS = Pattern.compile("\"cards\"\\s*:\\s*\\[[^\\]]*\\]");
    private static final Pattern AUTH = Pattern.compile("\"auth\"\\s*:\\s*\"([0-9a-fA-F]{8})[0-9a-fA-F]+\"");
    private static final Pattern ESC_KEY = Pattern.compile("\\\\\"(key|master|ble)\\\\\"\\s*:\\s*\\\\\"[0-9a-fA-F]{8,}\\\\\"");
    private static final Pattern ESC_STEPS = Pattern.compile("\\\\\"steps\\\\\"\\s*:\\s*\\[[^\\]]*\\]");

    /** A gateway's keys (item 53): its page's, and the ones for a server, GitHub or an alarm receiver. */
    private static final Pattern GW = Pattern.compile("(\\\\?)\"(secret|k|salt|token)(?:\\\\?)\"\\s*:\\s*(?:\\\\?)\"[^\"\\\\]*(?:\\\\?)\"");

    /** Firmware on its way to a board is thousands of characters a line, and says nothing in a log: only how long it was. */
    static String brief(String s) {
        int i = s.indexOf("b64");
        while (i >= 0) {
            int from = s.indexOf(':', i);
            if (from < 0) break;
            from++;
            while (from < s.length() && (s.charAt(from) == '\\' || s.charAt(from) == '"' || s.charAt(from) == ' ')) from++;
            int to = s.indexOf('"', from);
            if (to < 0) to = s.length();
            while (to > from && s.charAt(to - 1) == '\\') to--;
            if (to - from > 80) s = s.substring(0, from) + "… " + (to - from) + " characters" + s.substring(to);
            i = s.indexOf("b64", from);
        }
        return s;
    }

    static String mask(String s) {
        s = brief(s);
        s = GW.matcher(s).replaceAll("$1\"$2$1\":$1\"••••$1\"");
        s = KEY.matcher(s).replaceAll("\"$1\":\"••••\"");
        s = ESC_KEY.matcher(s).replaceAll("\\\\\"$1\\\\\":\\\\\"••••\\\\\"");
        s = STEPS.matcher(s).replaceAll("\"steps\":[••••]");
        s = ESC_STEPS.matcher(s).replaceAll("\\\\\"steps\\\\\":[••••]");
        s = CODES.matcher(s).replaceAll("\"codes\":[••••]");
        s = CARDS.matcher(s).replaceAll("\"cards\":[••••]");   // access-card numbers stay out of shared logs
        s = AUTH.matcher(s).replaceAll("\"auth\":\"$1…\"");
        return s;
    }

    /** One line: `tag` is a short source (usb, esp, →, ←, ble, app). */
    static void log(String tag, String text) {
        if (!on) return;
        String line;
        synchronized (T) { line = T.format(new Date()) + "  " + pad(tag) + mask(text); }
        List<Listener> ls;
        synchronized (all) {
            all.append(line).append('\n');
            if (all.length() > MAX) all.delete(0, all.length() - MAX + 256 * 1024);
            ls = new ArrayList<>(listeners);
        }
        for (Listener l : ls) l.onLine(line);
    }

    private static String pad(String t) {
        StringBuilder s = new StringBuilder(t);
        while (s.length() < 5) s.append(' ');
        return s.append(' ').toString();
    }

    static String all() { synchronized (all) { return all.toString(); } }

    /** The last `n` lines. */
    static String tail(int n) {
        String a;
        synchronized (all) { a = all.substring(Math.max(0, all.length() - 1000 * Math.max(1, n))); }   // not the whole session, which can be megabytes
        int i = a.length();
        for (int k = 0; k <= n && i > 0; k++) i = a.lastIndexOf('\n', i - 1);
        return a.substring(Math.max(0, i + 1));
    }

    static void clear() { synchronized (all) { all.setLength(0); } }

    static void listen(Listener l) { synchronized (all) { listeners.add(l); } }
    static void unlisten(Listener l) { synchronized (all) { listeners.remove(l); } }

    static String hexShort(byte[] b, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(len, 24); i++) s.append(String.format("%02X ", b[i] & 0xFF));
        if (len > 24) s.append("… (").append(len).append(" bytes)");
        return s.toString().trim();
    }
}
