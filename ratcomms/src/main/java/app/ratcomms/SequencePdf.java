package app.ratcomms;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A one-page PDF of a switch sequence (the pairing sequence or Ghost Start): every step drawn as a card,
 * the time limits, the boards and the date. Written by hand (no library, no Android graphics), so the app
 * stays small. Optional password: standard PDF AES-256 encryption (ISO 32000-2, revision 6), which every
 * PDF reader understands. Plain Java, so it's tested on a PC.
 */
final class SequencePdf {
    private SequencePdf() {}

    static final class Step {
        String input;
        int presses, holdMs;
        boolean keep;
        Step(String input, int presses, int holdMs, boolean keep) {
            this.input = input; this.presses = presses; this.holdMs = holdMs; this.keep = keep;
        }
    }

    static final class Sheet {
        String brand = "Ratcomms", title = "Pairing sequence", what = "", site = "", boards = "", date = "";
        final List<String> whileOn = new ArrayList<>();
        final List<Step> steps = new ArrayList<>();
        int pressGapMs = 1500, stepGapMs = 4000, totalMs = 0;
        String warning = "Keep this somewhere safe. Anyone with this sheet and access to the switches can do the sequence.";
    }

    private static final float W = 595, H = 842;   // A4 in points

    static byte[] make(Sheet s, String password) throws Exception {
        String content = draw(s);
        boolean lock = password != null && !password.isEmpty();
        byte[] fileKey = new byte[32];
        if (lock) new SecureRandom().nextBytes(fileKey);
        byte[] stream = latin(content);
        if (lock) stream = aesCbc(fileKey, stream);

        ByteArrayOutputStream o = new ByteArrayOutputStream();
        List<Integer> at = new ArrayList<>();
        w(o, "%PDF-1.7\n%âãÏÓ\n");
        String[] objs = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> /Contents 4 0 R >>",
            null,  // content stream
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>",
        };
        byte[] id = new byte[16];
        new SecureRandom().nextBytes(id);
        String encrypt = lock ? encryptDict(password, fileKey) : null;
        int n = objs.length + (lock ? 1 : 0);
        for (int i = 0; i < objs.length; i++) {
            at.add(o.size());
            w(o, (i + 1) + " 0 obj\n");
            if (objs[i] != null) w(o, objs[i]);
            else {
                w(o, "<< /Length " + stream.length + " >>\nstream\n");
                o.write(stream);
                w(o, "\nendstream");
            }
            w(o, "\nendobj\n");
        }
        if (lock) {
            at.add(o.size());
            w(o, n + " 0 obj\n" + encrypt + "\nendobj\n");
        }
        int xref = o.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (n + 1) + "\n0000000000 65535 f \n");
        for (int a : at) x.append(String.format(Locale.US, "%010d 00000 n \n", a));
        x.append("trailer\n<< /Size ").append(n + 1).append(" /Root 1 0 R");
        if (lock) x.append(" /Encrypt ").append(n).append(" 0 R");
        x.append(" /ID [<").append(hex(id)).append("><").append(hex(id)).append(">] >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        w(o, x.toString());
        return o.toByteArray();
    }

    // ---------------- drawing ----------------

    private static final class Pen {
        final StringBuilder b = new StringBuilder();
        Pen fill(int rgb) { return op(rgb, "rg"); }
        Pen stroke(int rgb) { return op(rgb, "RG"); }
        private Pen op(int rgb, String o) {
            b.append(f(((rgb >> 16) & 255) / 255f)).append(' ').append(f(((rgb >> 8) & 255) / 255f)).append(' ')
                    .append(f((rgb & 255) / 255f)).append(' ').append(o).append('\n');
            return this;
        }
        Pen rect(float x, float y, float w, float h) { b.append(f(x)).append(' ').append(f(y)).append(' ').append(f(w)).append(' ').append(f(h)).append(" re f\n"); return this; }
        /** Rounded rectangle, filled. */
        Pen round(float x, float y, float w, float h, float r) {
            float k = 0.5523f * r;
            b.append(f(x + r)).append(' ').append(f(y)).append(" m\n");
            line(x + w - r, y); curve(x + w - r + k, y, x + w, y + r - k, x + w, y + r);
            line(x + w, y + h - r); curve(x + w, y + h - r + k, x + w - r + k, y + h, x + w - r, y + h);
            line(x + r, y + h); curve(x + r - k, y + h, x, y + h - r + k, x, y + h - r);
            line(x, y + r); curve(x, y + r - k, x + r - k, y, x + r, y);
            b.append("f\n");
            return this;
        }
        Pen circle(float cx, float cy, float r) { return round(cx - r, cy - r, 2 * r, 2 * r, r); }
        private void line(float x, float y) { b.append(f(x)).append(' ').append(f(y)).append(" l\n"); }
        private void curve(float a, float c, float d, float e, float g, float h) {
            b.append(f(a)).append(' ').append(f(c)).append(' ').append(f(d)).append(' ').append(f(e)).append(' ').append(f(g)).append(' ').append(f(h)).append(" c\n");
        }
        Pen text(float x, float y, float size, boolean bold, String s) {
            b.append("BT /").append(bold ? "F2 " : "F1 ").append(f(size)).append(" Tf ").append(f(x)).append(' ').append(f(y))
                    .append(" Td (").append(esc(s)).append(") Tj ET\n");
            return this;
        }
        Pen centred(float cx, float y, float size, boolean bold, String s) { return text(cx - width(s, size, bold) / 2, y, size, bold, s); }
        /** Wraps to `w` points; returns the y below the last line. */
        float para(float x, float y, float w, float size, boolean bold, float lead, String s) {
            for (String l : wrap(s, w, size, bold)) { text(x, y, size, bold, l); y -= lead; }
            return y;
        }
    }

    private static final int INK = 0x0A0A0B, PAPER = 0xFFFFFF, AMBER = 0xD9A35B, SOFT = 0xF4F1EC, LINE = 0xE2DDD5, DIM = 0x5E5B57, RED = 0xA5140C;

    private static String draw(Sheet s) {
        Pen p = new Pen();
        p.fill(PAPER).rect(0, 0, W, H);
        // Header band.
        p.fill(INK).rect(0, H - 150, W, 150);
        p.fill(AMBER).text(48, H - 58, 10, true, s.brand.toUpperCase(Locale.ROOT) + "   ·   " + s.what.toUpperCase(Locale.ROOT));
        p.fill(0xECE8E1).text(48, H - 96, 30, false, s.title);
        String sub = join(" · ", s.site, s.boards);
        if (!sub.isEmpty()) p.fill(0x8E8A84).text(48, H - 124, 11, false, sub);
        float y = H - 190;
        if (!s.whileOn.isEmpty()) {
            p.fill(DIM).text(48, y, 9, true, "THE WHOLE TIME");
            y -= 22;
            p.fill(SOFT).round(48, y - 14, W - 96, 34, 8);
            p.fill(INK).text(64, y, 12, true, String.join("  +  ", s.whileOn));
            y -= 46;
        }
        p.fill(DIM).text(48, y, 9, true, "STEPS, IN ORDER");
        y -= 16;
        int n = 0;
        for (Step st : s.steps) {
            n++;
            float h = 64, top = y, bot = top - h;
            if (bot < 190) {  // room for the limits and the warning
                p.fill(DIM).text(48, top - 14, 11, false, "... " + (s.steps.size() - n + 1) + " more steps: see the app.");
                y = top - 30;
                break;
            }
            p.fill(SOFT).round(48, bot, W - 96, h, 10);
            p.fill(AMBER).circle(80, bot + h / 2, 16);
            p.fill(INK).centred(80, bot + h / 2 - 6, 15, true, String.valueOf(n));
            p.fill(INK).text(110, bot + h / 2 + 6, 15, true, clip(st.input, 34));
            String act = st.presses > 0 ? "Press " + (st.presses == 1 ? "once" : st.presses == 2 ? "twice" : st.presses + " times")
                    : st.holdMs <= 0 ? "Press or hold (any length)" : "Hold for " + secs(st.holdMs);
            if (st.keep) act += ", then keep it held to the end";
            p.fill(DIM).text(110, bot + h / 2 - 12, 11, false, act);
            // The step as a picture on the right: dots per press, or a bar for a hold.
            float rx = W - 72;
            if (st.presses > 0) {
                int k = Math.min(st.presses, 8);
                for (int i = 0; i < k; i++) p.fill(INK).circle(rx - (k - 1 - i) * 16, bot + h / 2 + 6, 5);
                p.fill(DIM).centred(rx - (k - 1) * 8, bot + h / 2 - 16, 9, true, "×" + st.presses);
            } else {
                float bw = st.holdMs <= 0 ? 44 : Math.min(120, 24 + st.holdMs / 100f);
                p.fill(INK).round(rx - bw, bot + h / 2 + 1, bw, 10, 5);
                String sec = st.holdMs % 1000 == 0 ? String.valueOf(st.holdMs / 1000) : String.valueOf(st.holdMs / 100 / 10.0);
                p.fill(DIM).centred(rx - Math.max(bw, 60) / 2, bot + h / 2 - 16, 9, true, st.holdMs <= 0 ? "PRESS / HOLD" : "HOLD " + sec + " S");
            }
            if (st.keep) p.fill(AMBER).rect(48, bot + 8, 4, h - 16);
            y = bot - 10;
        }
        // Time limits.
        y -= 8;
        p.fill(DIM).text(48, y, 9, true, "TIME LIMITS");
        y -= 18;
        String lim = "Up to " + secs(s.pressGapMs) + " between presses  ·  up to " + secs(s.stepGapMs) + " to start the next step";
        if (s.totalMs > 0) lim += "  ·  the whole sequence within " + secs(s.totalMs);
        y = p.fill(INK).para(48, y, W - 96, 11, false, 15, lim + ". Too slow, or a wrong step: start again from step 1.");
        // Warning and date at the foot.
        p.fill(0xFBEAE8).round(48, 56, W - 96, 70, 10);
        p.fill(RED).rect(48, 64, 4, 54);
        p.fill(RED).text(64, 104, 11, true, "Keep this safe");
        p.fill(INK).para(64, 88, W - 136, 10, false, 13, s.warning);
        if (!s.date.isEmpty()) p.fill(DIM).text(48, 32, 9, false, "Written " + s.date);
        return p.b.toString();
    }

    static String secs(int ms) {
        String n = ms % 1000 == 0 ? String.valueOf(ms / 1000) : String.valueOf(ms / 100 / 10.0);
        return n + (ms == 1000 ? " second" : " seconds");
    }

    private static String join(String sep, String... parts) {
        StringBuilder b = new StringBuilder();
        for (String x : parts) if (x != null && !x.isEmpty()) b.append(b.length() > 0 ? sep : "").append(x);
        return b.toString();
    }

    private static String clip(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 1) + "…"; }

    // Helvetica widths (per 1000), enough for wrapping and centring.
    private static float width(String s, float size, boolean bold) {
        float w = 0;
        for (char c : s.toCharArray()) {
            if (c == ' ') w += 278;
            else if ("il.,:;'|!".indexOf(c) >= 0) w += 260;
            else if ("fjtrI()[]-".indexOf(c) >= 0) w += 333;
            else if (Character.isDigit(c)) w += 556;
            else if ("mwMW".indexOf(c) >= 0) w += 860;
            else if (Character.isUpperCase(c)) w += 690;
            else w += bold ? 600 : 556;
        }
        return w * size / 1000f;
    }

    private static List<String> wrap(String s, float w, float size, boolean bold) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            String t = line.length() == 0 ? word : line + " " + word;
            if (width(t, size, bold) > w && line.length() > 0) { out.add(line.toString()); line = new StringBuilder(word); }
            else { line.setLength(0); line.append(t); }
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    private static final Charset WIN = Charset.forName("windows-1252");

    /** A PDF string literal's inside, in the fonts' WinAnsi encoding (anything else becomes '?'). */
    private static String esc(String s) {
        byte[] b = s.getBytes(WIN);
        StringBuilder o = new StringBuilder();
        for (byte x : b) {
            int c = x & 255;
            if (c == '(' || c == ')' || c == '\\') o.append('\\').append((char) c);
            else if (c < 32 || c > 126) o.append(String.format(Locale.US, "\\%03o", c));
            else o.append((char) c);
        }
        return o.toString();
    }

    private static String f(float v) {
        if (v == Math.round(v)) return String.valueOf(Math.round(v));
        return String.format(Locale.US, "%.2f", v);
    }

    private static byte[] latin(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    private static void w(ByteArrayOutputStream o, String s) { byte[] b = latin(s); o.write(b, 0, b.length); }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.US, "%02X", x & 255));
        return s.toString();
    }

    // ---------------- AES-256 encryption (PDF 2.0 standard security handler, revision 6) ----------------

    private static String encryptDict(String password, byte[] key) throws Exception {
        byte[] pw = password.getBytes(StandardCharsets.UTF_8);
        if (pw.length > 127) pw = java.util.Arrays.copyOf(pw, 127);
        SecureRandom rnd = new SecureRandom();
        byte[] uv = new byte[8], uk = new byte[8], ov = new byte[8], ok = new byte[8], tail = new byte[4];
        rnd.nextBytes(uv); rnd.nextBytes(uk); rnd.nextBytes(ov); rnd.nextBytes(ok); rnd.nextBytes(tail);
        byte[] u = cat(hash2b(pw, uv, new byte[0]), uv, uk);
        byte[] ue = aesNoPad(hash2b(pw, uk, new byte[0]), key);
        // Same password for the owner: whoever can open it can print it.
        byte[] o = cat(hash2b(pw, ov, u), ov, ok);
        byte[] oe = aesNoPad(hash2b(pw, ok, u), key);
        int perm = -4;   // everything allowed
        byte[] pb = {(byte) perm, (byte) (perm >> 8), (byte) (perm >> 16), (byte) (perm >> 24), -1, -1, -1, -1, 'T', 'a', 'd', 'b', tail[0], tail[1], tail[2], tail[3]};
        Cipher ecb = Cipher.getInstance("AES/ECB/NoPadding");
        ecb.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
        byte[] perms = ecb.doFinal(pb);
        return "<< /Filter /Standard /V 5 /R 6 /Length 256 /P " + perm
                + " /CF << /StdCF << /AuthEvent /DocOpen /CFM /AESV3 /Length 32 >> >> /StmF /StdCF /StrF /StdCF"
                + " /U <" + hex(u) + "> /UE <" + hex(ue) + "> /O <" + hex(o) + "> /OE <" + hex(oe) + "> /Perms <" + hex(perms) + ">"
                + " /EncryptMetadata true >>";
    }

    /** ISO 32000-2 algorithm 2.B. */
    static byte[] hash2b(byte[] pw, byte[] salt, byte[] udata) throws Exception {
        byte[] k = MessageDigest.getInstance("SHA-256").digest(cat(pw, salt, udata));
        for (int i = 0; ; i++) {
            byte[] one = cat(pw, k, udata);
            byte[] k1 = new byte[one.length * 64];
            for (int r = 0; r < 64; r++) System.arraycopy(one, 0, k1, r * one.length, one.length);
            Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(java.util.Arrays.copyOf(k, 16), "AES"),
                    new IvParameterSpec(java.util.Arrays.copyOfRange(k, 16, 32)));
            byte[] e = c.doFinal(k1);
            int sum = 0;
            for (int j = 0; j < 16; j++) sum += e[j] & 255;
            String alg = sum % 3 == 0 ? "SHA-256" : sum % 3 == 1 ? "SHA-384" : "SHA-512";
            k = MessageDigest.getInstance(alg).digest(e);
            if (i >= 63 && (e[e.length - 1] & 255) <= i - 32) break;
        }
        return java.util.Arrays.copyOf(k, 32);
    }

    private static byte[] aesNoPad(byte[] key, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        return c.doFinal(data);
    }

    /** A stream encrypted the AESV3 way: a random 16-byte IV, then AES-256-CBC with PKCS#7 padding. */
    private static byte[] aesCbc(byte[] key, byte[] data) throws Exception {
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cat(iv, c.doFinal(data));
    }

    private static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] o = new byte[n];
        int at = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, o, at, p.length); at += p.length; }
        return o;
    }
}
