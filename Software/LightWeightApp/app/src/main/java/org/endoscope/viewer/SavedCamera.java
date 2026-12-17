package org.endoscope.viewer;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class SavedCamera {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY = "saved-wf150-wifi";
    private static final String SSID = "ssid";
    private static final String BSSID = "bssid";
    private static final String PASSWORD = "password";
    private static final String PASSWORD_IV = "password_iv";
    private static final String CIPHER = "AES/GCM/NoPadding";

    private final SharedPreferences preferences;

    SavedCamera(Context context) {
        preferences = context.getSharedPreferences("saved_camera", Context.MODE_PRIVATE);
    }

    String ssid() {
        return preferences.getString(SSID, "");
    }

    String bssid() {
        return preferences.getString(BSSID, "");
    }

    String password(String ssid) throws GeneralSecurityException, IOException {
        String encrypted = preferences.getString(PASSWORD, "");
        if (encrypted.isEmpty()) {
            return "";
        }
        try {
            Cipher cipher = Cipher.getInstance(CIPHER);
            byte[] iv = Base64.decode(preferences.getString(PASSWORD_IV, ""), Base64.NO_WRAP);
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, iv));
            cipher.updateAAD(ssid.getBytes(StandardCharsets.UTF_8));
            byte[] decoded = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP));
            return new String(decoded, StandardCharsets.US_ASCII);
        } catch (IllegalArgumentException error) {
            throw new GeneralSecurityException("Invalid stored password", error);
        }
    }

    boolean save(String ssid, String bssid, String password) throws GeneralSecurityException, IOException {
        SharedPreferences.Editor editor = preferences.edit().putString(SSID, ssid).putString(BSSID, bssid);
        if (password.isEmpty()) {
            editor.remove(PASSWORD).remove(PASSWORD_IV);
        } else {
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(ssid.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(password.getBytes(StandardCharsets.US_ASCII));
            editor.putString(PASSWORD, Base64.encodeToString(encrypted, Base64.NO_WRAP));
            editor.putString(PASSWORD_IV, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
        }
        return editor.commit();
    }

    boolean forget() {
        return preferences.edit().clear().commit();
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
        keyStore.load(null);
        SecretKey existing = (SecretKey) keyStore.getKey(KEY, null);
        if (existing != null) {
            return existing;
        }
        if (!create) {
            throw new GeneralSecurityException("Saved camera key is missing");
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
