package app.ratcomms;

import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads a pulled setup (see PulledSetup) onto the connected board, over USB. It's a copy of the settings,
 * never of the identity: a TX always gets a new name, a new group and a new key; an RX gets a new name and
 * joins a TX on this phone, with that TX's group and key. What will be loaded is shown first, and an RX's
 * outputs are tested with nothing linked to them before it goes live.
 */
class LoadSetup {
    static final int REQ_PICK = 33;

    private final MainActivity a;
    private JSONObject file, cfg, app;   // the file, its board config, the app's own notes on it (if any)
    private String side;                 // TX or RX
    private Boards.Board from, to;
    private final List<String> moved = new ArrayList<>();
    private String moveProblem;

    LoadSetup(MainActivity a) { this.a = a; }

    /** Asks for the file. The answer comes back through MainActivity.onActivityResult. */
    void pick() {
        if (a.viaBle() || a.node == null) { a.toastPage("Loading a setup needs the USB cable."); return; }
        a.loading = this;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "application/octet-stream"});
        try { a.startActivityForResult(i, REQ_PICK); }
        catch (Exception e) { a.loading = null; a.failed("No file picker on this phone."); }
    }

    void picked(Uri uri) {
        a.loading = null;
        try {
            byte[] b;
            try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    o.write(buf, 0, n);
                    if (o.size() > 256 * 1024) throw new Exception("That file is too big to be a setup.");
                }
                b = o.toByteArray();
            }
            String err = read(new JSONObject(new String(b, StandardCharsets.UTF_8)));
            if (err != null) { a.failed(err); return; }
            preview();
        } catch (Exception e) { a.failed("That isn't a Ratcomms setup file."); }
    }

    /** Checks the file and the board it's going on. Returns what's wrong, or null. */
    String read(JSONObject f) throws Exception {
        if (f.optInt("ratcomms_setup") != 1 || f.optJSONObject("config") == null) return "That isn't a Ratcomms setup file.";
        file = f;
        cfg = SetupCopy.strip(new JSONObject(f.getJSONObject("config").toString()));
        app = f.optJSONObject("app_setup") == null ? null : new JSONObject(f.getJSONObject("app_setup").toString());
        side = f.optString("side", SetupCopy.side(cfg));
        if (!side.equals("TX") && !side.equals("RX")) return "Only TX and RX setups can be loaded.";
        if (!Setup.firmwareOk(a.info)) return "Update the firmware on this board first.";
        JSONObject now = a.info.optJSONObject("config");
        String role = now == null ? "" : now.optString("role");
        if ((role.equals("TX") && side.equals("RX")) || (role.equals("RX") && side.equals("TX")))
            return "This board is set up as " + (role.equals("TX") ? "a TX" : "an RX") + " and that's " + (side.equals("TX") ? "a TX" : "an RX")
                    + " setup. Wipe this board first if you want it to change sides.";
        from = Boards.byId(f.optJSONObject("from") == null ? "" : f.getJSONObject("from").optString("board"));
        to = Boards.byId(a.info.optString("board"));
        if (to == null) return "This app doesn't know this board well enough to load a setup onto it.";
        moved.clear();
        moveProblem = from == to ? null : SetupCopy.movePins(cfg, app, to, moved);
        return null;
    }

    // ================= pages =================

    private void preview() {
        a.stopLive();
        a.page.removeAllViews();
        a.title("Load a setup");
        String old = cfg.optString("name");
        LinearLayout c = a.card();
        a.text(c, old.isEmpty() ? "A " + side + " setup" : old, 17, true);
        a.pair(c, "Side", side.equals("TX") ? "TX (sends)" : "RX (switches outputs)");
        if (!cfg.optString("job").isEmpty()) a.pair(c, "Job", cfg.optString("job"));
        a.pair(c, "From", from != null ? from.shown() : Boards.discreet ? Product.NAME + " module" : file.optJSONObject("from") == null ? "?" : file.optJSONObject("from").optString("board"));
        a.pair(c, "Onto", to.shown());
        if (!file.optString("pulled").isEmpty()) a.pair(c, "Copied", file.optString("pulled").replace('T', ' '));
        JSONArray l = cfg.optJSONArray(side.equals("TX") ? "inputs" : "outputs");
        if (l != null && l.length() > 0) {
            a.sub(side.equals("TX") ? "Inputs" : "Outputs");
            LinearLayout k = a.card();
            for (int i = 0; i < l.length(); i++) {
                JSONObject x = l.optJSONObject(i);
                a.pair(k, x.optInt("ch") + "  " + x.optString("name"), to.label(x.optInt("pin")));
            }
        }
        if (from != to) {
            LinearLayout k = a.card();
            if (moveProblem != null) {
                a.text(k, moveProblem, 15, true).setTextColor(0xFFF0A29B);
                a.back(() -> a.boardPage());
                return;
            }
            a.text(k, "That setup was made on " + (from != null ? "a " + from.shown() : "another kind of board")
                    + ". The pins move to this board's own:", 14, true).setTextColor(0xFFF0C48A);
            for (String s : moved) a.text(k, s, 13, false);
        }
        JSONObject now = a.info.optJSONObject("config");
        if (a.info.optBoolean("has_key") || (now != null && !now.optString("role").isEmpty())) {
            JSONObject g = a.store.groupOf(a.info.optString("node"));
            TextView w = a.text(a.page, "This board already has a setup" + (now != null && !now.optString("name").isEmpty() ? " (" + now.optString("name") + ")" : "")
                    + ". Loading replaces it" + (g != null ? " and takes it out of " + g.optString("name") : "") + ".", 14, true);
            w.setTextColor(0xFFF0C48A);
        }
        a.text(a.page, "It gets a new name and its own " + (side.equals("TX") ? "new group and key" : "TX's group and key")
                + ". Nothing secret came with the setup: set the pairing lock, Ghost Start and switch sequences again on the Security tab.", 13, false).setTextColor(Cine.DIM);

        a.sub("New name");
        LinearLayout k = a.card();
        String stem = old.replaceAll("\\s*(TX|RX)$", "");
        final EditText name = a.edit(k, "", stem.isEmpty() ? "e.g. Ute" : stem + " 2");
        a.text(k, side.equals("TX") ? "The job's name. The board is called this plus TX." : "Where it is, e.g. Rear. The board is called this plus RX.", 13, false).setTextColor(Cine.DIM);

        if (side.equals("TX")) {
            a.mainButton(a.page, "Load it", v -> {
                String n = name(name, stem);
                if (n != null) loadTx(n);
            });
        } else {
            a.sub("Which TX does it listen to?");
            List<JSONObject[]> txs = txs();
            if (txs.isEmpty()) a.text(a.page, "There's no TX on this phone yet. Set up or load the TX first, then load this RX.", 14, false);
            LinearLayout tl = txs.isEmpty() ? null : a.list();
            for (JSONObject[] t : txs) {
                List<Integer> miss = SetupCopy.missing(cfg, t[1]);
                String sub = t[0].optString("name") + (miss.isEmpty() ? "" : ". It has no input " + join(miss) + ", so those rules won't do anything");
                a.row(tl, t[1].optString("name"), sub, v -> {
                    String n = name(name, stem);
                    if (n != null) loadRx(n, t[0], t[1]);
                });
            }
        }
        a.back(() -> a.boardPage());
    }

    /** The typed name, or null after saying what's wrong with it. A copy never keeps the old name. */
    private String name(EditText e, String stem) {
        String n = e.getText().toString().trim().replaceAll("\\s*(TX|RX)$", "");
        if (n.isEmpty()) { a.toastPage("Give it a name."); return null; }
        if (n.equalsIgnoreCase(stem)) { a.toastPage("That's the old board's name. A copy gets a new one."); return null; }
        if (n.length() > 24) { a.toastPage("Keep the name under 25 letters."); return null; }
        return n;
    }

    private static String join(List<Integer> l) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < l.size(); i++) s.append(i == 0 ? "" : i == l.size() - 1 ? " or " : ", ").append(l.get(i));
        return s.toString();
    }

    /** {group, TX record} for every TX on this phone. */
    private List<JSONObject[]> txs() {
        List<JSONObject[]> r = new ArrayList<>();
        JSONArray gs = a.store.groups();
        String me = a.info.optString("node");
        for (int i = 0; i < gs.length(); i++) {
            JSONObject g = gs.optJSONObject(i);
            JSONArray b = g.optJSONArray("boards");
            for (int k = 0; b != null && k < b.length(); k++) {
                JSONObject x = b.optJSONObject(k), st = x.optJSONObject("setup");
                if (me.equals(x.optString("node"))) continue;
                boolean tx = st != null ? "tx".equals(st.optString("side")) : "Sender".equals(x.optString("role"));
                if (tx) r.add(new JSONObject[]{g, x});
            }
        }
        return r;
    }

    // ================= loading =================

    /** The parts every board gets from its group and its own hardware. */
    private JSONObject fill(JSONObject g, String boardName) throws Exception {
        JSONObject c = new JSONObject(cfg.toString());
        c.put("name", boardName).put("role", side);
        c.put("group", g.getString("id")).put("key", a.store.key(g));
        c.put("channel", g.optInt("channel", 1)).put("encrypt", g.optBoolean("encrypt", true));
        c.put("led", new JSONObject().put("pin", to.ledPin).put("type", to.ledType).put("active_low", to.ledLow));
        return c;
    }

    private JSONObject record(String boardName, JSONObject appSetup) throws Exception {
        JSONArray si = new JSONArray(), so = new JSONArray();
        JSONArray ins = cfg.optJSONArray("inputs"), outs = cfg.optJSONArray("outputs");
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.getJSONObject(i);
            si.put(new JSONObject().put("ch", x.optInt("ch")).put("name", x.optString("name")).put("pin", x.optInt("pin")).put("kind", "switch to gnd"));
        }
        for (int i = 0; outs != null && i < outs.length(); i++) {
            JSONObject x = outs.getJSONObject(i);
            so.put(new JSONObject().put("ch", x.optInt("ch")).put("name", x.optString("name")).put("pin", x.optInt("pin")).put("driven", ""));
        }
        JSONObject r = new JSONObject().put("node", a.info.optString("node")).put("name", boardName).put("role", side.equals("TX") ? "Sender" : "Receiver")
                .put("board", to.id).put("inputs", si).put("outputs", so).put("updated", System.currentTimeMillis());
        if (appSetup != null) r.put("setup", appSetup);
        return r;
    }

    private void loadTx(String jobName) {
        a.busy = true;
        a.progressPage("Load a setup", "Making a new key…");
        a.bg.execute(() -> {
            String err = null;
            try {
                String ck = KeySync.check(a, null, cfg.optBoolean("encrypt", true));
                if (ck != null) throw new Exception(ck);
                JSONObject g = a.store.newGroup(jobName, cfg.optBoolean("encrypt", true));
                String link = cfg.optString("link", "espnow");
                g.put("link", link);
                if (cfg.optJSONObject("lora") != null) g.put("lora", cfg.getJSONObject("lora"));
                a.store.putGroup(g);
                JSONObject c = fill(g, jobName + " TX");
                JSONObject st = app != null && "tx".equals(app.optString("side")) ? app : null;
                if (st != null) st.put("old_ch", new JSONArray());   // a new group: no RX has the old channels
                send(c);
                JSONObject rec = record(jobName + " TX", st);
                KeySync.give(a, g.getString("id"), rec.getString("node"), c, rec, "");
                a.store.putBoard(g.getString("id"), rec);
                a.backupSoon();
            } catch (Exception e) { err = e.getMessage(); }
            done(err, jobName + " TX", false);
        });
    }

    private void loadRx(String place, JSONObject g, JSONObject tx) {
        final String txNode = tx.optString("node");
        a.busy = true;
        a.progressPage("Load a setup", "Sending it with nothing linked…");
        a.bg.execute(() -> {
            String err = null;
            try {
                String ck = KeySync.check(a, g, true);
                if (ck != null) throw new Exception(ck);
                leftBehind = SetupCopy.firstTxOnly(cfg, app);
                SetupCopy.retarget(cfg, txNode);
                String link = cfg.optString("link", "espnow");
                if (link.equals("lora") || link.equals("both")) {
                    if (g.optJSONObject("lora") == null) throw new Exception(tx.optString("name") + " doesn't use LoRa, and this RX setup does.");
                    cfg.put("lora", g.getJSONObject("lora"));
                }
                JSONObject full = fill(g, place + " RX");
                // First with nothing linked: the outputs exist but nothing from the TX can switch them yet.
                JSONObject safe = new JSONObject(full.toString()).put("map", new JSONArray());
                safe.remove("arm");
                send(safe);
                JSONObject st = app != null && "rx".equals(app.optString("side")) ? app : null;
                if (st != null) st.put("tx", txNode).put("place", place).put("sig", Setup.signature(tx.optJSONObject("setup")));
                JSONObject rec = record(place + " RX", st);
                KeySync.give(a, g.getString("id"), rec.getString("node"), full, rec, txNode);
                a.store.putBoard(g.getString("id"), rec);
                KeySync.finishMove(a.store, g.getString("id"));
                a.backupSoon();
                pendingLive = full;
            } catch (Exception e) { err = e.getMessage(); }
            done(err, place + " RX", true);
        });
    }

    private JSONObject pendingLive;
    private int leftBehind;   // links to other TX boards that a copy can't bring along

    private void send(JSONObject c) throws Exception {
        JSONObject r = a.node.send(new JSONObject().put("cmd", "config").put("config", c), 5000);
        if (r == null) throw new Exception("The board didn't answer.");
        if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The board refused the settings."));
        JSONObject inf = a.node.info(3);
        if (inf != null) a.info = inf;
    }

    private void done(String err, String name, boolean test) {
        a.runOnUiThread(() -> {
            a.busy = false;
            if (err != null) { a.boardPage(); a.failed("Didn't load: " + err); return; }
            if (test) {
                a.goLive = this::goLive;
                a.testPage();
                if (leftBehind > 0) a.toastPage("The copy listened to more than one TX. Only its first TX's links came across: tick the others in this RX's setup.");
                return;
            }
            a.boardPage();
            a.moment("LOADED", name);
        });
    }

    /** After the outputs were tested: the full setup, with the rules that link it to the TX. */
    private void goLive() {
        final JSONObject full = pendingLive;
        a.goLive = null;
        if (full == null) { a.boardPage(); return; }
        a.busy = true;
        a.progressPage("Go live", "Linking it to the TX…");
        a.bg.execute(() -> {
            String err = null;
            try { send(full); } catch (Exception e) { err = e.getMessage(); }
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                a.boardPage();
                if (fe != null) a.failed("Didn't go live: " + fe);
                else { pendingLive = null; a.moment("LIVE", full.optString("name")); }
            });
        });
    }
}
