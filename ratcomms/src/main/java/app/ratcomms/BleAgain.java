package app.ratcomms;

import android.bluetooth.BluetoothDevice;

import org.json.JSONObject;

import java.util.function.BooleanSupplier;

/**
 * A long job over Bluetooth (a firmware update) outlives a dropped connection: while it's held, a drop doesn't close the page, and join()
 * connects to the same board again (22 Dec 2026).
 */
final class BleAgain {
    private BleAgain() {}

    /** The usual: when the connection goes, the board's page closes and says so. */
    static void watch(MainActivity a, BleLink l) {
        l.gone = () -> a.runOnUiThread(() -> { if (a.ble != l) return; a.dropBle(); a.toastPage("Bluetooth disconnected."); });
    }

    /** From here a drop is this job's to deal with. */
    static void hold(MainActivity a) { if (a.ble != null) a.ble.gone = null; }

    /** The job is over (UI thread). True if the board is still connected. */
    static boolean release(MainActivity a) {
        BleLink l = a.ble;
        if (l == null || !a.viaBle()) return a.node != null;
        watch(a, l);
        if (l.isUp()) return true;
        a.dropBle();
        return false;
    }

    static boolean down(MainActivity a) { return a.viaBle() && a.ble != null && !a.ble.isUp(); }

    /** Connects again, trying for `ms`. Its info, or null: couldn't, or `stop` said so. Not on the UI thread. */
    static JSONObject join(MainActivity a, long ms, BooleanSupplier stop) {
        BleLink old = a.ble;
        Node was = a.node;
        BluetoothDevice dev = old == null ? null : old.dev;
        if (dev == null || was == null || a.through() || was.over(old) == null) return null;
        old.gone = null;
        old.close();
        String id = a.info == null ? "" : a.info.optString("node");
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && !stop.getAsBoolean() && !a.isDestroyed() && a.ble == old) {
            BleLink l = new BleLink();
            try {
                l.connect(a, dev);
                Node n = was.over(l);
                JSONObject inf = n.info(2);
                if (inf != null && (id.isEmpty() || id.equalsIgnoreCase(inf.optString("node"))) && a.ble == old && !a.isDestroyed()) {
                    a.ble = l;
                    a.node = n;
                    return inf;
                }
            } catch (Exception e) { Trace.log("ble", "again: " + e.getMessage()); }
            l.close();
            LivePage.sleep(1500);
        }
        return null;
    }
}
