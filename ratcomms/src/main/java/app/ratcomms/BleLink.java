package app.ratcomms;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Bluetooth LE link to a board's service mode (see the firmware README). Blocking; use off the UI thread. */
@SuppressLint("MissingPermission")
class BleLink implements Link {
    static final UUID SVC = UUID.fromString("6f1c0001-5d2a-4d7e-9a0e-8a3c2b7e0b01");
    static final UUID RX = UUID.fromString("6f1c0002-5d2a-4d7e-9a0e-8a3c2b7e0b01");
    static final UUID TX = UUID.fromString("6f1c0003-5d2a-4d7e-9a0e-8a3c2b7e0b01");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    interface Gone { void onGone(); }

    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rx;
    private final LinkedBlockingQueue<byte[]> inbox = new LinkedBlockingQueue<>();
    private final Semaphore step = new Semaphore(0), wrote = new Semaphore(0);
    private volatile int mtu = 23;
    private volatile boolean up, ok;
    private byte[] pending = new byte[0];
    private volatile boolean noReply;          // the board takes writes without an answer for each one
    private volatile int prio = -1;            // connection priority we last asked for
    private volatile boolean quietMode;        // link test running: leave the radio to the boards
    private volatile long lastUse;
    private java.util.Timer idle;
    volatile Gone gone;
    BluetoothDevice dev;                       // who it's connected to, to connect again

    void connect(Context c, BluetoothDevice d) throws IOException {
        dev = d;
        Trace.log("ble", "connecting to " + d.getAddress());
        gatt = d.connectGatt(c, false, cb, BluetoothDevice.TRANSPORT_LE);
        // A board that's talking to its partners only shows itself about once a second, so this can take a while.
        long asked = System.currentTimeMillis();
        if (!await(step, 25000) || !ok) {
            Trace.log("ble", "couldn't connect: gave up after " + (System.currentTimeMillis() - asked) / 1000 + " s");
            close();
            throw new IOException("Couldn't connect. Move closer and try again. A board on firmware 0.37.0 to 0.39.0 can restart when a phone connects: update it by USB");
        }
        gatt.requestMtu(247);
        await(step, 3000);
        ok = false;
        gatt.discoverServices();
        if (!await(step, 8000) || !ok) { close(); throw new IOException("Board's Bluetooth service not found"); }
        BluetoothGattService s = gatt.getService(SVC);
        if (s == null) { close(); throw new IOException("This isn't a " + Product.NAME + " board in service mode"); }
        rx = s.getCharacteristic(RX);
        BluetoothGattCharacteristic tx = s.getCharacteristic(TX);
        gatt.setCharacteristicNotification(tx, true);
        BluetoothGattDescriptor dsc = tx.getDescriptor(CCCD);
        dsc.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        ok = false;
        gatt.writeDescriptor(dsc);
        if (!await(step, 3000) || !ok) { close(); throw new IOException("Couldn't listen to the board"); }
        noReply = (rx.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
        up = true;
        used();
        idle = new java.util.Timer("ble-idle", true);
        idle.schedule(new java.util.TimerTask() {
            @Override public void run() { if (up && prio == BluetoothGatt.CONNECTION_PRIORITY_HIGH && System.currentTimeMillis() - lastUse > IDLE_MS) priority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED); }
        }, 2000, 2000);
        Trace.log("ble", "connected · MTU " + mtu + " · notifications on" + (noReply ? " · fast writes" : ""));
    }

    private static final long IDLE_MS = 15000;

    /**
     * A page is using the board: ask for a fast connection (about 7.5 to 15 ms between radio slots instead of 30 to 50).
     * Back to normal after 15 s with nothing sent, so an idle phone doesn't keep the board's radio busy.
     */
    void used() {
        lastUse = System.currentTimeMillis();
        if (!quietMode && prio != BluetoothGatt.CONNECTION_PRIORITY_HIGH) priority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
    }

    /** Link test: normal connection speed the whole time, so Bluetooth shares the board's radio with ESP-NOW as little as it can. */
    void quiet(boolean q) {
        quietMode = q;
        if (q) priority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED);
        else used();
    }

    private synchronized void priority(int p) {
        if (gatt == null || !up || prio == p) return;
        try {
            if (gatt.requestConnectionPriority(p)) {
                prio = p;
                Trace.log("ble", p == BluetoothGatt.CONNECTION_PRIORITY_HIGH ? "fast connection" : "normal connection");
            }
        } catch (Exception ignored) {}
    }

    private static boolean await(Semaphore s, int ms) {
        try { return s.tryAcquire(ms, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { return false; }
    }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED) { ok = true; step.release(); }
            else {
                boolean was = up;
                Trace.log("ble", "disconnected (status " + status + ")");
                up = false;
                ok = false;
                step.release();
                wrote.release();
                Gone g2 = gone;
                if (was && g2 != null) g2.onGone();
            }
        }
        @Override public void onMtuChanged(BluetoothGatt g, int m, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = m;
            step.release();
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            ok = status == BluetoothGatt.GATT_SUCCESS;
            step.release();
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            ok = status == BluetoothGatt.GATT_SUCCESS;
            step.release();
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            wrote.release();
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue();
            if (v != null) inbox.offer(v.clone());
        }
    };

    @Override public synchronized void write(byte[] b, int len) throws IOException {
        if (!up) throw new IOException("Bluetooth disconnected");
        int chunk = Math.max(20, Math.min(240, mtu - 3));
        for (int o = 0; o < len; o += chunk) {
            byte[] part = new byte[Math.min(chunk, len - o)];
            System.arraycopy(b, o, part, 0, part.length);
            rx.setValue(part);
            // Without an answer per write where the board allows it: the phone's Bluetooth still makes sure each piece
            // arrives, in order, but doesn't wait a round trip for each one.
            rx.setWriteType(noReply ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            wrote.drainPermits();
            boolean started = false;
            for (int t = 0; t < (noReply ? 60 : 20) && !started; t++) {
                started = gatt.writeCharacteristic(rx);
                if (!started) try { Thread.sleep(noReply ? 5 : 20); } catch (InterruptedException ignored) {}
            }
            if (!started) throw new IOException("Bluetooth write failed");
            // Android says when the piece has gone to its Bluetooth chip; with no answer to wait for that's quick.
            // A phone that never says so for these writes isn't held up long.
            if (!await(wrote, noReply ? 300 : 3000) && !noReply) throw new IOException("Bluetooth write failed");
        }
    }

    @Override public int read(byte[] dst, int timeout) throws IOException {
        if (pending.length == 0) {
            try {
                byte[] v = inbox.poll(Math.max(1, timeout), TimeUnit.MILLISECONDS);
                if (v == null) return 0;
                pending = v;
            } catch (InterruptedException e) { return 0; }
        }
        int n = Math.min(dst.length, pending.length);
        System.arraycopy(pending, 0, dst, 0, n);
        byte[] rest = new byte[pending.length - n];
        System.arraycopy(pending, n, rest, 0, rest.length);
        pending = rest;
        return n;
    }

    boolean isUp() { return up; }

    /** Lets go of the board and gives the phone a moment to tell it (not on the UI thread). Closed in the same breath, the board can go on
     *  thinking a phone is there for a few seconds, and other boards are harder to find meanwhile. */
    void letGo() {
        gone = null;
        up = false;
        try {
            if (gatt != null) { step.drainPermits(); gatt.disconnect(); await(step, 1500); }
        } catch (Exception ignored) {}
        close();
    }

    void close() {
        up = false;
        if (idle != null) idle.cancel();
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        gatt = null;
    }
}
