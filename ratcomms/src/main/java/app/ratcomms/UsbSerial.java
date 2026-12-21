package app.ratcomms;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;

/**
 * Minimal USB serial port: CDC-ACM (ESP32-S3 native USB, CH343, CH9102), CP210x (Heltec boards)
 * and CH340. Blocking reads and writes; call from a background thread.
 */
abstract class UsbSerial implements Link {
    static final int VID_ESPRESSIF = 0x303A, VID_SILABS = 0x10C4, VID_WCH = 0x1A86, VID_FTDI = 0x0403;

    final UsbDevice dev;
    UsbDeviceConnection conn;
    UsbEndpoint in, out;
    UsbInterface dataIf;
    private UsbInterface ctrlIf;
    boolean dtr, rts;
    private final byte[] rbuf = new byte[16384];

    UsbSerial(UsbDevice d) { dev = d; }

    /** Picks a driver for the device, or null if it isn't a serial chip we know. */
    static UsbSerial forDevice(UsbDevice d) {
        int vid = d.getVendorId(), pid = d.getProductId();
        if (vid == VID_SILABS) return new Cp210x(d);
        if (vid == VID_FTDI) return new Ftdi(d);
        if (vid == VID_WCH && (pid == 0x7523 || pid == 0x5523 || pid == 0x7522)) return new Ch340(d);
        for (int i = 0; i < d.getInterfaceCount(); i++)
            if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA) return new CdcAcm(d);
        return null;
    }

    /** Short description of the USB chip, for the screen. */
    String chipName() {
        if (Boards.discreet) return nativeUsb() ? Product.NAME + " module" : "USB device";
        int vid = dev.getVendorId(), pid = dev.getProductId();
        if (vid == VID_ESPRESSIF) return "ESP32 built-in USB";
        if (vid == VID_SILABS) return "CP210x USB chip";
        if (vid == VID_FTDI) return "FTDI USB chip";
        if (vid == VID_WCH) return pid == 0x55D3 ? "CH343 USB chip" : pid == 0x55D4 ? "CH9102 USB chip" : "CH340 USB chip";
        return String.format("USB %04x:%04x", vid, pid);
    }

    boolean nativeUsb() { return dev.getVendorId() == VID_ESPRESSIF; }

    void open(UsbManager um) throws IOException {
        conn = um.openDevice(dev);
        if (conn == null) throw new IOException("Couldn't open the USB device");
        Trace.log("usb", String.format("open %04x:%04x · %s driver", dev.getVendorId(), dev.getProductId(), getClass().getSimpleName()));
        findInterfaces();
        if (ctrlIf != null && ctrlIf != dataIf) conn.claimInterface(ctrlIf, true);
        if (!conn.claimInterface(dataIf, true)) throw new IOException("Couldn't claim the USB interface");
        init();
    }

    void findInterfaces() throws IOException {
        // Vendor chips: one interface with a bulk in and a bulk out.
        dataIf = dev.getInterface(0);
        ctrlIf = dataIf;
        pickEndpoints();
    }

    void pickEndpoints() throws IOException {
        in = out = null;
        for (int i = 0; i < dataIf.getEndpointCount(); i++) {
            UsbEndpoint e = dataIf.getEndpoint(i);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e; else out = e;
        }
        if (in == null || out == null) throw new IOException("No serial endpoints on this USB device");
    }

    void setCtrl(UsbInterface i) { ctrlIf = i; }

    abstract void init() throws IOException;
    abstract void setBaud(int baud) throws IOException;

    static final int PARITY_NONE = 0, PARITY_ODD = 1, PARITY_EVEN = 2;
    int baud = 115200, parity = PARITY_NONE, stopBits = 1;

    /** 8 data bits; parity none/odd/even; 1 or 2 stop bits. */
    void setFormat(int parity, int stopBits) throws IOException {
        this.parity = parity;
        this.stopBits = stopBits;
        applyFormat();
    }

    abstract void applyFormat() throws IOException;
    abstract void applyLines() throws IOException;

    void setDtr(boolean v) throws IOException { dtr = v; applyLines(); }
    void setRts(boolean v) throws IOException { rts = v; applyLines(); }
    void setLines(boolean d, boolean r) throws IOException { dtr = d; rts = r; applyLines(); }

    public void write(byte[] b, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = Math.min(len - off, 16384);
            byte[] chunk = b;
            if (off != 0) { chunk = new byte[n]; System.arraycopy(b, off, chunk, 0, n); }
            int w = conn.bulkTransfer(out, chunk, n, 2000);
            if (w < 0) throw new IOException("USB write failed (unplugged?)");
            off += w;
        }
    }

    /** Reads what's available within timeout ms. Returns bytes read (0 on timeout). */
    public int read(byte[] dst, int timeout) throws IOException {
        int n = conn.bulkTransfer(in, rbuf, Math.min(rbuf.length, dst.length), Math.max(timeout, 1));
        if (n < 0) return 0;   // Android returns -1 on timeout too
        System.arraycopy(rbuf, 0, dst, 0, n);
        return n;
    }

    void close() {
        try { if (conn != null) { conn.releaseInterface(dataIf); conn.close(); } } catch (Exception ignored) {}
        conn = null;
    }

    int ctrlOut(int type, int req, int value, int index, byte[] data) throws IOException {
        int r = conn.controlTransfer(type, req, value, index, data, data == null ? 0 : data.length, 1000);
        if (r < 0) throw new IOException("USB control request failed");
        return r;
    }

    // ---------------- CDC-ACM ----------------
    static class CdcAcm extends UsbSerial {
        private int ctrlIndex;
        CdcAcm(UsbDevice d) { super(d); }

        @Override void findInterfaces() throws IOException {
            UsbInterface comm = null, data = null;
            for (int i = 0; i < dev.getInterfaceCount(); i++) {
                UsbInterface x = dev.getInterface(i);
                if (x.getInterfaceClass() == UsbConstants.USB_CLASS_COMM && comm == null) comm = x;
                if (x.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA && data == null) data = x;
            }
            if (data == null) throw new IOException("No CDC data interface");
            dataIf = data;
            setCtrl(comm != null ? comm : data);
            ctrlIndex = comm != null ? comm.getId() : 0;
            pickEndpoints();
        }

        @Override void init() throws IOException { setBaud(115200); applyLines(); }

        @Override void setBaud(int baud) throws IOException {
            this.baud = baud;
            applyFormat();
        }

        @Override void applyFormat() throws IOException {
            byte[] lc = {(byte) baud, (byte) (baud >> 8), (byte) (baud >> 16), (byte) (baud >> 24),
                    (byte) (stopBits == 2 ? 2 : 0), (byte) parity, 8};
            ctrlOut(0x21, 0x20, 0, ctrlIndex, lc);
        }

        @Override void applyLines() throws IOException {
            ctrlOut(0x21, 0x22, (dtr ? 1 : 0) | (rts ? 2 : 0), ctrlIndex, null);
        }
    }

    // ---------------- Silicon Labs CP210x ----------------
    static class Cp210x extends UsbSerial {
        Cp210x(UsbDevice d) { super(d); }

        @Override void init() throws IOException {
            ctrlOut(0x41, 0x00, 1, 0, null);          // IFC_ENABLE
            ctrlOut(0x41, 0x03, 0x0800, 0, null);     // SET_LINE_CTL: 8N1
            setBaud(115200);
            applyLines();
        }

        @Override void setBaud(int baud) throws IOException {
            this.baud = baud;
            byte[] b = {(byte) baud, (byte) (baud >> 8), (byte) (baud >> 16), (byte) (baud >> 24)};
            ctrlOut(0x41, 0x1E, 0, 0, b);             // SET_BAUDRATE
        }

        @Override void applyFormat() throws IOException {
            // SET_LINE_CTL: data bits << 8 | parity << 4 | stop (0 = 1 bit, 2 = 2 bits)
            ctrlOut(0x41, 0x03, (8 << 8) | (parity << 4) | (stopBits == 2 ? 2 : 0), 0, null);
        }

        @Override void applyLines() throws IOException {
            ctrlOut(0x41, 0x07, (dtr ? 1 : 0) | (rts ? 2 : 0) | 0x0300, 0, null);   // SET_MHS
        }

        @Override void close() {
            try { if (conn != null) ctrlOut(0x41, 0x00, 0, 0, null); } catch (Exception ignored) {}
            super.close();
        }
    }

    // ---------------- WCH CH340 / CH341 ----------------
    static class Ch340 extends UsbSerial {
        Ch340(UsbDevice d) { super(d); }

        private void w(int req, int value, int index) throws IOException { ctrlOut(0x40, req, value, index, null); }

        @Override void init() throws IOException {
            byte[] v = new byte[2];
            conn.controlTransfer(0xC0, 0x5F, 0, 0, v, 2, 1000);
            w(0xA1, 0, 0);
            setBaud(115200);
            w(0x9A, 0x2518, 0x00C3);                  // 8N1
            w(0xA1, 0x501F, 0xD90A);
            setBaud(115200);
            applyLines();
        }

        @Override void applyFormat() throws IOException {
            int lcr = 0xC0 | 0x03;                    // rx + tx enable, 8 data bits
            if (parity != PARITY_NONE) lcr |= 0x08 | (parity == PARITY_EVEN ? 0x10 : 0);
            if (stopBits == 2) lcr |= 0x04;
            w(0x9A, 0x2518, lcr);
        }

        @Override void setBaud(int baud) throws IOException {
            this.baud = baud;
            long factor = 1532620800L / baud;
            int divisor = 3;
            while (factor > 0xFFF0 && divisor > 0) { factor >>= 3; divisor--; }
            factor = 0x10000 - factor;
            divisor |= 0x0080;
            w(0x9A, 0x1312, (int) ((factor & 0xFF00) | divisor));
            w(0x9A, 0x0F2C, (int) (factor & 0xFF));
        }

        @Override void applyLines() throws IOException {
            w(0xA4, ~((dtr ? 0x20 : 0) | (rts ? 0x40 : 0)) & 0xFFFF, 0);
        }
    }

    // ---------------- FTDI FT232R / FT230X and friends ----------------
    static class Ftdi extends UsbSerial {
        private final byte[] raw = new byte[16384];
        Ftdi(UsbDevice d) { super(d); }

        private void w(int req, int value, int index) throws IOException { ctrlOut(0x40, req, value, index, null); }

        @Override void init() throws IOException {
            w(0, 0, 1);                 // reset
            w(9, 1, 1);                 // latency timer 1 ms (snappier small packets)
            setBaud(115200);
            applyFormat();
            applyLines();
        }

        @Override void setBaud(int baud) throws IOException {
            this.baud = baud;
            int div = (int) ((3000000L * 8 + baud / 2) / baud);   // in 1/8 steps of a 3 MHz clock
            int[] code = {0, 3, 2, 4, 1, 5, 6, 7};
            int frac = code[div & 7], whole = div >> 3;
            if (whole == 1 && frac == 0) whole = 0;   // 3 Mbaud special case
            int value = (whole & 0x3FFF) | ((frac & 3) << 14);
            w(3, value, (frac >> 2) & 1);
        }

        @Override void applyFormat() throws IOException {
            w(4, 8 | (parity << 8) | (stopBits == 2 ? 2 << 11 : 0), 1);
        }

        @Override void applyLines() throws IOException {
            w(1, (dtr ? 1 : 0) | (rts ? 2 : 0) | 0x0300, 1);
        }

        /** FTDI puts 2 status bytes at the start of every USB packet: drop them. */
        @Override public int read(byte[] dst, int timeout) throws IOException {
            int n = conn.bulkTransfer(in, raw, Math.min(raw.length, dst.length), Math.max(timeout, 1));
            if (n <= 0) return 0;
            int mps = in.getMaxPacketSize(), o = 0;
            for (int p = 0; p < n; p += mps) {
                int len = Math.min(mps, n - p) - 2;
                if (len > 0) { System.arraycopy(raw, p + 2, dst, o, len); o += len; }
            }
            return o;
        }
    }
}
