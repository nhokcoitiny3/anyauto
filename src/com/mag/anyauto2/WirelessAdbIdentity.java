package com.mag.anyauto2;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Date;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/** Software RSA for TLS, encrypted at rest with an Android Keystore AES key. */
final class WirelessAdbIdentity {
    private static final String ALIAS = "anyauto_adb_identity_wrap_v1";
    private static final byte[] AAD = "AnyAuto ADB identity v1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    final PrivateKey key;
    final Certificate certificate;
    private WirelessAdbIdentity(PrivateKey key, Certificate certificate) { this.key = key; this.certificate = certificate; }

    static synchronized WirelessAdbIdentity load(Context context) throws Exception {
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences("adb_identity", Context.MODE_PRIVATE);
        String saved = prefs.getString("encrypted", null);
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            if (saved != null) throw new IllegalStateException("ADB wrapping key unavailable");
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            generator.generateKey();
        }
        SecretKey wrapping = (SecretKey) store.getKey(ALIAS, null);
        if (wrapping == null) throw new IllegalStateException("ADB wrapping key unavailable");
        byte[] plain = null;
        try {
            if (saved != null) {
                byte[] blob = Base64.decode(saved, Base64.NO_WRAP);
                if (blob.length < 29) throw new IllegalStateException("Invalid encrypted identity");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, wrapping, new GCMParameterSpec(128, blob, 0, 12));
                cipher.updateAAD(AAD);
                plain = cipher.doFinal(blob, 12, blob.length - 12);
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain));
                int len = in.readInt();
                if (len < 1 || len > 8192 || len > in.available()) throw new IllegalStateException("Invalid identity");
                byte[] encoded = new byte[len];
                in.readFully(encoded);
                try {
                    PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(encoded));
                    Certificate cert = CertificateFactory.getInstance("X.509").generateCertificate(in);
                    return new WirelessAdbIdentity(key, cert);
                } finally { Arrays.fill(encoded, (byte) 0); }
            }
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048, new SecureRandom());
            KeyPair pair = generator.generateKeyPair();
            X500Name subject = new X500Name("CN=AnyAuto ADB");
            long now = System.currentTimeMillis();
            byte[] certBytes = new JcaX509v3CertificateBuilder(subject, new BigInteger(128, new SecureRandom()).abs().add(BigInteger.ONE),
                    new Date(now - 86400000L), new Date(now + 315360000000L), subject, pair.getPublic())
                    .build(new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate())).getEncoded();
            byte[] encoded = pair.getPrivate().getEncoded();
            try {
                plain = java.nio.ByteBuffer.allocate(4 + encoded.length + certBytes.length)
                        .putInt(encoded.length).put(encoded).put(certBytes).array();
            }
            finally { Arrays.fill(encoded, (byte) 0); }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, wrapping);
            cipher.updateAAD(AAD);
            byte[] ciphertext = cipher.doFinal(plain);
            byte[] iv = cipher.getIV();
            if (iv.length != 12) throw new IllegalStateException("Unexpected IV size");
            byte[] blob = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, blob, 0, iv.length);
            System.arraycopy(ciphertext, 0, blob, iv.length, ciphertext.length);
            if (!context.getApplicationContext().getSharedPreferences("wireless_adb", Context.MODE_PRIVATE)
                    .edit().putBoolean("paired", false).commit())
                throw new IllegalStateException("Unable to clear old pairing state");
            if (!prefs.edit().putString("encrypted", Base64.encodeToString(blob, Base64.NO_WRAP)).commit())
                throw new IllegalStateException("Unable to save ADB identity");
            return new WirelessAdbIdentity(pair.getPrivate(), CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(certBytes)));
        } finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
    }

    /** Explicit user reset only. Caller must end the process to discard libadb's TLS cache. */
    static synchronized void reset(Context context) throws Exception {
        Context app = context.getApplicationContext();
        if (!app.getSharedPreferences("wireless_adb", Context.MODE_PRIVATE).edit().putBoolean("paired", false).commit())
            throw new IllegalStateException("Unable to clear pairing state");
        if (!app.getSharedPreferences("adb_identity", Context.MODE_PRIVATE).edit().remove("encrypted").commit())
            throw new IllegalStateException("Unable to clear identity");
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
    }
}
