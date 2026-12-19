package app.ratcomms;

import android.view.View;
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
        a.back(() -> { if (a.info != null && a.node != null) new BoardHome(a, BoardHome.TROUBLE).show(); else a.home(); });
        a.text(a.page, "Match the colour and the flash to the light on the board.", 14, false).setAlpha(0.75f);
        final TextView say = board ? a.text(a.page, "Asking the board what it's showing…", 13, false) : null;
        if (say != null) say.setTextColor(Cine.DIM);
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
            Lights.Row r = now == null ? null : Lights.row(now);
            // No card at the top: the board's light is the one boxed in the list, with its name.
            say.setVisibility(r == null ? View.VISIBLE : View.GONE);
            if (r == null) say.setText(!asked ? "Asking the board what it's showing…" : "Update this board's firmware to see what its light is showing right now.");
            String label, extra = null;
            if (m != null && m.optBoolean("no_light")) label = name() + " has no light. This is what it would be showing";
            else label = name() + " is showing this now";
            Lights.Row n = Lights.row(next);
            if (r != null && n != null) extra = "When the phone's gone and Bluetooth is off: " + n.name.toLowerCase(java.util.Locale.ROOT) + "."
                    + (next.equals("plain") ? " Encryption is off." : next.equals("missing") ? " A partner board hasn't come back." : "");
            if (r != null && m.optBoolean("one_colour")) extra = (extra == null ? "" : extra + " ") + "Its light only has one colour, so go by the flash.";
            all.removeAllViews();
            Lights.fill(all, Cine.TEXT, Cine.DIM, r == null ? null : now, label, extra);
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
