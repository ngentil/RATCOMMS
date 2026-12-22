package app.ratcomms;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Talks to Ratcomms firmware: one JSON line out, one "@{...}" line back. Over USB that's all;
 * over Bluetooth every command is signed with the group key against a one-time challenge, or,
 * for a board with no group yet, sealed with a Claim session (see Claim / firmware claim.h).
 */
class Node {
    private final Link link;
    private final UsbSerial usb;          // null over Bluetooth
    private final byte[] signKey;         // group key (Bluetooth only)
    private final byte[] bleKey;          // this board's own Bluetooth key (separate keys, firmware 0.28.0), or null
    private volatile boolean useBle;      // the board's last challenge said it checks its own Bluetooth key
    private final Claim claim;            // first-time setup over Bluetooth, or null
    private final StringBuilder line = new StringBuilder();
    private final byte[] buf = new byte[4096];
    private boolean unclean = true;       // the board may still hold half a line from before (USB)

    Node(UsbSerial p) { link = p; usb = p; signKey = null; bleKey = null; claim = null; }

    Node(Link l, byte[] groupKey) { this(l, groupKey, null); }

    /** Bluetooth service mode on a board that may have its own Bluetooth key (the board's challenge says which). */
    Node(Link l, byte[] groupKey, byte[] boardKey) { link = l; usb = null; signKey = groupKey; bleKey = boardKey; claim = null; }

    Node(Link l, Claim c) { link = l; usb = null; signKey = null; bleKey = null; claim = c; }

    /** The same board over a new Bluetooth connection, or null when that isn't possible (setting up a new board: its secret was for that one). */
    Node over(Link l) { return claim != null || usb != null ? null : new Node(l, signKey, bleKey); }

    /** True while setting up a new board over Bluetooth (sealed session, group changes allowed). */
    boolean claiming() { return claim != null; }

    /** Claim step 1: send our public key, get the board's. */
    synchronized JSONObject hello() throws IOException {
        try { return raw(new JSONObject().put("cmd", "hello").put("pub", toHex(claim.pub)).toString(), 4000); }
        catch (org.json.JSONException e) { throw new IOException(e); }
    }

    boolean overBluetooth() { return usb == null; }

    /** Puts the USB port in normal running state (not reset, not bootloader). */
    void start() throws IOException {
        if (usb != null) {
            usb.setBaud(115200);
            usb.setLines(false, false);
        }
        line.setLength(0);
        unclean = true;
    }

    /**
     * Firmware up to 0.15.0 only buffers 256 bytes over USB and drops the rest, so long lines
     * (settings) go out in small pieces with time for the board to read each one.
     */
    private void write(byte[] out) throws IOException {
        if (usb == null) { link.write(out, out.length); return; }
        // An RX's firmware through its TX: those boards are all on 0.38.0 or newer, which holds 4096 bytes, more than one of these.
        if (out.length < 4000 && new String(out, 0, Math.min(out.length, 24), StandardCharsets.UTF_8).contains("rx_ota_data")) {
            for (int off = 0; off < out.length; off += 512) {
                byte[] part = java.util.Arrays.copyOfRange(out, off, Math.min(off + 512, out.length));
                link.write(part, part.length);
            }
            return;
        }
        for (int off = 0; off < out.length; off += 64) {
            if (off > 0) pause(10);
            byte[] part = java.util.Arrays.copyOfRange(out, off, Math.min(off + 64, out.length));
            link.write(part, part.length);
        }
    }

    private static void pause(int ms) throws IOException {
        try { Thread.sleep(ms); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Stopped"); }
    }

    private JSONObject raw(String text, int timeoutMs) throws IOException {
        if (usb != null && unclean) {
            // Finish any half-received line first, or this command gets glued to it ("bad json").
            write(new byte[]{'\n'});
            pause(50);
        }
        unclean = true;                   // until this command is answered
        // Drop old output. Over Bluetooth only answers arrive, one per command, so don't wait 20 ms for more each time.
        while (link.read(buf, usb == null ? 1 : 20) > 0) { /* drop old output */ }
        line.setLength(0);
        byte[] out = (text + "\n").getBytes(StandardCharsets.UTF_8);
        if (!quiet) Trace.log(usb == null ? "ble→" : "→", text);
        write(out);
        long end = System.currentTimeMillis() + timeoutMs * (link instanceof ViaLink ? (long) ViaLink.SLOWER : 1L);
        while (System.currentTimeMillis() < end) {
            int n = link.read(buf, 100);
            for (int i = 0; i < n; i++) {
                char c = (char) (buf[i] & 0xFF);
                if (c == '\n' || c == '\r') {
                    String l = line.toString().trim();
                    line.setLength(0);
                    if (!l.isEmpty() && !(quiet && l.contains("{"))) Trace.log(usb == null ? "ble←" : "←", new String(l.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
                    // Replies start with "@". Over Bluetooth only replies are sent, and the "@" has been
                    // seen to go missing on some phones, so a bare JSON line counts there too.
                    String js = Reply.json(l, usb == null);
                    if (js != null) {
                        try {
                            JSONObject r = new JSONObject(new String(js.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
                            unclean = false;
                            return r;
                        }
                        catch (Exception ignored) {}
                    }
                } else if (line.length() < 65536) line.append(c);
            }
        }
        return null;
    }

    /** One command at a time: two at once (a page's own reading and a button) would mix up each other's answers. */
    synchronized JSONObject send(JSONObject cmd, int timeoutMs) throws IOException {
        if (claim != null) {
            // Sealed both ways; "press" (BOOT not pressed yet) and errors come back plain.
            try {
                JSONObject r = raw(new JSONObject().put("s", toHex(claim.seal(cmd.toString()))).toString(), timeoutMs + 3000);
                if (r == null || !r.has("s")) return r;
                return new JSONObject(claim.open(hex(r.getString("s"))));
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Secure link: " + e.getMessage());
            }
        }
        String name = cmd.optString("cmd");
        String why = Fw.missing(name, fw);
        if (why != null) {
            // Don't send a command the board doesn't have: say why instead of waiting for no answer.
            Trace.log("app", name + " not sent: board firmware " + fw);
            try { return new JSONObject().put("ok", false).put("error", why).put("old_fw", true); }
            catch (org.json.JSONException e) { throw new IOException(e); }
        }
        if (link instanceof BleLink) ((BleLink) link).used();
        long t0 = System.currentTimeMillis();
        JSONObject r;
        if (signKey == null) r = raw(cmd.toString(), timeoutMs);
        else {
            r = signed(cmd.toString(), timeoutMs, true);
            if (!quiet) Trace.log("ble", (name.isEmpty() ? "command" : name) + " took " + (System.currentTimeMillis() - t0) + " ms, "
                    + lastTrips + (lastTrips == 1 ? " round trip" : " round trips"));
            bleCmds++;
            bleMs += System.currentTimeMillis() - t0;
        }
        if (r != null && "info".equals(name) && r.has("fw")) fw = r.optString("fw");
        return r;
    }

    private volatile String fw = "";      // the board's firmware, from its last "info"
    private byte[] nextChal;              // a one-time challenge the board sent with its last signed reply (0.27.0+)
    private long nextAt;
    private int lastTrips;
    long bleCmds, bleMs;                  // signed commands sent and the time they took: Bluetooth speed, for the bench

    /** The board's firmware version, once it has answered "info" ("" before that). */
    String firmware() { return fw; }

    /**
     * Bluetooth: sign challenge + command with the group key. Firmware 0.27.0 and newer sends the next challenge with each
     * signed reply, so the next command needs one round trip instead of two. Each challenge still works once, for 60 s,
     * and only on the board that made it. Older firmware never sends one, so it gets the old way: ask, then sign.
     */
    private JSONObject signed(String c, int timeoutMs, boolean mayRetry) throws IOException {
        byte[] chal = null;
        if (nextChal != null && System.currentTimeMillis() - nextAt < 45000) chal = nextChal;   // well inside the board's 60 s
        nextChal = null;                  // used once, whatever happens
        boolean cached = chal != null;
        lastTrips = cached ? 1 : 2;
        if (!cached) {
            JSONObject ch = raw("{\"cmd\":\"challenge\"}", 3000);
            if (ch == null || !ch.optBoolean("ok")) throw new IOException("The board didn't answer over Bluetooth");
            chal = hex(ch.optString("challenge"));
            useBle = ch.optBoolean("ble_key");
        }
        try {
            byte[] cb = c.getBytes(StandardCharsets.UTF_8);
            byte[] msg = new byte[chal.length + cb.length];
            System.arraycopy(chal, 0, msg, 0, chal.length);
            System.arraycopy(cb, 0, msg, chal.length, cb.length);
            Mac mac = Mac.getInstance("HmacSHA256");
            byte[] k = useBle ? bleKey : signKey;
            if (k == null) throw new IOException("This phone doesn't have this board's own Bluetooth key. Plug it in with the USB cable and save it again.");
            mac.init(new SecretKeySpec(k, "HmacSHA256"));
            String sig = EspLoader.hex(mac.doFinal(msg), 0, 32);
            JSONObject r = raw(new JSONObject().put("auth", sig).put("c", c).toString(), timeoutMs + 2000);
            if (r != null && r.optString("next").length() == 32) {
                nextChal = hex(r.optString("next"));
                nextAt = System.currentTimeMillis();
                r.remove("next");
            }
            // The board had already let that challenge go (it restarted its Bluetooth, or it ran out): ask for a
            // fresh one, once. A wrong key is a different error and isn't tried again.
            if (cached && mayRetry && r != null && r.optBoolean("stale")) {
                Trace.log("ble", "challenge had expired on the board: asking for a new one");
                JSONObject again = signed(c, timeoutMs, false);
                lastTrips = 3;
                return again;
            }
            return r;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage());
        }
    }

    /** Link test: slower Bluetooth connection so it shares the radio less (no effect over USB). */
    void quietLink(boolean q) { if (link instanceof BleLink) ((BleLink) link).quiet(q); }

    /** For readings repeated every second: kept out of the terminal, so it stays readable. */
    synchronized JSONObject poll(JSONObject cmd, int timeoutMs) throws IOException {
        quiet = true;
        try { return send(cmd, timeoutMs); } finally { quiet = false; }
    }

    private boolean quiet;

    JSONObject cmd(String name, int timeoutMs) throws IOException {
        try { return send(new JSONObject().put("cmd", name), timeoutMs); }
        catch (org.json.JSONException e) { throw new IOException(e); }
    }

    /**
     * Listens without sending anything for the line a board prints for a few seconds after power-up:
     * "#ratcomms {...}" with its brand, role, name, node, firmware, job and outputs (firmware 0.23 and newer).
     * Safe on a port that might be a bus adapter, since it only reads. Null if nothing like that arrives.
     */
    synchronized JSONObject listenHello(int ms) throws IOException {
        StringBuilder l = new StringBuilder();
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            int n = link.read(buf, 100);
            for (int i = 0; i < n; i++) {
                char c = (char) (buf[i] & 0xFF);
                if (c != '\n' && c != '\r') { if (l.length() < 4096) l.append(c); continue; }
                String s = l.toString().trim();
                l.setLength(0);
                int at = s.indexOf("#ratcomms {");
                if (at < 0) continue;
                try {
                    JSONObject r = new JSONObject(new String(s.substring(at + 10).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
                    Trace.log("←", s.substring(at));
                    return r;
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    /** info, retried a few times (a board may still be booting). Null if no Ratcomms firmware answers. */
    JSONObject info(int tries) throws IOException {
        for (int i = 0; i < tries; i++) {
            JSONObject r = cmd("info", overBluetooth() ? 4000 : 700);
            if (r != null && r.optBoolean("ok")) { setClock(r); return r; }
        }
        return null;
    }

    private boolean clockSet;

    /**
     * Time of day rules (firmware 0.36.0): the phone sets the board's clock each time it connects (Nathan, 21 Dec 2026),
     * in local time, so the board needs no time zones. Once per connection; older firmware is never sent it.
     */
    private void setClock(JSONObject info) {
        String fw = info.optString("fw");
        if (clockSet || claiming() || Fw.parse(fw) == null || Fw.compare(fw, Rules.FW) < 0) return;
        clockSet = true;
        try {
            send(new JSONObject().put("cmd", "time").put("local", Rules.local2020(System.currentTimeMillis(), java.util.TimeZone.getDefault())), 1500);
        } catch (Exception ignored) {}
    }

    static String toHex(byte[] b) {
        char[] d = "0123456789abcdef".toCharArray(), o = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) { o[2 * i] = d[(b[i] >> 4) & 15]; o[2 * i + 1] = d[b[i] & 15]; }
        return new String(o);
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
