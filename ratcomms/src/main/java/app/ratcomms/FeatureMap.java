package app.ratcomms;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/**
 * Feature map: every feature, what it does, how to test it, and whether it's been tested.
 * The list is docs/spec/features.json (copied into the app when it's built). Marks are kept in their own
 * preferences file, so they survive app updates. Works with no board plugged in.
 */
final class FeatureMap {
    static final int GREEN = 0xFF7FD08A, AMBER = MainActivity.AMBER_TEXT, RED = 0xFFF08A8A, GREY = 0xFF8E8A84;

    private final MainActivity a;
    private final SharedPreferences marksFile;
    private FeatureData data;
    private String query = "", filter = "all";
    private final HashSet<String> passed = new HashSet<>();   // "Test next" skipped these this visit
    private LinearLayout listBox;
    private int scrollTo = -1;

    FeatureMap(MainActivity a) {
        this.a = a;
        marksFile = a.getSharedPreferences("feature_marks", Context.MODE_PRIVATE);
    }

    private boolean load() {
        if (data != null) return true;
        try (InputStream in = a.getAssets().open("features.json")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            data = FeatureData.parse(b.toString("UTF-8"));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private Map<String, JSONObject> marks() {
        Map<String, JSONObject> m = new HashMap<>();
        for (Map.Entry<String, ?> e : marksFile.getAll().entrySet()) {
            try { m.put(e.getKey(), new JSONObject(String.valueOf(e.getValue()))); } catch (Exception ignored) {}
        }
        return m;
    }

    static String word(String s) {
        switch (s) {
            case FeatureData.TESTED: return "Tested";
            case FeatureData.CHANGED: return "Changed since you tested it";
            case FeatureData.FAILED: return "Didn't work";
            case FeatureData.PLANNED: return "Planned";
            case FeatureData.IDEA: return "Idea";
            default: return "Built, not tested";
        }
    }

    static int colour(String s) {
        switch (s) {
            case FeatureData.TESTED: return GREEN;
            case FeatureData.FAILED: return RED;
            case FeatureData.PLANNED: case FeatureData.IDEA: return GREY;
            default: return AMBER;
        }
    }

    /** A small round dot: filled, or just an outline for ideas. */
    private View dot(String s) {
        View v = new View(a);
        int c = colour(s), d = a.dp;
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        if (s.equals(FeatureData.IDEA)) g.setStroke(Math.max(1, d * 3 / 2), c); else g.setColor(c);
        v.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(12 * d, 12 * d);
        lp.rightMargin = 14 * d;
        v.setLayoutParams(lp);
        return v;
    }

    /** The line under the Feature map row on the Board menu. */
    String line() {
        if (!load()) return "What the app does and what's tested";
        int[] p = data.progress(marks());
        return p[0] + " of " + p[1] + " tested";
    }

    // ---------------- the list ----------------

    void show() {
        a.stopLive();
        a.page.removeAllViews();
        a.title("Feature map");
        a.back(a::backToBoardMenu);
        if (!load()) {
            LinearLayout c = a.card();
            a.text(c, "The feature list isn't in this copy of the app.", 15, true);
            a.text(c, "It's added when the app is built on GitHub. Update " + Product.NAME + " from Ministore.", 13, false).setAlpha(0.75f);
            return;
        }
        Map<String, JSONObject> marks = marks();
        int[] p = data.progress(marks);
        LinearLayout top = a.card();
        a.text(top, p[0] + " of " + p[1] + " tested", 22, true);
        android.widget.ProgressBar bar = new android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(Math.max(1, p[1]));
        bar.setProgress(p[0]);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        top.addView(bar, new LinearLayout.LayoutParams(-1, 10 * a.dp));
        Map<String, Integer> n = data.counts(marks);
        StringBuilder sb = new StringBuilder();
        for (String s : new String[]{FeatureData.BUILT, FeatureData.CHANGED, FeatureData.FAILED, FeatureData.PLANNED, FeatureData.IDEA}) {
            int k = n.getOrDefault(s, 0);
            if (k == 0) continue;
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(k).append(" ").append(s.equals(FeatureData.CHANGED) ? "changed" : word(s).toLowerCase(java.util.Locale.ROOT));
        }
        a.text(top, sb.toString(), 13, false).setTextColor(Cine.DIM);
        final FeatureData.Feature next = data.next(marks, passed);
        if (next != null) a.mainButton(top, "Test next: " + next.name, v -> detail(next.id, true));
        else a.text(top, "Nothing left to test.", 14, false);

        EditText search = a.edit(a.page, query, "Search features");
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int i, int j, int k) {}
            public void onTextChanged(CharSequence s, int i, int j, int k) {}
            public void afterTextChanged(Editable e) { query = e.toString(); fillList(); }
        });
        if (data.security != null) {
            LinearLayout sl = a.list();
            a.row(sl, "Security, spelled out", "What each one stops, what it doesn't, and whether it's on", v -> {
                scrollTo = ((android.widget.ScrollView) a.page.getParent()).getScrollY();
                securityPage();
            });
        }
        chips();
        listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        a.page.addView(listBox);
        fillList();
        a.button(a.page, "Share results", v -> share());
        if (scrollTo >= 0) {
            final int y = scrollTo;
            a.page.post(() -> ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, y));
            scrollTo = -1;
        }
    }

    private static final String[][] FILTERS = {{"all", "All"}, {"todo", "Not tested"}, {FeatureData.CHANGED, "Changed"},
            {FeatureData.FAILED, "Didn't work"}, {FeatureData.TESTED, "Tested"}, {FeatureData.PLANNED, "Planned"}, {FeatureData.IDEA, "Ideas"}};

    private void chips() {
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        hs.addView(row);
        for (String[] f : FILTERS) {
            TextView t = new TextView(a);
            t.setText(f[1]);
            t.setTextSize(14);
            boolean on = f[0].equals(filter);
            t.setTextColor(on ? 0xFF17120A : Cine.TEXT);
            t.setPadding(14 * a.dp, 8 * a.dp, 14 * a.dp, 8 * a.dp);
            t.setBackground(Cine.box(on ? Cine.AMBER : Cine.CARD, on ? Cine.AMBER : Cine.LINE, 16 * a.dp, Math.max(1, a.dp / 2 + 1)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(0, 8 * a.dp, 8 * a.dp, 8 * a.dp);
            t.setOnClickListener(v -> {
                filter = f[0];
                for (int i = 0; i < row.getChildCount(); i++) {
                    TextView c = (TextView) row.getChildAt(i);
                    boolean o = FILTERS[i][0].equals(filter);
                    c.setTextColor(o ? 0xFF17120A : Cine.TEXT);
                    c.setBackground(Cine.box(o ? Cine.AMBER : Cine.CARD, o ? Cine.AMBER : Cine.LINE, 16 * a.dp, Math.max(1, a.dp / 2 + 1)));
                }
                fillList();
            });
            row.addView(t, lp);
        }
        a.page.addView(hs);
    }

    private boolean passes(String shown) {
        switch (filter) {
            case "all": return true;
            case "todo": return shown.equals(FeatureData.BUILT) || shown.equals(FeatureData.CHANGED);
            default: return shown.equals(filter);
        }
    }

    private void fillList() {
        if (listBox == null) return;
        listBox.removeAllViews();
        Map<String, JSONObject> marks = marks();
        int shownCount = 0;
        for (String g : data.groups) {
            LinearLayout card = null;
            for (FeatureData.Feature f : data.features) {
                if (!f.group.equals(g)) continue;
                String s = data.shown(f, marks);
                if (!passes(s) || !FeatureData.matches(f, query)) continue;
                if (card == null) {
                    TextView h = a.text(listBox, g.toUpperCase(java.util.Locale.ROOT), 11, false);
                    h.setTypeface(Cine.MEDIUM);
                    h.setLetterSpacing(0.32f);
                    h.setTextColor(Cine.DIM);
                    h.setPadding(0, 18 * a.dp, 0, 6 * a.dp);
                    card = new LinearLayout(a);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackground(Cine.box(Cine.CARD, Cine.LINE, 8 * a.dp, Math.max(1, a.dp / 2 + 1)));
                    listBox.addView(card, new LinearLayout.LayoutParams(-1, -2));
                }
                featureRow(card, f, s);
                shownCount++;
            }
        }
        if (shownCount == 0) a.text(listBox, "Nothing matches.", 14, false).setPadding(0, 16 * a.dp, 0, 0);
    }

    private void featureRow(LinearLayout card, FeatureData.Feature f, String s) {
        if (card.getChildCount() > 0) {
            View line = new View(a);
            line.setBackgroundColor(Cine.LINE);
            card.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, a.dp / 2)));
        }
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(16 * a.dp, 10 * a.dp, 14 * a.dp, 10 * a.dp);
        r.setMinimumHeight(56 * a.dp);
        r.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33D9A35B), null, Cine.box(0xFFFFFFFF, 0, 0, 0)));
        r.addView(dot(s));
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        TextView nm = a.text(t, f.name + (f.safety ? "  ⚠" : ""), 15, false);
        nm.setTextColor(Cine.TEXT);
        nm.setPadding(0, 0, 0, 0);
        TextView st = a.text(t, word(s), 12, false);
        st.setTextColor(colour(s));
        st.setPadding(0, 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        r.setContentDescription(f.name + ". " + word(s));
        r.setOnClickListener(v -> {
            scrollTo = ((android.widget.ScrollView) a.page.getParent()).getScrollY();
            detail(f.id, false);
        });
        card.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    // ---------------- security, spelled out ----------------

    static int yesColour(String v) {
        switch (v) {
            case "Yes": return GREEN;
            case "Optional": return AMBER;
            case "Planned": return 0xFF8FB4F5;
            default: return GREY;
        }
    }

    /** Ratwire, Low-threat and Adversarial side by side for every security feature. Tap one for the detail. */
    private void securityPage() {
        a.stopLive();
        a.page.removeAllViews();
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title("Security");
        a.back(this::show);
        JSONObject sec = data.security;
        a.text(a.page, sec.optString("intro"), 14, false);
        org.json.JSONArray notes = sec.optJSONArray("notes");
        LinearLayout nc = a.card();
        for (int i = 0; notes != null && i < notes.length(); i++) a.text(nc, "•  " + notes.optString(i), 14, true);
        String[] keys = {"ratwire", "low", "adv"};
        String[] heads = {"Ratwire", "Low-threat", "Adversarial"};
        LinearLayout key = new LinearLayout(a);
        for (String[] k : new String[][]{{"Yes", "Yes"}, {"Optional", "Optional"}, {"Planned", "Planned"}, {"No", "No"}}) {
            TextView t = a.text(key, k[1], 12, true);
            t.setTextColor(yesColour(k[0]));
            t.setPadding(0, 0, 14 * a.dp, 0);
        }
        a.page.addView(key);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(Cine.box(Cine.CARD, Cine.LINE, 8 * a.dp, Math.max(1, a.dp / 2 + 1)));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        llp.topMargin = 8 * a.dp;
        a.page.addView(list, llp);
        org.json.JSONArray items = sec.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            final JSONObject x = items.optJSONObject(i);
            if (x == null) continue;
            if (list.getChildCount() > 0) {
                View line = new View(a);
                line.setBackgroundColor(Cine.LINE);
                list.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, a.dp / 2)));
            }
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setPadding(16 * a.dp, 10 * a.dp, 14 * a.dp, 10 * a.dp);
            TextView nm = a.text(r, x.optString("name"), 15, false);
            nm.setTextColor(Cine.TEXT);
            nm.setPadding(0, 0, 0, 2 * a.dp);
            LinearLayout three = new LinearLayout(a);
            for (int k = 0; k < 3; k++) {
                String v = x.optString(keys[k]);
                TextView t = a.text(three, heads[k] + ": " + v, 12, false);
                t.setTextColor(yesColour(v));
                t.setPadding(0, 0, 0, 0);
                t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            }
            r.addView(three);
            final LinearLayout more = new LinearLayout(a);
            more.setOrientation(LinearLayout.VERTICAL);
            more.setVisibility(View.GONE);
            more.setPadding(0, 8 * a.dp, 0, 4 * a.dp);
            detailLine(more, "Stops", x.optString("stops"));
            detailLine(more, "Doesn't stop", x.optString("not_stops"));
            detailLine(more, "To start with", x.optString("default"));
            detailLine(more, "Where", x.optString("where"));
            r.addView(more);
            r.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33D9A35B), null, Cine.box(0xFFFFFFFF, 0, 0, 0)));
            r.setOnClickListener(v -> more.setVisibility(more.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
            list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        }
        a.text(a.page, "Tap a row for what it stops, what it doesn't, and where to turn it on.", 13, false).setTextColor(Cine.DIM);
    }

    private void detailLine(LinearLayout parent, String label, String value) {
        if (value.isEmpty()) return;
        TextView l = a.text(parent, label, 12, true);
        l.setTextColor(Cine.DIM);
        l.setPadding(0, 6 * a.dp, 0, 0);
        TextView v = a.text(parent, value, 14, false);
        v.setTextColor(Cine.TEXT);
        v.setPadding(0, 0, 0, 0);
    }

    // ---------------- one feature ----------------

    private void detail(String id, boolean fromNext) {
        final FeatureData.Feature f = data.get(id);
        if (f == null) { show(); return; }
        a.stopLive();
        a.page.removeAllViews();
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        a.title(f.name);
        a.back(this::show);
        JSONObject m = marks().get(f.id);
        String s = FeatureData.shown(f, m);
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(dot(s));
        TextView w = a.text(head, word(s), 16, true);
        w.setTextColor(colour(s));
        a.page.addView(head);
        if (m != null && (m.optString("mark").equals("works") || m.optString("mark").equals("failed"))) {
            TextView when = a.text(a.page, "You marked it " + (m.optString("mark").equals("works") ? "Works" : "Didn't work")
                    + " on " + m.optString("date") + " (app " + m.optString("app") + ", firmware " + m.optString("fw") + ")", 13, false);
            when.setTextColor(Cine.DIM);
            if (!m.optString("note").trim().isEmpty()) a.text(a.page, "Note: " + m.optString("note"), 13, false);
        }
        LinearLayout c = a.card();
        a.text(c, f.what, 16, false).setTextColor(Cine.TEXT);
        a.pair(c, "Where", f.where);
        a.pair(c, "For", (f.product.equals("both") ? "Ratcomms and Ratwire" : f.product.equals("ratwire") ? "Ratwire" : "Ratcomms")
                + (f.side.equals("both") ? "" : f.side.equals("tx") ? ", TX" : ", RX"));
        if (f.safety) a.pair(c, "Safety", "Yes");
        if (!f.changed.isEmpty()) a.pair(c, "Last changed", f.changed.matches("[0-9.]+") ? "app " + f.changed : f.changed);
        if (f.testable()) {
            a.sub("How to test it");
            LinearLayout t = a.card();
            for (int i = 0; i < f.test.size(); i++) a.text(t, (i + 1) + ".  " + f.test.get(i), 15, false);
            openButton(f);
            LinearLayout two = new LinearLayout(a);
            android.widget.Button ok = a.button(two, "Works", v -> save(f, "works", "", fromNext));
            android.widget.Button bad = a.button(two, "Didn't work", v -> askNote(f, fromNext));
            ok.setTextColor(GREEN);
            bad.setTextColor(RED);
            for (android.widget.Button b : new android.widget.Button[]{ok, bad}) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 52 * a.dp, 1);
                lp.setMargins(b == ok ? 0 : 5 * a.dp, 7 * a.dp, b == ok ? 5 * a.dp : 0, 7 * a.dp);
                b.setLayoutParams(lp);
            }
            a.page.addView(two);
            if (m != null) a.flat(a.page, "Not tested yet", v -> save(f, "untested", "", false));
            if (fromNext) a.flat(a.page, "Skip this one", v -> { passed.add(f.id); show(); });
        } else {
            a.text(a.page, f.status.equals(FeatureData.IDEA) ? "Just an idea for now: nothing to test." : "Not built yet: nothing to test.", 14, false);
            for (String step : f.test) if (!step.startsWith("Not ")) a.text(a.page, step, 13, false).setAlpha(0.75f);
        }
    }

    /** "Open it in the app": the page the feature lives on. Pages on a board need one plugged in. */
    private void openButton(FeatureData.Feature f) {
        final String p = f.page;
        if (p.equals("none")) return;
        // Groups are on a connected board's page now; Backup and Settings still open without one.
        boolean needsBoard = !(p.equals("home") || p.equals("lights") || p.equals("settings")
                || p.equals("backup") || p.equals("nearby"));
        android.widget.Button b = a.button(a.page, "Open it in the app", v -> open(p));
        if (needsBoard && a.info == null) {
            MainActivity.enable(b, false);
            a.text(a.page, "Connect a board to open this", 13, false).setTextColor(Cine.DIM);
        }
    }

    private void open(String p) {
        switch (p) {
            case "home": case "groups": a.home(); break;
            case "lights": a.lightsPage(); break;
            case "settings": a.settingsPage(); break;
            case "backup": a.backupPage(); break;
            case "nearby": a.blePages.scanPage(); break;
            case "board": a.boardPage(); break;
            case "linktest": new LinkTest(a).show(); break;
            case "testout": a.testPage(); break;
            case "status": a.statusPage(); break;
            case "stats": new StatsPage(a).show(); break;
            case "security": a.securityPage(); break;
            case "tools": new BoardHome(a, BoardHome.TOOLS).show(); break;
            case "boardinfo": new BoardHome(a, BoardHome.BOARD).show(); break;
            case "radio": new RadioPage(a, null).show(); break;
            default: show();
        }
    }

    private void askNote(FeatureData.Feature f, boolean fromNext) {
        final EditText e = new EditText(a);
        e.setHint("What happened? (optional)");
        e.setMinLines(2);
        new AlertDialog.Builder(a).setTitle("Didn't work").setView(e)
                .setPositiveButton("Save", (d, w) -> save(f, "failed", e.getText().toString(), fromNext))
                .setNegativeButton("Cancel", null).show();
    }

    private void save(FeatureData.Feature f, String mark, String note, boolean fromNext) {
        try {
            if (mark.equals("untested")) {
                // the list's own status (from results pasted back) can say tested: this mark wins over it
                if (f.status.equals(FeatureData.TESTED) || f.status.equals(FeatureData.FAILED))
                    marksFile.edit().putString(f.id, new JSONObject().put("mark", "untested").toString()).apply();
                else marksFile.edit().remove(f.id).apply();
            } else {
                String fw = a.info != null ? a.info.optString("fw").replace("ratcomms ", "") : "no board";
                marksFile.edit().putString(f.id, FeatureData.mark(f, mark, note, today(), appVersion(), fw).toString()).apply();
            }
        } catch (Exception e) {
            a.failed("Couldn't save: " + e.getMessage());
            return;
        }
        if (fromNext && !mark.equals("untested")) {
            FeatureData.Feature n = data.next(marks(), passed);
            if (n != null) { detail(n.id, true); return; }
        }
        show();
    }

    private String appVersion() {
        try { return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(new java.util.Date());
    }

    /** Text to paste back: copied, and offered to other apps. */
    private void share() {
        String t = data.share(marks(), appVersion(), today());
        android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Feature map results", t));
        try {
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t)
                    .putExtra(Intent.EXTRA_SUBJECT, Product.NAME + " feature map results");
            a.startActivity(Intent.createChooser(i, "Share results"));
        } catch (Exception e) {
            a.toastPage("Copied. Paste it wherever you like.");
        }
    }
}
