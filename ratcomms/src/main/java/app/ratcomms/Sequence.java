package app.ratcomms;

import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayDeque;

/**
 * The cinematic install screen: the current step in spaced amber capitals, a big thin counter, a
 * hairline bar and a running log. Every step shown is real work; the screen may hold a step for a
 * moment so it can be read on camera (Settings), but never shows anything that didn't happen.
 * Safe to call from any thread.
 */
class Sequence {
    private static final int HOLD_STEP = 650, HOLD_LINE = 320;

    private final MainActivity a;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Object[]> queue = new ArrayDeque<>();
    private final long t0 = System.currentTimeMillis();
    private final TextView stepView, pctView, logView;
    private final Cine.Bar bar;
    private final SpannableStringBuilder log = new SpannableStringBuilder();
    private boolean pumping;
    private Runnable onDone;

    Sequence(MainActivity a, String title) {
        this.a = a;
        a.page.removeAllViews();
        a.backLocked();
        a.title(title);
        pctView = new TextView(a);
        pctView.setTextSize(84);
        pctView.setTypeface(Cine.THIN);
        pctView.setTextColor(Cine.TEXT);
        pctView.setText("0");
        a.page.addView(pctView);
        bar = new Cine.Bar(a);
        a.page.addView(bar, new LinearLayout.LayoutParams(-1, 3 * a.dp));
        stepView = a.text(a.page, "", 13, false);
        stepView.setTypeface(Cine.MEDIUM);
        stepView.setLetterSpacing(0.28f);
        stepView.setTextColor(Cine.AMBER);
        stepView.setPadding(0, 16 * a.dp, 0, 10 * a.dp);
        LinearLayout card = a.card();
        logView = a.text(card, "", 12, false);
        logView.setTypeface(Cine.MONO);
        logView.setTextColor(Cine.DIM);
        logView.setLineSpacing(4 * a.dp, 1f);
        if (Trace.on) {   // installer mode: the raw traffic, live, under the story
            LinearLayout tc = a.card();
            TextView th = a.text(tc, "TERMINAL", 10, false);
            th.setLetterSpacing(0.3f);
            th.setTextColor(Cine.AMBER);
            final TextView tv = a.text(tc, Trace.tail(8), 10, false);
            tv.setTypeface(Cine.MONO);
            tv.setTextColor(0xFFB8E0B0);
            final java.util.concurrent.atomic.AtomicBoolean due = new java.util.concurrent.atomic.AtomicBoolean();
            final Trace.Listener l = line -> {   // a few times a second at most, however fast the lines come
                if (due.compareAndSet(false, true)) tv.postDelayed(() -> { due.set(false); tv.setText(Trace.tail(10)); }, 250);
            };
            Trace.listen(l);
            tv.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(android.view.View v) {}
                @Override public void onViewDetachedFromWindow(android.view.View v) { Trace.unlisten(l); }
            });
        }
    }

    /** A new stage: its name goes up top; the counter moves toward `pct` (0-100 over the whole job). */
    void step(String name, int pct) { post(new Object[]{"step", name, pct, now()}); }

    /** A finished thing, added to the log with the real time it happened. */
    void done(String line) { post(new Object[]{"line", line, -1, now()}); }

    /** A warning line (amber). */
    void note(String line) { post(new Object[]{"note", line, -1, now()}); }

    /** Live progress inside a stage (no hold). */
    void progress(int pct) { post(new Object[]{"pct", null, pct, now()}); }

    /** Runs `then` on the UI thread once everything queued has been shown. */
    void finish(Runnable then) {
        ui.post(() -> {
            onDone = then;
            pump();
        });
    }

    private double now() { return (System.currentTimeMillis() - t0) / 1000.0; }

    private void post(Object[] e) {
        ui.post(() -> {
            queue.add(e);
            pump();
        });
    }

    private void pump() {
        if (pumping) return;
        Object[] e = queue.poll();
        if (e == null) {
            if (onDone != null) { Runnable r = onDone; onDone = null; r.run(); }
            return;
        }
        String kind = (String) e[0];
        int hold = 0;
        switch (kind) {
            case "step":
                stepView.setText(((String) e[1]).toUpperCase());
                stepView.setAlpha(0f);
                stepView.animate().alpha(1f).setDuration(350).start();
                setPct((int) e[2]);
                hold = HOLD_STEP;
                break;
            case "line":
            case "note":
                int s0 = log.length();
                log.append(String.format("%5.1fs  › ", (double) e[3]));
                log.setSpan(new ForegroundColorSpan(0xFF5E5B57), s0, log.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                int s1 = log.length();
                log.append((String) e[1]).append('\n');
                if (kind.equals("note")) log.setSpan(new ForegroundColorSpan(Cine.AMBER), s1, log.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                logView.setText(log);
                hold = HOLD_LINE;
                break;
            default:
                setPct((int) e[2]);
        }
        if (!a.holdSteps || hold == 0) { pump(); return; }
        pumping = true;
        ui.postDelayed(() -> { pumping = false; pump(); }, hold);
    }

    private void setPct(int p) {
        p = Math.max(0, Math.min(100, p));
        pctView.setText(String.valueOf(p));
        bar.set(p);
    }
}
