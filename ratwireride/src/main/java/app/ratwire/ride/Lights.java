package app.ratwire.ride;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * "What the light means": every status light pattern, animated exactly as the board shows it
 * (firmware main.cpp updateLed and lightName), with what it means and what to do. One colour, one meaning:
 * green = healthy, blue = phone or Bluetooth, amber = warning, red = fault, white = traffic.
 * Self-contained (plain Android), copied from the Ratcomms app (app.ratcomms.Lights): keep the two the same.
 */
final class Lights {
    private Lights() {}

    static final int GREEN = 0xFF22C55E, BLUE = 0xFF3B82F6, AMBER = 0xFFF59E0B, RED = 0xFFEF4444, WHITE = 0xFFF1F5F9;

    /** What colour the light is at time t (ms), or 0 for off. */
    interface Pattern { int at(long t); }

    static final class Row {
        final String group, id, name, means;   // id = what the board calls it ("light" in its answers)
        final Pattern p;
        Row(String group, String id, String name, String means, Pattern p) {
            this.group = group; this.id = id; this.name = name; this.means = means; this.p = p;
        }
    }

    static Row row(String id) { for (Row r : ROWS) if (r.id.equals(id)) return r; return null; }

    private static boolean doubleFlash(long t, long period, long len) {
        long x = t % period;
        return x < len || (x >= 2 * len && x < 3 * len);
    }

    static final Row[] ROWS = {
        new Row("All good", "ok", "Green, double flash", "Working normally.",
                t -> doubleFlash(t, 2000, 120) ? GREEN : 0),
        new Row(null, "ble", "Blue, double flash", "Working, and Bluetooth is on: open for a phone, or a phone is connected by Bluetooth. "
                + "A phone on the USB cable leaves it green. Goes back to green once Bluetooth closes.",
                t -> doubleFlash(t, 2000, 120) ? BLUE : 0),
        new Row(null, "msg", "White, quick flash", "A message just came through. It shows over any other colour.",
                t -> { long x = t % 2000; return x >= 1300 && x < 1380 ? WHITE : doubleFlash(t, 2000, 120) ? GREEN : 0; }),
        new Row("Setting up", "unset", "Blue, 1 second on, 1 second off", "Not set up yet. Tap Set up this board in the app.",
                t -> (t / 1000) % 2 == 1 ? BLUE : 0),
        new Row(null, "pair", "Red, blue, green in turn", "Pairing is open for 3 minutes. Finish pairing in the app.",
                t -> new int[]{RED, BLUE, GREEN}[(int) ((t / 400) % 3)]),
        new Row(null, "find", "Its own colour, quick double strobe", "Someone tapped Blink in the app to find this board. An RX strobes in its colour "
                + "in the app; a TX, or a board on older firmware, in white. It stops by itself.",
                t -> { long x = t % 400; return x < 40 || (x >= 100 && x < 140) ? 0xFFF97316 : 0; }),
        new Row(null, "claim", "One colour, flashing", "A phone wants to set this board up. Check it's the same colour as on the phone, then press BOOT: it goes solid. "
                + "Different colour? Stop, it's the wrong board.",
                t -> (t / 400) % 2 == 1 || (t % 6000) > 3600 ? 0xFFD946EF : 0),
        new Row("Needs a look", "partner", "Red, fast flashing", "Lost contact with its partner board. Check the other board has power and is in range.",
                t -> (t / 150) % 2 == 1 ? RED : 0),
        new Row(null, "missing", "Amber, three quick flashes", "A partner board hasn't answered for 15 minutes, or the time set for the group, "
                + "usually after a power cut. The app names it. Switch that board off and on, or plug it in by USB. It stops by itself once the partner answers. "
                + "An RX that lost its TX shows fast red instead.",
                t -> { long x = t % 2000; return x < 120 || (x >= 240 && x < 360) || (x >= 480 && x < 600) ? AMBER : 0; }),
        new Row(null, "radio", "Red, solid", "Something on this board has failed, like its radio. Turn it off and on. Still red? Reinstall the firmware.",
                t -> RED),
        new Row(null, "plain", "Amber, double flash", "Working, but encryption is off. Turn it on unless you're just testing.",
                t -> doubleFlash(t, 2000, 120) ? AMBER : 0),
        new Row(null, "off", "No light", "No power, no firmware, or this board has no light. Check the power, then reinstall the firmware. "
                + "While an RX is being set up or its outputs tested, the light is off on purpose and comes back by itself.",
                t -> 0),
    };

    /** An animated LED: a lit dot with a soft glow. */
    static final class LedView extends View {
        private final Pattern p;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;
        private final long start = SystemClock.uptimeMillis();

        LedView(Context c, Pattern p) {
            super(c);
            this.p = p;
            d = c.getResources().getDisplayMetrics().density;
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension((int) (48 * d), (int) (48 * d));
        }

        @Override protected void onDraw(Canvas cv) {
            long now = SystemClock.uptimeMillis() - start;
            int col = p.at(now);
            float cy = getHeight() / 2f, cx = getWidth() / 2f, r = 9 * d;
            if (col != 0) {
                paint.setShader(new RadialGradient(cx, cy, r * 2.4f, (col & 0x00FFFFFF) | 0x70000000, col & 0x00FFFFFF, Shader.TileMode.CLAMP));
                cv.drawCircle(cx, cy, r * 2.4f, paint);
                paint.setShader(null);
            }
            paint.setColor(col != 0 ? col : 0xFF2A2A2E);
            cv.drawCircle(cx, cy, r, paint);
            paint.setColor(0x55FFFFFF);
            cv.drawCircle(cx - r * 0.35f, cy - r * 0.35f, r * 0.28f, paint);
            postInvalidateOnAnimation();
        }
    }

    /** Fills `parent` with every pattern, sorted by whether anything needs doing. */
    static void fill(LinearLayout parent, int textColor, int dimColor) { fill(parent, textColor, dimColor, null); }

    /** The same, with the one the board is showing right now boxed and marked (null = not known). */
    static void fill(LinearLayout parent, int textColor, int dimColor, String now) { fill(parent, textColor, dimColor, now, "currently in this mode", null); }

    /** The same, with the box saying whose light it is (`label`), and a note under it (`extra`, or null). */
    static void fill(LinearLayout parent, int textColor, int dimColor, String now, String label, String extra) {
        Context c = parent.getContext();
        float d = c.getResources().getDisplayMetrics().density;
        for (Row r : ROWS) {
            if (r.group != null) {
                TextView g = text(c, r.group, 18, true, r.group.startsWith("Needs") ? 0xFFF0B35A : textColor);
                g.setPadding(0, (int) ((r == ROWS[0] ? 0 : 20) * d), 0, (int) (4 * d));
                parent.addView(g);
            }
            boolean it = r.id.equals(now);
            parent.addView(view(c, r, textColor, dimColor, it ? label : null, it ? extra : null));
        }
        TextView one = text(c, "Boards with a one-colour light use the same flashes: double flash = working, 1 second on and off = not set up, fast = lost its partner, three quick flashes = a partner hasn't come back, solid = failed.", 13, false, dimColor);
        one.setPadding(0, (int) (14 * d), 0, 0);
        parent.addView(one);
    }

    /** One pattern: the light, what you see, what it means. */
    static LinearLayout view(Context c, Row r, int textColor, int dimColor, boolean now) {
        return view(c, r, textColor, dimColor, now ? "currently in this mode" : null, null);
    }

    /** One pattern, boxed and marked with `label` when it's the one showing (null = not). */
    static LinearLayout view(Context c, Row r, int textColor, int dimColor, String label, String extra) {
        boolean now = label != null;
        float d = c.getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(c);
        row.setPadding(0, (int) (7 * d), (int) (10 * d), (int) (9 * d));
        row.addView(new LedView(c, r.p));
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = (int) (8 * d);
        lp.topMargin = (int) (3 * d);
        row.addView(t, lp);
        if (now) t.addView(text(c, label, 13, true, 0xFFF0C48A));
        t.addView(text(c, r.name, 16, true, textColor));
        t.addView(text(c, r.means, 14, false, dimColor));
        if (extra != null) t.addView(text(c, extra, 13, false, dimColor));
        if (now) {
            android.graphics.drawable.GradientDrawable box = new android.graphics.drawable.GradientDrawable();
            box.setColor(0x1AD9A35B);
            box.setCornerRadius(8 * d);
            box.setStroke((int) Math.max(1, d), 0xB3D9A35B);
            row.setBackground(box);
        }
        return row;
    }

    private static TextView text(Context c, String s, int sp, boolean bold, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        return t;
    }
}
