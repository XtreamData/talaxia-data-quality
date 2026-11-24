package org.talaxia.dq.connections;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.talaxia.dq.DqProperties;

/**
 * The connections' passwords, encrypted in dq.db with AES-GCM. The key: TALAXIA_DQ_SECRET_KEY (32 bytes, base64), else a
 * key file made in the data folder at first start (keep it with the backups: without it the passwords are lost).
 */
@Service
public class Secrets {
    private static final Logger log = LoggerFactory.getLogger(Secrets.class);
    private static final String PREFIX = "v1:";
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public Secrets(DqProperties props) throws IOException {
        byte[] raw;
        if (props.secretKey() != null && !props.secretKey().isBlank()) {
            raw = Base64.getDecoder().decode(props.secretKey().trim());
        } else {
            Path f = props.dataDir().resolve("secret.key");
            if (Files.exists(f)) {
                raw = Base64.getDecoder().decode(Files.readString(f).trim());
            } else {
                raw = new byte[32];
                random.nextBytes(raw);
                Files.createDirectories(f.getParent());
                Files.writeString(f, Base64.getEncoder().encodeToString(raw) + "\n");
                try {
                    Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException | IOException e) {
                    // not a POSIX file system
                }
                log.warn("Made a key for stored passwords in {}: keep it with the backups, or set TALAXIA_DQ_SECRET_KEY.", f);
            }
        }
        if (raw.length != 32) throw new IllegalStateException("The key for stored passwords must be 32 bytes (base64).");
        key = new SecretKeySpec(raw, "AES");
    }

    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return null;
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The password could not be encrypted.", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return null;
        if (!stored.startsWith(PREFIX)) throw new IllegalStateException("A stored password is in an unknown form.");
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("A stored password cannot be read with this key (was TALAXIA_DQ_SECRET_KEY or secret.key changed?).");
        }
    }
}
