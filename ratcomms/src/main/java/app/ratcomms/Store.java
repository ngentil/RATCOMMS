package app.ratcomms;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Groups and the boards in them, kept on this phone. Group keys are encrypted with a key that
 * lives in Android's keystore (it never leaves the phone's secure hardware).
 */
class Store {
    private static final String ALIAS = "retic-groups";   // keystore alias: never rename (keys live under it)
    private final SharedPreferences sp;

    Store(Context c) { sp = c.getSharedPreferences("retic", Context.MODE_PRIVATE); }

    JSONArray groups() {
        try { return new JSONArray(sp.getString("groups", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    void save(JSONArray g) { sp.edit().putString("groups", g.toString()).apply(); }

    JSONObject group(String id) {
        JSONArray g = groups();
        for (int i = 0; i < g.length(); i++) if (id.equals(g.optJSONObject(i).optString("id"))) return g.optJSONObject(i);
        return null;
    }

    void putGroup(JSONObject grp) {
        JSONArray g = groups(), out = new JSONArray();
        boolean done = false;
        for (int i = 0; i < g.length(); i++) {
            JSONObject x = g.optJSONObject(i);
            if (x.optString("id").equals(grp.optString("id"))) {
                // A group read before its separate keys were saved keeps them (they're only ever changed by putSec).
                if (!grp.has("sec") && x.has("sec")) try { grp.put("sec", x.get("sec")); } catch (Exception ignored) {}
                out.put(grp); done = true;
            } else out.put(x);
        }
        if (!done) out.put(grp);
        save(out);
    }

    void deleteGroup(String id) {
        JSONArray g = groups(), out = new JSONArray();
        for (int i = 0; i < g.length(); i++) if (!id.equals(g.optJSONObject(i).optString("id"))) out.put(g.optJSONObject(i));
        save(out);
    }

    /** New group: random 4-byte id and 32-byte key. */
    JSONObject newGroup(String name, boolean encrypt) throws Exception {
        SecureRandom r = new SecureRandom();
        byte[] id = new byte[4], key = new byte[32];
        r.nextBytes(id);
        r.nextBytes(key);
        JSONObject g = new JSONObject();
        g.put("id", EspLoader.hex(id, 0, 4));
        g.put("name", Groups.uniqueName(groups(), name, null));
        g.put("channel", 1);
        g.put("encrypt", encrypt);
        g.put("key", seal(EspLoader.hex(key, 0, 32)));
        if (encrypt) g.put("sep", true);   // separate keys for each TX-RX pair from the start (see Keys)
        g.put("boards", new JSONArray());
        putGroup(g);
        return g;
    }

    String key(JSONObject g) throws Exception { return open(g.getString("key")); }

    /** The group's separate keys (see Keys), unsealed. Empty when it has none yet. */
    JSONObject sec(JSONObject g) throws Exception {
        String s = g.optString("sec", "");
        return s.isEmpty() ? new JSONObject() : new JSONObject(open(s));
    }

    /** Saves a group's separate keys, sealed with this phone's keystore. */
    void putSec(String groupId, JSONObject sec) throws Exception {
        JSONObject g = group(groupId);
        if (g == null) throw new Exception("No such group");
        g.put("sec", seal(sec.toString()));
        putGroup(g);
    }

    /** Group that holds this node, or null. */
    JSONObject groupOf(String node) {
        JSONArray g = groups();
        for (int i = 0; i < g.length(); i++) if (boardIn(g.optJSONObject(i), node) != null) return g.optJSONObject(i);
        return null;
    }

    static JSONObject boardIn(JSONObject g, String node) {
        JSONArray b = g.optJSONArray("boards");
        if (b == null) return null;
        for (int i = 0; i < b.length(); i++) if (node.equals(b.optJSONObject(i).optString("node"))) return b.optJSONObject(i);
        return null;
    }

    /**
     * Puts a board in a group (and takes it out of any other group). A group it leaves with no boards in it is taken
     * away too, unless it has access cards saved.
     */
    void putBoard(String groupId, JSONObject board) throws Exception {
        String node = board.getString("node");
        JSONArray g = groups();
        java.util.Set<String> left = new java.util.HashSet<>();
        for (int i = 0; i < g.length(); i++) {
            JSONObject grp = g.getJSONObject(i);
            JSONArray b = grp.optJSONArray("boards"), nb = new JSONArray();
            if (b != null) for (int k = 0; k < b.length(); k++) {
                if (!node.equals(b.getJSONObject(k).optString("node"))) nb.put(b.get(k));
                else if (!grp.optString("id").equals(groupId)) left.add(grp.optString("id"));
            }
            if (grp.optString("id").equals(groupId)) nb.put(board);
            grp.put("boards", nb);
        }
        save(Groups.dropLeftBehind(g, left, groupId));
    }

    /** Renames a group on this phone only (boards know the group by its id). Returns the name it got. */
    String renameGroup(String id, String name) throws Exception {
        JSONObject g = group(id);
        if (g == null) throw new Exception("No such group");
        String n = Groups.uniqueName(groups(), name, id);
        g.put("name", n);
        putGroup(g);
        return n;
    }

    /** Clears the groups with no boards and no access cards. Returns how many went. */
    int clearEmpty() {
        JSONArray g = groups(), keep = Groups.withoutEmpty(g);
        save(keep);
        return g.length() - keep.length();
    }

    /** Numbers groups that share a name ("Motorcycle 2"). True if any changed. */
    boolean numberRepeats() {
        try {
            JSONArray g = groups();
            if (!Groups.numberRepeats(g)) return false;
            save(g);
            return true;
        } catch (Exception e) { return false; }
    }

    /** Takes a board out of every group on this phone. The groups themselves stay. */
    void removeBoard(String node) throws Exception {
        JSONArray g = groups();
        for (int i = 0; i < g.length(); i++) {
            JSONObject grp = g.getJSONObject(i);
            JSONArray b = grp.optJSONArray("boards"), nb = new JSONArray();
            if (b != null) for (int k = 0; k < b.length(); k++) if (!node.equals(b.getJSONObject(k).optString("node"))) nb.put(b.get(k));
            grp.put("boards", nb);
        }
        save(g);
    }

    /** All groups with their keys in the clear, for the encrypted backup only. */
    JSONArray exportPlain() throws Exception {
        JSONArray g = groups(), out = new JSONArray();
        for (int i = 0; i < g.length(); i++) {
            JSONObject x = new JSONObject(g.getJSONObject(i).toString());
            x.put("key", open(x.getString("key")));
            x.remove("sec");   // separate keys go beside the groups (exportSecrets), so older apps never store them unsealed
            out.put(x);
        }
        return out;
    }

    /** Each group's separate keys in the clear, by group id, for the encrypted backup only. */
    JSONObject exportSecrets() throws Exception {
        JSONArray g = groups();
        JSONObject out = new JSONObject();
        for (int i = 0; i < g.length(); i++) {
            JSONObject x = g.getJSONObject(i);
            if (!x.optString("sec", "").isEmpty()) out.put(x.optString("id"), sec(x));
        }
        return out;
    }

    /** Replaces all groups with ones from a backup (keys in the clear), sealing keys for this phone. */
    void importPlain(JSONArray plain, JSONObject secrets) throws Exception {
        JSONArray out = new JSONArray();
        for (int i = 0; i < plain.length(); i++) {
            JSONObject x = new JSONObject(plain.getJSONObject(i).toString());
            String k = x.getString("key");
            if (!k.matches("[0-9a-f]{64}")) throw new Exception("Backup has a broken group key");
            x.put("key", seal(k));
            x.remove("sec");
            JSONObject sc = secrets == null ? null : secrets.optJSONObject(x.optString("id"));
            if (sc != null) x.put("sec", seal(sc.toString()));
            out.put(x);
        }
        save(out);
    }

    // ---------- access cards (per group) ----------

    JSONArray cards(String groupId) {
        JSONObject g = group(groupId);
        JSONArray c = g == null ? null : g.optJSONArray("cards");
        return c == null ? new JSONArray() : c;
    }

    /** Adds (or renames) a card. uid = hex, as read by the phone or a Wiegand reader. */
    void putCard(String groupId, String uid, String name) throws Exception {
        JSONObject g = group(groupId);
        if (g == null) throw new Exception("No such group");
        JSONArray c = cards(groupId), out = new JSONArray();
        for (int i = 0; i < c.length(); i++) if (!uid.equalsIgnoreCase(c.getJSONObject(i).optString("uid"))) out.put(c.get(i));
        out.put(new JSONObject().put("uid", uid.toUpperCase()).put("name", name).put("added", System.currentTimeMillis()));
        g.put("cards", out);
        putGroup(g);
    }

    void removeCard(String groupId, String uid) throws Exception {
        JSONObject g = group(groupId);
        if (g == null) return;
        JSONArray c = cards(groupId), out = new JSONArray();
        for (int i = 0; i < c.length(); i++) if (!uid.equalsIgnoreCase(c.getJSONObject(i).optString("uid"))) out.put(c.get(i));
        g.put("cards", out);
        putGroup(g);
    }

    /** Name of a card by uid, or null. */
    String cardName(String groupId, String uid) {
        JSONArray c = cards(groupId);
        for (int i = 0; i < c.length(); i++)
            if (uid.equalsIgnoreCase(c.optJSONObject(i).optString("uid"))) return c.optJSONObject(i).optString("name");
        return null;
    }

    static JSONArray cardUids(JSONArray cards) {
        JSONArray a = new JSONArray();
        for (int i = 0; i < cards.length(); i++) a.put(cards.optJSONObject(i).optString("uid"));
        return a;
    }

    // ---------- keystore ----------

    private SecretKey ksKey() throws Exception {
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

    String seal(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, ksKey());
        byte[] iv = c.getIV(), ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, all, 0, iv.length);
        System.arraycopy(ct, 0, all, iv.length, ct.length);
        return Base64.encodeToString(all, Base64.NO_WRAP);
    }

    String open(String sealed) throws Exception {
        byte[] all = Base64.decode(sealed, Base64.NO_WRAP);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, ksKey(), new GCMParameterSpec(128, all, 0, 12));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }
}
