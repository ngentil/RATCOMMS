package app.ratcomms;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.ParcelUuid;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * From the TX to its RX boards, one plain step at a time, moving on by itself wherever the app can tell a
 * step is done: unplug the TX, power it on its own, plug in the RX, then straight into that RX's setup.
 * Unplugging never closes it: it waits for the next board. Also walks through RX boards that need saving
 * again after a TX change, naming each one in turn.
 */
@SuppressLint("MissingPermission")
class ToRx extends LivePage implements MainActivity.Guide {
    static final int UNPLUG_TX = 0, POWER_TX = 1, PLUG_RX = 2, UNPLUG_RX = 3;

    final String gid, txNode;
    int step;
    String lastRx = "";                          // the RX just done, for "Unplug the Front RX"
    final List<String> queue = new ArrayList<>(); // RX boards to save again, in order (nodes)
    boolean txOff;                               // they chose to carry on with the TX switched off
    boolean txSeen;                              // seen over Bluetooth after it was powered on its own
    boolean bleTx;                               // the TX was set up over Bluetooth: it stays powered where it is
    private String wrong;                        // the board plugged in isn't the one asked for

    ToRx(MainActivity a, String gid, String txNode, int step) {
        super(a);
        this.gid = gid;
        this.txNode = txNode;
        this.step = step;
    }

    /** Starts (or carries on) the guide: it stays in charge of plugging and unplugging until Finish. */
    void open(int s) {
        step = s;
        wrong = null;
        a.guide = this;
        show();
    }

    private JSONObject group() { return a.store.group(gid); }

    private String txName() {
        JSONObject g = group(), b = g == null ? null : Store.boardIn(g, txNode);
        return b != null ? b.optString("name") : "the TX";
    }

    String nameOf(String node) {
        JSONObject g = group(), b = g == null ? null : Store.boardIn(g, node);
        return b != null ? b.optString("name") : "RX";
    }

    // ---------- what the phone sees ----------

    /** The board on USB went away. */
    @Override public void unplugged() {
        if (step == UNPLUG_TX) step = txOff ? PLUG_RX : POWER_TX;
        else if (step == UNPLUG_RX) step = PLUG_RX;
        wrong = null;
        show();
    }

    /** A board answered on USB (after any install). Decides what happens with it. */
    @Override public void arrived() {
        String node = a.info.optString("node");
        if (node.equals(txNode)) {
            if (step == UNPLUG_TX || step == POWER_TX) { step = UNPLUG_TX; show(); return; }
            wrong = "That's the TX. Unplug it and plug in the RX.";
            step = PLUG_RX;
            show();
            return;
        }
        if (step == UNPLUG_RX && node.equals(lastNode)) { show(); return; }   // the same RX, still plugged in
        if (!queue.isEmpty() && !queue.contains(node)) {
            JSONObject g = a.store.groupOf(node), b = g == null ? null : Store.boardIn(g, node);
            wrong = "That's " + (b != null ? "the " + b.optString("name") : "a different board") + ". Plug in the " + nameOf(queue.get(0)) + ".";
            step = PLUG_RX;
            show();
            return;
        }
        wrong = null;
        JSONObject g = group(), txb = g == null ? null : Store.boardIn(g, txNode);
        if (g == null || txb == null || txb.optJSONObject("setup") == null) { a.guide = null; a.boardPage(); return; }
        if (queue.contains(node)) new Setup(a).start();          // an RX of this job: open its own settings again
        else new Setup(a).startRxFor(g, txb);                     // a new RX: straight to "Where is this RX going?"
    }

    private String lastNode = "";

    /** Called by the RX setup when it's saved. */
    void rxSaved(String node, String name) {
        queue.remove(node);
        lastNode = node;
        lastRx = name;
        step = UNPLUG_RX;
        a.guide = this;
    }

    // ---------- pages ----------

    @Override void build() {
        ((android.widget.ScrollView) a.page.getParent()).scrollTo(0, 0);
        if (a.port == null && (step == UNPLUG_TX || step == UNPLUG_RX)) step = step == UNPLUG_TX ? (txOff ? PLUG_RX : POWER_TX) : PLUG_RX;
        switch (step) {
            case UNPLUG_TX: unplugTx(); break;
            case POWER_TX: powerTx(); break;
            case UNPLUG_RX: unplugRx(); break;
            default: plugRx();
        }
        a.back("Finish", this::finish);
    }

    void finish() {
        a.guide = null;
        stop();
        if (a.port != null && a.info != null) a.boardPage(); else a.home();
    }

    /** TX, a line, the RX: the link being made, at the top of every step. */
    private void strip(String rx) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, 0, 0, 12 * a.dp);
        TextView t = a.text(r, txName(), 14, true);
        t.setTextColor(Cine.AMBER);
        TextView line = a.text(r, "  ────  ", 14, false);
        line.setTextColor(Cine.DIM);
        TextView x = a.text(r, rx, 14, true);
        x.setTextColor(Cine.TEXT);
        a.page.addView(r);
    }

    private String nextRx() { return queue.isEmpty() ? "next RX" : nameOf(queue.get(0)); }

    private void big(String s) {
        TextView t = a.text(a.page, s, 26, true);
        t.setPadding(0, 10 * a.dp, 0, 10 * a.dp);
    }

    private void unplugTx() {
        a.title("Step 1 of 3");
        strip(nextRx());
        big("Unplug the TX.");
        a.text(a.page, "It keeps its settings. This moves on by itself once it's unplugged.", 15, false);
    }

    private void powerTx() {
        a.title("Step 2 of 3");
        strip(nextRx());
        big("Plug the TX into its own power.");
        a.text(a.page, "Its own supply, a USB charger or a power bank. Then the RX can be tested with it.", 15, false);
        final TextView seen = a.text(a.page, "", 15, true);
        a.mainButton(a.page, "Next", v -> { step = PLUG_RX; show(); });
        a.flat(a.page, "Skip: set up the RX with the TX off", v -> { txOff = true; step = PLUG_RX; show(); });
        look(seen);
    }

    private void plugRx() {
        a.title(lastRx.isEmpty() ? "Step 3 of 3" : "Next board");
        strip(nextRx());
        if (wrong != null) {
            LinearLayout c = a.card();
            c.setBackground(Cine.box(0xFF1F1810, 0x99D9A35B, 8 * a.dp, Math.max(1, a.dp / 2 + 1)));
            a.text(c, wrong, 16, true).setTextColor(0xFFF0C48A);
            if (!queue.isEmpty() && a.info != null && !a.info.optString("node").equals(txNode))
                a.button(c, "Set this one up as a new RX instead", v -> {
                    JSONObject g = group(), txb = g == null ? null : Store.boardIn(g, txNode);
                    if (g != null && txb != null) new Setup(a).startRxFor(g, txb);
                });
        }
        big(queue.isEmpty() ? (lastRx.isEmpty() ? "Plug in the RX." : "Plug in the next RX.") : "Plug in the " + nameOf(queue.get(0)) + ".");
        a.text(a.page, "This RX will link to " + txName() + ". If it's new, " + Product.NAME + " gets installed on it first.", 15, false);
        if (bleTx) a.text(a.page, "Leave the TX powered where it is.", 14, true);
        if (txOff) a.text(a.page, "The TX is off, so the RX can be set up but not tested until it's on.", 14, false).setTextColor(Cine.DIM);
        else if (txSeen) a.text(a.page, "TX is on.", 14, true).setTextColor(0xFF7FD08A);
        if (a.port != null && a.info != null && wrong == null && !a.busy) ui.post(this::arrived);
    }

    private void unplugRx() {
        a.title(queue.isEmpty() ? "Another RX?" : "Next board");
        strip(nextRx());
        big("Unplug the " + (lastRx.isEmpty() ? "RX" : lastRx) + ".");
        a.text(a.page, queue.isEmpty() ? "Then plug in the next RX. Or tap Finish if that's all of them."
                : "Then plug in the " + nameOf(queue.get(0)) + ".", 15, false);
    }

    // ---------- is the TX on? ----------

    private BluetoothLeScanner scanner;
    private ScanCallback cb;

    /** A set-up board opens Bluetooth for a while after it powers up: if the phone sees the TX, it's on. */
    private void look(TextView seen) {
        if (!a.allowed(BlePages.perms())) return;
        BluetoothManager bm = (BluetoothManager) a.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) return;
        scanner = ad.getBluetoothLeScanner();
        if (scanner == null) return;
        running = true;   // so leaving the page stops the scan
        ui.postDelayed(this::stopScan, 60000);
        seen.setText("Looking for the TX…");
        seen.setTextColor(Cine.DIM);
        cb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                byte[] md = r.getScanRecord() != null ? r.getScanRecord().getManufacturerSpecificData(0xFFFF) : null;
                String name = r.getScanRecord() != null ? r.getScanRecord().getDeviceName() : null;
                boolean it = md != null && md.length >= 5 && Node.toHex(java.util.Arrays.copyOfRange(md, 1, 5)).equals(txNode)
                        || name != null && name.endsWith(txNode);
                if (!it) return;
                a.runOnUiThread(() -> {
                    if (step != POWER_TX || a.live != ToRx.this) return;
                    txSeen = true;
                    seen.setText("TX is on");
                    seen.setTextColor(0xFF7FD08A);
                    stopScan();
                    ui.postDelayed(() -> { if (step == POWER_TX && a.live == ToRx.this) { step = PLUG_RX; show(); } }, 900);
                });
            }
        };
        try {
            ScanFilter f = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(BleLink.SVC)).build();
            ScanGate.started(android.os.SystemClock.elapsedRealtime());   // counts towards Android's 5 looks in 30 s
            scanner.startScan(Collections.singletonList(f), new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb);
        } catch (Exception e) { scanner = null; seen.setText(""); }
    }

    private void stopScan() {
        try { if (scanner != null && cb != null) scanner.stopScan(cb); } catch (Exception ignored) {}
        scanner = null;
    }

    @Override void onStop() { stopScan(); }
}
