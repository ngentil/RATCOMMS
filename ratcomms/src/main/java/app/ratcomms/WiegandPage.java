package app.ratcomms;

import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Card reader tester: wire a keypad or card reader's D0/D1 to two pins, and watch every key and
 * card arrive. Unknown cards can be added to the group straight from here (this also covers old
 * 125 kHz prox fobs, which a phone can't read itself).
 */
class WiegandPage extends LivePage {
    private final List<String> lines = new ArrayList<>();
    private volatile String lastCard;   // hex of the last card's number, for "Add this card"
    private volatile int lastBits;

    WiegandPage(MainActivity a) { super(a); }

    @Override void build() {
        Boards.Board bd = Boards.byId(a.info.optString("board"));
        if (bd == null) bd = Boards.ALL[0];
        final Boards.Board b = bd;
        a.title("Card reader tester");
        a.text(a.page, "Wire the reader's D0 and D1 to two free pins, and its GND to the board's GND. "
                + "Most readers run on 12 V and send 5 V signals: put a level shifter (or 2 resistors as a divider) "
                + "on D0/D1, because the board's pins take 3.3 V max.", 14, false);
        JSONObject cfg = a.info.optJSONObject("config");
        JSONObject w = cfg == null ? null : cfg.optJSONObject("wiegand");
        final List<Integer> pins = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int p : b.pins) if (p < 100) { pins.add(p); names.add(b.label(p)); }
        if (pins.size() < 2) { a.text(a.page, "This board has no free direct pins for a reader.", 15, true); a.button(a.page, "Back", v -> a.boardPage()); return; }
        LinearLayout c = a.card();
        a.text(c, "D0 (green wire)", 13, true);
        final Spinner d0 = a.spinner(c, names, w != null ? Math.max(0, pins.indexOf(w.optInt("d0"))) : 0);
        a.text(c, "D1 (white wire)", 13, true);
        final Spinner d1 = a.spinner(c, names, w != null ? Math.max(0, pins.indexOf(w.optInt("d1"))) : 1);
        final TextView st = a.text(a.page, "", 14, true);
        final Button add = a.button(a.page, "Add the last card to this group", v -> {
            String uid = lastCard;
            JSONObject g = a.store.groupOf(a.info.optString("node"));
            if (uid == null) { a.toastPage("Show the reader a card first."); return; }
            if (g == null) { a.toastPage("Set this board up in a group first."); return; }
            a.nfc.askName(g.optString("id"), uid, null);
        });
        add.setAlpha(0.85f);
        LinearLayout out = a.card();
        final TextView view = mono(out);
        a.button(a.page, "Start listening", v -> {
            int p0 = pins.get(d0.getSelectedItemPosition()), p1 = pins.get(d1.getSelectedItemPosition());
            if (p0 == p1) { a.toastPage("D0 and D1 need different pins."); return; }
            start(p0, p1);
        });
        a.button(a.page, "Back", v -> a.boardPage()).setAlpha(0.7f);
        every(300, () -> {
            st.setText(status);
            synchronized (lock) { view.setText(lines.isEmpty() ? "Nothing yet. Swipe a card or press keys." : String.join("\n", lines)); }
        });
        if (w != null) start(w.optInt("d0"), w.optInt("d1"));
    }

    private void start(int p0, int p1) {
        work(() -> {
            try {
                JSONObject r = a.node.send(new JSONObject().put("cmd", "wgtest").put("d0", p0).put("d1", p1), 2000);
                if (r == null || !r.optBoolean("ok")) { status = r == null ? "No answer." : r.optString("error"); return; }
                long seq = r.optLong("seq");
                status = "Listening on " + p0 + " / " + p1 + ". Swipe a card or press keys.";
                String gid = groupId();
                StringBuilder keys = new StringBuilder();
                while (running) {
                    JSONObject q = a.node.send(new JSONObject().put("cmd", "wiegand").put("since", seq), a.viaBle() ? 4000 : 1500);
                    if (q != null) {
                        seq = q.optLong("seq", seq);
                        JSONArray reads = q.optJSONArray("reads");
                        for (int i = 0; reads != null && i < reads.length(); i++) {
                            JSONObject x = reads.getJSONObject(i);
                            String line;
                            if (x.has("key")) {
                                String k = x.optString("key");
                                keys.append(k);
                                line = "Key " + k + (x.has("code_ok") ? (x.optBoolean("code_ok") ? "  → code accepted ✓" : "  → code not on the list") : "")
                                        + "   (typed: " + keys + ")";
                                if (k.equals("#") || k.equals("*")) keys.setLength(0);
                            } else {
                                int bits = x.optInt("bits");
                                String data = x.optString("data");
                                int bytes = (bits == 26 ? 24 : bits == 34 ? 32 : bits) / 8;
                                String uid = pad(data, bytes * 2);
                                lastCard = bytes >= 3 ? uid : null;
                                lastBits = bits;
                                String who = x.optInt("match", -1) >= 0 && gid != null ? a.store.cardName(gid, x.optString("uid")) : null;
                                line = "Card · " + bits + "-bit"
                                        + (x.has("facility") ? " · facility " + x.optInt("facility") + " · number " + x.optInt("card") : "")
                                        + " · " + (x.optBoolean("parity_ok") ? "parity OK" : "PARITY BAD (check wiring / noise)")
                                        + "\n   data " + uid + " · "
                                        + (x.optInt("match", -1) >= 0 ? "allowed: " + (who != null ? who : x.optString("uid")) : "not on the board's list");
                            }
                            synchronized (lock) {
                                lines.add(0, line);
                                while (lines.size() > 40) lines.remove(lines.size() - 1);
                            }
                        }
                    }
                    sleep(300);
                }
            } catch (Exception e) {
                status = "Stopped: " + e.getMessage();
            }
        });
    }

    private String groupId() {
        JSONObject g = a.store.groupOf(a.info.optString("node"));
        return g == null ? null : g.optString("id");
    }

    private static String pad(String hex, int len) {
        StringBuilder s = new StringBuilder(hex.toUpperCase());
        while (s.length() < len) s.insert(0, '0');
        return s.toString();
    }

    @Override void onStop() {
        final Node n = a.node;
        if (n != null) a.bg.execute(() -> {
            try { n.send(new JSONObject().put("cmd", "wgtest").put("off", true), 1500); } catch (Exception ignored) {}
        });
    }
}
