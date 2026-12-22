package app.ratcomms;

import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * An RX's outputs: each one lights up when it switches, whoever switched it, and says which button did it. A tap switches it on for a
 * second. It was "Test outputs", which only did the tapping (asked for on 22 Dec 2026, with nothing wired to the boards yet).
 */
final class OutputsPage extends LivePage {
    private static final int GREEN = 0xFF22C55E, ON_CARD = 0xFF12301D;

    private final class Tile {
        JSONObject cfg;
        int ch;
        LinearLayout card;
        TextView state, line;
        int n = -1;          // times switched on, as last told
        String when = "";
        long flashUntil;     // came on and went off again between two looks: still shown for a moment
        Boolean lit;
    }

    private final List<Tile> tiles = new ArrayList<>();
    private volatile JSONObject stat;
    private volatile long statAt;
    private volatile String err;
    private TextView said;
    private boolean old;

    OutputsPage(MainActivity a) { super(a); }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        tiles.clear();
        stat = null;
        err = null;
        old = Fw.older(a.info.optString("fw").replaceAll("[^0-9.]", ""), OutWords.FW);
        a.title(Screens.OUTPUTS);
        final View here = a.page.getChildAt(0);
        a.quietLight(here::isAttachedToWindow);   // status light off while this page is up
        a.text(a.page, "They light up here when a TX switches them. Tap one to switch it on for a second: whatever's wired to it will move.", 14, false)
                .setTextColor(Cine.DIM);
        said = a.text(a.page, "", 14, true);
        said.setTextColor(MainActivity.AMBER_TEXT);
        said.setVisibility(View.GONE);
        if (a.goLive != null) {
            a.text(a.page, "Nothing on the TX can switch these yet. Check each one, then link it to the TX.", 14, true).setTextColor(MainActivity.AMBER_TEXT);
            final Runnable go = a.goLive;
            a.mainButton(a.page, "Go live", v -> go.run());
        }
        JSONObject cfg = a.info.optJSONObject("config");
        JSONArray outs = cfg == null ? null : cfg.optJSONArray("outputs");
        Boards.Board bd = Boards.byId(a.info.optString("board"));
        if (bd == null) bd = Boards.ALL[0];
        for (int i = 0; outs != null && i < outs.length(); i++) tile(outs.optJSONObject(i), bd);
        if (old) a.text(a.page, "Update this board's firmware to " + OutWords.FW + " to see which button switched each one, when, and how many times.", 13, false)
                .setTextColor(Cine.DIM);
        a.back(() -> {
            if (a.goLive == null) { a.boardPage(); return; }
            a.confirm("Leave without going live?", "It stays on the board with nothing linked to the TX. Load the setup again to finish.",
                    () -> { a.goLive = null; a.boardPage(); });
        });
        work(this::watch);
        every(100, this::draw);
    }

    private void tile(JSONObject o, Boards.Board bd) {
        final Tile t = new Tile();
        t.cfg = o;
        t.ch = o.optInt("ch");
        t.card = a.card();
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        a.text(l, name(t), 18, true);
        a.text(l, bd.label(o.optInt("pin")) + (o.optBoolean("fresh") ? "  ·  Hold to test" : ""), 13, false).setTextColor(Cine.DIM);
        r.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
        t.state = a.text(r, "…", 24, true);
        t.card.addView(r);
        t.line = a.text(t.card, "", 14, false);
        t.line.setVisibility(View.GONE);
        t.card.setClickable(true);
        t.card.setFocusable(true);
        if (o.optBoolean("fresh")) {
            // A starter: runs only while held, so a mis-tap can't crank the engine (1 second at most).
            t.card.setOnTouchListener((v, e) -> {
                int act = e.getActionMasked();
                boolean down = act == MotionEvent.ACTION_DOWN;
                if (down || act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) switchIt(t, down, down ? 1000 : 0);
                return true;
            });
        } else t.card.setOnClickListener(v -> switchIt(t, true, 1000));
        tiles.add(t);
    }

    private static String name(Tile t) { return t.cfg.optString("name", "Output " + t.ch); }

    private void switchIt(Tile t, boolean on, int ms) {
        final Node nd = a.node;
        if (nd == null) { a.home(); return; }
        a.bg.execute(() -> {
            String e;
            try {
                JSONObject r = nd.send(new JSONObject().put("cmd", "out").put("ch", t.ch).put("on", on).put("ms", ms), 3000);
                e = r == null ? "No answer from the board." : !r.optBoolean("ok") ? r.optString("error", "The board said no.") : null;
            } catch (Exception x) { e = "Couldn't reach the board: " + x.getMessage(); }
            final String fe = e;
            ui.post(() -> say(fe == null ? "" : name(t) + ": " + fe));
        });
    }

    private void say(String s) {
        said.setText(s);
        said.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void watch() {
        int missed = 0;
        while (running) {
            try {
                JSONObject r = a.node.poll(new JSONObject().put("cmd", "status"), a.viaBle() ? 3000 : 1500);
                if (r != null && r.optBoolean("ok")) {
                    missed = 0;
                    err = null;
                    statAt = System.currentTimeMillis();
                    stat = r;
                } else if (++missed > 2) err = "No answer from the board. What's shown may be out of date.";
            } catch (Exception e) { if (++missed > 2) err = "Lost touch with the board. What's shown may be out of date."; }
            sleep(a.viaBle() ? 250 : 120);
        }
    }

    private void draw() {
        if (err != null) say(err);
        else if (said.getText().toString().endsWith("out of date.")) say("");
        JSONObject s = stat;
        if (s == null) return;
        long now = System.currentTimeMillis();
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        for (Tile t : tiles) {
            JSONObject o = OutWords.find(s, t.ch);
            if (o == null) continue;
            boolean on = o.optBoolean("on");
            int n = o.optInt("n");
            if (n != t.n) {
                if (t.n >= 0 && n > t.n) t.flashUntil = now + 700;
                t.n = n;
                t.when = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date(statAt - o.optLong("ago")));
                if (!old) {
                    t.line.setText(OutWords.line(o, g, t.when));
                    t.line.setVisibility(View.VISIBLE);
                }
            }
            boolean lit = on || now < t.flashUntil;
            if (t.lit != null && t.lit == lit) continue;
            t.lit = lit;
            t.state.setText(lit ? "ON" : "off");
            t.state.setTextColor(lit ? GREEN : Cine.DIM);
            t.card.setBackground(Cine.box(lit ? ON_CARD : Cine.CARD, lit ? GREEN : Cine.LINE, 6 * a.dp, Math.max(1, lit ? 2 * a.dp : a.dp / 2 + 1)));
            t.card.setPadding(18 * a.dp, 16 * a.dp, 18 * a.dp, 16 * a.dp);
        }
    }
}
