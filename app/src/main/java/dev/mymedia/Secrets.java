package dev.mymedia;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Secrets {
    private static final String ALIAS = "MyMedia.credentials.v1";
    private Secrets() {}

    private static synchronized SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(ALIAS, null);
        if (key != null) return key;
        if (!create) throw new GeneralSecurityException("Credential key unavailable");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return generator.generateKey();
    }
    static String seal(String field, String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(field.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "."
                + Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException("Could not protect credential.", e);
        }
    }
    static String open(String field, String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            int split = value.indexOf('.');
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128,
                Base64.decode(value.substring(0, split), Base64.NO_WRAP)));
            cipher.updateAAD(field.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(Base64.decode(value.substring(split + 1), Base64.NO_WRAP)),
                StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Could not unlock credential.", e);
        }
    }
    static void migrate(SharedPreferences prefs, String... fields) {
        SharedPreferences.Editor edit = prefs.edit();
        boolean changed = false;
        for (String field : fields) {
            if (!prefs.contains(field)) continue;
            edit.putString("secure." + field, seal(field, prefs.getString(field, ""))).remove(field);
            changed = true;
        }
        if (changed && !edit.commit()) throw new IllegalStateException("Credential migration failed.");
    }
}
