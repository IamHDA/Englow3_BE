package com.englow3.shared.storage;

import java.nio.charset.StandardCharsets;
import java.util.Map;

public final class ImageFileHeader {

    public static final int LENGTH = 12;

    /** Largest photo a user may upload (profile, support ticket, blog). */
    public static final long MAX_UPLOAD_BYTES = 5L * 1024 * 1024;

    private static final Map<String, String> UPLOAD_EXTENSIONS = Map.of("image/png", "png", "image/jpeg", "jpg",
            "image/webp", "webp");

    private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A };

    private ImageFileHeader() {
    }

    /** The file extension of an accepted photo type, or null when the type is not accepted. */
    public static String uploadExtension(String type) {
        return type == null ? null : UPLOAD_EXTENSIONS.get(type);
    }

    public static boolean matches(byte[] header, String type) {
        if ("image/png".equals(type)) {
            return startsWith(header, PNG);
        }
        if ("image/jpeg".equals(type)) {
            return header.length >= 3 && (header[0] & 255) == 0xFF && (header[1] & 255) == 0xD8
                    && (header[2] & 255) == 0xFF;
        }
        if ("image/webp".equals(type)) {
            return header.length >= LENGTH && new String(header, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
                    && new String(header, 8, 4, StandardCharsets.US_ASCII).equals("WEBP");
        }
        return false;
    }

    private static boolean startsWith(byte[] header, byte[] prefix) {
        if (header.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (header[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
