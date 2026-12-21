package app.ratcomms;

import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;

/**
 * Board profile (firmware 0.36.0), in the Board menu under Update firmware: which pins, light, LoRa and expanders the
 * board uses, as data saved on the board. A board with no profile uses its firmware build's own settings, exactly as
 * before. The profiles come from boards.json (made from platformio.ini by firmware/profiles.py). USB only.
 */
final class ProfilePage extends LivePage {
    ProfilePage(MainActivity a) { super(a); }

    static boolean offered(MainActivity a) {
        String fw = a.info.optString("fw");
        return a.port != null && Fw.parse(fw) != null && Fw.compare(fw, Rules.FW) >= 0;
    }

    static String line(MainActivity a) {
        String p = a.info.optString("profile");
        return p.isEmpty() ? "Using the firmware's own pins for this board" : "Using the " + nice(p) + " profile";
    }

    /** Every profile the app knows, or an empty list. */
    static JSONArray all() {
        try (InputStream in = ProfilePage.class.getResourceAsStream("/app/ratcomms/boards.json")) {
            if (in == null) return new JSONArray();
            byte[] b = new byte[64 * 1024];
            int n = 0, r;
            while ((r = in.read(b, n, b.length - n)) > 0) n += r;
            return new JSONObject(new String(b, 0, n, "UTF-8")).optJSONArray("profiles");
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** A profile's name as the app shows it: the board's own name where the app knows it. */
    static String nice(String id) {
        Boards.Board b = Boards.byId(id);
        return b != null ? b.shown() : id;
    }

    @Override void build() {
        a.title(Screens.PROFILE);
        TextView t = a.text(a.page, "Pick the board this really is, only if it isn't the one its firmware was built for. "
                + "The board restarts to use it. Its setup stays as it is.", 14, false);
        t.setTextColor(Cine.DIM);
        String now = a.info.optString("profile");
        long flash = a.info.optLong("flash");
        LinearLayout l = a.list();
        a.row(l, "The firmware's own settings" + (now.isEmpty() ? " (in use)" : ""), "As the firmware build says: " + a.info.optString("board"),
                v -> ask(null));
        JSONArray ps = all();
        for (int i = 0; i < ps.length(); i++) {
            final JSONObject p = ps.optJSONObject(i);
            // Only boards with the same flash size: a profile changes pins, not the firmware build.
            if (flash > 0 && p.optInt("flash_mb") * 1024L * 1024L != flash) continue;
            String id = p.optString("id");
            String about = (p.optJSONObject("lora") != null && p.optJSONObject("lora").length() > 0 ? "LoRa, " : "")
                    + (p.optString("expanders").isEmpty() ? "" : "relay expanders, ")
                    + (p.optJSONObject("led") != null && p.optJSONObject("led").optInt("pin", -1) >= 0 ? "status light on pin " + p.optJSONObject("led").optInt("pin") : "no status light");
            a.row(l, nice(id) + (id.equals(now) ? " (in use)" : ""), about, v -> ask(p));
        }
        a.back(a::boardMenu);
    }

    private void ask(JSONObject p) {
        String what = p == null ? "the firmware's own settings" : "the " + nice(p.optString("id")) + " profile";
        a.confirm("Use " + what + "?", "The board restarts and uses those pins from then on. Pick the board this really is: wrong pins can stop "
                + "its light, LoRa or relays working until you set it back here.", () -> {
            try {
                JSONObject q = new JSONObject().put("cmd", "board");
                if (p == null) q.put("clear", true);
                else {
                    JSONObject x = new JSONObject(p.toString());
                    x.put("name", x.optString("id"));
                    x.remove("id");
                    x.remove("env");
                    x.remove("flash_mb");
                    q.put("profile", x);
                }
                a.busy = true;
                a.progressPage("Saving", "Sending to the board…");
                a.bg.execute(() -> {
                    String err = null;
                    try {
                        JSONObject r = a.node.send(q, 3000);
                        if (r == null) err = "No answer from the board.";
                        else if (!r.optBoolean("ok")) err = r.optString("error", "The board said no.");
                    } catch (Exception e) { err = e.getMessage(); }
                    final String fe = err;
                    a.runOnUiThread(() -> {
                        a.busy = false;
                        if (fe != null) { show(); a.failed("Didn't save: " + fe); }
                        else a.restartThis();   // pins are set up at power-up
                    });
                });
            } catch (Exception e) { a.failed(e.getMessage()); }
        });
    }
}
