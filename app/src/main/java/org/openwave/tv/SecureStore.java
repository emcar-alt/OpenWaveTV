package org.openwave.tv;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.KeyStore;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypts playlist credentials, favorites, and watch history with Android Keystore. */
final class SecureStore {
    private static final String ALIAS = "openwave_catalog_v1";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private final Context context;

    SecureStore(Context context) { this.context = context; }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }

    void write(String json) throws Exception {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(compressed.toByteArray());
        File file = new File(context.getFilesDir(), "library.bin");
        File temp = new File(context.getFilesDir(), "library.bin.tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(iv.length); out.write(iv); out.write(ciphertext); out.getFD().sync();
        }
        if (!temp.renameTo(file)) throw new Exception("Could not replace encrypted catalog");
    }

    String read() throws Exception {
        File file = new File(context.getFilesDir(), "library.bin");
        if (!file.exists()) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            int ivLength = in.read();
            if (ivLength < 12 || ivLength > 16) throw new Exception("Invalid catalog IV");
            byte[] iv = new byte[ivLength];
            if (in.read(iv) != ivLength) throw new Exception("Truncated catalog IV");
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            byte[] encrypted = readAll(in);
            try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(cipher.doFinal(encrypted)))) {
                return new String(readAll(gzip), java.nio.charset.StandardCharsets.UTF_8);
            }
        }
    }

    private static byte[] readAll(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
