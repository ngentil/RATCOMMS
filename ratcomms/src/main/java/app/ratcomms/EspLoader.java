package app.ratcomms;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.zip.Deflater;

/**
 * Talks to the ESP32 ROM bootloader (the same protocol esptool uses) to write a flash image.
 * ROM only (no stub), compressed writes, MD5 check at the end.
 */
class EspLoader {
    interface Progress { void step(String what, int percent); }

    private static final int SYNC = 0x08, WRITE_REG = 0x09, READ_REG = 0x0A, SPI_SET_PARAMS = 0x0B, SPI_ATTACH = 0x0D,
            CHANGE_BAUD = 0x0F, DEFL_BEGIN = 0x10, DEFL_DATA = 0x11, DEFL_END = 0x12, FLASH_MD5 = 0x13,
            SECURITY_INFO = 0x14;
    private static final int BLOCK = 0x400;   // ROM write block size

    private final UsbSerial port;
    private final ByteArrayOutputStream rx = new ByteArrayOutputStream();
    private final byte[] tmp = new byte[16384];
    private byte[] pending = new byte[0];

    String chip = "?";
    int chipId = -1;

    EspLoader(UsbSerial p) { port = p; }

    // ---------- reset into the bootloader ----------

    private static void sleep(int ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    /** Tries the reset sequences that fit this USB chip until the ROM answers SYNC. */
    void connect(Progress pr) throws IOException {
        for (int attempt = 0; attempt < 8; attempt++) {
            pr.step("Waking the bootloader (try " + (attempt + 1) + ")", 0);
            Trace.log("esp", "reset into bootloader, try " + (attempt + 1) + (port.nativeUsb() || attempt % 2 == 1 ? " (usb-jtag sequence)" : " (classic DTR/RTS)"));
            if (port.nativeUsb() || attempt % 2 == 1) usbJtagReset(); else classicReset();
            sleep(200);
            drain();
            for (int s = 0; s < 4; s++) {
                if (sync()) {
                    Trace.log("esp", "SYNC ok");
                    detectChip();
                    Trace.log("esp", "chip " + chip + " (id " + chipId + ")");
                    return;
                }
            }
        }
        throw new IOException("The board didn't answer. Hold its BOOT button, tap RESET, let go of BOOT, then try again.");
    }

    private void classicReset() throws IOException {
        port.setLines(false, true);   // EN low
        sleep(100);
        port.setLines(true, false);   // IO0 low, EN high
        sleep(50);
        port.setLines(false, false);
    }

    private void usbJtagReset() throws IOException {
        port.setLines(false, false);
        sleep(100);
        port.setLines(true, false);
        sleep(100);
        port.setLines(false, true);
        sleep(100);
        port.setLines(false, false);
    }

    /** Restarts the chip into its new firmware. */
    void hardReset() throws IOException {
        Trace.log("esp", "hard reset via RTS");
        port.setLines(false, true);
        sleep(200);
        port.setLines(false, false);
        sleep(100);
    }

    /**
     * Is the chip sitting in its own installer (BOOT was low at power-up) instead of running firmware? Only asks: no
     * reset, and DTR/RTS don't move. A board that's running sees one line of rubbish and ignores it.
     */
    boolean inInstaller() throws IOException {
        drain();
        boolean yes = false;
        for (int i = 0; i < 3 && !yes; i++) yes = sync();
        Trace.log("esp", yes ? "the chip's installer answered: no firmware is running" : "the chip's installer didn't answer");
        if (!yes) { port.write(new byte[]{'\n'}, 1); drain(); }   // ends the rubbish line, so the next command is read cleanly
        return yes;
    }

    /**
     * Out of the installer and into the firmware. On an S3 the RTS reset keeps the BOOT pin's reading from power-up, so it
     * would land straight back in the installer: use the watchdog, which reads the pin again (as esptool does).
     */
    void leaveInstaller() throws IOException {
        drain();
        detectChip();
        if (chipId != 9) { hardReset(); return; }
        try { Trace.log("esp", "boot pins at power-up 0x" + Integer.toHexString(readReg(0x60004038))); } catch (IOException ignored) {}
        writeReg(0x6000812C, 0, 1);              // no forced installer after this reset
        writeReg(0x600080B0, 0x50D83AA1, -1);    // unlock the watchdog
        writeReg(0x6000809C, 2000, -1);          // how long until it fires
        Trace.log("esp", "restart with the watchdog");
        try {
            writeReg(0x60008098, (1 << 31) | (5 << 28) | (1 << 8) | 2, -1);
            writeReg(0x600080B0, 0, -1);
        } catch (IOException ignored) { /* already restarting */ }
        sleep(500);
    }

    private void writeReg(int addr, int value, int mask) throws IOException {
        byte[] d = new byte[16];
        put(d, 0, addr);
        put(d, 4, value);
        put(d, 8, mask);
        put(d, 12, 0);
        command(WRITE_REG, d, 0, 500);
    }

    private void drain() throws IOException {
        while (port.read(tmp, 30) > 0) { /* throw away */ }
        rx.reset();
        pending = new byte[0];
    }

    private boolean sync() throws IOException {
        byte[] d = new byte[36];
        d[0] = 0x07; d[1] = 0x07; d[2] = 0x12; d[3] = 0x20;
        for (int i = 4; i < 36; i++) d[i] = 0x55;
        try {
            command(SYNC, d, 0, 120);
            // The ROM answers SYNC several times: swallow the extra replies.
            long end = System.currentTimeMillis() + 120;
            while (System.currentTimeMillis() < end) if (readPacket(30) == null) break;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void detectChip() throws IOException {
        try {
            byte[] r = command(SECURITY_INFO, new byte[0], 0, 500);
            if (r.length >= 20) chipId = (r[12] & 0xFF) | (r[13] & 0xFF) << 8 | (r[14] & 0xFF) << 16 | (r[15] & 0xFF) << 24;
        } catch (IOException ignored) { /* the original ESP32 doesn't have this command */ }
        if (chipId < 0) {
            long magic = readReg(0x40001000) & 0xFFFFFFFFL;
            if (magic == 0x00F01D83L) chipId = 0;
            else if (magic == 0x000007C6L) chipId = 2;
            else if (magic == 0x9L) chipId = 9;
            else if (magic == 0x6921506FL || magic == 0x1B31506FL) chipId = 5;
        }
        switch (chipId) {
            case 0: chip = "ESP32"; break;
            case 2: chip = "ESP32-S2"; break;
            case 5: chip = "ESP32-C3"; break;
            case 9: chip = "ESP32-S3"; break;
            case 12: chip = "ESP32-C2"; break;
            case 13: chip = "ESP32-C6"; break;
            case 16: chip = "ESP32-H2"; break;
            case 23: chip = "ESP32-C5"; break;
            default: chip = "Unknown ESP (id " + chipId + ")";
        }
    }

    int readReg(int addr) throws IOException {
        command(READ_REG, le(addr), 0, 500);
        return lastValue;
    }

    // ---------- flashing ----------

    void changeBaud(int baud) throws IOException {
        if (port.nativeUsb()) return;   // the built-in USB has no real baud rate
        byte[] d = new byte[8];
        put(d, 0, baud);
        put(d, 4, 0);
        command(CHANGE_BAUD, d, 0, 500);
        Trace.log("esp", "CHANGE_BAUDRATE " + baud);
        port.setBaud(baud);
        sleep(50);
        drain();
    }

    /** Writes `image` at `offset`, then checks it with MD5. */
    void flash(byte[] image, int offset, int flashSize, Progress pr) throws IOException {
        write(image, offset, flashSize, pr);
        done();
    }

    /**
     * New firmware, keeping the board's settings: the app into the first slot, then the slot choice, so the board starts what
     * was just written. Without the second part a board last updated over Bluetooth would go on starting its other slot.
     * full: the whole image (from address 0); it holds both parts.
     */
    void update(byte[] full, int flashSize, Progress pr) throws IOException {
        write(java.util.Arrays.copyOfRange(full, APP, full.length), APP, flashSize, pr);
        write(java.util.Arrays.copyOfRange(full, SLOT_CHOICE, APP), SLOT_CHOICE, flashSize, (s, pc) -> {});
        done();
    }

    private static final int SLOT_CHOICE = 0xE000, APP = 0x10000;

    /** Only after the last part: on some chips this ends the installer. 1 = no restart, we do that ourselves. */
    private void done() throws IOException {
        command(DEFL_END, le(1), 0, 2000);
        Trace.log("esp", "FLASH_DEFL_END");
    }

    private void write(byte[] image, int offset, int flashSize, Progress pr) throws IOException {
        command(SPI_ATTACH, new byte[8], 0, 1000);
        byte[] p = new byte[24];
        put(p, 0, 0); put(p, 4, flashSize); put(p, 8, 64 * 1024); put(p, 12, 4096); put(p, 16, 256); put(p, 20, 0xFFFF);
        command(SPI_SET_PARAMS, p, 0, 1000);

        pr.step("Compressing", 0);
        Deflater df = new Deflater(9);
        df.setInput(image);
        df.finish();
        ByteArrayOutputStream zb = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        while (!df.finished()) zb.write(buf, 0, df.deflate(buf));
        df.end();
        byte[] z = zb.toByteArray();
        int blocks = (z.length + BLOCK - 1) / BLOCK;
        Trace.log("esp", "image " + image.length + " bytes → deflate " + z.length + " bytes, " + blocks + " blocks of " + BLOCK);

        pr.step("Erasing", 0);
        byte[] b = new byte[20];
        put(b, 0, image.length); put(b, 4, blocks); put(b, 8, BLOCK); put(b, 12, offset); put(b, 16, 0);
        int eraseMs = Math.max(10000, (int) (30000L * image.length / (1024 * 1024)) + 3000);
        Trace.log("esp", String.format("FLASH_DEFL_BEGIN offset 0x%X, erase %d bytes", offset, image.length));
        command(DEFL_BEGIN, b, 0, eraseMs);
        Trace.log("esp", "erase done");

        for (int i = 0; i < blocks; i++) {
            int len = Math.min(BLOCK, z.length - i * BLOCK);
            byte[] d = new byte[16 + len];
            put(d, 0, len); put(d, 4, i);
            System.arraycopy(z, i * BLOCK, d, 16, len);
            int ck = 0xEF;
            for (int k = 0; k < len; k++) ck ^= z[i * BLOCK + k] & 0xFF;
            IOException last = null;
            boolean ok = false;
            for (int t = 0; t < 3 && !ok; t++) {
                try { command(DEFL_DATA, d, ck, 10000); ok = true; } catch (IOException e) { last = e; }
            }
            if (!ok) throw last;
            if (i % 32 == 0 || i == blocks - 1) Trace.log("esp", String.format("FLASH_DEFL_DATA block %d/%d ok (checksum 0x%02X)", i + 1, blocks, ck));
            pr.step("Writing", (i + 1) * 100 / blocks);
        }

        pr.step("Checking", 100);
        byte[] m = new byte[16];
        put(m, 0, offset); put(m, 4, image.length);
        byte[] r = command(FLASH_MD5, m, 0, Math.max(8000, image.length / 1024 * 30));
        String got;
        if (r.length >= 32) got = new String(r, 0, 32, "US-ASCII").toLowerCase();
        else got = hex(r, 0, Math.min(16, r.length));
        String want;
        try {
            want = hex(MessageDigest.getInstance("MD5").digest(image), 0, 16);
        } catch (Exception e) { throw new IOException(e); }
        Trace.log("esp", "SPI_FLASH_MD5 module " + got + " · image " + want + (got.equals(want) ? " ✓" : " ✗"));
        if (!got.equals(want)) throw new IOException("Check failed: what's on the board doesn't match. Try again.");
    }

    // ---------- packets ----------

    private int lastValue;

    private byte[] command(int op, byte[] data, int checksum, int timeoutMs) throws IOException {
        byte[] pkt = new byte[8 + data.length];
        pkt[0] = 0; pkt[1] = (byte) op;
        pkt[2] = (byte) data.length; pkt[3] = (byte) (data.length >> 8);
        put(pkt, 4, checksum);
        System.arraycopy(data, 0, pkt, 8, data.length);
        byte[] slip = slip(pkt);
        port.write(slip, slip.length);
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) throw new IOException("No answer from the board (command " + op + ")");
            byte[] r = readPacket((int) left);
            if (r == null) continue;
            if (r.length < 8 || r[0] != 1 || (r[1] & 0xFF) != op) continue;   // stale reply
            int size = (r[2] & 0xFF) | (r[3] & 0xFF) << 8;
            lastValue = (r[4] & 0xFF) | (r[5] & 0xFF) << 8 | (r[6] & 0xFF) << 16 | (r[7] & 0xFF) << 24;
            byte[] body = new byte[Math.min(size, r.length - 8)];
            System.arraycopy(r, 8, body, 0, body.length);
            // ROM replies end with 4 status bytes (2 on the ESP8266-style loaders): first = failed
            int sl = body.length >= 4 ? 4 : body.length >= 2 ? 2 : 0;
            if (sl > 0 && body[body.length - sl] != 0 && op != SYNC)
                Trace.log("esp", "command 0x" + Integer.toHexString(op) + " refused, error 0x" + Integer.toHexString(body[body.length - sl + 1] & 0xFF));
            if (sl > 0 && body[body.length - sl] != 0)
                throw new IOException("The board refused command " + op + " (error 0x"
                        + Integer.toHexString(body[body.length - sl + 1] & 0xFF) + ")");
            byte[] payload = new byte[body.length - sl];
            System.arraycopy(body, 0, payload, 0, payload.length);
            return payload;
        }
    }

    /** Reads one SLIP frame, or null if none arrived in time. */
    private byte[] readPacket(int timeoutMs) throws IOException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            // look for a full frame in what we already have
            int start = -1;
            for (int i = 0; i < pending.length; i++) {
                if (pending[i] == (byte) 0xC0) {
                    if (start < 0) start = i;
                    else if (i == start + 1) start = i;   // empty frame: treat as a new start
                    else {
                        byte[] frame = unslip(pending, start + 1, i);
                        byte[] rest = new byte[pending.length - i - 1];
                        System.arraycopy(pending, i + 1, rest, 0, rest.length);
                        pending = rest;
                        return frame;
                    }
                }
            }
            if (start > 0) {   // drop junk before a frame start
                byte[] rest = new byte[pending.length - start];
                System.arraycopy(pending, start, rest, 0, rest.length);
                pending = rest;
            } else if (start < 0) {
                pending = new byte[0];
            }
            long left = end - System.currentTimeMillis();
            if (left <= 0) return null;
            int n = port.read(tmp, (int) Math.min(left, 200));
            if (n > 0) {
                byte[] p = new byte[pending.length + n];
                System.arraycopy(pending, 0, p, 0, pending.length);
                System.arraycopy(tmp, 0, p, pending.length, n);
                pending = p;
            }
        }
    }

    private static byte[] slip(byte[] d) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(d.length + 16);
        o.write(0xC0);
        for (byte b : d) {
            if (b == (byte) 0xC0) { o.write(0xDB); o.write(0xDC); }
            else if (b == (byte) 0xDB) { o.write(0xDB); o.write(0xDD); }
            else o.write(b);
        }
        o.write(0xC0);
        return o.toByteArray();
    }

    private static byte[] unslip(byte[] d, int from, int to) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(to - from);
        for (int i = from; i < to; i++) {
            if (d[i] == (byte) 0xDB && i + 1 < to) {
                i++;
                o.write(d[i] == (byte) 0xDC ? 0xC0 : d[i] == (byte) 0xDD ? 0xDB : d[i]);
            } else o.write(d[i]);
        }
        return o.toByteArray();
    }

    private static byte[] le(int v) { byte[] b = new byte[4]; put(b, 0, v); return b; }

    private static void put(byte[] b, int off, int v) {
        b[off] = (byte) v; b[off + 1] = (byte) (v >> 8); b[off + 2] = (byte) (v >> 16); b[off + 3] = (byte) (v >> 24);
    }

    static String hex(byte[] b, int off, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = off; i < off + len; i++) s.append(String.format("%02x", b[i] & 0xFF));
        return s.toString();
    }
}
