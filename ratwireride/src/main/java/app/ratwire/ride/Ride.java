package app.ratwire.ride;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * One sealed conversation with a vehicle's board over Bluetooth. Lines of JSON, answers start with '@'.
 * hello() makes a fresh session key; every command after it is sealed both ways.
 */
final class Ride {
    private final Link link;
    private Claim c;
    private final StringBuilder buf = new StringBuilder();

    Ride(Link link) { this.link = link; }

    /** Raw line out, one '@' answer back. */
    private JSONObject raw(String line, int timeoutMs) throws Exception {
        byte[] b = (line + "\n").getBytes(StandardCharsets.UTF_8);
        link.write(b, b.length);
        long end = System.currentTimeMillis() + timeoutMs;
        byte[] in = new byte[512];
        while (System.currentTimeMillis() < end) {
            int nl;
            while ((nl = buf.indexOf("\n")) >= 0) {
                String l = buf.substring(0, nl).trim();
                buf.delete(0, nl + 1);
                if (l.startsWith("@")) return new JSONObject(l.substring(1));
            }
            int n = link.read(in, 200);
            if (n > 0) buf.append(new String(in, 0, n, StandardCharsets.UTF_8));
        }
        throw new IOException("No answer from the vehicle");
    }

    /** Starts a sealed session. Returns the board's hello answer (node, name, pairing seconds left). */
    JSONObject hello() throws Exception {
        c = Claim.start();
        JSONObject r = raw(new JSONObject().put("cmd", "ride_hello").put("pub", Hex.of(c.pub)).toString(), 6000);
        if (!r.optBoolean("ok")) throw new IOException(r.optString("error", "The vehicle said no"));
        c.finish(Hex.from(r.getString("pub")));
        return r;
    }

    /** Sends a sealed command, returns the opened answer. */
    JSONObject send(JSONObject cmd) throws Exception {
        if (c == null) throw new IOException("Not connected");
        String s = Hex.of(c.seal(cmd.toString()));
        JSONObject r = raw(new JSONObject().put("s", s).toString(), 6000);
        if (!r.has("s")) throw new IOException(r.optString("error", "The vehicle said no"));
        return new JSONObject(c.open(Hex.from(r.getString("s"))));
    }

    JSONObject login(String pid, byte[] secret) throws Exception {
        return send(new JSONObject().put("cmd", "ride_login").put("pid", pid).put("proof", Hex.of(c.proof(secret))));
    }
}
