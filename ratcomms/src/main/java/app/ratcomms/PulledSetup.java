package app.ratcomms;

import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Pulls the setup off the connected board, TX or RX, on any phone with the app: view it, save it, share it.
 * It's a copy of the settings for reading or for loading onto another board later, never of the identity
 * or the secrets: no group key, PINs, access cards or secret switch sequences, and no group or node.
 */
class PulledSetup {
    private final MainActivity a;

    PulledSetup(MainActivity a) { this.a = a; }

    /** What goes in a pulled setup. Kept here so nothing secret can slip in by accident. */
    static final String[] SECRET = {"key", "codes", "codes_count", "cards", "combos", "group"};

    static JSONObject make(JSONObject info) throws Exception {
        JSONObject cfg = new JSONObject(info.optJSONObject("config") == null ? "{}" : info.getJSONObject("config").toString());
        for (String k : SECRET) cfg.remove(k);
        // Ghost Start / Ghost Switch are kept as which pins they guard; the sequence that unlocks them is a combo (gone above).
        JSONObject from = new JSONObject()
                .put("name", cfg.optString("name"))
                .put("board", info.optString("board"))
                .put("fw", info.optString("fw").replace("ratcomms ", ""));
        return new JSONObject()
                .put("ratcomms_setup", 1)
                .put("pulled", new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", java.util.Locale.ROOT).format(new java.util.Date()))
                .put("side", side(cfg))
                .put("from", from)
                .put("config", cfg);
    }

    /** TX or RX, from the board's own role, or from what it has when the role is missing. */
    static String side(JSONObject cfg) {
        String r = cfg.optString("role");
        if (r.equals("TX") || r.equals("RX") || r.equals("RW") || r.equals("TRX")) return r;
        JSONArray ins = cfg.optJSONArray("inputs");
        return ins != null && ins.length() > 0 ? "TX" : "RX";
    }

    /** True if no secret is anywhere in it. Checked before anything leaves the phone. */
    static boolean clean(JSONObject p) {
        JSONObject cfg = p.optJSONObject("config");
        if (cfg != null) for (String k : SECRET) if (cfg.has(k)) return false;
        return noSecretKeys(p);
    }

    private static boolean noSecretKeys(Object o) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                if (k.equals("key") || k.equals("codes") || k.equals("cards") || k.equals("combos")) return false;
                if (!noSecretKeys(j.opt(k))) return false;
            }
        } else if (o instanceof JSONArray) {
            JSONArray x = (JSONArray) o;
            for (int i = 0; i < x.length(); i++) if (!noSecretKeys(x.opt(i))) return false;
        }
        return true;
    }

    void show() {
        a.stopLive();
        a.page.removeAllViews();
        a.title("Copy this setup");
        final JSONObject p;
        try { p = make(a.info); } catch (Exception e) { a.failed("Couldn't read the setup: " + e.getMessage()); a.boardPage(); return; }
        final JSONObject cfg = p.optJSONObject("config");
        String name = cfg.optString("name");
        LinearLayout c = a.card();
        a.text(c, name.isEmpty() ? "Board " + a.info.optString("node") : name, 17, true);
        String side = p.optString("side");
        a.pair(c, "Side", side.equals("TX") ? "TX (sends)" : side.equals("RX") ? "RX (switches outputs)" : side);
        if (!cfg.optString("job").isEmpty()) a.pair(c, "Job", cfg.optString("job"));
        Boards.Board bd = Boards.byId(a.info.optString("board"));
        a.pair(c, "Board", bd != null ? bd.shown() : Boards.discreet ? "Ratcomms module" : a.info.optString("board"));
        a.pair(c, "Link", cfg.optString("link", "espnow"));
        a.pair(c, "Firmware", p.optJSONObject("from").optString("fw"));

        JSONArray ins = cfg.optJSONArray("inputs"), outs = cfg.optJSONArray("outputs"), map = cfg.optJSONArray("map");
        if (ins != null && ins.length() > 0) {
            a.sub("Inputs");
            LinearLayout l = a.card();
            for (int i = 0; i < ins.length(); i++) {
                JSONObject x = ins.optJSONObject(i);
                a.pair(l, x.optInt("ch") + "  " + x.optString("name"), pin(bd, x.optInt("pin")));
            }
        }
        if (outs != null && outs.length() > 0) {
            a.sub("Outputs");
            LinearLayout l = a.card();
            for (int i = 0; i < outs.length(); i++) {
                JSONObject x = outs.optJSONObject(i);
                a.pair(l, x.optInt("ch") + "  " + x.optString("name"), pin(bd, x.optInt("pin")));
            }
        }
        if (map != null && map.length() > 0) a.text(a.page, map.length() + (map.length() == 1 ? " rule" : " rules") + " for what each input switches.", 13, false).setTextColor(Cine.DIM);
        a.text(a.page, "Keys, PINs, access cards and secret switch sequences are never in a pulled setup, and nor is the group it belongs to.", 13, false)
                .setTextColor(Cine.DIM);

        final String file = "Ratcomms setup " + (name.isEmpty() ? a.info.optString("node") : name).replaceAll("[^A-Za-z0-9 _-]", "") + " " + MainActivity.stamp() + ".json";
        final byte[] data;
        try { data = p.toString(2).getBytes(StandardCharsets.UTF_8); } catch (Exception e) { a.failed(e.getMessage()); return; }
        if (!clean(p)) { a.failed("Something secret was in this setup, so it wasn't offered. Update the app."); a.boardPage(); return; }
        a.mainButton(a.page, "Save to phone", v -> a.saveToPhone(file, data));
        a.button(a.page, "Share", v -> a.shareFiles(java.util.Collections.singletonMap(file, data), "Ratcomms setup: " + name, null));
        a.back(() -> new BoardHome(a, BoardHome.BOARD).show());
    }

    private static String pin(Boards.Board bd, int p) {
        if (p < 0) return "";
        return bd != null ? bd.label(p) : (Boards.discreet ? "Pin " : "GPIO ") + p;
    }
}
