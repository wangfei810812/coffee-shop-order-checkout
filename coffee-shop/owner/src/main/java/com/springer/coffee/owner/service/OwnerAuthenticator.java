package com.springer.coffee.owner.service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * Owner authentication with PBKDF2-SHA256 verification and constant-time comparison.
 *
 * <p>The verifier string format is pbkdf2_sha256$iterations$saltB64$hashB64.
 * No plaintext password is stored or logged. Demo credentials exist only for local use.
 */
public class OwnerAuthenticator {

    private final String expectedUsername;
    private final String expectedVerifier;

    public OwnerAuthenticator(String expectedUsername, String expectedVerifier) {
        this.expectedUsername = expectedUsername;
        this.expectedVerifier = expectedVerifier;
    }

    public boolean matches(String username, String password) {
        if (username == null || password == null) {
            return false;
        }
        // Constant-time username check too, so timing does not leak the expected name.
        boolean userOk = MessageDigest.isEqual(
                username.getBytes(StandardCharsets.UTF_8),
                expectedUsername.getBytes(StandardCharsets.UTF_8));

        String[] parts = expectedVerifier.split("\\$");
        if (parts.length != 4 || !"pbkdf2_sha256".equals(parts[0])) {
            return false;
        }
        int iterations;
        try {
            iterations = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        byte[] salt = Base64.getDecoder().decode(parts[2]);
        byte[] expectedHash = Base64.getDecoder().decode(parts[3]);

        byte[] actualHash = derive(password.toCharArray(), salt, iterations, expectedHash.length);
        return userOk && MessageDigest.isEqual(expectedHash, actualHash);
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations, int length) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, length * 8);
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return factory.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 verification failed", e);
        }
    }
}
