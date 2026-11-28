package org.openwave.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.KeyStore;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** User settings for optional services. Secrets are encrypted with an Android Keystore key. */
public final class Integrations {
    private static final String ALIAS = "openwave_integrations_v1";
    private final SharedPreferences prefs;

    public Integrations(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("integrations", Context.MODE_PRIVATE);
    }

    public boolean introDbEnabled() { return prefs.getBoolean("introdb", true); }
    public void setIntroDbEnabled(boolean on) { prefs.edit().putBoolean("introdb", on).apply(); }

    public String subtitleLanguage() { return prefs.getString("os_lang", Locale.getDefault().getLanguage()); }
    public String apiKey() { return secret("os_key"); }
    public String username() { return prefs.getString("os_user", ""); }
    public String password() { return secret("os_pass"); }
    public boolean openSubtitlesConfigured() { return !apiKey().isEmpty() && !username().isEmpty() && !password().isEmpty(); }

    public void saveOpenSubtitles(String key, String user, String pass, String lang) {
        prefs.edit().putString("os_user", user).putString("os_lang", lang.isEmpty() ? Locale.getDefault().getLanguage() : lang)
                .putString("os_key", encrypt(key)).putString("os_pass", encrypt(pass)).apply();
    }
    public void clearOpenSubtitles() { prefs.edit().remove("os_user").remove("os_key").remove("os_pass").apply(); }

    private String secret(String name) {
        String v = prefs.getString(name, "");
        return v.isEmpty() ? "" : decrypt(v);
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    private static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV(), ct = c.doFinal(plain.getBytes("UTF-8"));
            byte[] all = new byte[1 + iv.length + ct.length];
            all[0] = (byte) iv.length;
            System.arraycopy(iv, 0, all, 1, iv.length);
            System.arraycopy(ct, 0, all, 1 + iv.length, ct.length);
            return Base64.encodeToString(all, Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }

    private static String decrypt(String stored) {
        try {
            byte[] all = Base64.decode(stored, Base64.NO_WRAP);
            int n = all[0];
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 1, n));
            return new String(c.doFinal(all, 1 + n, all.length - 1 - n), "UTF-8");
        } catch (Exception e) { return ""; }
    }
}
