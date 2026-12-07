package app.retic;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Site survey: the plugged-in board listens to every ESP-NOW frame and reports who it hears and
 * how strongly. Walk the site to find dead spots; with GPS on, it draws a coverage map.
 */
class SurveyPage extends LivePage {
    private static final class Heard { String key, label; int rssi, avg; double age; boolean retic; }
    private static final class Sample { double lat, lon; Map<String, Integer> rssi = new LinkedHashMap<>(); }

    private final List<Heard> heard = new ArrayList<>();
    private final List<Sample> walk = new ArrayList<>();
    private volatile boolean recording;
    private Location lastFix;
    private LocationManager lm;
    private MapView map;
    private Spinner pick;
    private final List<String> pickKeys = new ArrayList<>();

    SurveyPage(MainActivity a) { super(a); }

    static String quality(int rssi) {
        if (rssi >= -67) return "great";
        if (rssi >= -75) return "good";
        if (rssi >= -82) return "weak";
        return "very weak";
    }

    static int colour(int rssi) {
        if (rssi >= -67) return 0xFF2E9E44;
        if (rssi >= -75) return 0xFF8DBF2E;
        if (rssi >= -82) return 0xFFE8A20A;
        return 0xFFD93025;
    }

    @Override void build() {
        a.title("Site survey");
        a.text(a.page, "This board now listens to every Ratcomms board on its channel. Walk around with the phone and "
                + "watch each board's signal. Under −82 is risky; under −88 expect drop-outs.", 14, false);
        final TextView st = a.text(a.page, "", 14, true);
        LinearLayout c = a.card();
        final TextView list = a.text(c, "", 15, false);
        LinearLayout m = a.card();
        a.text(m, "Coverage map (GPS)", 16, true);
        a.text(m, "Tap Record, then walk. Each dot is where you stood, coloured by the signal from the board picked below.", 13, false).setAlpha(0.7f);
        pick = a.spinner(m, new ArrayList<>(), 0);
        map = new MapView(a);
        m.addView(map, new LinearLayout.LayoutParams(-1, (int) (a.getResources().getDisplayMetrics().widthPixels * 0.9)));
        final android.widget.Button rec = a.button(m, "Record walk", null);
        rec.setOnClickListener(v -> {
            if (recording) { stopGps(); rec.setText("Record walk"); return; }
            a.withPerms(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, () -> {
                startGps();
                rec.setText("Stop recording");
            });
        });
        a.button(m, "Clear map", v -> { synchronized (lock) { walk.clear(); } map.invalidate(); }).setAlpha(0.8f);
        a.button(a.page, "Back", v -> a.boardPage()).setAlpha(0.7f);

        work(() -> {
            try {
                a.node.send(new JSONObject().put("cmd", "survey").put("on", true).put("clear", true), 2000);
                status = "Listening…";
                long nextSample = 0;
                while (running) {
                    JSONObject r = a.node.cmd("peers", a.viaBle() ? 4000 : 1500);
                    if (r != null) {
                        List<Heard> h = new ArrayList<>();
                        JSONArray arr = r.optJSONArray("heard");
                        for (int i = 0; arr != null && i < arr.length(); i++) {
                            JSONObject x = arr.getJSONObject(i);
                            Heard e = new Heard();
                            e.retic = x.has("node");
                            e.key = e.retic ? x.optString("node") : x.optString("mac");
                            e.label = e.retic ? label(x.optString("node"), x.optString("group")) : (Boards.discreet ? "Other device " : "Other ESP-NOW device ") + x.optString("mac");
                            if ("lora".equals(x.optString("via"))) e.label += "  ·  long range" + (x.has("snr") ? String.format(" (SNR %.0f dB)", x.optDouble("snr")) : "");
                            e.rssi = x.optInt("rssi");
                            e.avg = x.optInt("avg");
                            e.age = x.optDouble("age");
                            h.add(e);
                        }
                        h.sort((p, q) -> Integer.compare(q.avg, p.avg));
                        synchronized (lock) { heard.clear(); heard.addAll(h); }
                        status = "Channel " + r.optInt("channel") + " · " + h.size() + " heard";
                        long now = System.currentTimeMillis();
                        if (recording && lastFix != null && now >= nextSample) {
                            nextSample = now + 2000;
                            Sample s = new Sample();
                            s.lat = lastFix.getLatitude();
                            s.lon = lastFix.getLongitude();
                            for (Heard e : h) if (e.age < 3) s.rssi.put(e.key, e.avg);
                            synchronized (lock) { walk.add(s); }
                        }
                    }
                    sleep(700);
                }
            } catch (Exception e) {
                status = "Stopped: " + e.getMessage();
            }
        });
        every(700, () -> {
            st.setText(status + (recording ? (lastFix == null ? " · waiting for GPS…" : " · recording, " + walk.size() + " points") : ""));
            SpannableStringBuilder sb = new SpannableStringBuilder();
            synchronized (lock) {
                if (heard.isEmpty()) sb.append("Nothing heard yet. Boards send every 5 seconds.");
                for (Heard e : heard) {
                    int s0 = sb.length();
                    sb.append("● ");
                    sb.setSpan(new ForegroundColorSpan(e.age > 12 ? 0xFF888888 : colour(e.avg)), s0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.append(e.label).append("\n   ").append(String.valueOf(e.avg)).append(" dBm, ").append(quality(e.avg))
                            .append(e.age > 12 ? String.format(" · not heard for %.0f s", e.age) : "").append("\n");
                }
                // keep the map's board list in step with what's heard
                boolean changed = false;
                for (Heard e : heard) if (e.retic && !pickKeys.contains(e.key)) { pickKeys.add(e.key); changed = true; }
                if (changed) {
                    List<String> names = new ArrayList<>();
                    for (String k : pickKeys) names.add(label(k, ""));
                    int sel = pick.getSelectedItemPosition();
                    pick.setAdapter(a.adapter(names));
                    if (sel >= 0 && sel < names.size()) pick.setSelection(sel);
                }
            }
            list.setText(sb);
            map.invalidate();
        });
    }

    private String label(String node, String group) {
        JSONObject g = a.store.groupOf(node);
        JSONObject b = g == null ? null : Store.boardIn(g, node);
        if (b != null) return b.optString("name") + " (" + g.optString("name") + ")";
        JSONObject gg = group.isEmpty() ? null : a.store.group(group);
        return "Board " + node + (gg != null ? " (" + gg.optString("name") + ")" : group.isEmpty() ? "" : " (group " + group + ")");
    }

    @SuppressLint("MissingPermission")
    private void startGps() {
        lm = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return;
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gps);
            recording = true;
        } catch (Exception e) {
            a.toastPage("GPS isn't available: " + e.getMessage());
        }
    }

    private void stopGps() {
        recording = false;
        if (lm != null) try { lm.removeUpdates(gps); } catch (Exception ignored) {}
    }

    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location l) { if (l.getAccuracy() < 25) lastFix = l; }
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };

    @Override void onStop() {
        stopGps();
        final Node n = a.node;
        if (n != null) a.bg.execute(() -> {
            try { n.send(new JSONObject().put("cmd", "survey").put("on", false), 1500); } catch (Exception ignored) {}
        });
    }

    /** Dots on a plain grid, north up, scaled to the walk. */
    private class MapView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        MapView(Context c) { super(c); }

        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            p.setColor(0x22888888);
            cv.drawRect(0, 0, w, h, p);
            List<Sample> pts;
            synchronized (lock) { pts = new ArrayList<>(walk); }
            String key = pick.getSelectedItemPosition() >= 0 && pick.getSelectedItemPosition() < pickKeys.size()
                    ? pickKeys.get(pick.getSelectedItemPosition()) : null;
            p.setColor(0xFF888888);
            p.setTextSize(28);
            if (pts.isEmpty()) { cv.drawText("No points yet", 20, 40, p); return; }
            double minLat = 1e9, maxLat = -1e9, minLon = 1e9, maxLon = -1e9;
            for (Sample s : pts) {
                minLat = Math.min(minLat, s.lat); maxLat = Math.max(maxLat, s.lat);
                minLon = Math.min(minLon, s.lon); maxLon = Math.max(maxLon, s.lon);
            }
            double midLat = Math.toRadians((minLat + maxLat) / 2);
            double mx = (maxLon - minLon) * 111320 * Math.cos(midLat), my = (maxLat - minLat) * 110540;
            double span = Math.max(20, Math.max(mx, my));   // metres shown across the box
            double scale = (Math.min(w, h) - 60) / span;
            double cx = (minLon + maxLon) / 2, cy = (minLat + maxLat) / 2;
            for (Sample s : pts) {
                float x = (float) (w / 2.0 + (s.lon - cx) * 111320 * Math.cos(midLat) * scale);
                float y = (float) (h / 2.0 - (s.lat - cy) * 110540 * scale);
                Integer r = key == null ? null : s.rssi.get(key);
                p.setColor(r == null ? 0xFF555555 : colour(r));   // grey = not heard there
                cv.drawCircle(x, y, 12, p);
            }
            p.setColor(0xFF888888);
            cv.drawText(String.format("%.0f m across · grey = not heard", span), 20, h - 20, p);
        }
    }
}
