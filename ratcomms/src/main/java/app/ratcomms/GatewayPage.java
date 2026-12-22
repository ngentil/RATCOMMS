package app.ratcomms;

import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** The gateway's own page (item 53): is the cable in, its status page, and its log. Built, not tested on the real board yet (Dec 2026). */
final class GatewayPage extends LivePage {
    private JSONObject s;      // the board's last answer to "gw"
    private String note;

    GatewayPage(MainActivity a) { super(a); }

    /** The connected board is a gateway: by its own settings, or the phone's record. */
    static boolean here(MainActivity a) {
        JSONObject c = a.info == null ? null : a.info.optJSONObject("config");
        return c != null && "GW".equals(c.optString("role"));
    }

    /** Sends the site's names if they changed. Off the UI thread. Null, or what went wrong. */
    static String sendNames(MainActivity a, String gid, String node) {
        try {
            JSONObject g = a.store.group(gid), gw = g == null ? null : Store.boardIn(g, node);
            if (gw == null) return null;
            JSONObject n = GwNames.names(g, gw, GwNames.tz(java.time.ZoneId.systemDefault(), java.time.Instant.now()));
            String sig = GwNames.sig(n);
            JSONObject r = a.node.send(n.put("cmd", "gw_names"), 5000);
            if (r == null) return "The gateway didn't answer when told the names.";
            if (!r.optBoolean("ok")) return r.optString("error", "It couldn't take the names.");
            gw.put("gw_sig", sig);
            a.store.putBoard(gid, gw);
            return null;
        } catch (Exception e) { return "Couldn't send the names: " + e.getMessage(); }
    }

    private void refresh() {
        final String node = a.info.optString("node");
        a.bg.execute(() -> {
            String w = null;
            JSONObject r = null;
            try {
                JSONObject g = a.store.groupOf(node), gw = g == null ? null : Store.boardIn(g, node);
                if (GwNames.is(gw) && !GwNames.sig(GwNames.names(g, gw, GwNames.tz(java.time.ZoneId.systemDefault(), java.time.Instant.now()))).equals(gw.optString("gw_sig")))
                    w = sendNames(a, g.optString("id"), node);
                r = a.node.cmd("gw", 3000);
            } catch (Exception e) { w = e.getMessage(); }
            final JSONObject fr = r;
            final String fw = w;
            a.runOnUiThread(() -> {
                if (a.live != this) return;
                s = fr != null && fr.optBoolean("ok") ? fr : null;
                note = fw != null ? fw : s == null ? fr == null ? "The gateway didn't answer." : fr.optString("error") : null;
                draw();
            });
        });
    }

    @Override void build() { draw(); refresh(); }

    private void send(JSONObject q) {
        a.bg.execute(() -> {
            JSONObject r = null;
            try { r = a.node.send(q, 5000); } catch (Exception ignored) {}
            final JSONObject fr = r;
            a.runOnUiThread(() -> {
                if (a.live != this) return;
                if (fr == null) note = "The gateway didn't answer.";
                else if (!fr.optBoolean("ok")) note = fr.optString("error");
                else { s = fr; note = null; }
                draw();
            });
        });
    }

    private void draw() {
        a.page.removeAllViews();
        a.title("Gateway");
        a.back(a::boardPage);
        if (note != null) a.text(a.page, note, 15, true).setTextColor(MainActivity.AMBER_TEXT);
        if (s == null) { a.text(a.page, note == null ? "Asking the gateway…" : "", 15, false); if (note != null) a.button(a.page, "Try again", v -> { note = null; draw(); refresh(); }); return; }
        final JSONObject pg = s.optJSONObject("page"), lg = s.optJSONObject("log");
        String ip = s.optString("ip");
        LinearLayout c = a.card();
        a.text(c, s.has("fault") ? "Network port fault" : !s.optBoolean("cable") ? "Network cable not connected" : ip.isEmpty() ? "Cable in, waiting for the network" : "Connected to the network", 17, true)
                .setTextColor(s.optBoolean("cable") && !s.has("fault") ? 0xFF7FD08A : MainActivity.AMBER_TEXT);
        if (s.has("fault")) a.text(c, s.optString("fault"), 14, false);
        else if (!s.optBoolean("cable")) a.text(c, "Plug its network cable into the router or switch.", 14, false);
        a.text(c, s.optString("headline"), 14, false);

        LinearLayout p = a.card();
        a.text(p, "Status page", 17, true);
        final boolean on = pg.optBoolean("on");
        final String host = pg.optString("host", "ratgw");
        a.text(p, on ? "On. Anyone in the building with the password can read it. Nothing can be switched or changed from it." : "Off. Turn it on so anyone in the building with the password can see what's happening.", 14, false);
        if (on) {
            a.pair(p, "Address", "http://" + host + ".local");
            if (!ip.isEmpty()) a.pair(p, "Or", "http://" + ip);
            a.text(p, "The browser may say \"Not secure\". That's normal for a page inside a building. The password is never sent.", 13, false).setTextColor(Cine.DIM);
            a.button(p, "Change the password", v -> password(host));
            a.button(p, "Change the address", v -> address(host));
            a.button(p, "Turn it off", v -> send(cmd("gw_page", "on", false)));
        } else if (pg.optBoolean("password")) {
            a.mainButton(p, "Turn it on", v -> send(cmd("gw_page", "on", true)));
            a.button(p, "Change the password", v -> password(host));
        } else a.mainButton(p, "Choose a password and turn it on", v -> password(host));

        LinearLayout l = a.card();
        a.text(l, "Log", 17, true);
        long n = lg.optLong("records");
        a.text(l, (n == 0 ? "Nothing yet." : n + " things written down" + (lg.optInt("days") > 0 ? ", over " + lg.optInt("days") + " days." : "."))
                + " Kept for 90 days, oldest dropped first. Download it from the status page.", 14, false);
        if (!lg.optBoolean("ok")) a.text(l, "Its storage is having trouble, so some of the log is being lost.", 14, true).setTextColor(MainActivity.AMBER_TEXT);
        String ck = s.optString("clock");
        if (!ck.equals("internet")) a.text(l, ck.equals("group") ? "Using this phone's time. It gets the exact time once it reaches the internet." : "It doesn't know the time yet.", 13, false).setTextColor(Cine.DIM);
        a.button(l, "Choose which ones are alarms", v -> alarms());

        LinearLayout w = a.list();
        JSONArray ds = s.optJSONArray("dests");
        int bad = 0;
        for (int i = 0; ds != null && i < ds.length(); i++) if (!GwDest.good(ds.optJSONObject(i))) bad++;
        a.row(w, "Where the log goes", ds == null ? "Needs firmware " + GwDest.FW + " or newer" : ds.length() == 0 ? "Only here. Add GitHub or your own server"
                : bad > 0 ? bad + (bad == 1 ? " needs a look" : " need a look") : ds.length() == 1 ? GwDest.title(ds.optJSONObject(0)) + ", connected" : ds.length() + " places, all connected",
                v -> new DestPage(a).show());

        a.row(w, ControlPage.ROW, "Off unless you turn it on here, at the site", v -> new ControlPage(a).show());

        JSONArray b = s.optJSONArray("boards");
        LinearLayout h = a.card();
        a.text(h, "Boards it hears", 17, true);
        for (int i = 0; b != null && i < b.length(); i++) {
            JSONObject x = b.optJSONObject(i);
            a.pair(h, x.optString("name"), (x.optBoolean("up") ? "heard " : "not answering, last heard ") + x.optInt("heard_s") + " s ago");
        }
        if (b == null || b.length() == 0) a.text(h, "None yet. Is the TX on?", 14, false);
        a.button(a.page, "Refresh", v -> refresh());
    }

    static JSONObject cmd(String c, String k, Object v) {
        try { return new JSONObject().put("cmd", c).put(k, v); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private void password(String host) {
        a.page.removeAllViews();
        a.title("Status page password");
        a.text(a.page, "People type this to open the page. Don't use one you use anywhere else.", 15, false);
        final EditText e = a.edit(a.page, "", "At least " + GwNames.MIN_PASSWORD + " characters");
        final TextView w = a.text(a.page, "", 14, true);
        w.setTextColor(MainActivity.AMBER_TEXT);
        a.mainButton(a.page, "Save and turn the page on", v -> {
            final String p = e.getText().toString();
            String no = GwNames.passwordProblem(p);
            if (no != null) { w.setText(no); return; }
            try {
                String salt = Keys.random32().substring(0, 32);
                send(cmd("gw_page", "on", true).put("salt", salt).put("k", GwNames.pageKey(p, salt)));
                a.text(a.page, "Saving…", 14, false);
            } catch (Exception x) { w.setText("Couldn't save: " + x.getMessage()); }
        });
        a.back(this::draw);
    }

    private void address(String host) {
        a.page.removeAllViews();
        a.title("Status page address");
        a.text(a.page, "Change this if the building has more than one gateway.", 15, false);
        final EditText e = a.edit(a.page, host, "ratgw");
        final TextView w = a.text(a.page, "It opens at http://name.local", 14, false);
        a.mainButton(a.page, "Save", v -> {
            String h = e.getText().toString().trim().toLowerCase(java.util.Locale.ROOT), no = GwNames.hostProblem(h);
            if (no != null) { w.setText(no); return; }
            send(cmd("gw_page", "host", h));
        });
        a.back(this::draw);
    }

    private void alarms() {
        final String node = a.info.optString("node");
        final JSONObject g = a.store.groupOf(node), gw = g == null ? null : Store.boardIn(g, node);
        if (gw == null) { a.toastPage("This phone doesn't have this gateway in a group."); return; }
        a.page.removeAllViews();
        a.title("Which ones are alarms?");
        a.text(a.page, "Tick the ones someone should act on. They go to the top of the page.", 15, false);
        final Map<String, CheckBox> t = new LinkedHashMap<>();
        try {
            java.util.Set<String> on = GwNames.alarms(g, gw);
            String last = "";
            for (JSONObject p : GwNames.points(g, gw)) {
                if (!p.optString("board").equals(last)) a.text(a.page, last = p.optString("board"), 15, true);
                t.put(GwNames.id(p), a.check(a.page, p.optString("name"), on.contains(GwNames.id(p))));
            }
        } catch (Exception e) { a.text(a.page, "Couldn't read the job: " + e.getMessage(), 14, false); }
        a.mainButton(a.page, "Save", v -> {
            JSONArray al = new JSONArray();
            for (Map.Entry<String, CheckBox> e : t.entrySet()) if (e.getValue().isChecked()) al.put(e.getKey());
            try {
                gw.put("alarms", al);
                a.store.putBoard(g.optString("id"), gw);
                a.backupSoon();
            } catch (Exception e) { a.toastPage("Couldn't save that."); return; }
            draw();
            refresh();
        });
        a.back(this::draw);
    }
}
