package app.ratcomms;

import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.URL;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * This phone as the owner's (item 57 round B). While the app is open it looks on the owner's server for a question, shows it, and signs a yes with
 * a key that never leaves the phone and needs the fingerprint or screen lock each time. The gateway checks that signature itself.
 */
final class OwnerPhone {
    private static final String ALIAS = "ratgw_owner";
    static final int REQ_LOCK = 7431;

    interface Done { void done(String signatureHex, String why); }

    private final MainActivity a;
    private final SharedPreferences sp;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean open;
    private Thread worker;
    private AlertDialog box;
    private String shown = "";      // the question on screen, or the last one answered
    private Runnable afterLock;     // older phones: what to do once the screen lock is passed

    OwnerPhone(MainActivity a) {
        this.a = a;
        sp = a.getSharedPreferences("owner", Context.MODE_PRIVATE);
    }

    // ---------- the key ----------

    static boolean locked(Context c) {
        KeyguardManager k = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return k != null && k.isDeviceSecure();
    }

    private static PrivateKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return (PrivateKey) ks.getKey(ALIAS, null);
    }

    /** This phone's public key, made the first time. */
    static String point() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).setUserAuthenticationRequired(true);
            if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);   // each and every time
            else b.setUserAuthenticationValidityDurationSeconds(5);
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            g.initialize(b.build());
            g.generateKeyPair();
        }
        ECPublicKey p = (ECPublicKey) ks.getCertificate(ALIAS).getPublicKey();
        return GwAsk.point(p.getW().getAffineX(), p.getW().getAffineY());
    }

    /** Fingerprint or screen lock, then signs. On the UI thread; so is the answer. */
    private void sign(final String title, final String text, final Done d) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                final Signature s = Signature.getInstance("SHA256withECDSA");
                s.initSign(key());
                new BiometricPrompt.Builder(a).setTitle(title).setSubtitle("Yes, this one time")
                        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                        .authenticate(new BiometricPrompt.CryptoObject(s), new CancellationSignal(), a.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                                try {
                                    Signature x = r.getCryptoObject().getSignature();
                                    x.update(text.getBytes("UTF-8"));
                                    d.done(Keys.hex(x.sign()), null);
                                } catch (Exception e) { d.done(null, "Couldn't sign it: " + e.getMessage()); }
                            }
                            @Override public void onAuthenticationError(int code, CharSequence msg) { d.done(null, "Not sent: " + msg); }
                        });
                return;
            }
            KeyguardManager k = (KeyguardManager) a.getSystemService(Context.KEYGUARD_SERVICE);
            afterLock = () -> {
                try {
                    Signature s = Signature.getInstance("SHA256withECDSA");
                    s.initSign(key());
                    s.update(text.getBytes("UTF-8"));
                    d.done(Keys.hex(s.sign()), null);
                } catch (Exception e) { d.done(null, "Couldn't sign it: " + e.getMessage()); }
            };
            a.startActivityForResult(k.createConfirmDeviceCredentialIntent(title, "Yes, this one time"), REQ_LOCK);
        } catch (Exception e) { d.done(null, "This phone's key can't be used any more. Set this phone up as the owner's again, at the gateway."); }
    }

    void lockAnswered(boolean ok) {
        Runnable r = afterLock;
        afterLock = null;
        if (ok && r != null) r.run();
        else a.toastPage("Not sent.");
    }

    // ---------- the sites this phone answers for ----------

    private JSONArray sites() {
        try { return new JSONArray(a.store.open(sp.getString("sites", ""))); } catch (Exception e) { return new JSONArray(); }
    }

    boolean any() { return sp.contains("sites"); }

    /** {"gw","site","to","pin","token"}: replaces the one for the same gateway. */
    void add(JSONObject s) throws Exception {
        JSONArray l = sites(), n = new JSONArray();
        for (int i = 0; i < l.length(); i++) if (!l.optJSONObject(i).optString("gw").equals(s.optString("gw"))) n.put(l.get(i));
        n.put(s);
        sp.edit().putString("sites", a.store.seal(n.toString())).apply();
        start();
    }

    void forget(String gw) {
        try {
            JSONArray l = sites(), n = new JSONArray();
            for (int i = 0; i < l.length(); i++) if (!l.optJSONObject(i).optString("gw").equals(gw)) n.put(l.get(i));
            if (n.length() == 0) sp.edit().remove("sites").apply();
            else sp.edit().putString("sites", a.store.seal(n.toString())).apply();
        } catch (Exception ignored) {}
    }

    // ---------- looking for a question, while the app is open ----------

    void start() {
        open = true;
        if (worker != null && worker.isAlive() || !any()) return;
        worker = new Thread(() -> {
            while (open) {
                JSONArray l = sites();
                if (l.length() == 0) return;
                for (int i = 0; i < l.length() && open; i++) {
                    final JSONObject s = l.optJSONObject(i);
                    try {
                        final JSONObject q = ask(s, "/owner/ask", null).optJSONObject("ask");
                        if (GwAsk.ours(q, s.optString("gw"))) ui.post(() -> show(s, q));
                    } catch (Exception ignored) {}   // not reachable from here, or control is off: nothing to say
                }
                try { Thread.sleep(2500); } catch (InterruptedException e) { return; }
            }
        });
        worker.start();
    }

    void stop() {
        open = false;
        if (worker != null) worker.interrupt();
        worker = null;
    }

    private void show(final JSONObject s, final JSONObject q) {
        if (!open || a.busy || a.isFinishing() || q.optString("id").equals(shown) || box != null && box.isShowing()) return;
        shown = q.optString("id");
        box = new AlertDialog.Builder(a).setTitle(GwAsk.title(q)).setMessage(GwAsk.words(q, s.optString("site"))).setCancelable(false)
                .setPositiveButton("Yes", (d, w) -> sign(GwAsk.title(q), GwAsk.text(q), (sig, why) -> { if (sig == null) a.toastPage(why); else send(s, q, true, sig); }))
                .setNegativeButton("No", (d, w) -> send(s, q, false, "")).show();
        final AlertDialog b = box;
        ui.postDelayed(() -> { if (b.isShowing()) { b.dismiss(); a.toastPage("That request ran out. Nothing was switched."); } }, Math.max(1, Math.min(60, q.optInt("seconds", 60))) * 1000L);
    }

    private void send(final JSONObject s, final JSONObject q, final boolean yes, final String sig) {
        new Thread(() -> {
            String m;
            try {
                JSONObject r = ask(s, "/owner/answer", new JSONObject().put("id", q.optString("id")).put("yes", yes).put("sig", sig));
                m = r.optBoolean("done") ? q.optString("name") + ": done." : r.has("error") ? r.optString("error") : q.optString("name") + ": " + r.optString("text");
            } catch (Exception e) { m = "Couldn't reach the server, so nothing was switched."; }
            final String fm = m;
            ui.post(() -> a.toastPage(fm));
        }).start();
    }

    /** One question to the owner's server: only the one whose certificate the gateway was set up with, or a normal certificate for its web address. */
    private static JSONObject ask(JSONObject s, String path, JSONObject body) throws Exception {
        HttpsURLConnection c = (HttpsURLConnection) new URL(s.getString("to") + path).openConnection();
        final String pin = s.optString("pin");
        if (!pin.isEmpty()) {
            SSLContext x = SSLContext.getInstance("TLS");
            x.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] ch, String t) throws CertificateException { throw new CertificateException("no"); }
                @Override public void checkServerTrusted(X509Certificate[] ch, String t) throws CertificateException {
                    try {
                        if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(ch[0].getEncoded()), Keys.unhex(pin))) throw new CertificateException("another server");
                    } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
                }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            c.setSSLSocketFactory(x.getSocketFactory());
            c.setHostnameVerifier((h, ses) -> true);   // its own certificate has no address in it: the fingerprint above already decided
        }
        c.setConnectTimeout(4000);
        c.setReadTimeout(12000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Authorization", "Bearer " + s.getString("token"));
        try {
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.getOutputStream().write(body.toString().getBytes("UTF-8"));
            }
            InputStream in = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
            if (in == null) return new JSONObject();
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; o.size() < 65536 && (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return new JSONObject(o.toString("UTF-8"));
        } finally { c.disconnect(); }
    }
}
