package app.ratwire.ride;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** The vehicles this phone is paired with. Each one's secret is sealed with an Android Keystore key. */
final class Bikes {
    private static final String ALIAS = "ratwire-ride";
    private final SharedPreferences p;

    Bikes(Context c) { p = c.getSharedPreferences("bikes", Context.MODE_PRIVATE); }

    JSONArray all() {
        try { return new JSONArray(p.getString("list", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    void add(String node, String name, String pid, byte[] secret) throws Exception {
        JSONArray a = all(), out = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (!node.equals(a.getJSONObject(i).optString("node"))) out.put(a.get(i));
        out.put(new JSONObject().put("node", node).put("name", name).put("pid", pid).put("secret", seal(Hex.of(secret))));
        p.edit().putString("list", out.toString()).apply();
    }

    void remove(String node) {
        JSONArray a = all(), out = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (!node.equals(a.optJSONObject(i).optString("node"))) out.put(a.opt(i));
        p.edit().putString("list", out.toString()).apply();
    }

    JSONObject get(String node) {
        JSONArray a = all();
        for (int i = 0; i < a.length(); i++) if (node.equals(a.optJSONObject(i).optString("node"))) return a.optJSONObject(i);
        return null;
    }

    byte[] secret(JSONObject bike) throws Exception { return Hex.from(open(bike.getString("secret"))); }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return kg.generateKey();
    }

    private String seal(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV(), ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, all, 0, iv.length);
        System.arraycopy(ct, 0, all, iv.length, ct.length);
        return Base64.encodeToString(all, Base64.NO_WRAP);
    }

    private String open(String sealed) throws Exception {
        byte[] all = Base64.decode(sealed, Base64.NO_WRAP);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, 12));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }
}
