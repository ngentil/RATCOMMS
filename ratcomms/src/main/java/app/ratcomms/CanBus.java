package app.ratcomms;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** USB-CAN adapters: candleLight / gs_usb (CANable, many cheap ones) and slcan (serial ASCII). */
abstract class CanBus {
    static final int[] RATES = {500000, 250000, 125000, 1000000, 100000, 50000, 800000, 20000};

    static final class Frame {
        int id, dlc;
        boolean ext, rtr, error;
        final byte[] data = new byte[8];
    }

    abstract String name();
    /** Starts listening at `bitrate`. listenOnly = never transmit or acknowledge. */
    abstract void start(int bitrate, boolean listenOnly) throws IOException;
    abstract void stop();
    /** Reads frames received within `timeout` ms into `out`. */
    abstract void read(List<Frame> out, int timeout) throws IOException;
    abstract void close();

    // ================= gs_usb (candleLight firmware) =================

    static boolean isGsUsb(UsbDevice d) {
        int v = d.getVendorId(), p = d.getProductId();
        return (v == 0x1D50 && (p == 0x606F || p == 0x6070)) || (v == 0x1209 && p == 0x2323)
                || (v == 0x1CD2 && p == 0x606F) || (v == 0x16D0 && (p == 0x10B8 || p == 0x0F30));
    }

    static final class GsUsb extends CanBus {
        private static final int HOST_FORMAT = 0, BITTIMING = 1, MODE = 2, BT_CONST = 4;
        private final UsbDevice dev;
        private UsbDeviceConnection conn;
        private UsbInterface intf;
        private UsbEndpoint in, out;
        private final byte[] buf = new byte[512];
        private long fclk;
        private int tseg1Min = 1, tseg1Max = 16, tseg2Min = 1, tseg2Max = 8, brpMin = 1, brpMax = 1024;

        GsUsb(UsbDevice d) { dev = d; }

        @Override String name() { return "candleLight USB-CAN"; }

        void open(UsbManager um) throws IOException {
            conn = um.openDevice(dev);
            if (conn == null) throw new IOException("Couldn't open the CAN adapter");
            intf = dev.getInterface(0);
            if (!conn.claimInterface(intf, true)) throw new IOException("Couldn't claim the CAN adapter");
            for (int i = 0; i < intf.getEndpointCount(); i++) {
                UsbEndpoint e = intf.getEndpoint(i);
                if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e; else out = e;
            }
            if (in == null) throw new IOException("CAN adapter has no data endpoint");
            ctrlOut(HOST_FORMAT, 1, le(0x0000BEEF));
            byte[] bt = new byte[40];
            int n = conn.controlTransfer(0xC1, BT_CONST, 0, 0, bt, bt.length, 1000);
            if (n < 40) throw new IOException("CAN adapter didn't say its clock");
            fclk = u32(bt, 4);
            tseg1Min = (int) u32(bt, 8); tseg1Max = (int) u32(bt, 12);
            tseg2Min = (int) u32(bt, 16); tseg2Max = (int) u32(bt, 20);
            brpMin = (int) u32(bt, 28); brpMax = (int) u32(bt, 32);
        }

        @Override void start(int bitrate, boolean listenOnly) throws IOException {
            stop();
            // Find a prescaler giving 8-25 time quanta per bit, sample point ~87.5 %.
            int brp = -1, tq = 0;
            for (int b = Math.max(1, brpMin); b <= brpMax; b++) {
                if (fclk % ((long) b * bitrate) != 0) continue;
                int q = (int) (fclk / ((long) b * bitrate));
                if (q >= 8 && q <= 25) { brp = b; tq = q; break; }
            }
            if (brp < 0) throw new IOException("This adapter can't do " + bitrate / 1000 + " kbit/s");
            int tseg2 = Math.max(tseg2Min, Math.min(tseg2Max, Math.round(tq * 0.125f)));
            int tseg1 = Math.max(tseg1Min, Math.min(tseg1Max, tq - 1 - tseg2));
            int prop = tseg1 / 2, ph1 = tseg1 - prop;
            byte[] t = new byte[20];
            put(t, 0, prop); put(t, 4, ph1); put(t, 8, tseg2); put(t, 12, 1); put(t, 16, brp);
            ctrlOut(BITTIMING, 0, t);
            byte[] m = new byte[8];
            put(m, 0, 1);                         // start
            put(m, 4, listenOnly ? 1 : 0);        // GS_CAN_MODE_LISTEN_ONLY
            ctrlOut(MODE, 0, m);
        }

        @Override void stop() {
            try { ctrlOut(MODE, 0, new byte[8]); } catch (Exception ignored) {}   // reset
        }

        @Override void read(List<Frame> outList, int timeout) throws IOException {
            int n = conn.bulkTransfer(in, buf, buf.length, Math.max(1, timeout));
            for (int o = 0; o + 20 <= n; o += 20) {
                long echo = u32(buf, o);
                if (echo != 0xFFFFFFFFL) continue;   // our own transmit echo
                long id = u32(buf, o + 4);
                Frame f = new Frame();
                f.ext = (id & 0x80000000L) != 0;
                f.rtr = (id & 0x40000000L) != 0;
                f.error = (id & 0x20000000L) != 0;
                f.id = (int) (id & (f.ext ? 0x1FFFFFFF : 0x7FF));
                f.dlc = Math.min(8, buf[o + 8] & 0xFF);
                System.arraycopy(buf, o + 12, f.data, 0, 8);
                outList.add(f);
            }
        }

        @Override void close() {
            stop();
            try { conn.releaseInterface(intf); conn.close(); } catch (Exception ignored) {}
        }

        private void ctrlOut(int req, int value, byte[] data) throws IOException {
            if (conn.controlTransfer(0x41, req, value, 0, data, data.length, 1000) < 0)
                throw new IOException("CAN adapter refused a setting");
        }
    }

    // ================= slcan (Lawicel ASCII over a serial port) =================

    static final class Slcan extends CanBus {
        private final UsbSerial port;
        private final StringBuilder line = new StringBuilder();
        private final byte[] buf = new byte[4096];
        boolean refused;   // the adapter answered BEL (error), e.g. to listen-only mode

        Slcan(UsbSerial p) { port = p; }

        @Override String name() { return "slcan adapter (" + port.chipName() + ")"; }

        private void send(String s) throws IOException {
            byte[] b = (s + "\r").getBytes(StandardCharsets.US_ASCII);
            port.write(b, b.length);
        }

        @Override void start(int bitrate, boolean listenOnly) throws IOException {
            String code;
            switch (bitrate) {
                case 10000: code = "S0"; break;
                case 20000: code = "S1"; break;
                case 50000: code = "S2"; break;
                case 100000: code = "S3"; break;
                case 125000: code = "S4"; break;
                case 250000: code = "S5"; break;
                case 500000: code = "S6"; break;
                case 800000: code = "S7"; break;
                case 1000000: code = "S8"; break;
                default: throw new IOException("slcan can't do " + bitrate / 1000 + " kbit/s");
            }
            send("C");
            send(code);
            try { Thread.sleep(50); } catch (InterruptedException ignored) {}
            while (port.read(buf, 30) > 0) { /* drop replies to C / S */ }
            refused = false;
            send(listenOnly ? "L" : "O");
            line.setLength(0);
        }

        @Override void stop() {
            try { send("C"); } catch (Exception ignored) {}
        }

        @Override void read(List<Frame> out, int timeout) throws IOException {
            int n = port.read(buf, timeout);
            for (int i = 0; i < n; i++) {
                char c = (char) (buf[i] & 0xFF);
                if (c == 7) { refused = true; line.setLength(0); continue; }
                if (c == '\r' || c == '\n') {
                    Frame f = parse(line.toString());
                    if (f != null) out.add(f);
                    line.setLength(0);
                } else if (line.length() < 64) line.append(c);
            }
        }

        static Frame parse(String s) {
            if (s.isEmpty()) return null;
            char k = s.charAt(0);
            boolean ext = k == 'T' || k == 'R', rtr = k == 'r' || k == 'R';
            if (k != 't' && k != 'T' && k != 'r' && k != 'R') return null;
            int idLen = ext ? 8 : 3;
            try {
                Frame f = new Frame();
                f.ext = ext;
                f.rtr = rtr;
                f.id = (int) Long.parseLong(s.substring(1, 1 + idLen), 16);
                f.dlc = Math.min(8, Character.digit(s.charAt(1 + idLen), 16));
                if (!rtr) for (int i = 0; i < f.dlc; i++) {
                    int p = 2 + idLen + i * 2;
                    f.data[i] = (byte) Integer.parseInt(s.substring(p, p + 2), 16);
                }
                return f;
            } catch (Exception e) {
                return null;
            }
        }

        @Override void close() { stop(); }
    }

    // ---------- little helpers ----------

    static byte[] le(int v) { byte[] b = new byte[4]; put(b, 0, v); return b; }

    static void put(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    static long u32(byte[] b, int o) {
        return (b[o] & 0xFFL) | (b[o + 1] & 0xFFL) << 8 | (b[o + 2] & 0xFFL) << 16 | (b[o + 3] & 0xFFL) << 24;
    }
}
