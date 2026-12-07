package app.ratcomms;

import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A page with a background worker and a screen refresh. MainActivity stops it when you leave. */
abstract class LivePage {
    final MainActivity a;
    final Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean running;
    volatile String status = "";
    private Thread worker;
    private Runnable refresher;
    final Object lock = new Object();

    LivePage(MainActivity a) { this.a = a; }

    /** Called (on the UI thread) when the page is left; override to tidy up the board. */
    void onStop() {}

    final void stop() {
        boolean was = running || refresher != null;
        running = false;
        if (refresher != null) ui.removeCallbacks(refresher);
        refresher = null;
        Thread w = worker;
        worker = null;
        if (w != null && w != Thread.currentThread()) try { w.join(2000); } catch (InterruptedException ignored) {}
        if (was) onStop();
    }

    /** Shows this page: stops whatever live page was running and makes this the current one. */
    final void show() {
        a.stopLive();
        a.live = this;
        a.page.removeAllViews();
        build();
    }

    abstract void build();

    final void work(Runnable body) {
        Thread old = worker;
        running = false;
        if (old != null) try { old.join(2000); } catch (InterruptedException ignored) {}
        running = true;
        worker = new Thread(() -> {
            try { body.run(); } catch (Exception e) { status = "Stopped: " + e.getMessage(); }
        });
        worker.start();
    }

    final void every(int ms, Runnable r) {
        if (refresher != null) ui.removeCallbacks(refresher);
        refresher = new Runnable() {
            @Override public void run() {
                if (refresher != this || a.live != LivePage.this) return;
                r.run();
                ui.postDelayed(this, ms);
            }
        };
        ui.post(refresher);
    }

    TextView mono(LinearLayout parent) {
        TextView t = a.text(parent, "", 13, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        return t;
    }

    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }
}
