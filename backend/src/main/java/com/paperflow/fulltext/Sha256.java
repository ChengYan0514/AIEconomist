package com.paperflow.fulltext;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class Sha256 {
    private Sha256() {}

    public static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static String hex(MessageDigest digest) {
        return HexFormat.of().formatHex(digest.digest());
    }

    public static String read(InputStream input) throws IOException {
        try (input) {
            var digest = digest();
            try (var bytes = new java.security.DigestInputStream(input, digest)) {
                bytes.transferTo(java.io.OutputStream.nullOutputStream());
            }
            return hex(digest);
        }
    }

    public static String text(String value) {
        var digest = digest();
        digest.update(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return hex(digest);
    }
}
