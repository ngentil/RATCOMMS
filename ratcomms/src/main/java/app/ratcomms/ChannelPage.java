package app.ratcomms;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Map;

/**
 * "Find quietest channel" (Radio menu, firmware 0.41.0): every board listens on channels 1 to 13, one board at a time, and this
 * shows how busy each one is at its worst end. It never moves anything by itself: Move is the Radio menu's own whole-group change.
 */
final class ChannelPage extends LivePage {
    private final String from;   // the radio page to go back to (null = the menu)
    private volatile JSONObject stat;
    private volatile String err;
    private volatile boolean over;
    private boolean drawn;
    private TextView say;

    ChannelPage(MainActivity a, String from) { super(a); this.from = from; }

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title("Quietest channel");
        stat = null;
        err = null;
        over = drawn = false;
        a.text(a.page, "Each board listens on every channel for about 10 seconds, one board at a time. Switches keep working: using one stops the check.", 14, false)
                .setTextColor(Cine.DIM);
        say = a.text(a.page, "Starting…", 15, true);
        a.back(() -> new RadioPage(a, from).show());
        work(this::check);
        every(300, this::draw);
    }

    /** Left before it was finished: the boards stop too. */
    @Override void onStop() {
        if (over || err != null) return;
        a.bg.execute(() -> { try { a.node.send(new JSONObject().put("cmd", "chanscan").put("stop", true), 1500); } catch (Exception ignored) {} });
    }

    private void check() {
        try {
            JSONObject r = a.node.send(new JSONObject().put("cmd", "chanscan"), 3000);
            if (r == null) { err = "No answer from the board you're connected to."; return; }
            if (!r.optBoolean("ok")) {
                String e = r.optString("error");
                err = e.equals("unknown command") ? "Update this board's firmware to " + ChannelPick.FW + " or newer to check the channels."
                        : "Can't check right now: " + e + ".";
                return;
            }
            long until = System.currentTimeMillis() + 50000L * Math.max(1, r.optInt("boards", 1));
            int missed = 0;
            while (running && System.currentTimeMillis() < until) {
                sleep(600);
                JSONObject s = a.node.poll(new JSONObject().put("cmd", "chanstat"), a.viaBle() ? 3000 : 1500);
                if (s == null) { if (++missed > 8) { err = "Lost touch with the board you're connected to."; return; } continue; }
                missed = 0;
                stat = s;
                if (!s.optString("state").equals("running")) { over = true; return; }
            }
            if (running) err = "It took too long. Try again.";
        } catch (Exception e) { err = "Couldn't reach the board: " + e.getMessage(); }
    }

    private void draw() {
        if (drawn) return;
        if (err != null) { drawn = true; say.setText(err); again(); return; }
        Map<String, String> names = RadioPage.names(a);
        JSONObject s = stat;
        if (!over) { if (s != null) say.setText(ChannelPick.progress(s, names)); return; }
        drawn = true;
        result(s, names);
    }

    private void again() { a.button(a.page, "Check again", v -> show()); }

    private void result(JSONObject s, Map<String, String> names) {
        final int now = s.optInt("channel", 1);
        final int[] w = ChannelPick.worst(s);
        boolean stopped = s.optString("state").equals("stopped");
        if (w == null) {
            say.setText("The check was stopped, because a switch was used or the radio was needed for something else.");
            again();
            return;
        }
        say.setText((stopped ? "Stopped early. So far: " : "") + ChannelPick.headline(w, now));
        final int to = ChannelPick.suggest(w, now), best = ChannelPick.best(w, now);
        LinearLayout c = a.card();
        int[] nets = ChannelPick.networks(s);
        c.addView(new Bars(w, nets, now, best), new LinearLayout.LayoutParams(-1, ChannelPick.N * 30 * a.dp));
        a.text(c, "Shorter is quieter. Each bar is the board that hears the most on that channel.", 12, false).setTextColor(Cine.DIM);
        if (to > 0) a.mainButton(a.page, "Move to channel " + to, v -> { RadioPage p = new RadioPage(a, from); p.show(); p.askChannel(now, to); });
        java.util.List<String> out = ChannelPick.leftOut(s, names);
        if (!out.isEmpty()) {
            LinearLayout o = a.card();
            a.text(o, "Not included", 15, true).setTextColor(MainActivity.AMBER_TEXT);
            a.text(o, String.join("\n", out), 14, false);
        }
        again();
        a.text(a.page, ChannelPick.NOTE, 12, false).setTextColor(Cine.DIM);
    }

    /** One bar per channel. The channel in use and the quietest one say so in words, not only by colour. */
    private final class Bars extends View {
        private final int[] w, nets;
        private final int now, best;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Bars(int[] w, int[] nets, int now, int best) {
            super(a);
            this.w = w;
            this.nets = nets;
            this.now = now;
            this.best = best;
            StringBuilder d = new StringBuilder();
            for (int i = 0; i < w.length; i++) d.append("Channel ").append(i + 1).append(' ').append(ChannelPick.word(w[i])).append(mark(i + 1)).append(". ");
            setContentDescription(d);
        }

        private String mark(int ch) { return ch == now && ch == best ? ", now, quietest" : ch == now ? ", now" : ch == best ? ", quietest" : ""; }

        @Override protected void onDraw(Canvas c) {
            float row = getHeight() / (float) w.length, left = 30 * a.dp, right = getWidth() - 150 * a.dp, th = 13 * a.dp;
            for (int i = 0; i < w.length; i++) {
                float y = row * i, mid = y + row / 2, r = 3 * a.dp;
                boolean on = i + 1 == now, top = i + 1 == best;
                p.setTextSize(th);
                p.setFakeBoldText(on || top);
                p.setColor(on || top ? Cine.TEXT : Cine.DIM);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(String.valueOf(i + 1), left - 8 * a.dp, mid + th * 0.35f, p);
                p.setColor(0xFF1C1C1F);
                c.drawRoundRect(new RectF(left, mid - 5 * a.dp, right, mid + 5 * a.dp), r, r, p);
                p.setColor(top ? 0xFF22C55E : on ? Cine.AMBER : 0xFF6B6863);
                float x = left + (right - left) * Math.max(2, w[i]) / 100f;
                c.drawRoundRect(new RectF(left, mid - 5 * a.dp, x, mid + 5 * a.dp), r, r, p);
                p.setTextAlign(Paint.Align.LEFT);
                p.setColor(on || top ? Cine.TEXT : Cine.DIM);
                p.setTextSize(12 * a.dp);
                String say = on && top ? "Now, quietest" : on ? "Now · " + ChannelPick.word(w[i]) : top ? "Quietest" : ChannelPick.word(w[i]);
                c.drawText(say + (nets[i] > 0 ? " · " + nets[i] : ""), right + 10 * a.dp, mid + th * 0.33f, p);
            }
        }
    }
}
