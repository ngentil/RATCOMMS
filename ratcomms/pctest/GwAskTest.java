package app.ratcomms;

import org.json.JSONObject;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;

/** The owner's yes: exactly the text the gateway checks (firmware/test/test_gwctl.cpp has the other end), and what's shown is what's signed. */
public class GwAskTest {
    static JSONObject q() throws Exception {
        return new JSONObject().put("id", "c14").put("gateway", "0000c001").put("nonce", "03030303030303030303030303030303").put("board", "Front").put("name", "Gate motor").put("on", true).put("who", "Claude").put("seconds", 60);
    }

    public static void main(String[] x) throws Exception {
        JSONObject q = q();
        assert GwAsk.text(q).equals("RatGW yes v1\n0000c001\n03030303030303030303030303030303\nFront\nGate motor\non\nClaude\n") : GwAsk.text(q);
        assert GwAsk.text(q().put("name", "Gate\nmotor")).equals(GwAsk.text(q)) : "a name can't add a line";
        assert GwAsk.title(q).equals("Switch Gate motor on?") && GwAsk.words(q, "Home").contains("Claude is asking, for Front at Home");
        assert GwAsk.ours(q, "0000c001") && !GwAsk.ours(q, "0000c002") && !GwAsk.ours(null, "0000c001") && !GwAsk.ours(q().put("nonce", ""), "0000c001") && !GwAsk.ours(q().put("name", ""), "0000c001");
        for (String w : new String[]{"Front Gate", "garage", "Door strike", "Maglock", "Arm alarm", "Roller shutter"}) assert GwAsk.mustAsk(w) : w;
        for (String w : new String[]{"Lights", "Farm lights", "Warm lamp", "Fan", "Pump"}) assert !GwAsk.mustAsk(w) : w;
        assert GwAsk.point(BigInteger.ONE, BigInteger.TEN).length() == 130 && GwAsk.point(BigInteger.ONE, BigInteger.TEN).startsWith("0400");
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair k = g.generateKeyPair();
        ECPublicKey p = (ECPublicKey) k.getPublic();
        java.security.Signature s = java.security.Signature.getInstance("SHA256withECDSA");
        s.initSign(k.getPrivate());
        s.update(GwAsk.text(q).getBytes("UTF-8"));
        String sig = Keys.hex(s.sign());
        assert sig.startsWith("30") && sig.length() <= 144;
        if (x.length > 0) System.out.println(GwAsk.point(p.getW().getAffineX(), p.getW().getAffineY()) + " " + sig);   // for test_gwctl: a Java phone's own yes
        String t = new JSONObject().put("cmd", "gw_control").put("owner", new JSONObject().put("token", Keys.random32())).toString();
        assert Trace.mask(t).contains("••••") && !Trace.mask(t).matches(".*[0-9a-f]{64}.*") : Trace.mask(t);
    }
}
