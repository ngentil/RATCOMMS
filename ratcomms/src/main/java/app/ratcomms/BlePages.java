package app.ratcomms;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Find boards in Bluetooth service mode nearby and connect to one (no cable, box stays shut). */
@SuppressLint("MissingPermission")
class BlePages {
    private final MainActivity a;
    private BluetoothLeScanner scanner;
    private final Map<String, ScanResult> found = new LinkedHashMap<>();

    BlePages(MainActivity a) { this.a = a; }

    static String[] perms() {
        if (Build.VERSION.SDK_INT >= 31) return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    void scanPage() {
        wanted = wantedName = null;
        a.withPerms(perms(), this::scan);
    }

    private String wanted, wantedName;   // looking for this one board: connects as soon as it's found

    /** The name of the board in between. */
    String nearName() {
        JSONObject i = a.nearInfo, g = i == null ? null : a.store.groupOf(i.optString("node")), b = g == null ? null : Store.boardIn(g, i.optString("node"));
        return b == null || b.optString("name").isEmpty() ? "another board" : b.optString("name");
    }

    /** Which board to reach through this one (Nathan, 22 Dec 2026: "get around low Bluetooth range"). */
    void throughPage() {
        final String here = a.info == null ? "" : a.info.optString("node");
        final JSONObject g = a.store.groupOf(here);
        a.stopLive();
        a.page.removeAllViews();
        a.title(Screens.THROUGH);
        a.text(a.page, "For a board that's too far for your phone. This board carries what you do to the other one, over the boards' own wireless, and brings the "
                + "answers back. It's a bit slower than being connected to it. The other board needs firmware " + ViaLink.FW + " too.", 14, false).setTextColor(Cine.DIM);
        LinearLayout l = a.list();
        int n = 0;
        org.json.JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            final String node = b.optString("node"), name = b.optString("name", node);
            if (node.isEmpty() || node.equalsIgnoreCase(here)) continue;
            n++;
            a.row(l, name, "Open its page", v -> goThrough(g, node, name));
        }
        if (n == 0) a.text(a.page, "This phone knows no other boards in this group.", 14, false);
        a.back(() -> a.boardPage());
    }

    private void goThrough(JSONObject g, String node, String name) {
        if (a.busy || a.node == null || a.through()) return;
        final byte[] key, own;
        try {
            key = Node.hex(a.store.key(g));
            String k = Keys.bleKey(a.store.sec(g), node);
            own = k == null ? null : Node.hex(k);
        } catch (Exception e) { a.failed("Couldn't unlock the group key."); return; }
        final Node near = a.node;
        final JSONObject nearInfo = a.info;
        a.busy = true;
        a.progressPage(Screens.THROUGH, "Reaching " + name + "…");
        a.bg.execute(() -> {
            JSONObject inf = null;
            Node far = null;
            String err = null;
            try {
                far = new Node(new ViaLink(near::poll, node), key, own);
                inf = far.info(2);
                if (inf == null) throw new Exception(name + " didn't answer.");
            } catch (Exception e) { err = e.getMessage(); }
            final JSONObject fi = inf;
            final Node fn = far;
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (a.node != near) return;   // Bluetooth to the board in between dropped meanwhile: that has shown its own page
                if (fe != null) { a.boardPage(); a.failed("Couldn't reach " + name + ". " + fe); return; }
                a.near = near;
                a.nearInfo = nearInfo;
                a.node = fn;
                a.info = fi;
                a.boardPage();
            });
        });
    }

    /** From one board straight to another, without going through the app's start (22 Dec 2026: people closed the app to do it). */
    void switchPage() {
        final String here = a.info == null ? "" : a.info.optString("node");
        final JSONObject g = a.store.groupOf(here);
        a.stopLive();
        a.page.removeAllViews();
        a.title(Screens.SWITCH);
        a.text(a.page, "The board you're on first asks the other one to open its Bluetooth, over the boards' own wireless.", 14, false).setTextColor(Cine.DIM);
        LinearLayout l = a.list();
        org.json.JSONArray bs = g == null ? null : g.optJSONArray("boards");
        for (int i = 0; bs != null && i < bs.length(); i++) {
            JSONObject b = bs.optJSONObject(i);
            final String node = b.optString("node"), name = b.optString("name", node);
            if (node.isEmpty() || node.equalsIgnoreCase(here)) continue;
            a.row(l, name, "Connect to this one", v -> switchTo(node, name));
        }
        a.row(l, "Another board", "Look for everything nearby", v -> { a.dropBle(); scanPage(); });
        a.back(() -> a.boardPage());
    }

    private void switchTo(String node, String name) {
        if (a.busy || a.node == null) return;
        a.busy = true;
        a.progressPage(Screens.SWITCH, "Asking " + name + " to open its Bluetooth…");
        a.bg.execute(() -> {
            // Never makes it shorter: a board already open for longer stays so. No answer is fine, it may be open anyway.
            try { a.node.send(new JSONObject().put("cmd", "ble_keep").put("min", 10).put("node", node), 3000); } catch (Exception ignored) {}
            LivePage.sleep(1500);   // it's told a few times over
            a.runOnUiThread(() -> {
                a.busy = false;
                a.dropBle();
                wanted = node;
                wantedName = name;
                a.withPerms(perms(), this::scan);
            });
        });
    }

    /** The board's id in what it broadcasts, or "". */
    private static String nodeOf(ScanResult r) {
        byte[] md = r.getScanRecord() == null ? null : r.getScanRecord().getManufacturerSpecificData(0xFFFF);
        return md != null && md.length >= 5 && md[0] != 0 ? Node.toHex(java.util.Arrays.copyOfRange(md, 1, 5)) : "";
    }

    private void scan() {
        BluetoothManager bm = (BluetoothManager) a.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null) { a.toastPage("This phone has no Bluetooth."); return; }
        if (!ad.isEnabled()) { a.toastPage("Turn Bluetooth on first."); return; }
        a.stopLive();
        stopScan();
        found.clear();
        shown.clear();
        a.page.removeAllViews();
        a.title(wanted == null ? "Boards nearby" : "Looking for " + wantedName);
        a.text(a.page, "New boards wait here until they're set up. A set-up board opens Bluetooth for 10 minutes "
                + "after it powers up: switch it off and on, then look here. Only a phone holding its group's key can change it.", 14, false);
        final LinearLayout list = a.card();
        list.setVisibility(View.GONE);   // until there's something in it
        final TextView say = a.text(a.page, "Looking… it can take " + lookSecs() + " seconds or more.", 14, false);
        final Button again = a.button(a.page, "Look again", v -> scan());
        again.setVisibility(View.GONE);   // only once this look has finished: cutting one short misses boards
        a.back(() -> { stopScan(); a.home(); });
        if (Build.VERSION.SDK_INT < 31 && !locationOn(a)) {   // Android 11 and older finds nothing, without saying so, while Location is off
            over(say, again, "Turn on Location on this phone first. This version of Android can't look for Bluetooth boards without it.");
            return;
        }
        // Android quietly finds nothing after 5 looks started within 30 seconds, so wait until it will listen again.
        long wait = ScanGate.waitMs(SystemClock.elapsedRealtime());
        if (wait > 0) say.setText("Waiting " + ((wait + 999) / 1000) + " s for the phone's Bluetooth, then looking for 30 seconds…");
        final int me = ++look;
        a.ui.postDelayed(() -> { if (me == look) listen(me, ad, list, say, again); }, Math.max(0, wait));
    }

    /** Location is on (Android 11 and older need it to look for Bluetooth boards). */
    @SuppressWarnings("deprecation")
    static boolean locationOn(Context c) {
        if (Build.VERSION.SDK_INT >= 28) {
            android.location.LocationManager lm = (android.location.LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            return lm == null || lm.isLocationEnabled();
        }
        try {
            return android.provider.Settings.Secure.getInt(c.getContentResolver(), android.provider.Settings.Secure.LOCATION_MODE)
                    != android.provider.Settings.Secure.LOCATION_MODE_OFF;
        } catch (Exception e) { return true; }   // can't tell: look anyway
    }

    private void listen(int me, BluetoothAdapter ad, LinearLayout list, TextView say, Button again) {
        say.setText("Looking… it can take " + lookSecs() + " seconds or more." + (wanted == null ? "" : " It connects as soon as it hears " + wantedName + "."));
        scanner = ad.getBluetoothLeScanner();
        if (scanner == null) { over(say, again, "Bluetooth is off on this phone. Turn it on, then look again."); return; }
        ScanFilter f = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(BleLink.SVC)).build();
        ScanSettings s = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                a.runOnUiThread(() -> {
                    if (me != look) return;
                    final String w = wanted;
                    if (w != null && w.equalsIgnoreCase(nodeOf(r))) {
                        Trace.log("ble", "found " + wantedName + " · " + r.getRssi() + " dBm");
                        wanted = wantedName = null;
                        connect(r.getDevice(), w);
                        return;
                    }
                    String at = r.getDevice().getAddress();
                    ScanResult was = found.put(at, r);
                    if (was == null) Trace.log("ble", "found " + at + " · " + r.getRssi() + " dBm");
                    // Only the signal changed: change the words, not the buttons, or a tap can land on one that's just been taken away.
                    Button b = shown.get(at);
                    if (b == null || !labelOf(was).equals(labelOf(r))) draw(list);
                    else b.setText(labelOf(r) + "  ·  " + r.getRssi() + " dBm");
                });
            }
            @Override public void onScanFailed(int code) {
                a.runOnUiThread(() -> {
                    if (me != look) return;
                    Trace.log("ble", "scan failed (" + code + ")");
                    over(say, again, "Android couldn't start looking (error " + code + "). Turn the phone's Bluetooth off and on, then look again.");
                });
            }
        };
        Trace.log("ble", "looking for boards");
        ScanGate.started(SystemClock.elapsedRealtime());
        try { scanner.startScan(Collections.singletonList(f), s, scanCb); }
        catch (Exception e) { over(say, again, "Couldn't look for boards: " + e.getMessage()); return; }
        // It keeps looking for as long as the page is open: a board that's far away or just switched on turns up when it's heard.
        a.ui.postDelayed(() -> {
            if (me != look) return;   // a newer look, or the page was left
            Trace.log("ble", "still looking: " + found.size() + " found so far");
            String keep = "Still looking. ";
            say.setText(wanted != null ? keep + "Nothing from " + wantedName + " yet. Its Bluetooth may be closed: switch it off and on, and it opens for 10 minutes. Moving closer helps too."
                    : found.isEmpty() ? keep + "Nothing yet. A board's Bluetooth closes 10 minutes after it powers up, and then no search can find it: switch it off and on and it "
                    + "turns up here. A blue double flash on its light means it's open."
                    : keep + "Board not here? Its Bluetooth may have closed. Switch it off and on and it turns up here.");
        }, lookSecs() * 1000L);
        a.ui.postDelayed(() -> { if (me == look) over(say, again, "Stopped after 10 minutes, to save the battery."); }, 600000);
    }

    // Before firmware 0.49.1 a board with its partners about only shows itself once a second, and a weak one is only heard now and then.
    private int lookSecs() { return wanted == null ? 30 : 60; }

    /** This look is finished: says how it went and lets them start another. */
    private void over(TextView say, Button again, String what) {
        stopScan();
        say.setText(what);
        again.setVisibility(View.VISIBLE);
    }

    private final Map<String, Button> shown = new LinkedHashMap<>();
    private ScanCallback scanCb;
    private int look;                                            // which look is running: an older one's timer mustn't stop a newer one

    void stopScan() {
        look++;
        try { if (scanner != null && scanCb != null) scanner.stopScan(scanCb); } catch (Exception ignored) {}
        scanner = null;
        scanCb = null;
    }

    private static String nameOf(ScanResult r) {
        String name = r.getScanRecord() != null && r.getScanRecord().getDeviceName() != null ? r.getScanRecord().getDeviceName() : r.getDevice().getName();
        return name == null ? r.getDevice().getAddress() : name;
    }

    /** Newer firmware: manufacturer data (company 0xFFFF) = flag (0 new, 1 set up) + 4-byte node id. Older: it's in the name. */
    private static boolean isNew(ScanResult r) {
        byte[] md = r.getScanRecord() == null ? null : r.getScanRecord().getManufacturerSpecificData(0xFFFF);
        return md != null && md.length >= 5 ? md[0] == 0 : nameOf(r).startsWith("Ratcomms-new-");
    }

    private static String idOf(ScanResult r) {
        byte[] md = r.getScanRecord() == null ? null : r.getScanRecord().getManufacturerSpecificData(0xFFFF);
        if (md != null && md.length >= 5) return Node.toHex(java.util.Arrays.copyOfRange(md, 1, 5));
        String name = nameOf(r);
        return name.startsWith("Ratcomms-new-") ? name.substring(13) : name.startsWith("Ratcomms-") ? name.substring(9) : "";
    }

    /** What its button says, without the signal. */
    private String labelOf(ScanResult r) {
        String name = nameOf(r), id = idOf(r);
        if (isNew(r)) {
            String s = name.startsWith("RAT") ? name : "New board " + id;
            return s + (s.endsWith("-SETUP") ? "" : " · new") + " · set it up";
        }
        JSONObject g = id.isEmpty() ? null : a.store.groupOf(id), b = g == null ? null : Store.boardIn(g, id);
        return b != null ? b.optString("name") + " (" + g.optString("name") + ")" : name;
    }

    private void draw(LinearLayout list) {
        list.removeAllViews();
        shown.clear();
        list.setVisibility(View.VISIBLE);
        for (Map.Entry<String, ScanResult> e : found.entrySet()) {
            final ScanResult r = e.getValue();
            final BluetoothDevice dev = r.getDevice();
            final String id = idOf(r);
            final boolean fresh = isNew(r);
            Button b = a.button(list, labelOf(r) + "  ·  " + r.getRssi() + " dBm", v -> { if (fresh) claim(dev, id); else connect(dev, id); });
            if (!fresh && (id.isEmpty() || a.store.groupOf(id) == null)) b.setAlpha(0.6f);
            shown.put(e.getKey(), b);
        }
    }

    private void connect(BluetoothDevice dev, String node) {
        stopScan();
        JSONObject g = a.store.groupOf(node);
        if (g == null) { a.toastPage("This phone doesn't have that board's group, so it can't change it."); return; }
        final byte[] key, own;
        try {
            key = Node.hex(a.store.key(g));
            String b = Keys.bleKey(a.store.sec(g), node);
            own = b == null ? null : Node.hex(b);
        } catch (Exception e) { a.failed("Couldn't unlock the group key."); return; }
        a.busy = true;
        a.progressPage("Bluetooth", "Connecting to the board… this can take up to 25 seconds.");
        a.bg.execute(() -> {
            BleLink l = new BleLink();
            JSONObject inf = null;
            String err = null;
            try {
                l.connect(a, dev);
                Node n = new Node(l, key, own);
                inf = n.info(2);
                if (inf == null) throw new Exception("The board didn't accept this phone's key");
                a.ble = l;
                a.near = null;
                a.node = n;
            } catch (Exception e) {
                err = e.getMessage();
                l.close();
            }
            final String fe = err;
            final JSONObject fi = inf;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe != null) { a.home(); a.toastPage("Bluetooth: " + fe); return; }
                BleAgain.watch(a, l);
                a.info = fi;
                a.boardPage();
                a.moment("CONNECTED", "over the air  ·  signed with the group key");
            });
        });
    }

    // ---------- new board: set it up over Bluetooth ----------

    private volatile boolean claimStop;

    /** Secure hello with a board that has no group, then wait for its BOOT button. */
    private void claim(BluetoothDevice dev, String id) {
        stopScan();
        a.busy = true;
        claimStop = false;
        a.progressPage("New board", "Connecting and agreeing a secret key…");
        a.bg.execute(() -> {
            BleLink l = new BleLink();
            Node n;
            int col;
            boolean rgb;
            String board;
            try {
                l.connect(a, dev);
                Claim c = Claim.start();
                n = new Node(l, c);
                JSONObject h = n.hello();
                if (h == null) throw new Exception("The board didn't answer");
                if (!h.optBoolean("ok")) throw new Exception(h.optString("error", "The board said no"));
                c.finish(Node.hex(h.getString("pub")));
                col = c.colour();
                rgb = h.optBoolean("rgb");
                board = h.optString("board");
            } catch (Exception e) {
                l.close();
                final String fe = e.getMessage();
                a.runOnUiThread(() -> { a.busy = false; a.home(); a.toastPage("Bluetooth: " + fe); });
                return;
            }
            final Node fn = n;
            final int fc = col;
            final boolean frgb = rgb;
            final String fb = board;
            a.runOnUiThread(() -> pressPage(l, fn, id, fc, frgb, fb));
        });
    }

    private void pressPage(BleLink l, Node n, String id, int col, boolean rgb, String board) {
        a.page.removeAllViews();
        a.title("Press BOOT");
        LinearLayout c = a.card();
        a.text(c, "Press the BOOT button on board " + id + ".", 16, true);
        a.text(c, "That proves the board is in your hands. You have 2 minutes.", 14, false);
        if ("esp32s3-n16r8".equals(board)) a.picture(c, R.drawable.board_s3_boot, 220);
        if (rgb) {
            String name = Claim.COLOURS[col];
            a.text(c, "Its light should be flashing " + name.toUpperCase() + ", the same as this:", 14, false);
            android.view.View sw = new android.view.View(a);
            int[] rgbs = {0xFFE53935, 0xFF43A047, 0xFF1E88E5, 0xFFFDD835, 0xFF00ACC1, 0xFF8E24AA};
            sw.setBackgroundColor(rgbs[col]);
            c.addView(sw, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (48 * a.getResources().getDisplayMetrics().density)));
            a.text(c, "If it's a different colour, don't press: tap Cancel. Something may be listening in.", 13, false).setAlpha(0.75f);
        }
        final android.widget.TextView st = a.text(a.page, "Waiting for the button…", 14, false);
        a.back("Cancel", () -> { claimStop = true; l.close(); a.busy = false; a.home(); });
        a.bg.execute(() -> {
            JSONObject inf = null;
            String err = null;
            long end = System.currentTimeMillis() + 125000;
            try {
                while (!claimStop && System.currentTimeMillis() < end) {
                    JSONObject r = n.cmd("info", 3000);
                    if (r != null && r.optBoolean("ok")) { inf = r; break; }
                    if (r != null && !"press".equals(r.optString("error"))) throw new Exception(r.optString("error", "The board said no"));
                    final long left = (end - System.currentTimeMillis()) / 1000;
                    a.runOnUiThread(() -> st.setText("Waiting for the button… " + Math.max(0, left) + " s"));
                    Thread.sleep(800);
                }
                if (inf == null && !claimStop) throw new Exception("BOOT wasn't pressed in time. Try again.");
            } catch (Exception e) {
                err = e.getMessage();
            }
            if (claimStop) return;
            final JSONObject fi = inf;
            final String fe = err;
            a.runOnUiThread(() -> {
                a.busy = false;
                if (fe != null) { l.close(); a.home(); a.toastPage("Bluetooth: " + fe); return; }
                a.ble = l;
                a.near = null;
                a.node = n;
                a.info = fi;
                BleAgain.watch(a, l);
                a.boardPage();
                a.moment("PAIRED", "sealed over the air  ·  ECDH P-256  ·  AES-256");
            });
        });
    }
}
