package app.retic;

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
import android.widget.LinearLayout;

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
        a.withPerms(perms(), this::scan);
    }

    private void scan() {
        BluetoothManager bm = (BluetoothManager) a.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null) { a.toastPage("This phone has no Bluetooth."); return; }
        if (!ad.isEnabled()) { a.toastPage("Turn Bluetooth on first."); return; }
        a.stopLive();
        stopScan();
        found.clear();
        a.page.removeAllViews();
        a.title("Boards nearby");
        a.text(a.page, "New boards wait here until they're set up. A set-up board opens Bluetooth for 10 minutes "
                + "after it powers up: switch it off and on, then look here. Only a phone holding its group's key can change it.", 14, false);
        final LinearLayout list = a.card();
        a.text(list, "Looking…", 14, false);
        a.button(a.page, "Look again", v -> scan());
        a.button(a.page, "Back", v -> { stopScan(); a.home(); }).setAlpha(0.7f);
        scanner = ad.getBluetoothLeScanner();
        ScanFilter f = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(BleLink.SVC)).build();
        ScanSettings s = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanCb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                found.put(r.getDevice().getAddress(), r);
                a.runOnUiThread(() -> draw(list));
            }
        };
        scanner.startScan(Collections.singletonList(f), s, scanCb);
        a.page.postDelayed(this::stopScan, 15000);
    }

    private ScanCallback scanCb;

    void stopScan() {
        try { if (scanner != null && scanCb != null) scanner.stopScan(scanCb); } catch (Exception ignored) {}
        scanner = null;
    }

    private void draw(LinearLayout list) {
        list.removeAllViews();
        for (ScanResult r : found.values()) {
            String name = r.getScanRecord() != null && r.getScanRecord().getDeviceName() != null ? r.getScanRecord().getDeviceName() : r.getDevice().getName();
            if (name == null) name = r.getDevice().getAddress();
            // Newer firmware: manufacturer data (company 0xFFFF) = flag (0 new, 1 set up) + 4-byte node id.
            // Older firmware: it's in the name (Ratcomms-new-<id>, Ratcomms-<id>, Keystone-…, RETiC-…).
            byte[] md = r.getScanRecord() != null ? r.getScanRecord().getManufacturerSpecificData(0xFFFF) : null;
            boolean isNew;
            String node;
            if (md != null && md.length >= 5) {
                isNew = md[0] == 0;
                node = Node.toHex(java.util.Arrays.copyOfRange(md, 1, 5));
            } else if (name.startsWith("Ratcomms-new-") || name.startsWith("Keystone-new-")) {
                isNew = true;
                node = name.substring(13);
            } else {
                isNew = false;
                node = name.startsWith("Ratcomms-") ? name.substring(9) : name.startsWith("Keystone-") ? name.substring(9)
                        : name.startsWith("RETiC-") ? name.substring(6) : "";
            }
            if (isNew) {
                final BluetoothDevice nd = r.getDevice();
                final String id = node;
                String shown = name.startsWith("RAT") ? name : "New board " + id;
                a.button(list, shown + (shown.endsWith("-SETUP") ? "" : " · new") + " · set it up  ·  " + r.getRssi() + " dBm", v -> claim(nd, id));
                continue;
            }
            JSONObject g = node.isEmpty() ? null : a.store.groupOf(node);
            JSONObject b = g == null ? null : Store.boardIn(g, node);
            String label = (b != null ? b.optString("name") + " (" + g.optString("name") + ")" : name) + "  ·  " + r.getRssi() + " dBm";
            final BluetoothDevice dev = r.getDevice();
            final String fnode = node;
            a.button(list, label, v -> connect(dev, fnode)).setAlpha(g == null ? 0.6f : 1f);
        }
    }

    private void connect(BluetoothDevice dev, String node) {
        stopScan();
        JSONObject g = a.store.groupOf(node);
        if (g == null) { a.toastPage("This phone doesn't have that board's group, so it can't change it."); return; }
        final byte[] key;
        try { key = Node.hex(a.store.key(g)); } catch (Exception e) { a.toastPage("Couldn't unlock the group key."); return; }
        a.busy = true;
        a.progressPage("Bluetooth", "Connecting to the board…");
        a.bg.execute(() -> {
            BleLink l = new BleLink();
            JSONObject inf = null;
            String err = null;
            try {
                l.connect(a, dev);
                Node n = new Node(l, key);
                inf = n.info(2);
                if (inf == null) throw new Exception("The board didn't accept this phone's key");
                a.ble = l;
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
                l.gone = () -> a.runOnUiThread(() -> { a.dropBle(); a.toastPage("Bluetooth disconnected."); });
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
        a.button(a.page, "Cancel", v -> { claimStop = true; l.close(); a.busy = false; a.home(); }).setAlpha(0.7f);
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
                a.node = n;
                a.info = fi;
                l.gone = () -> a.runOnUiThread(() -> { a.dropBle(); a.toastPage("Bluetooth disconnected."); });
                a.boardPage();
                a.moment("PAIRED", "sealed over the air  ·  ECDH P-256  ·  AES-256");
            });
        });
    }
}
