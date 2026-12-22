package app.ratcomms;

import org.json.JSONObject;

/** "Add another TX" to a job (item 56): wait for the new board to be plugged in, then straight into its inputs. */
final class AddTx extends LivePage implements MainActivity.Guide {
    private final String gid, from;   // from = the board plugged in when this was opened
    private String wrong;

    AddTx(MainActivity a, String gid) {
        super(a);
        this.gid = gid;
        from = a.info == null ? "" : a.info.optString("node");
    }

    /** Null, or why this job can't take another TX. */
    static String cant(JSONObject g) {
        JSONObject tx = Groups.tx(g);
        JSONObject st = tx == null ? null : tx.optJSONObject("setup");
        if (st == null) return "Set up its first TX with the new setup, then add more.";
        if (Job.vehicle(st.optString("type"))) return "A vehicle has one TX.";
        return TxSet.full(g);
    }

    void open() {
        JSONObject g = a.store.group(gid);
        String no = g == null ? "That job isn't on this phone any more." : cant(g);
        if (no != null) { a.toastPage(no); return; }
        a.guide = this;
        show();
    }

    @Override public void unplugged() { wrong = null; show(); }

    @Override public void arrived() {
        JSONObject g = a.store.group(gid);
        if (g == null) { a.guide = null; a.boardPage(); return; }
        String node = a.info.optString("node");
        JSONObject b = Store.boardIn(g, node);
        if (b != null) {
            wrong = node.equals(from) ? null : "That's the " + b.optString("name") + ", already in this job. Plug in the new TX.";
            show();
            return;
        }
        new Setup(a).startTxFor(g);
    }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        JSONObject g = a.store.group(gid);
        a.title("Add another TX");
        a.text(a.page, "To " + (g == null ? "this job" : g.optString("name")) + ". Its inputs can set off the same outputs as the TX you've got.", 15, false);
        if (wrong != null) a.text(a.page, wrong, 16, true).setTextColor(MainActivity.AMBER_TEXT);
        boolean in = a.port != null && a.info != null;
        a.text(a.page, in ? "Unplug this board, then plug in the new TX." : "Plug in the new TX.", 24, true);
        a.text(a.page, "If it's new, " + Product.NAME + " gets installed on it first. This moves on by itself.", 14, false).setTextColor(Cine.DIM);
        a.back("Cancel", () -> {
            a.guide = null;
            stop();
            if (a.port != null && a.info != null) a.boardPage(); else a.home();
        });
    }
}
