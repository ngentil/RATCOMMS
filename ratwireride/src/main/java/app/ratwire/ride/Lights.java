package app.ratwire.ride;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * "What's the light saying?": every status light pattern, animated exactly as the board shows it
 * (firmware main.cpp updateLed), with what it means and what to do. One colour, one meaning:
 * green = healthy, blue = phone or Bluetooth, amber = warning, red = fault, white = traffic.
 * Self-contained (plain Android), copied from the Ratcomms app (app.ratcomms.Lights): keep the two the same.
 */
final class Lights {
    private Lights() {}

    static final int GREEN = 0xFF22C55E, BLUE = 0xFF3B82F6, AMBER = 0xFFF59E0B, RED = 0xFFEF4444, WHITE = 0xFFF1F5F9;

    /** What colour the light is at time t (ms), or 0 for off. */
    interface Pattern { int at(long t); }

    static final class Row {
        final String group, name, means, todo;
        final Pattern p;
        Row(String group, String name, String means, String todo, Pattern p) {
            this.group = group; this.name = name; this.means = means; this.todo = todo; this.p = p;
        }
    }

    private static boolean doubleFlash(long t, long period, long len) {
        long x = t % period;
        return x < len || (x >= 2 * len && x < 3 * len);
    }

    static final Row[] ROWS = {
        new Row("Green means healthy", "Heartbeat", "All good, running normally.", "Nothing.",
                t -> doubleFlash(t, 2000, 120) ? GREEN : 0),
        new Row("Blue means phone or Bluetooth", "Slow blink", "Not set up yet.", "Set it up in the app.",
                t -> (t / 1000) % 2 == 1 ? BLUE : 0),
        new Row(null, "Heartbeat", "Bluetooth is open, or a phone is connected.", "Nothing. It goes back to green by itself.",
                t -> doubleFlash(t, 2000, 120) ? BLUE : 0),
        new Row("Amber means warning", "Heartbeat", "Running with encryption off.", "Turn encryption on unless it's a bench test.",
                t -> doubleFlash(t, 2000, 120) ? AMBER : 0),
        new Row("Red means fault", "Solid", "Something on the board failed, like the radio.", "Restart it. Still red: check the wiring, then reinstall the firmware.",
                t -> RED),
        new Row(null, "Fast blink", "A partner board has gone quiet.", "Check the other board's power and that it's in range.",
                t -> (t / 150) % 2 == 1 ? RED : 0),
        new Row("White means traffic", "Quick flash", "A message just came through. Shows over any colour.", "Nothing.",
                t -> { long x = t % 2000; return x >= 1300 && x < 1380 ? WHITE : doubleFlash(t, 2000, 120) ? GREEN : 0; }),
        new Row("Setup only", "Red, blue, green", "Pairing is open (for 3 minutes).", "Finish pairing in the app.",
                t -> new int[]{RED, BLUE, GREEN}[(int) ((t / 400) % 3)]),
        new Row(null, "Flashing colour, then solid", "Bluetooth setup. The colour matches the one on your phone. Flashing: press BOOT. Solid: pressed.",
                "Check it's the same colour as the phone. Different? Stop: it's the wrong board.",
                t -> (t / 400) % 2 == 1 || (t % 6000) > 3600 ? 0xFFD946EF : 0),
        new Row("Off", "No light", "No power, or the firmware isn't running.", "Check power. Still off: plug it in and reinstall the firmware.",
                t -> 0),
    };

    /** An animated LED: a lit dot with a soft glow, plus the last 4 seconds drawn as a strip. */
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
            setMeasuredDimension(resolveSize((int) (120 * d), w), (int) (44 * d));
        }

        @Override protected void onDraw(Canvas cv) {
            long now = SystemClock.uptimeMillis() - start;
            int col = p.at(now);
            float cy = getHeight() / 2f, cx = 22 * d, r = 9 * d;
            if (col != 0) {
                paint.setShader(new RadialGradient(cx, cy, r * 2.4f, (col & 0x00FFFFFF) | 0x70000000, col & 0x00FFFFFF, Shader.TileMode.CLAMP));
                cv.drawCircle(cx, cy, r * 2.4f, paint);
                paint.setShader(null);
            }
            paint.setColor(col != 0 ? col : 0xFF2A2A2E);
            cv.drawCircle(cx, cy, r, paint);
            paint.setColor(0x55FFFFFF);
            cv.drawCircle(cx - r * 0.35f, cy - r * 0.35f, r * 0.28f, paint);
            // Strip: the last 4 s, newest on the right.
            float x0 = 46 * d, x1 = getWidth() - 4 * d, h = 8 * d, y = cy - h / 2;
            paint.setColor(0xFF0F172A);
            cv.drawRoundRect(x0, y, x1, y + h, h / 2, h / 2, paint);
            int n = 120;
            float step = (x1 - x0) / n;
            for (int i = 0; i < n; i++) {
                long t = now - 4000 + i * 4000L / n;
                int c = t < 0 ? 0 : p.at(t);
                if (c == 0) continue;
                paint.setColor(c);
                cv.drawRect(x0 + i * step, y + 1.5f * d, x0 + (i + 1) * step + 0.5f, y + h - 1.5f * d, paint);
            }
            postInvalidateOnAnimation();
        }
    }

    /** Fills `parent` with every pattern: a heading per colour, then the light, its name, meaning and what to do. */
    static void fill(LinearLayout parent, int textColor, int dimColor) {
        Context c = parent.getContext();
        float d = c.getResources().getDisplayMetrics().density;
        for (Row r : ROWS) {
            if (r.group != null) {
                TextView g = text(c, r.group, 13, true, dimColor);
                g.setAllCaps(true);
                g.setLetterSpacing(0.08f);
                g.setPadding(0, (int) (18 * d), 0, (int) (4 * d));
                parent.addView(g);
            }
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, (int) (4 * d), 0, (int) (10 * d));
            LinearLayout top = new LinearLayout(c);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(new LedView(c, r.p), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f));
            TextView name = text(c, r.name, 16, true, textColor);
            name.setPadding((int) (10 * d), 0, 0, 0);
            top.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(top);
            row.addView(text(c, r.means, 15, false, textColor));
            TextView todo = text(c, "What to do: " + r.todo, 13, false, dimColor);
            todo.setPadding(0, (int) (2 * d), 0, 0);
            row.addView(todo);
            parent.addView(row);
        }
        parent.addView(text(c, "Boards with a one-colour light use the same rhythms: slow blink = not set up, heartbeat = running, fast blink = problem.", 13, false, dimColor));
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
