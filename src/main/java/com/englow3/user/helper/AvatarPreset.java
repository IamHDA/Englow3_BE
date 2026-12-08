package com.englow3.user.helper;

import java.util.List;

import com.englow3.shared.error.BadRequestException;

public final class AvatarPreset {

    public static final List<String> IDS = List.of("fox", "owl", "cat", "panda", "bear", "rabbit", "penguin", "frog");

    private static final String PREFIX = "preset:";

    private AvatarPreset() {
    }

    public static String storedKey(String presetId) {
        if (presetId == null || !IDS.contains(presetId)) {
            throw new BadRequestException("AVATAR_PRESET_UNKNOWN", "Choose one of the available profile pictures");
        }
        return PREFIX + presetId;
    }

    public static boolean isPreset(String storedKey) {
        return storedKey != null && storedKey.startsWith(PREFIX);
    }

    public static String url(String presetBaseUrl, String presetId) {
        return presetBaseUrl + "/" + presetId + ".svg";
    }

    public static String urlForStoredKey(String storedKey, String presetBaseUrl, String publicBaseUrl) {
        if (storedKey == null) {
            return null;
        }
        return isPreset(storedKey) ? url(presetBaseUrl, storedKey.substring(PREFIX.length()))
                : publicBaseUrl + "/" + storedKey;
    }
}
