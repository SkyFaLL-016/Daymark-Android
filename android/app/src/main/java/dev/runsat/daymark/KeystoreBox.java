package dev.runsat.daymark;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class KeystoreBox {
    private static final String STORE = "AndroidKeyStore";
    private static final int NONCE_BYTES = 12;

    private final KeyStore store;

    KeystoreBox() throws Exception {
        store = KeyStore.getInstance(STORE);
        store.load(null);
    }

    private static String alias(String compartment) {
        return "daymark.v1." + compartment;
    }

    private SecretKey key(String compartment, boolean create) throws Exception {
        SecretKey key = (SecretKey) store.getKey(alias(compartment), null);
        if (key != null) return key;
        if (!create) throw new IllegalStateException("Device storage key unavailable");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        generator.init(new KeyGenParameterSpec.Builder(
            alias(compartment), KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        ).setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    synchronized byte[] seal(String compartment, String binding, String value, boolean allowKeyCreation) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(compartment, allowKeyCreation));
        cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));
        byte[] nonce = cipher.getIV();
        if (nonce.length != NONCE_BYTES) throw new IllegalStateException("Unexpected storage nonce");
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        return ByteBuffer.allocate(1 + nonce.length + encrypted.length).put((byte) 1).put(nonce).put(encrypted).array();
    }

    synchronized String open(String compartment, String binding, byte[] value) throws Exception {
        if (value.length < 1 + NONCE_BYTES + 16 || value[0] != 1) {
            throw new IllegalStateException("Invalid encrypted storage envelope");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(compartment, false), new GCMParameterSpec(128, value, 1, NONCE_BYTES));
        cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(value, NONCE_BYTES + 1, value.length - NONCE_BYTES - 1), StandardCharsets.UTF_8);
    }

    synchronized void destroy(String compartment) throws Exception {
        store.deleteEntry(alias(compartment));
    }
}
