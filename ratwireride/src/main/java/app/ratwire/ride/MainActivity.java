package app.ratwire.ride;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ratwire Ride: the rider's app. Pair this phone with a vehicle (only while the vehicle's pairing switch
 * combo has opened pairing), see its lights and switches, and hand it over to a new owner.
 */
@SuppressLint("MissingPermission")
public class MainActivity extends Activity {
    private static final int TEXT = 0xFFECE8E1, DIM = 0xFF8A867F, ACCENT = 0xFFD9A35B, CARD = 0xFF121214;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Bikes bikes;
    private LinearLayout page;
    private int dp;
    private BleLink link;
    private Ride ride;
    private String rideNode;
    private Runnable afterPerms;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = Math.round(getResources().getDisplayMetrics().density);
        bikes = new Bikes(this);
        ScrollView sv = new ScrollView(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(20 * dp, 36 * dp, 20 * dp, 36 * dp);
        sv.addView(page);
        setContentView(sv);
        home();
    }

    @Override protected void onDestroy() {
        stopScan();
        disconnect();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (ride != null || scanCb != null) { stopScan(); disconnect(); home(); }
        else super.onBackPressed();
    }

    // ---------- permissions ----------

    private void withBluetooth(Runnable go) {
        String[] want = Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        for (String p : want) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                afterPerms = go;
                requestPermissions(want, 1);
                return;
            }
        }
        BluetoothAdapter ad = ((BluetoothManager) getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        if (ad == null || !ad.isEnabled()) { toast("Turn Bluetooth on first."); return; }
        go.run();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        for (int r : res) if (r != PackageManager.PERMISSION_GRANTED) { toast("Ratwire Ride needs Bluetooth to reach your vehicle."); return; }
        if (afterPerms != null) { Runnable r = afterPerms; afterPerms = null; r.run(); }
    }

    // ---------- pages ----------

    private void home() {
        page.removeAllViews();
        title("Ratwire Ride");
        JSONArray a = bikes.all();
        if (a.length() == 0) text(page, "No vehicles yet. Pair this phone with your vehicle to start.", 15, false);
        for (int i = 0; i < a.length(); i++) {
            final JSONObject bk = a.optJSONObject(i);
            LinearLayout c = card();
            text(c, bk.optString("name", "Vehicle"), 18, true);
            button(c, "Connect", v -> withBluetooth(() -> connectPaired(bk)));
        }
        button(page, "Pair a vehicle", v -> withBluetooth(this::pairScan));
        button(page, "Troubleshooting (what the light means)", v -> lightsPage(this::home)).setAlpha(0.8f);
    }

    /** What the vehicle board's status light is saying: every pattern animated, what it means, what to do. */
    private void lightsPage(Runnable back) {
        page.removeAllViews();
        title("What's the light saying?");
        text(page, "Match the light on the module to one below. One colour always means the same thing.", 14, false).setAlpha(0.75f);
        LinearLayout c = card();
        Lights.fill(c, TEXT, DIM);
        button(page, "Back", v -> back.run()).setAlpha(0.7f);
    }

    /** Lists nearby vehicle boards (Bluetooth names ending in -RW). */
    private void pairScan() {
        page.removeAllViews();
        title("Pair a vehicle");
        LinearLayout how = card();
        text(how, "1. Tap your vehicle below.\n2. On the vehicle, do its pairing combo (your installer set it up, "
                + "e.g. ignition on, then a few presses of a switch).\n3. Name it and you're paired.", 14, false);
        final LinearLayout list = card();
        text(list, "Looking for vehicles…", 14, false).setTextColor(DIM);
        final Map<String, BluetoothDevice> seen = new LinkedHashMap<>();
        BluetoothAdapter ad = ((BluetoothManager) getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        scanner = ad.getBluetoothLeScanner();
        if (scanner == null) { toast("Bluetooth isn't ready."); return; }
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                BluetoothDevice d = r.getDevice();
                String n = r.getScanRecord() != null ? r.getScanRecord().getDeviceName() : null;
                if (n == null || !n.startsWith("RAT-") || !n.endsWith("-RW") || seen.containsKey(d.getAddress())) return;
                seen.put(d.getAddress(), d);
                String[] parts = n.split("-");
                String label = "Vehicle " + (parts.length > 2 ? parts[2] : n);
                button(list, label, v -> { stopScan(); pairWith(d); });
            }
        };
        scanner.startScan(scanCb);
        button(page, "Back", v -> { stopScan(); home(); }).setAlpha(0.7f);
    }

    private void stopScan() {
        try { if (scanner != null && scanCb != null) scanner.stopScan(scanCb); } catch (Exception ignored) {}
        scanCb = null;
    }

    private void pairWith(BluetoothDevice d) {
        busy("Connecting to the vehicle…");
        bg.execute(() -> {
            try {
                open(d);
                JSONObject h = ride.hello();
                ui.post(() -> pairPage(d, h));
            } catch (Exception e) { fail(e); }
        });
    }

    private void pairPage(BluetoothDevice d, JSONObject hello) {
        page.removeAllViews();
        title("Pair this phone");
        LinearLayout c = card();
        int left = hello.optInt("pairing");
        text(c, left > 0 ? "Pairing is open on the vehicle (" + left + " s left)."
                : "Now do the pairing combo on the vehicle, then tap Pair.", 15, true);
        final EditText name = edit(c, hello.optString("name").isEmpty() ? "My vehicle" : hello.optString("name"), "Name for this vehicle");
        button(c, "Pair", v -> {
            final String nm = name.getText().toString().trim();
            busy("Pairing…");
            bg.execute(() -> {
                try {
                    if (link == null || !link.isUp()) { open(d); ride.hello(); }
                    JSONObject r = ride.send(new JSONObject().put("cmd", "ride_pair").put("name", Build.MODEL));
                    if (!r.optBoolean("ok")) {
                        final String err = r.optString("error", "The vehicle said no");
                        ui.post(() -> { pairPage(d, hello); toast(err); });
                        return;
                    }
                    String node = hello.optString("node");
                    bikes.add(node, nm.isEmpty() ? "My vehicle" : nm, r.getString("pid"), Hex.from(r.getString("secret")));
                    rideNode = node;
                    ui.post(() -> { toast("Paired."); loadBike(); });
                } catch (Exception e) { fail(e); }
            });
        });
        button(page, "Cancel", v -> { disconnect(); home(); }).setAlpha(0.7f);
    }

    /** Finds a paired vehicle nearby and logs in. */
    private void connectPaired(JSONObject bk) {
        page.removeAllViews();
        title(bk.optString("name", "Vehicle"));
        text(page, "Looking for it nearby… (switch the vehicle on)", 14, false).setTextColor(DIM);
        final String node = bk.optString("node");
        final String tail = node.length() >= 6 ? node.substring(node.length() - 6).toUpperCase() : node;
        BluetoothAdapter ad = ((BluetoothManager) getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        scanner = ad.getBluetoothLeScanner();
        if (scanner == null) { toast("Bluetooth isn't ready."); return; }
        final boolean[] done = {false};
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                String n = r.getScanRecord() != null ? r.getScanRecord().getDeviceName() : null;
                if (done[0] || n == null || !n.startsWith("RAT-") || !n.contains("-" + tail)) return;
                done[0] = true;
                stopScan();
                final BluetoothDevice d = r.getDevice();
                busy("Connecting…");
                bg.execute(() -> {
                    try {
                        open(d);
                        ride.hello();
                        JSONObject li = ride.login(bk.getString("pid"), bikes.secret(bk));
                        if (!li.optBoolean("ok")) throw new Exception(li.optString("error", "The vehicle didn't accept this phone"));
                        rideNode = node;
                        ui.post(MainActivity.this::loadBike);
                    } catch (Exception e) { fail(e); }
                });
            }
        };
        scanner.startScan(scanCb);
        button(page, "Back", v -> { stopScan(); home(); }).setAlpha(0.7f);
    }

    /** The connected vehicle: its lights and switches, and handing it over. */
    private void loadBike() {
        busy("Reading the vehicle…");
        bg.execute(() -> {
            try {
                JSONObject info = ride.send(new JSONObject().put("cmd", "info"));
                JSONObject st = ride.send(new JSONObject().put("cmd", "status"));
                JSONObject ph = ride.send(new JSONObject().put("cmd", "ride_phones"));
                ui.post(() -> bikePage(info, st, ph));
            } catch (Exception e) { fail(e); }
        });
    }

    private void bikePage(JSONObject info, JSONObject st, JSONObject ph) {
        page.removeAllViews();
        JSONObject bk = bikes.get(rideNode);
        title(bk != null ? bk.optString("name") : "Vehicle");
        JSONObject cfg = info.optJSONObject("config");
        LinearLayout o = card();
        text(o, "Lights and outputs", 15, true);
        JSONArray outs = st.optJSONArray("outputs");
        for (int i = 0; outs != null && i < outs.length(); i++) {
            JSONObject x = outs.optJSONObject(i);
            text(o, name(cfg, "outputs", x.optInt("ch"), "Output") + ":  " + (x.optBoolean("on") ? "ON" : "off"), 14, x.optBoolean("on"));
        }
        LinearLayout in = card();
        text(in, "Switches", 15, true);
        JSONArray ins = st.optJSONArray("inputs");
        for (int i = 0; ins != null && i < ins.length(); i++) {
            JSONObject x = ins.optJSONObject(i);
            text(in, name(cfg, "inputs", x.optInt("ch"), "Input") + ":  " + (x.optBoolean("active") ? "ON" : "off"), 14, x.optBoolean("active"));
        }
        if (st.optBoolean("fault")) text(in, "⚠ A partner board has gone quiet.", 14, true);
        LinearLayout p = card();
        text(p, "Paired phones", 15, true);
        JSONArray pa = ph.optJSONArray("phones");
        for (int i = 0; pa != null && i < pa.length(); i++)
            text(p, pa.optString(i) + (pa.optString(i).equals(ph.optString("me")) ? "  (this phone)" : ""), 14, false);
        button(page, "Timings (indicators, brake flashes, heaters…)", v -> loadTimings(cfg));
        button(page, "Refresh", v -> loadBike());
        button(page, "Troubleshooting (what the light means)", v -> lightsPage(this::loadBike)).setAlpha(0.8f);
        button(page, "Hand over to a new owner", v -> new AlertDialog.Builder(this)
                .setTitle("Hand over this vehicle?")
                .setMessage("This phone is removed from the vehicle, and pairing opens for 3 minutes so the new owner can "
                        + "pair their phone right now. Do this with them standing at the vehicle.")
                .setPositiveButton("Hand over", (d, w) -> transfer())
                .setNegativeButton("Cancel", null).show()).setAlpha(0.8f);
        button(page, "Disconnect", v -> { disconnect(); home(); }).setAlpha(0.7f);
    }

    private static final Map<String, String> MODE_WORDS = new LinkedHashMap<>();
    static {
        MODE_WORDS.put("follow", "on while the switch is on");
        MODE_WORDS.put("pulse", "on for a set time");
        MODE_WORDS.put("toggle", "press on, press off");
        MODE_WORDS.put("flash", "flashes");
        MODE_WORDS.put("flash_hold", "flashes while held");
        MODE_WORDS.put("brake", "quick flashes, then on");
        MODE_WORDS.put("level", "steps through levels");
        MODE_WORDS.put("delay_off", "stays on a while after");
    }

    private void loadTimings(JSONObject cfg) {
        busy("Reading timings…");
        bg.execute(() -> {
            try {
                JSONObject r = ride.send(new JSONObject().put("cmd", "ride_rules"));
                if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The vehicle said no"));
                ui.post(() -> timingsPage(cfg, r.optJSONArray("rules")));
            } catch (Exception e) { fail(e); }
        });
    }

    /** One card per rule with a timing a rider may change. Wiring itself can't be changed here. */
    private void timingsPage(JSONObject cfg, JSONArray rules) {
        page.removeAllViews();
        title("Timings");
        text(page, "Change how things behave. Which switch drives what stays as your installer set it.", 13, false).setTextColor(DIM);
        int shown = 0;
        for (int k = 0; rules != null && k < rules.length(); k++) {
            final JSONObject m = rules.optJSONObject(k);
            String mode = m.optString("mode");
            boolean flashy = mode.equals("flash") || mode.equals("flash_hold") || mode.equals("brake");
            boolean timed = mode.equals("pulse") || mode.equals("delay_off");
            boolean hasCancel = mode.equals("flash"), hasCount = mode.equals("brake") || mode.equals("level"), hasPresses = m.has("presses");
            if (!flashy && !timed && !hasCount && !hasPresses) continue;
            shown++;
            LinearLayout c = card();
            text(c, name(cfg, "outputs", m.optInt("out"), "Output") + ": " + MODE_WORDS.getOrDefault(mode, mode), 15, true);
            boolean own = m.optString("src").equals(rideNode);
            text(c, "Switch: " + (own ? name(cfg, "inputs", m.optInt("in"), "Input") : "input " + m.optInt("in") + " on another board"), 13, false).setTextColor(DIM);
            final EditText ms = flashy || timed ? field(c, flashy ? "Flash speed (seconds per flash, e.g. 0.35)" : "Time (seconds)",
                    fmt(m.optInt("ms") / 1000.0)) : null;
            final EditText cancel = hasCancel ? field(c, "Stops by itself after (seconds, 0 = never)", fmt(m.optInt("cancel_ms") / 1000.0)) : null;
            final EditText count = hasCount ? field(c, mode.equals("brake") ? "Quick flashes" : "Levels", String.valueOf(m.optInt("count"))) : null;
            final EditText presses = hasPresses ? field(c, "Presses", String.valueOf(m.optInt("presses"))) : null;
            button(c, "Save", v -> {
                try {
                    JSONObject t = new JSONObject().put("cmd", "ride_tune").put("i", m.getInt("i"));
                    if (ms != null) t.put("ms", Math.round(Double.parseDouble(ms.getText().toString().trim()) * 1000));
                    if (cancel != null) t.put("cancel_ms", Math.round(Double.parseDouble(cancel.getText().toString().trim()) * 1000));
                    if (count != null) t.put("count", Integer.parseInt(count.getText().toString().trim()));
                    if (presses != null) t.put("presses", Integer.parseInt(presses.getText().toString().trim()));
                    tune(cfg, t);
                } catch (NumberFormatException e) { toast("Check the numbers."); }
                catch (Exception e) { toast(String.valueOf(e.getMessage())); }
            });
        }
        if (shown == 0) text(page, "Nothing on this vehicle has a timing to change.", 14, false);
        button(page, "Back", v -> loadBike()).setAlpha(0.7f);
    }

    private void tune(JSONObject cfg, JSONObject t) {
        busy("Saving…");
        bg.execute(() -> {
            try {
                JSONObject r = ride.send(t);
                if (!r.optBoolean("ok")) {
                    final String err = r.optString("error", "The vehicle said no");
                    JSONObject rr = ride.send(new JSONObject().put("cmd", "ride_rules"));
                    ui.post(() -> { timingsPage(cfg, rr.optJSONArray("rules")); toast(err); });
                    return;
                }
                JSONObject rr = ride.send(new JSONObject().put("cmd", "ride_rules"));
                ui.post(() -> { timingsPage(cfg, rr.optJSONArray("rules")); toast("Saved."); });
            } catch (Exception e) { fail(e); }
        });
    }

    private EditText field(LinearLayout c, String label, String value) {
        text(c, label, 13, false);
        EditText e = edit(c, value, label);
        e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        return e;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(Math.round(v * 1000) / 1000.0);
    }

    private void transfer() {
        busy("Handing over…");
        bg.execute(() -> {
            try {
                JSONObject r = ride.send(new JSONObject().put("cmd", "ride_transfer"));
                if (!r.optBoolean("ok")) throw new Exception(r.optString("error", "The vehicle said no"));
                bikes.remove(rideNode);
                ui.post(() -> {
                    disconnect();
                    home();
                    toast("Done. The new owner has 3 minutes to pair: open Ratwire Ride on their phone and tap Pair a vehicle.");
                });
            } catch (Exception e) { fail(e); }
        });
    }

    private static String name(JSONObject cfg, String key, int ch, String kind) {
        JSONArray a = cfg == null ? null : cfg.optJSONArray(key);
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x.optInt("ch") == ch && !x.optString("name").isEmpty()) return x.optString("name");
        }
        return kind + " " + ch;
    }

    // ---------- connection ----------

    private void open(BluetoothDevice d) throws Exception {
        disconnect();
        link = new BleLink();
        link.gone = () -> ui.post(() -> { if (ride != null) { ride = null; home(); toast("The vehicle disconnected."); } });
        link.connect(this, d);
        ride = new Ride(link);
    }

    private void disconnect() {
        ride = null;
        if (link != null) { BleLink l = link; link = null; l.gone = null; bg.execute(l::close); }
    }

    private void fail(Exception e) {
        ui.post(() -> { disconnect(); home(); toast(e.getMessage() == null ? "Something went wrong." : e.getMessage()); });
    }

    // ---------- look ----------

    private void title(String s) {
        TextView t = text(page, s, 30, false);
        t.setPadding(0, 0, 0, 18 * dp);
    }

    private void busy(String s) {
        page.removeAllViews();
        title("Ratwire Ride");
        text(page, s, 15, false).setTextColor(DIM);
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(18 * dp, 14 * dp, 18 * dp, 14 * dp);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(8 * dp);
        c.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, 12 * dp);
        page.addView(c, lp);
        return c;
    }

    private TextView text(ViewGroup parent, String s, int size, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(bold ? TEXT : 0xFFC9C5BE);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setPadding(0, 3 * dp, 0, 3 * dp);
        parent.addView(t);
        return t;
    }

    private Button button(ViewGroup parent, String s, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(0xFF0A0A0B);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(ACCENT);
        g.setCornerRadius(6 * dp);
        b.setBackground(g);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 52 * dp);
        lp.setMargins(0, 6 * dp, 0, 6 * dp);
        parent.addView(b, lp);
        return b;
    }

    private EditText edit(ViewGroup parent, String value, String hint) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextColor(TEXT);
        e.setHintTextColor(DIM);
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private void toast(String msg) {
        new AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show();
    }
}
