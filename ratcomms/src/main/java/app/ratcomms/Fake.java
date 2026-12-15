package app.ratcomms;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Check branch only: a pretend board and a script that taps through the app. */
class Fake {
    static boolean on;
    static String node = "aaaa0001", lora = "", fw = "ratcomms 0.16.0";
    static final Map<String, JSONObject> cfg = new HashMap<>();
    static int changes; static boolean high = true;
    static List<long[]> script; static long t0; static int sent;

    static JSONObject answer(String text) {
        try {
            JSONObject q = new JSONObject(text), r = new JSONObject().put("ok", true);
            String c = q.optString("cmd");
            Thread.sleep(8);
            JSONObject cf = cfg.get(node);
            if (c.equals("info")) return r.put("fw", fw).put("board", lora.isEmpty() ? "esp32s3-n16r8" : "heltec-wireless-stick-lite-v3").put("chip", "ESP32-S3").put("flash", 16777216).put("psram", 8386023).put("node", node).put("lora", lora)
                    .put("has_key", cf != null).put("web", false).put("config", cf != null ? cf : new JSONObject().put("name", "").put("inputs", new JSONArray()).put("outputs", new JSONArray()).put("map", new JSONArray()));
            if (c.equals("peek")) { boolean h = (SystemClock.uptimeMillis() / 700) % 2 == 0; if (h != high) { high = h; changes++; } return r.put("high", h).put("changes", changes); }
            if (c.equals("pulse")) { Thread.sleep(300); return r; }
            if (c.equals("config")) { cfg.put(node, q.getJSONObject("config")); Log.i("UICHECK", "CONFIG " + q.getJSONObject("config").toString().replaceAll("\"key\":\"[^\"]*\"", "\"key\":0")); return r; }
            if (c.equals("set")) { if (q.has("combos")) cf.put("combos", q.get("combos")); Log.i("UICHECK", "SET " + q); return r; }
            if (c.equals("selftest")) return r.put("roundtrip", true);
            if (c.equals("status")) { JSONArray o = new JSONArray(); JSONArray os = cf.optJSONArray("outputs"); for (int i = 0; i < os.length(); i++) o.put(new JSONObject().put("ch", os.getJSONObject(i).getInt("ch")).put("on", i == 0)); return r.put("outputs", o).put("arm", cf.has("arm") ? "entry" : null).put("peers", new JSONArray().put(new JSONObject().put("node", "aaaa0001").put("online", true))); }
            if (c.equals("edges")) {
                long now = SystemClock.uptimeMillis(); JSONArray e = new JSONArray();
                if (script != null && t0 == 0 && q.optLong("from") < 4000000000L) t0 = now + 300;
                while (script != null && t0 > 0 && sent < script.size() && t0 + script.get(sent)[0] <= now) { long[] s = script.get(sent++); e.put(new JSONObject().put("src", "aaaa0001").put("in", s[1]).put("on", s[2] == 1).put("t", t0 + s[0])); }
                return r.put("next", sent).put("now", now).put("edges", e).put("now_on", new JSONObject().put("aaaa0001", 0));
            }
            return r;
        } catch (Exception e) { Log.e("UICHECK", "fake", e); return null; }
    }

    static final Handler ui = new Handler(Looper.getMainLooper());
    static <T> T on(Callable<T> c) throws Exception { FutureTask<T> f = new FutureTask<>(c); ui.post(f); return f.get(20, TimeUnit.SECONDS); }

    static View find(View v, String t) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextView && !(v instanceof EditText)) { String s = ((TextView) v).getText().toString().replace("✓   ", ""); if (s.equals(t) || (t.endsWith("*") && s.startsWith(t.substring(0, t.length() - 1)))) return v; }
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { View r = find(((ViewGroup) v).getChildAt(i), t); if (r != null) return r; }
        return null;
    }
    static EditText edit(View v) { if (v instanceof EditText) return (EditText) v; if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { EditText r = edit(((ViewGroup) v).getChildAt(i)); if (r != null) return r; } return null; }
    static Spinner spin(View v, String has) { if (v instanceof Spinner) { Spinner s = (Spinner) v; for (int i = 0; i < s.getCount(); i++) if (s.getItemAtPosition(i).toString().startsWith(has)) return s; } if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { Spinner r = spin(((ViewGroup) v).getChildAt(i), has); if (r != null) return r; } return null; }

    static void run(MainActivity a, String[] steps) {
        new Thread(() -> {
            int fails = 0;
            for (String st : steps) try {
                String k = st.substring(0, st.indexOf(' ')), x = st.substring(k.length() + 1);
                boolean ok = true;
                if (k.equals("node")) { node = x; on(() -> { a.port = null; a.node = new Node((UsbSerial) null); a.info = answer("{\"cmd\":\"info\"}"); a.boardPage(); return 0; }); }
                else if (k.equals("lora")) lora = x.equals("yes") ? "sx1262" : "";
                else if (k.equals("fw")) fw = "ratcomms " + x;
                else if (k.equals("wait")) Thread.sleep(Long.parseLong(x));
                else if (k.equals("type")) on(() -> { edit(a.page).setText(x); return 0; });
                else if (k.equals("pick")) ok = on(() -> { Spinner s = spin(a.page, x); if (s == null) return false; for (int i = 0; i < s.getCount(); i++) if (s.getItemAtPosition(i).toString().startsWith(x)) s.setSelection(i); return true; });
                else if (k.equals("back")) on(() -> { a.onBackPressed(); return 0; });
                else if (k.equals("see")) { ok = false; for (int i = 0; i < 40 && !ok; i++) { ok = on(() -> find(a.root, x) != null); if (!ok) Thread.sleep(500); } }
                else if (k.equals("not")) ok = on(() -> find(a.root, x) == null);
                else if (k.equals("combo")) { script = new ArrayList<>(); t0 = 0; sent = 0; long t = 0; for (String p : x.split(",")) { int in = p.charAt(0) - '0'; long d = Long.parseLong(p.substring(2)); script.add(new long[]{t, in, 1}); script.add(new long[]{t + d, in, 0}); t += d + 300; } }
                else if (k.equals("hold")) { final View v = on(() -> find(a.root, x)); long d = SystemClock.uptimeMillis(); on(() -> v.dispatchTouchEvent(MotionEvent.obtain(d, d, MotionEvent.ACTION_DOWN, 20, 20, 0))); Thread.sleep(3300); on(() -> v.dispatchTouchEvent(MotionEvent.obtain(d, d + 3300, MotionEvent.ACTION_UP, 20, 20, 0))); }
                else if (k.equals("tap")) { ok = false; for (int i = 0; i < 12 && !ok; i++) { ok = on(() -> { View v = find(a.root, x); while (v != null && !v.hasOnClickListeners()) v = v.getParent() instanceof View ? (View) v.getParent() : null; if (v == null || !v.isEnabled()) return false; v.performClick(); return true; }); if (!ok) Thread.sleep(500); } }
                else if (k.equals("shot")) { Thread.sleep(1500); on(() -> { View s = (View) a.page.getParent(); Bitmap b = Bitmap.createBitmap(a.page.getWidth(), Math.max(1, a.page.getHeight()), Bitmap.Config.ARGB_8888); Canvas c = new Canvas(b); s.getBackground().setBounds(0, 0, b.getWidth(), b.getHeight()); s.getBackground().draw(c); a.page.draw(c); try (OutputStream o = new FileOutputStream(new File(a.getExternalFilesDir(null), x + ".png"))) { b.compress(Bitmap.CompressFormat.PNG, 100, o); } return 0; }); }
                if (!ok) { fails++; StringBuilder all = new StringBuilder(); on(() -> { dump(a.root, all); return 0; }); Log.e("UICHECK", "FAILED: " + st + " ON: " + all); } else Log.i("UICHECK", "ok " + st);
                Thread.sleep(k.equals("tap") || k.equals("pick") ? 450 : 50);
            } catch (Throwable e) { fails++; Log.e("UICHECK", "ERROR in " + st, e); }
            Log.i("UICHECK", "FINISHED " + fails + " failures");
        }).start();
    }
    static void dump(View v, StringBuilder b) { if (v.getVisibility() != View.VISIBLE) return; if (v instanceof TextView) b.append(((TextView) v).getText()).append(" | "); if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) dump(((ViewGroup) v).getChildAt(i), b); }
}
