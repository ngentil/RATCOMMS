package app.ratcomms;

import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/** What the board's status light means. With a board connected, it says which one it's showing right now. */
class LightPage extends LivePage {
    private volatile JSONObject me;
    private volatile boolean asked;

    LightPage(MainActivity a) { super(a); }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        final boolean board = a.info != null && a.node != null;
        a.title("What the light means");
        a.back(() -> { if (a.info != null && a.node != null) a.boardPage(); else a.home(); });
        a.text(a.page, "Match the colour and the flash to the light on the board.", 14, false).setAlpha(0.75f);
        final LinearLayout top = board ? a.card() : null;
        final LinearLayout all = a.card();
        Lights.fill(all, Cine.TEXT, Cine.DIM);
        if (!board) return;
        final String[] shown = {"?"};
        every(200, () -> {
            JSONObject m = me;
            String now = m == null ? null : m.optString("light"), next = m == null ? "" : m.optString("light_next");
            String key = now + "|" + next + "|" + asked;
            if (key.equals(shown[0])) return;
            shown[0] = key;
            top.removeAllViews();
            a.text(top, name(), 15, true);
            Lights.Row r = now == null ? null : Lights.row(now);
            if (r == null) {
                a.text(top, !asked ? "Asking the board…" : "Update this board's firmware to see what its light is showing right now.", 14, false).setTextColor(Cine.DIM);
            } else if (m.optBoolean("no_light")) {
                a.text(top, "This board has no status light. If it had one: " + r.name.toLowerCase(java.util.Locale.ROOT) + ".", 14, false);
                a.text(top, r.means, 14, false).setTextColor(Cine.DIM);
            } else {
                top.addView(Lights.view(a, r, Cine.TEXT, Cine.DIM, true));
                Lights.Row n = Lights.row(next);
                if (n != null) {
                    TextView t = a.text(top, "When the phone's gone and Bluetooth has closed: " + n.name.toLowerCase(java.util.Locale.ROOT) + "."
                            + (next.equals("plain") ? " Encryption is off." : ""), 13, false);
                    t.setTextColor(next.equals("plain") ? 0xFFF0B35A : Cine.DIM);
                }
                if (m.optBoolean("one_colour")) a.text(top, "Its light only has one colour, so go by the flash.", 13, false).setTextColor(Cine.DIM);
            }
            all.removeAllViews();
            Lights.fill(all, Cine.TEXT, Cine.DIM, r == null ? null : now);
        });
        work(() -> {
            while (running) {
                try {
                    JSONObject r = a.node.poll(new JSONObject().put("cmd", "partners"), a.viaBle() ? 3000 : 1200), m = r == null ? null : r.optJSONObject("me");
                    if (r != null) { me = m != null && m.has("light") ? m : null; asked = true; }
                } catch (Exception ignored) {}
                for (int i = 0; i < 16 && running; i++) sleep(50);
            }
        });
    }

    private String name() {
        String node = a.info.optString("node");
        JSONObject g = a.store.groupOf(node), b = g == null ? null : Store.boardIn(g, node);
        return b == null || b.optString("name").isEmpty() ? "Board " + node : b.optString("name");
    }
}
