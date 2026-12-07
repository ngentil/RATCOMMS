package app.ratcomms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Modbus RTU: CRC, frame finding in a raw byte stream, and a "learner" that pairs requests
 * with replies to build a live table of every device and register seen on the bus.
 * Pure Java (no Android) so it can be tested on a PC.
 */
final class Modbus {
    private Modbus() {}

    static int crc(byte[] b, int off, int len) {
        int c = 0xFFFF;
        for (int i = off; i < off + len; i++) {
            c ^= b[i] & 0xFF;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ 0xA001 : c >>> 1;
        }
        return c;
    }

    static boolean crcOk(byte[] b, int off, int len) {
        if (len < 4) return false;
        int c = crc(b, off, len - 2);
        return (b[off + len - 2] & 0xFF) == (c & 0xFF) && (b[off + len - 1] & 0xFF) == (c >>> 8);
    }

    /** Builds a request frame with its CRC. */
    static byte[] request(int addr, int fn, int start, int countOrValue) {
        byte[] f = new byte[8];
        f[0] = (byte) addr; f[1] = (byte) fn;
        f[2] = (byte) (start >> 8); f[3] = (byte) start;
        f[4] = (byte) (countOrValue >> 8); f[5] = (byte) countOrValue;
        int c = crc(f, 0, 6);
        f[6] = (byte) c; f[7] = (byte) (c >>> 8);
        return f;
    }

    /** One frame found on the wire. */
    static final class Frame {
        final byte[] b;
        Frame(byte[] b) { this.b = b; }
        int addr() { return b[0] & 0xFF; }
        int fn() { return b[1] & 0x7F; }
        boolean exception() { return (b[1] & 0x80) != 0; }
        int u16(int i) { return (b[i] & 0xFF) << 8 | (b[i + 1] & 0xFF); }
        String hex() {
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(String.format("%02X ", x & 0xFF));
            return s.toString().trim();
        }
    }

    /** Lengths a frame starting at `o` could have, given what we know of Modbus functions. */
    private static int[] candidates(byte[] b, int o, int n) {
        int fn = b[o + 1] & 0xFF;
        List<Integer> l = new ArrayList<>();
        if ((fn & 0x80) != 0) { l.add(5); }
        else switch (fn) {
            case 1: case 2: case 3: case 4:
                l.add(8);                                        // request
                if (n > 2) l.add(5 + (b[o + 2] & 0xFF));         // reply: addr fn count data crc
                break;
            case 5: case 6: case 8:
                l.add(8);
                break;
            case 15: case 16:
                l.add(8);                                        // reply
                if (n > 6) l.add(9 + (b[o + 6] & 0xFF));         // request: ... bytecount data crc
                break;
            case 23:
                if (n > 2) l.add(5 + (b[o + 2] & 0xFF));
                if (n > 10) l.add(13 + (b[o + 10] & 0xFF));
                break;
            default:
                for (int k = 4; k <= Math.min(n, 256); k++) l.add(k);
        }
        int[] r = new int[l.size()];
        for (int i = 0; i < r.length; i++) r[i] = l.get(i);
        return r;
    }

    /** Finds frames in a byte stream. Keeps unparsed tail bytes for the next call. */
    static final class Splitter {
        private byte[] buf = new byte[0];
        long junk;   // bytes that never formed a frame (a sign of the wrong baud or parity)

        List<Frame> feed(byte[] in, int len) {
            byte[] b = new byte[buf.length + len];
            System.arraycopy(buf, 0, b, 0, buf.length);
            System.arraycopy(in, 0, b, buf.length, len);
            List<Frame> out = new ArrayList<>();
            int o = 0;
            while (b.length - o >= 4) {
                int n = b.length - o;
                int addr = b[o] & 0xFF;
                boolean found = false, maybeLater = false;
                if (addr >= 1 && addr <= 247) {
                    for (int L : candidates(b, o, n)) {
                        if (L > 256 || L < 4) continue;
                        if (L > n) { maybeLater = true; continue; }
                        if (crcOk(b, o, L)) {
                            byte[] f = new byte[L];
                            System.arraycopy(b, o, f, 0, L);
                            out.add(new Frame(f));
                            o += L;
                            found = true;
                            break;
                        }
                    }
                }
                if (found) continue;
                if (maybeLater && n < 260) break;   // wait for more bytes
                o++;
                junk++;
            }
            buf = new byte[b.length - o];
            System.arraycopy(b, o, buf, 0, buf.length);
            if (buf.length > 1024) { junk += buf.length; buf = new byte[0]; }
            return out;
        }

        void reset() { buf = new byte[0]; junk = 0; }
    }

    // ---------------- learner ----------------

    static final String[] TABLE = {"", "Coil", "Input", "Holding", "Input reg"};

    /** One register (or coil) seen on the bus. */
    static final class Reg {
        int value = -1, changes;
        long changedAt, seenAt;
    }

    static final class Device {
        final int addr;
        long frames, exceptions, lastSeen;
        final TreeMap<Integer, Reg> regs = new TreeMap<>();   // key = table * 100000 + register
        Device(int a) { addr = a; }
    }

    /** Pairs requests with replies and records register values. */
    static final class Learner {
        final Map<Integer, Device> devices = new TreeMap<>();
        long frames, requests, replies;
        private Frame lastReq;
        final List<String> log = new ArrayList<>();

        Device device(int addr) {
            Device d = devices.get(addr);
            if (d == null) devices.put(addr, d = new Device(addr));
            return d;
        }

        void add(Frame f, long now) {
            frames++;
            Device d = device(f.addr());
            d.frames++;
            d.lastSeen = now;
            int fn = f.fn();
            if (f.exception()) { d.exceptions++; lastReq = null; note(now, f, "error reply, code " + (f.b[2] & 0xFF)); return; }
            Frame req = lastReq;
            if (fn >= 1 && fn <= 4) {
                if (req != null && req.addr() == f.addr() && req.fn() == fn && isReplyTo(req, f)) {
                    replies++;
                    int start = req.u16(2), count = req.u16(4);
                    if (fn <= 2) {
                        for (int i = 0; i < count; i++) put(d, fn, start + i, (f.b[3 + i / 8] >> (i % 8)) & 1, now);
                    } else {
                        for (int i = 0; i < count; i++) put(d, fn, start + i, f.u16(3 + 2 * i), now);
                    }
                    lastReq = null;
                } else if (f.b.length == 8) {
                    requests++;
                    lastReq = f;
                }
                return;
            }
            if (fn == 5 || fn == 6) {   // single write (request and echo look the same)
                put(d, fn == 5 ? 1 : 3, f.u16(2), fn == 5 ? (f.u16(4) == 0xFF00 ? 1 : 0) : f.u16(4), now);
                note(now, f, (fn == 5 ? "write coil " : "write register ") + f.u16(2) + " = " + f.u16(4));
                lastReq = null;
                return;
            }
            if (fn == 15 || fn == 16) {
                if (f.b.length > 8 && fn == 16) {
                    int start = f.u16(2), count = f.u16(4);
                    for (int i = 0; i < count && 7 + 2 * i + 1 < f.b.length - 2; i++) put(d, 3, start + i, f.u16(7 + 2 * i), now);
                }
                note(now, f, "write " + f.u16(4) + " from " + f.u16(2));
                lastReq = null;
                return;
            }
            lastReq = null;
        }

        /** A read reply carries exactly the bytes the request asked for. */
        static boolean isReplyTo(Frame req, Frame f) {
            int bc = f.b[2] & 0xFF, count = req.u16(4);
            if (f.b.length != 5 + bc) return false;
            return req.fn() <= 2 ? bc == (count + 7) / 8 : bc == 2 * count;
        }

        private void put(Device d, int table, int reg, int value, long now) {
            int key = table * 100000 + reg;
            Reg r = d.regs.get(key);
            if (r == null) { d.regs.put(key, r = new Reg()); r.value = value; r.changedAt = 0; }
            else if (r.value != value) { r.value = value; r.changes++; r.changedAt = now; }
            r.seenAt = now;
        }

        private void note(long now, Frame f, String what) {
            log.add(0, "Device " + f.addr() + ": " + what);
            while (log.size() > 30) log.remove(log.size() - 1);
        }

        void clear() { devices.clear(); frames = requests = replies = 0; lastReq = null; log.clear(); }
    }

    static String regName(int key) {
        int table = key / 100000, reg = key % 100000;
        // Classic numbering: coils 00001, inputs 10001, input regs 30001, holding 40001
        int base = table == 1 ? 1 : table == 2 ? 10001 : table == 4 ? 30001 : 40001;
        return TABLE[table] + " " + (base + reg) + "  (" + reg + ")";
    }

    static final Map<String, int[]> SPEEDS = new LinkedHashMap<>();
    static {
        // baud, parity (0 none, 2 even, 1 odd), stop bits
        SPEEDS.put("9600 8N1", new int[]{9600, 0, 1});
        SPEEDS.put("9600 8E1", new int[]{9600, 2, 1});
        SPEEDS.put("19200 8E1", new int[]{19200, 2, 1});
        SPEEDS.put("19200 8N1", new int[]{19200, 0, 1});
        SPEEDS.put("38400 8N1", new int[]{38400, 0, 1});
        SPEEDS.put("115200 8N1", new int[]{115200, 0, 1});
        SPEEDS.put("4800 8N1", new int[]{4800, 0, 1});
        SPEEDS.put("9600 8N2", new int[]{9600, 0, 2});
        SPEEDS.put("57600 8N1", new int[]{57600, 0, 1});
        SPEEDS.put("9600 8O1", new int[]{9600, 1, 1});
        SPEEDS.put("2400 8N1", new int[]{2400, 0, 1});
    }
}
