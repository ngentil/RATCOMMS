package app.ratcomms;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Installer mode: the >_ button beside every page's title and the full-screen live terminal it opens.
 * Copy what's on screen, copy the whole session, or save the session as a file.
 */
final class TerminalView {
    static final int REQ_SAVE = 21;
    // Every change lays the whole text out again, so what's on screen is kept short and redrawn a few times a second at most. With 120,000
    // characters redrawn for every line, a firmware update with this open froze the app until Android closed it (22 Dec 2026).
    private static final int SHOW_MAX = 30_000;   // characters kept on screen
    private static final int LINE_MAX = 600;      // of one line; Copy all and Save log have all of it
    private static final int DRAW_MS = 300;
    private static final int SEND_MAX = 200_000;  // the most Android passes to the clipboard or another app without failing

    private final MainActivity a;
    private TextView fab;
    private FrameLayout overlay;
    private TextView text;
    private ScrollView scroll;
    private final StringBuilder shown = new StringBuilder();
    private final StringBuilder waiting = new StringBuilder();   // lines not drawn yet
    private final Trace.Listener listener = this::queue;

    TerminalView(MainActivity a) { this.a = a; }

    private LinearLayout top;   // the title line of the page on screen

    /** Puts the >_ button at the end of a page's title line (installer mode only). */
    void in(LinearLayout titleLine) {
        top = titleLine;
        fab = null;
        sync();
    }

    /** Shows or hides it to match installer mode. */
    void sync() {
        if (top == null) return;
        if (Trace.on && fab == null) {
            fab = new TextView(a);
            fab.setText(">_");
            fab.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            fab.setTextSize(14);
            fab.setTextColor(Cine.AMBER);
            fab.setGravity(Gravity.CENTER);
            fab.setContentDescription("Open the terminal");
            fab.setBackground(new android.graphics.drawable.InsetDrawable(Cine.box(0xFF121214, 0x99D9A35B, 8 * a.dp, Math.max(1, a.dp)), 2 * a.dp));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(48 * a.dp, 44 * a.dp);
            lp.leftMargin = 10 * a.dp;
            top.addView(fab, lp);
            fab.setOnClickListener(v -> open());
        } else if (!Trace.on) {
            if (fab != null) top.removeView(fab);
            fab = null;
            close();
        }
    }

    void open() {
        if (overlay != null) return;
        overlay = new FrameLayout(a);
        overlay.setBackgroundColor(0xF20A0A0B);
        overlay.setClickable(true);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(14 * a.dp, 28 * a.dp, 14 * a.dp, 14 * a.dp);
        overlay.addView(col, new FrameLayout.LayoutParams(-1, -1));

        TextView head = new TextView(a);
        head.setText("TERMINAL  ·  installer mode");
        head.setTextColor(Cine.AMBER);
        head.setTypeface(Cine.MEDIUM);
        head.setLetterSpacing(0.25f);
        head.setTextSize(12);
        col.addView(head);

        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(bar);
        col.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        small(bar, "Copy screen", v -> copy(visible(), "Screen copied"));
        small(bar, "Copy all", v -> copyAll());
        small(bar, "Save log", v -> save());
        small(bar, "Share", v -> share());
        small(bar, "Clear", v -> { Trace.clear(); shown.setLength(0); text.setText(""); });
        small(bar, "Close", v -> close());

        scroll = new ScrollView(a);
        text = new TextView(a);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(11);
        text.setTextColor(0xFFB8E0B0);
        text.setTextIsSelectable(true);
        text.setPadding(0, 10 * a.dp, 0, 40 * a.dp);
        scroll.addView(text);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        a.root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        shown.setLength(0);
        synchronized (waiting) { waiting.setLength(0); }
        for (String l : Trace.tail(200).split("\n")) if (!l.isEmpty()) shown.append(cut(l)).append('\n');
        if (shown.length() > SHOW_MAX) shown.delete(0, shown.length() - SHOW_MAX);
        if (shown.length() == 0) shown.append("Nothing yet. Plug in a module or start a job.\n");
        text.setText(shown);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        Trace.listen(listener);
    }

    boolean isOpen() { return overlay != null; }

    void close() {
        Trace.unlisten(listener);
        if (overlay != null) a.root.removeView(overlay);
        overlay = null;
        text = null;
        scroll = null;
    }

    private static String cut(String l) { return l.length() > LINE_MAX ? l.substring(0, LINE_MAX) + "…" : l; }

    /** Any thread. Lines that come close together are drawn together. */
    private void queue(String line) {
        TextView t = text;
        if (t == null) return;
        boolean first;
        synchronized (waiting) {
            first = waiting.length() == 0;
            waiting.append(cut(line)).append('\n');
            if (waiting.length() > SHOW_MAX) waiting.delete(0, waiting.length() - SHOW_MAX);
        }
        if (first) t.postDelayed(this::draw, DRAW_MS);
    }

    private void draw() {
        String more;
        synchronized (waiting) { more = waiting.toString(); waiting.setLength(0); }
        if (text == null || more.isEmpty()) return;
        boolean atEnd = scroll.getScrollY() + scroll.getHeight() >= text.getHeight() - 80 * a.dp;
        shown.append(more);
        if (shown.length() > SHOW_MAX) shown.delete(0, shown.length() - SHOW_MAX);
        text.setText(shown);
        if (atEnd) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** The lines currently visible in the terminal window. */
    private String visible() {
        if (text == null || text.getLayout() == null) return Trace.tail(40);
        android.text.Layout l = text.getLayout();
        int top = l.getLineForVertical(scroll.getScrollY());
        int bottom = l.getLineForVertical(scroll.getScrollY() + scroll.getHeight());
        return text.getText().subSequence(l.getLineStart(top), l.getLineEnd(bottom)).toString();
    }

    private void copyAll() {
        String s = Trace.all();
        if (s.length() > SEND_MAX) copy(s.substring(s.length() - SEND_MAX), "Only the last part fits: Save log keeps all of it");
        else copy(s, "Whole session copied");
    }

    private void copy(String s, String done) {
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText(Product.NAME + " log", s));
        android.widget.Toast.makeText(a, done, android.widget.Toast.LENGTH_SHORT).show();
    }

    static String fileName() {
        return Product.NAME.toLowerCase(Locale.ROOT) + "-log-" + new SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(new Date()) + ".txt";
    }

    private void save() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE, fileName());
        a.startActivityForResult(i, REQ_SAVE);
    }

    /** Called by MainActivity with the file the person picked. */
    void saveTo(android.net.Uri uri) {
        try (java.io.OutputStream o = a.getContentResolver().openOutputStream(uri)) {
            o.write(Trace.all().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            android.widget.Toast.makeText(a, "Log saved", android.widget.Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            android.widget.Toast.makeText(a, "Couldn't save: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void share() {
        String all = Trace.all();
        if (all.length() > SEND_MAX) all = "(last part of the session: Save log keeps all of it)\n" + all.substring(all.length() - SEND_MAX);
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, fileName()).putExtra(Intent.EXTRA_TEXT, all);
        a.startActivity(Intent.createChooser(i, "Share log"));
    }

    private void small(LinearLayout bar, String label, View.OnClickListener l) {
        Button b = new Button(a);
        b.setText(label);
        Cine.styleButton(b, a.dp);
        b.setTextSize(12);
        b.setPadding(14 * a.dp, 0, 14 * a.dp, 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, 40 * a.dp);
        lp.setMargins(0, 10 * a.dp, 8 * a.dp, 4 * a.dp);
        bar.addView(b, lp);
    }
}
