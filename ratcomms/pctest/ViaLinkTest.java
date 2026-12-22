package app.ratcomms;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class ViaLinkTest {
    public static void main(String[] x) throws Exception {
        List<String> sent = new ArrayList<>();
        int[] polls = {0};
        String[] mode = {"ok"};
        ViaLink l = new ViaLink((c, ms) -> { try {
            sent.add(c.optString("cmd") + "|" + c.optString("line"));
            if (mode[0].equals("dead")) return null;
            if (c.optString("cmd").equals("via")) {
                polls[0] = 0;
                return mode[0].equals("no") ? new JSONObject().put("ok", false).put("error", "which board?") : new JSONObject().put("ok", true);
            }
            if (mode[0].equals("gone")) return new JSONObject().put("ok", true).put("state", "failed").put("error", "that board didn't answer");
            return ++polls[0] < 3 ? new JSONObject().put("ok", true).put("state", "waiting") : new JSONObject().put("ok", true).put("state", "done").put("text", "@{\"ok\":true}\n");
        } catch (org.json.JSONException e) { throw new java.io.IOException(e); } }, "0000000a");
        byte[] buf = new byte[4];
        assert l.read(buf, 1) == 0 && sent.isEmpty() : "nothing asked, so nothing to look for";
        byte[] a = "{\"cmd\":".getBytes(), b = "\"info\"}\n".getBytes();
        l.write(a, a.length);
        assert sent.isEmpty() : "half a line waits";
        l.write(b, b.length);
        assert sent.size() == 1 && sent.get(0).equals("via|{\"cmd\":\"info\"}") : sent;
        StringBuilder got = new StringBuilder();
        for (int i = 0; i < 50 && got.indexOf("\n") < 0; i++) { int n = l.read(buf, 5); got.append(new String(buf, 0, n)); }
        assert got.toString().equals("@{\"ok\":true}\n") : got;
        for (String m : new String[]{"dead", "no"}) {
            mode[0] = m;
            try { l.write("x\n".getBytes(), 2); assert false; } catch (java.io.IOException e) { assert !e.getMessage().isEmpty(); }
        }
        mode[0] = "gone";
        l.write("x\n".getBytes(), 2);
        try { l.read(buf, 5); assert false; } catch (java.io.IOException e) { assert e.getMessage().startsWith("That board") : e.getMessage(); }
        assert l.read(buf, 1) == 0 : "said once";
        System.out.println("ViaLinkTest ok");
    }
}
