package app.ratcomms;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Board profiles as data (firmware 0.36.0), read-only in the app since item 48: the board is picked when Ratcomms is
 * installed, so there's no picker. The profiles come from boards.json (made from platformio.ini by firmware/profiles.py)
 * and say each board's light, LoRa, expanders and, since item 47, its real analog inputs.
 */
final class Profiles {
    private Profiles() {}

    private static JSONArray cache;

    /** Every profile the app knows, or an empty list. */
    static synchronized JSONArray all() {
        if (cache != null) return cache;
        try (InputStream in = Profiles.class.getResourceAsStream("/app/ratcomms/boards.json")) {
            if (in == null) return new JSONArray();
            byte[] b = new byte[64 * 1024];
            int n = 0, r;
            while ((r = in.read(b, n, b.length - n)) > 0) n += r;
            cache = new JSONObject(new String(b, 0, n, "UTF-8")).optJSONArray("profiles");
        } catch (Exception e) {
            cache = new JSONArray();
        }
        return cache;
    }

    /** The profile with this id (a board build's RC_BOARD), or null. */
    static JSONObject byId(String id) {
        JSONArray ps = all();
        for (int i = 0; ps != null && i < ps.length(); i++) if (ps.optJSONObject(i).optString("id").equals(id)) return ps.optJSONObject(i);
        return null;
    }

    /** The profile the board is using: the one saved on it, else its firmware build's. */
    static JSONObject of(JSONObject info) {
        if (info == null) return null;
        JSONObject p = byId(info.optString("profile"));
        return p != null ? p : byId(info.optString("board"));
    }

    /** "ESP32-S3 DevKitC (N16R8), status light on pin 48" (item 48), for the board's Details. */
    static String shown(JSONObject info, Boards.Board bd) {
        String name = bd != null ? bd.shown() : Boards.discreet ? Product.NAME + " module" : info.optString("board");
        JSONObject p = of(info);
        JSONObject led = p == null ? null : p.optJSONObject("led");
        if (led == null && bd != null) return name + (bd.ledPin >= 0 ? ", status light on pin " + bd.ledPin : ", no status light");
        if (led == null) return name;
        return name + (led.optInt("pin", -1) >= 0 ? ", status light on pin " + led.optInt("pin") : ", no status light");
    }

    /** One real analog input on a board (item 47). */
    static final class Analog {
        final int pin;
        final String name;
        Analog(int pin, String name) { this.pin = pin; this.name = name; }
    }

    /**
     * The board's real analog inputs (KinCony and carrier boards). What the board reports first (firmware with item 47),
     * else its profile. Empty on bare ESP32 boards, whose pins only safely read 0 to 3.3 V.
     */
    static List<Analog> analog(JSONObject info) {
        List<Analog> l = new ArrayList<>();
        JSONArray a = info == null ? null : info.optJSONArray("analog_in");
        if (a == null) {
            JSONObject p = of(info);
            a = p == null ? null : p.optJSONArray("analog");
        }
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x != null && x.optInt("pin", -1) > 0) l.add(new Analog(x.optInt("pin"), x.optString("name", "Analog " + (i + 1))));
        }
        return l;
    }
}
