package app.ratcomms;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypted backup of all groups (names, boards, keys) to one file in a GitHub repo.
 *
 * The file is AES-256-GCM encrypted with a key made from a 12-word recovery phrase (BIP39 words,
 * PBKDF2-SHA256, 210 000 rounds, random salt). GitHub only ever sees ciphertext. The phrase is
 * kept on this phone sealed by the Android keystore so backups can run by themselves; on a new
 * phone the phrase is what restores everything.
 */
final class Backup {
    static final String DEFAULT_REPO = Product.BACKUP_REPO, PATH = Product.BACKUP_PATH,
            OLD_PATH = Product.BACKUP_OLD_PATH;   // backups made before Dec 2026: still restored
    private static final int ITER = 210_000;

    private final Context c;
    private final Store store;
    private final SharedPreferences sp;

    Backup(Context c, Store store) {
        this.c = c.getApplicationContext();
        this.store = store;
        sp = c.getSharedPreferences("backup", Context.MODE_PRIVATE);
    }

    boolean ready() { return sp.contains("phrase") && sp.contains("token"); }
    String repo() { return sp.getString("repo", DEFAULT_REPO); }
    long last() { return sp.getLong("last", 0); }
    String lastError() { return sp.getString("error", ""); }

    String token() {
        try { return sp.contains("token") ? store.open(sp.getString("token", "")) : ""; } catch (Exception e) { return ""; }
    }

    void setAccess(String repo, String token) throws Exception {
        sp.edit().putString("repo", repo.trim()).putString("token", store.seal(token.trim())).apply();
    }

    /** The recovery phrase on this phone, or null if none yet. */
    String phrase() {
        try { return sp.contains("phrase") ? store.open(sp.getString("phrase", "")) : null; } catch (Exception e) { return null; }
    }

    /** Makes a new random recovery phrase (does not save it). */
    String newPhrase() throws Exception {
        byte[] ent = new byte[16];
        new SecureRandom().nextBytes(ent);
        return toWords(ent);
    }

    void keepPhrase(String phrase) throws Exception {
        sp.edit().putString("phrase", store.seal(normalise(phrase))).apply();
    }

    // ---------- backup / restore (network: call off the main thread) ----------

    synchronized void now() throws Exception {
        try {
            String phrase = phrase(), token = token();
            if (phrase == null || token.isEmpty()) throw new Exception("Backup isn't set up yet");
            JSONObject plain = BackupFormat.make(store.exportPlain(), store.exportSecrets(), System.currentTimeMillis());
            byte[] salt = new byte[16];
            new SecureRandom().nextBytes(salt);
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derive(phrase, salt, ITER), "AES"));
            byte[] ct = ci.doFinal(plain.toString().getBytes(StandardCharsets.UTF_8));
            JSONObject file = new JSONObject().put("v", 1).put("what", Product.NAME + " encrypted backup")
                    .put("kdf", "pbkdf2-sha256").put("iter", ITER)
                    .put("salt", b64(salt)).put("nonce", b64(ci.getIV())).put("data", b64(ct));
            put(token, file.toString(1).getBytes(StandardCharsets.UTF_8));
            sp.edit().putLong("last", System.currentTimeMillis()).putString("error", "").apply();
        } catch (Exception e) {
            sp.edit().putString("error", e.getMessage() == null ? "failed" : e.getMessage()).apply();
            throw e;
        }
    }

    /** Backs up if it's set up; errors are only remembered for the screen. */
    void quietly() {
        if (!ready()) return;
        try { now(); } catch (Exception ignored) {}
    }

    /** Downloads, decrypts with `phrase`, and replaces this phone's groups. Returns how many. */
    int restore(String repo, String token, String phrase) throws Exception {
        String p = normalise(phrase);
        toEntropy(p);   // checks the words and their checksum first
        String path = PATH;
        HttpURLConnection g = open(token, url(repo, path));
        int code = g.getResponseCode();
        if (code == 404 && OLD_PATH != null) { path = OLD_PATH; g = open(token, url(repo, path)); code = g.getResponseCode(); }
        if (code == 404) throw new Exception("No backup found in " + repo);
        if (code == 401 || code == 403) throw new Exception("GitHub didn't accept the token");
        if (code != 200) throw new Exception("GitHub error " + code);
        JSONObject meta = new JSONObject(read(g.getInputStream()));
        String content = meta.optString("content", "");
        byte[] raw;
        if (!content.isEmpty()) raw = Base64.decode(content, Base64.DEFAULT);
        else {   // files over 1 MB come without content: fetch the raw file
            HttpURLConnection r = open(token, url(repo, path));
            r.setRequestProperty("Accept", "application/vnd.github.raw");
            raw = read(r.getInputStream()).getBytes(StandardCharsets.UTF_8);
        }
        JSONObject file = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        int iter = file.optInt("iter", ITER);
        // the round count comes from the file: refuse absurd values instead of hanging the phone
        if (iter < 1 || iter > 10_000_000) throw new Exception("This backup file looks damaged");
        byte[] key = derive(p, unb64(file.getString("salt")), iter);
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, unb64(file.getString("nonce"))));
        byte[] pt;
        try { pt = ci.doFinal(unb64(file.getString("data"))); }
        catch (Exception e) { throw new Exception("Those words don't open this backup"); }
        JSONObject inside = BackupFormat.read(new JSONObject(new String(pt, StandardCharsets.UTF_8)));
        JSONArray groups = inside.getJSONArray("groups");
        store.importPlain(groups, inside.getJSONObject("secrets"));
        setAccess(repo, token);
        keepPhrase(p);
        sp.edit().putLong("last", System.currentTimeMillis()).putString("error", "").apply();
        return groups.length();
    }

    // ---------- GitHub ----------

    private String url(String repo) { return url(repo, PATH); }
    private String url(String repo, String path) { return "https://api.github.com/repos/" + repo.trim() + "/contents/" + path; }

    private void put(String token, byte[] data) throws Exception {
        String sha = null;
        HttpURLConnection g = open(token, url(repo()));
        int code = g.getResponseCode();
        if (code == 200) sha = new JSONObject(read(g.getInputStream())).optString("sha", null);
        else if (code == 401 || code == 403) throw new Exception("GitHub didn't accept the token (it needs Contents: Read and write on " + repo() + ")");
        g.disconnect();
        JSONObject body = new JSONObject().put("message", Product.NAME + " backup")
                .put("content", Base64.encodeToString(data, Base64.NO_WRAP));
        if (sha != null) body.put("sha", sha);
        HttpURLConnection p = open(token, url(repo()));
        p.setRequestMethod("PUT");
        p.setDoOutput(true);
        try (OutputStream os = p.getOutputStream()) { os.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int pc = p.getResponseCode();
        if (pc != 200 && pc != 201) {
            String err = read(p.getErrorStream());
            throw new Exception(pc == 401 || pc == 403 || pc == 404
                    ? "GitHub didn't accept the token (it needs Contents: Read and write on " + repo() + ")"
                    : "GitHub error " + pc + " " + err);
        }
    }

    private static HttpURLConnection open(String token, String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        h.setRequestProperty("Authorization", "Bearer " + token.trim());
        h.setRequestProperty("Accept", "application/vnd.github+json");
        h.setRequestProperty("User-Agent", Product.NAME);
        return h;
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (InputStream i = in) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) b.write(buf, 0, n);
        }
        return b.toString("UTF-8");
    }

    // ---------- recovery phrase (BIP39, 12 words = 128 bits + 4-bit checksum) ----------

    private List<String> words;

    private List<String> words() throws Exception {
        if (words != null) return words;
        List<String> w = new ArrayList<>(2048);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("bip39-english.txt"), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) if (!l.trim().isEmpty()) w.add(l.trim());
        }
        if (w.size() != 2048) throw new Exception("Word list is broken");
        return words = w;
    }

    static String normalise(String phrase) {
        return phrase.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]+", " ").trim();
    }

    private String toWords(byte[] ent) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(ent);
        boolean[] bits = new boolean[132];
        for (int i = 0; i < 128; i++) bits[i] = ((ent[i / 8] >> (7 - i % 8)) & 1) == 1;
        for (int i = 0; i < 4; i++) bits[128 + i] = ((h[0] >> (7 - i)) & 1) == 1;
        StringBuilder s = new StringBuilder();
        for (int w = 0; w < 12; w++) {
            int idx = 0;
            for (int b = 0; b < 11; b++) idx = (idx << 1) | (bits[w * 11 + b] ? 1 : 0);
            if (w > 0) s.append(' ');
            s.append(words().get(idx));
        }
        return s.toString();
    }

    /** Checks a phrase (known words, 12 of them, checksum) and returns its 16 bytes. */
    byte[] toEntropy(String phrase) throws Exception {
        String[] ws = normalise(phrase).split(" ");
        if (ws.length != 12) throw new Exception("The recovery phrase is 12 words (got " + (phrase.trim().isEmpty() ? 0 : ws.length) + ")");
        boolean[] bits = new boolean[132];
        for (int w = 0; w < 12; w++) {
            int idx = words().indexOf(ws[w]);
            if (idx < 0) throw new Exception("\"" + ws[w] + "\" isn't one of the recovery words. Check the spelling.");
            for (int b = 0; b < 11; b++) bits[w * 11 + b] = ((idx >> (10 - b)) & 1) == 1;
        }
        byte[] ent = new byte[16];
        for (int i = 0; i < 128; i++) if (bits[i]) ent[i / 8] |= (byte) (1 << (7 - i % 8));
        byte[] h = MessageDigest.getInstance("SHA-256").digest(ent);
        for (int i = 0; i < 4; i++)
            if (bits[128 + i] != (((h[0] >> (7 - i)) & 1) == 1))
                throw new Exception("Those 12 words don't fit together. One is probably wrong or out of order.");
        return ent;
    }

    private static byte[] derive(String phrase, byte[] salt, int iter) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(normalise(phrase).toCharArray(), salt, iter, 256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }

    private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.NO_WRAP); }
    private static byte[] unb64(String s) { return Base64.decode(s, Base64.DEFAULT); }
}
