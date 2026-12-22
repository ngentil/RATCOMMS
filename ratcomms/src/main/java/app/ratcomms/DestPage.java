package app.ratcomms;

import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** "Where the log goes" on a gateway's page (item 53 round B): GitHub or your own server, two boxes each. The rest is under Advanced. */
final class DestPage extends LivePage {
    private JSONObject s;
    private String note;
    private int sent = -1;       // the one being checked after Save
    private boolean advanced, form;

    DestPage(MainActivity a) { super(a); }

    @Override void build() {
        list();
        work(() -> {
            while (running) {
                if (!form) ask(new JSONObject());
                for (int i = 0; i < 30 && running; i++) try { Thread.sleep(50); } catch (InterruptedException e) { return; }
            }
        });
    }

    /** Sends a command (or just asks how it's going) and shows the answer. Off the UI thread. */
    private void ask(JSONObject q) {
        JSONObject r = null;
        try { r = a.node.send(q.has("cmd") ? q : q.put("cmd", "gw"), 5000); } catch (Exception ignored) {}
        final JSONObject fr = r;
        final boolean mine = q.has("do");
        a.runOnUiThread(() -> {
            if (a.live != this || form && !mine) return;
            if (fr == null) { if (mine || s == null) note = "The gateway didn't answer."; }
            else if (!fr.optBoolean("ok")) note = fr.optString("error");
            else { s = fr; if (mine) { note = null; if (fr.has("id")) sent = fr.optInt("id"); } }
            form = false;
            list();
        });
    }

    private void send(JSONObject q) { a.bg.execute(() -> ask(q)); }

    private JSONObject cmd(String what, JSONObject d) {
        try {
            JSONObject q = new JSONObject().put("cmd", "gw_dest").put("do", what);
            if (d != null) q.put("id", d.optInt("id"));
            return q;
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private void list() {
        a.page.removeAllViews();
        a.title("Where the log goes");
        a.back(() -> new GatewayPage(a).show());
        if (note != null) a.text(a.page, note, 15, true).setTextColor(MainActivity.AMBER_TEXT);
        if (s == null) { a.text(a.page, "Asking the gateway…", 15, false); return; }
        final long utc = s.optLong("utc");
        final ZoneId z = ZoneId.systemDefault();
        JSONArray l = s.optJSONArray("dests");
        if (l == null) { a.text(a.page, "Update the gateway's firmware to " + GwDest.FW + " or newer to send its log anywhere.", 15, false); return; }
        if (l.length() == 0) a.text(a.page, "Nowhere yet. The log stays on the gateway, for 90 days.", 15, false);
        for (int i = 0; i < l.length(); i++) {
            final JSONObject d = l.optJSONObject(i);
            LinearLayout c = a.card();
            a.text(c, GwDest.title(d), 17, true);
            a.text(c, d.optString("to"), 13, false).setTextColor(Cine.DIM);
            List<String> w = GwDest.lines(d, utc, z);
            a.text(c, w.get(0), 16, true).setTextColor(GwDest.good(d) ? 0xFF7FD08A : MainActivity.AMBER_TEXT);
            for (int k = 1; k < w.size(); k++) a.text(c, w.get(k), 14, false);
            if (d.has("fp")) {
                a.text(c, "This server made its own certificate. Check this is the fingerprint the server shows. You only do this once.", 15, false);
                a.text(c, GwDest.fingerprint(d.optString("fp")), 14, true).setTypeface(android.graphics.Typeface.MONOSPACE);
                a.mainButton(c, "They match", v -> { try { send(cmd("confirm", d).put("fp", d.optString("fp"))); } catch (Exception ignored) {} });
                a.button(c, "They don't", v -> send(cmd("remove", d)));
                continue;
            }
            if (d.optInt("id") == sent && !GwDest.good(d)) a.button(c, "Change it", v -> add(d.optString("kind"), d.optString("to")));
            if (d.optString("kind").equals("github")) a.text(c, "For records. Not for alarms someone must act on: it gets one send every 15 minutes at most.", 13, false).setTextColor(Cine.DIM);
            if (!d.optString("kind").equals("alarm") && d.optLong("waiting") > 0) a.button(c, "Send now", v -> { a.toastPage(GwDest.sendNow(d, utc, z)); send(cmd("send", d)); });
            if (advanced) {
                if (!d.optString("kind").equals("alarm")) {
                    final boolean daily = d.optBoolean("daily");
                    a.button(c, daily ? "Send once a day (3 am). Change to live" : "Live. Change to once a day (3 am)", v -> { try { send(cmd("set", d).put("daily", !daily)); } catch (Exception ignored) {} });
                }
                if (d.optString("kind").equals("server")) {
                    final boolean csv = d.optBoolean("csv");
                    a.button(c, "Format: " + (csv ? "CSV. Change to JSON" : "JSON. Change to CSV"), v -> { try { send(cmd("set", d).put("csv", !csv)); } catch (Exception ignored) {} });
                }
                if (d.optString("kind").equals("alarm")) a.text(c, "Account " + d.optString("acct") + ", " + d.optInt("codes") + " inputs or outputs report.", 14, false);
            }
            a.button(c, "Remove", v -> a.confirm("Stop sending to " + GwDest.title(d) + "?", "The gateway forgets its key. What was already sent stays there.", () -> send(cmd("remove", d))));
        }
        a.mainButton(a.page, "Add GitHub", v -> add("github", ""));
        a.button(a.page, "Add your server", v -> add("server", ""));
        a.flat(a.page, advanced ? "Hide advanced" : "Advanced", v -> { advanced = !advanced; list(); });
        if (advanced) a.button(a.page, "Add an alarm receiver (SIA DC-09)", v -> alarm());
    }

    private void add(String kind, String to) {
        final boolean gh = kind.equals("github");
        form = true;
        note = null;
        a.page.removeAllViews();
        a.title(gh ? "GitHub" : "Your server");
        if (gh) a.text(a.page, "A private repository. The gateway adds one readable file and one JSON file a day, at most every 15 minutes.", 15, false);
        final EditText e = a.edit(a.page, to, gh ? "Repo: name/repo, or paste its link" : "Address: https://192.168.1.20:8443"), k = a.edit(a.page, "", "Key");
        k.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final TextView w = a.text(a.page, "", 14, true);
        w.setTextColor(MainActivity.AMBER_TEXT);
        a.mainButton(a.page, "Save", v -> {
            String t = gh ? GwDest.repo(e.getText().toString()) : GwDest.server(e.getText().toString()), key = k.getText().toString().trim();
            if (t == null) { w.setText(gh ? "Repo should look like name/repo." : "The address should look like https://192.168.1.20:8443."); return; }
            if (key.length() < 10) { w.setText("Paste the key too."); return; }
            w.setText("Checking…");
            try { send(cmd("add", null).put("kind", kind).put("to", t).put("secret", key)); } catch (Exception x) { w.setText("Couldn't save that."); }
        });
        a.flat(a.page, "How do I get a key?", v -> {
            v.setVisibility(android.view.View.GONE);
            int n = 1;
            for (String x : gh ? GwDest.GITHUB_STEPS : GwDest.SERVER_STEPS) a.text(a.page, n++ + ". " + x, 15, false);
            if (gh) a.button(a.page, "Open GitHub", b -> {
                try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GwDest.GITHUB_URL))); } catch (Exception x) { a.toastPage("Open " + GwDest.GITHUB_URL + " in a browser."); }
            });
        });
        a.back(() -> { form = false; list(); });
    }

    /** SIA DC-09: an account, and a code and zone for each input or output that should report. */
    private void alarm() {
        final String node = a.info.optString("node");
        final JSONObject g = a.store.groupOf(node), gw = g == null ? null : Store.boardIn(g, node);
        if (gw == null) { a.toastPage("This phone doesn't have this gateway in a group."); return; }
        form = true;
        note = null;
        a.page.removeAllViews();
        a.title("Alarm receiver");
        a.text(a.page, "For a monitoring centre or your own receiver. Alarm events only, sent as they happen, always encrypted, with a test message once a day.", 15, false);
        final EditText to = a.edit(a.page, "", "Address: 192.168.1.20:8444"), acct = a.edit(a.page, "", "Account number"), key = a.edit(a.page, "", "Encryption key (AES, hex)");
        key.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        a.text(a.page, "Give a code and a zone to each one that should report. Leave the rest empty: they aren't sent this way.", 15, true);
        final List<JSONObject> pts = new ArrayList<>();
        final List<EditText> cs = new ArrayList<>(), zs = new ArrayList<>();
        try {
            for (JSONObject p : GwNames.points(g, gw)) {
                a.text(a.page, p.optString("name") + " (" + p.optString("board") + ")", 15, false);
                pts.add(p);
                cs.add(a.edit(a.page, "", "Code, like 130 for burglary"));
                zs.add(a.edit(a.page, "", "Zone, like " + pts.size()));
            }
        } catch (Exception ignored) {}
        final TextView w = a.text(a.page, "", 14, true);
        w.setTextColor(MainActivity.AMBER_TEXT);
        a.mainButton(a.page, "Save", v -> {
            try {
                JSONArray codes = new JSONArray();
                for (int i = 0; i < pts.size(); i++) {
                    String c = cs.get(i).getText().toString().trim(), z = zs.get(i).getText().toString().trim();
                    if (c.isEmpty() && z.isEmpty()) continue;
                    String no = GwDest.codeProblem(c, z);
                    if (no != null) { w.setText(pts.get(i).optString("name") + ": " + no); return; }
                    codes.put(new JSONObject().put("node", pts.get(i).optString("node")).put("dir", pts.get(i).optString("dir")).put("ch", pts.get(i).optInt("ch"))
                            .put("code", Integer.parseInt(c)).put("zone", Integer.parseInt(z)));
                }
                if (codes.length() == 0) { w.setText("Give at least one a code and a zone."); return; }
                w.setText("Checking…");
                send(cmd("add", null).put("kind", "alarm").put("to", to.getText().toString().trim()).put("acct", acct.getText().toString().trim())
                        .put("secret", key.getText().toString().trim()).put("codes", codes));
            } catch (Exception x) { w.setText("Couldn't save that."); }
        });
        a.back(() -> { form = false; list(); });
    }
}
