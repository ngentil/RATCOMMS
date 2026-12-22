package app.ratcomms;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * "Connect through this board" (firmware 0.49.0): the pipe to a far board that the phone can't reach by Bluetooth, through the one it's
 * connected to. Each line goes to the near board, which carries it over normal wireless and brings the answer back. The Node on top signs
 * every command for the far board, just as it does over the far board's own Bluetooth, so the near board can't make one up or change one.
 */
final class ViaLink implements Link {
    static final String FW = "0.49.0";
    /** Everything takes longer this way: how much longer to wait for an answer. */
    static final int SLOWER = 3;

    /** The board in between: sends one command and gives its answer (null = none). */
    interface Near { JSONObject ask(JSONObject cmd, int timeoutMs) throws IOException; }

    private final Near near;
    private final String node;
    private final StringBuilder out = new StringBuilder();
    private byte[] in = new byte[0];
    private boolean waiting;

    ViaLink(Near near, String node) { this.near = near; this.node = node; }

    @Override public synchronized void write(byte[] b, int len) throws IOException {
        out.append(new String(b, 0, len, StandardCharsets.UTF_8));
        int nl;
        while ((nl = out.indexOf("\n")) >= 0) {
            String line = out.substring(0, nl).trim();
            out.delete(0, nl + 1);
            if (line.isEmpty()) continue;
            in = new byte[0];
            JSONObject r;
            try { r = near.ask(new JSONObject().put("cmd", "via").put("node", node).put("line", line), 5000); }
            catch (org.json.JSONException e) { throw new IOException(e); }
            if (r == null) throw new IOException("The board in between didn't answer");
            if (!r.optBoolean("ok")) throw new IOException(cap(r.optString("error", "The board in between said no")));
            waiting = true;
        }
    }

    @Override public synchronized int read(byte[] dst, int timeout) throws IOException {
        if (in.length == 0) {
            if (!waiting) { sleep(Math.min(timeout, 20)); return 0; }
            JSONObject r;
            try { r = near.ask(new JSONObject().put("cmd", "via_state"), 3000); }
            catch (org.json.JSONException e) { throw new IOException(e); }
            String st = r == null ? "" : r.optString("state");
            if (st.equals("done")) {
                waiting = false;
                in = r.optString("text").getBytes(StandardCharsets.UTF_8);
            } else if (st.equals("failed") || st.equals("idle")) {
                waiting = false;
                throw new IOException(cap(r.optString("error", "the board in between restarted")));
            } else { sleep(Math.min(timeout, 60)); return 0; }
        }
        int n = Math.min(dst.length, in.length);
        System.arraycopy(in, 0, dst, 0, n);
        in = java.util.Arrays.copyOfRange(in, n, in.length);
        return n;
    }

    private static void sleep(int ms) throws IOException {
        try { Thread.sleep(Math.max(1, ms)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Stopped"); }
    }

    private static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}
