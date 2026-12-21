package app.ratcomms;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Phone end of the Bluetooth claim handshake for a board with no group yet. Same maths as the
 * firmware's src/claim.cpp (see its header): ECDH P-256, SHA-256 key, AES-256-GCM both ways.
 */
final class Claim {
    static final String[] COLOURS = {"red", "green", "blue", "yellow", "cyan", "purple"};

    private final PrivateKey priv;
    final byte[] pub;          // ours, 65 bytes uncompressed
    private byte[] key;
    private long tx, rx;

    private Claim(PrivateKey priv, byte[] pub) { this.priv = priv; this.pub = pub; }

    static Claim start() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        ECPoint w = ((ECPublicKey) kp.getPublic()).getW();
        byte[] p = new byte[65];
        p[0] = 4;
        fixed(w.getAffineX(), p, 1);
        fixed(w.getAffineY(), p, 33);
        return new Claim(kp.getPrivate(), p);
    }

    /** For the test: a known private key and its public key. */
    static Claim known(PrivateKey priv, byte[] pub) { return new Claim(priv, pub); }

    static ECParameterSpec p256() throws Exception {
        AlgorithmParameters ap = AlgorithmParameters.getInstance("EC");
        ap.init(new ECGenParameterSpec("secp256r1"));
        return ap.getParameterSpec(ECParameterSpec.class);
    }

    private static void fixed(BigInteger v, byte[] out, int at) {
        byte[] b = v.toByteArray();
        int n = Math.min(b.length, 32);
        System.arraycopy(b, b.length - n, out, at + 32 - n, n);
    }

    /** Finishes the handshake with the board's public key. */
    void finish(byte[] boardPub) throws Exception {
        if (boardPub.length != 65 || boardPub[0] != 4) throw new Exception("The board sent a bad key");
        BigInteger x = new BigInteger(1, java.util.Arrays.copyOfRange(boardPub, 1, 33));
        BigInteger y = new BigInteger(1, java.util.Arrays.copyOfRange(boardPub, 33, 65));
        PublicKey bp = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), p256()));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(priv);
        ka.doPhase(bp, true);
        byte[] z = ka.generateSecret();
        if (z.length != 32) {   // keep exactly 32 bytes, big-endian
            byte[] f = new byte[32];
            fixed(new BigInteger(1, z), f, 0);
            z = f;
        }
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        h.update("ratcomms-claim-1".getBytes(StandardCharsets.US_ASCII));
        h.update(z);
        h.update(pub);
        h.update(boardPub);
        key = h.digest();
        java.util.Arrays.fill(z, (byte) 0);
        tx = rx = 0;
    }

    /** 0-5: the check colour (index into COLOURS). */
    int colour() throws Exception {
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        h.update("ratcomms-sas".getBytes(StandardCharsets.US_ASCII));
        h.update(key);
        return (h.digest()[0] & 0xFF) % 6;
    }

    /** Login proof for a phone paired with a vehicle: HMAC-SHA256(secret, "ratwire-ride-1" || session key). Must match the firmware. */
    byte[] proof(byte[] secret) throws Exception {
        javax.crypto.Mac m = javax.crypto.Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(secret, "HmacSHA256"));
        m.update("ratwire-ride-1".getBytes(StandardCharsets.US_ASCII));
        m.update(key);
        return m.doFinal();
    }

    private static byte[] nonce(char dir, long ctr) {
        byte[] n = new byte[12];
        n[0] = (byte) dir;
        n[8] = (byte) (ctr >> 24);
        n[9] = (byte) (ctr >> 16);
        n[10] = (byte) (ctr >> 8);
        n[11] = (byte) ctr;
        return n;
    }

    synchronized byte[] seal(String plain) throws Exception {
        if (key == null || tx >= 0xFFFFFFFFL) throw new Exception("No secure session");
        byte[] n = nonce('P', ++tx);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, n));
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[12 + ct.length];
        System.arraycopy(n, 0, out, 0, 12);
        System.arraycopy(ct, 0, out, 12, ct.length);
        return out;
    }

    /** Opens a sealed reply from the board. Throws if forged, replayed or out of order. */
    synchronized String open(byte[] in) throws Exception {
        if (key == null || in.length < 28 || in[0] != 'B') throw new Exception("Bad secure reply");
        for (int i = 1; i < 8; i++) if (in[i] != 0) throw new Exception("Bad secure reply");
        long ctr = ((in[8] & 0xFFL) << 24) | ((in[9] & 0xFFL) << 16) | ((in[10] & 0xFFL) << 8) | (in[11] & 0xFFL);
        if (ctr <= rx) throw new Exception("Old secure reply");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, java.util.Arrays.copyOf(in, 12)));
        byte[] pt = c.doFinal(in, 12, in.length - 12);
        rx = ctr;
        return new String(pt, StandardCharsets.UTF_8);
    }
}
