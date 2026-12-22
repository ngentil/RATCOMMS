package app.ratcomms;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The film look: quiet black, warm amber hairlines, light type, everything easing in.
 * Built for being filmed over slow piano.
 */
final class Cine {
    private Cine() {}

    static final int BG = 0xFF0A0A0B, CARD = 0xFF121214, LINE = 0xFF26262A, TEXT = 0xFFECE8E1, DIM = 0xFF8E8A84,
            AMBER = 0xFFD9A35B;

    static final Typeface LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);
    static final Typeface THIN = Typeface.create("sans-serif-thin", Typeface.NORMAL);
    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface MONO = Typeface.MONOSPACE;

    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(2.2f);

    /** Page column: whatever is added right after it's cleared fades and rises in, one after another. */
    static class Page extends LinearLayout {
        private long clearedAt;
        private int count;
        Runnable onClear;   // a new page is about to be built

        Page(Context c) { super(c); setOrientation(VERTICAL); }

        @Override public void removeAllViews() {
            super.removeAllViews();
            clearedAt = SystemClock.uptimeMillis();
            count = 0;
            if (onClear != null) onClear.run();
        }

        @Override public void addView(View child, int index, ViewGroup.LayoutParams params) {
            super.addView(child, index, params);
            boolean fresh = SystemClock.uptimeMillis() - clearedAt < 400;
            int order = fresh ? count++ : 0;
            child.setAlpha(0f);
            child.setTranslationY(18 * getResources().getDisplayMetrics().density);
            child.animate().alpha(1f).translationY(0).setStartDelay(Math.min(order, 10) * 70L)
                    .setDuration(fresh ? 620 : 380).setInterpolator(EASE).start();
        }
    }

    /** Hairline progress bar. */
    static class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float shown, target;
        private ValueAnimator moving;

        Bar(Context c) { super(c); }

        void set(int percent) {
            float t = Math.max(0, Math.min(100, percent)) / 100f;
            if (t == target) return;
            target = t;
            if (moving != null) moving.cancel();   // two at once pull the bar back and forth
            ValueAnimator va = ValueAnimator.ofFloat(shown, t);
            moving = va;
            va.setDuration(450);
            va.setInterpolator(EASE);
            va.addUpdateListener(a -> { shown = (float) a.getAnimatedValue(); invalidate(); });
            va.start();
        }

        @Override protected void onDraw(Canvas cv) {
            float h = getHeight(), w = getWidth(), y = h / 2;
            p.setStrokeWidth(Math.max(1, h / 3));
            p.setColor(LINE);
            cv.drawLine(0, y, w, y, p);
            p.setColor(AMBER);
            p.setStrokeWidth(Math.max(2, h / 2));
            cv.drawLine(0, y, w * shown, y, p);
        }
    }

    /** Types a title out, letter by letter. */
    static void typewrite(TextView t, String s) {
        Handler h = new Handler(Looper.getMainLooper());
        long step = Math.max(18, Math.min(45, 700 / Math.max(1, s.length())));
        t.setText("");
        t.setTag(s);
        for (int i = 1; i <= s.length(); i++) {
            final int n = i;
            h.postDelayed(() -> { if (s.equals(t.getTag())) t.setText(s.substring(0, n)); }, 120 + step * i);
        }
    }

    static GradientDrawable box(int fill, int stroke, float radiusPx, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (stroke != 0) d.setStroke(strokePx, stroke);
        return d;
    }

    /** Outlined amber button with a soft amber ripple. */
    static void styleButton(TextView b, float dp) {
        b.setTextColor(TEXT);
        b.setTypeface(MEDIUM);
        b.setLetterSpacing(0.06f);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        GradientDrawable shape = box(0x00000000, (AMBER & 0x00FFFFFF) | 0x99000000, 4 * dp, Math.max(1, (int) dp));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33D9A35B), shape, box(0xFFFFFFFF, 0, 4 * dp, 0)));
    }

    /**
     * A full-screen beat: black, one word in thin type, a line of detail, a hairline growing under it.
     * Fades out by itself (or on tap).
     */
    static void moment(FrameLayout root, String big, String small) {
        Context c = root.getContext();
        float dp = c.getResources().getDisplayMetrics().density;
        FrameLayout o = new FrameLayout(c);
        o.setBackgroundColor(BG);
        o.setClickable(true);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding((int) (32 * dp), 0, (int) (32 * dp), 0);
        TextView t = new TextView(c);
        t.setText(big);
        t.setTextColor(TEXT);
        t.setTypeface(THIN);
        t.setTextSize(44);
        t.setLetterSpacing(0.12f);
        t.setGravity(Gravity.CENTER);
        View line = new View(c);
        line.setBackgroundColor(AMBER);
        TextView s = new TextView(c);
        s.setText(small == null ? "" : small);
        s.setTextColor(DIM);
        s.setTypeface(MONO);
        s.setTextSize(13);
        s.setLetterSpacing(0.08f);
        s.setGravity(Gravity.CENTER);
        col.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (120 * dp), Math.max(1, (int) dp));
        lp.setMargins(0, (int) (18 * dp), 0, (int) (18 * dp));
        col.addView(line, lp);
        col.addView(s);
        o.addView(col, new FrameLayout.LayoutParams(-1, -1));
        root.addView(o, new FrameLayout.LayoutParams(-1, -1));
        o.setAlpha(0f);
        t.setAlpha(0f);
        s.setAlpha(0f);
        line.setScaleX(0f);
        o.animate().alpha(1f).setDuration(500).setInterpolator(EASE).start();
        t.setTranslationY(10 * dp);
        t.animate().alpha(1f).translationY(0).setStartDelay(350).setDuration(900).setInterpolator(EASE).start();
        line.animate().scaleX(1f).setStartDelay(700).setDuration(900).setInterpolator(EASE).start();
        s.animate().alpha(1f).setStartDelay(1100).setDuration(800).setInterpolator(EASE).start();
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        Runnable out = () -> o.animate().alpha(0f).setStartDelay(0).setDuration(700).setInterpolator(EASE)
                .withEndAction(() -> root.removeView(o)).start();
        o.setOnClickListener(v -> out.run());
        o.postDelayed(out, 3200);
    }
}
