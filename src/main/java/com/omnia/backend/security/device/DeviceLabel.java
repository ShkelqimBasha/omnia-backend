package com.omnia.backend.security.device;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Turns what a client says about itself into a stable key and a short name for people. */
public final class DeviceLabel {

    private DeviceLabel() {
    }

    /**
     * The device identity: the per-browser id the web sends (X-Omnia-Device) when there is one,
     * otherwise the User-Agent without version numbers, so a browser or app update is not a
     * "new device".
     */
    public static String key(String deviceId, String userAgent) {
        if (deviceId != null && deviceId.strip().length() >= 16) return "id:" + deviceId.strip();
        String ua = userAgent == null ? "" : userAgent.strip();
        return "ua:" + ua.replaceAll("[0-9]+([._][0-9]+)*", "#").toLowerCase();
    }

    public static String hash(long userId, String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((userId + "|" + key).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** "Chrome në Windows", "Aplikacioni Omnia në Android", "Pajisje e panjohur". */
    public static String name(String userAgent) {
        String ua = userAgent == null ? "" : userAgent;
        String system = ua.contains("Android") ? "Android"
                : ua.contains("iPhone") || ua.contains("iPad") ? "iPhone/iPad"
                : ua.contains("Windows") ? "Windows"
                : ua.contains("Mac OS X") || ua.contains("Macintosh") ? "Mac"
                : ua.contains("Linux") ? "Linux" : "";
        String app = ua.contains("Edg/") ? "Edge"
                : ua.contains("OPR/") ? "Opera"
                : ua.contains("Firefox/") ? "Firefox"
                : ua.contains("Chrome/") ? "Chrome"
                : ua.contains("Safari/") ? "Safari"
                : ua.contains("okhttp") || ua.contains("Dalvik") ? "Aplikacioni Omnia" : "";
        if (app.isEmpty() && system.isEmpty()) return "Pajisje e panjohur";
        if (app.isEmpty()) return "Pajisje " + system;
        return system.isEmpty() ? app : app + " në " + system;
    }
}
