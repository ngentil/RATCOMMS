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
    private final Claim claim;            // first-time setup over Bluetooth, or null
    private final StringBuilder line = new StringBuilder();
    private final byte[] buf = new byte[4096];
    private boolean unclean = true;       // the board may still hold half a line from before (USB)

    Node(UsbSerial p) { link = p; usb = p; signKey = null; claim = null; }

    Node(Link l, byte[] groupKey) { link = l; usb = null; signKey = groupKey; claim = null; }

    Node(Link l, Claim c) { link = l; usb = null; signKey = null; claim = c; }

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
        while (link.read(buf, 20) > 0) { /* drop old output */ }
        line.setLength(0);
        byte[] out = (text + "\n").getBytes(StandardCharsets.UTF_8);
        if (!quiet) Trace.log(usb == null ? "ble→" : "→", text);
        write(out);
        long end = System.currentTimeMillis() + timeoutMs;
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
                    String js = l.startsWith("@{") ? l.substring(1) : usb == null && l.startsWith("{") ? l : null;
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
        if (signKey == null) return raw(cmd.toString(), timeoutMs);
        // Bluetooth: get a challenge, sign challenge + command with the group key.
        JSONObject ch = raw("{\"cmd\":\"challenge\"}", 3000);
        if (ch == null || !ch.optBoolean("ok")) throw new IOException("The board didn't answer over Bluetooth");
        try {
            byte[] chal = hex(ch.getString("challenge"));
            String c = cmd.toString();
            byte[] cb = c.getBytes(StandardCharsets.UTF_8);
            byte[] msg = new byte[chal.length + cb.length];
            System.arraycopy(chal, 0, msg, 0, chal.length);
            System.arraycopy(cb, 0, msg, chal.length, cb.length);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signKey, "HmacSHA256"));
            String sig = EspLoader.hex(mac.doFinal(msg), 0, 32);
            return raw(new JSONObject().put("auth", sig).put("c", c).toString(), timeoutMs + 2000);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage());
        }
    }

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
            if (r != null && r.optBoolean("ok")) return r;
        }
        return null;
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
