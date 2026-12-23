package com.claude.fetch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 插件运行配置；值来自插件专属数据表。 */
public final class FetchConfig {

    public static final String APPLE_MUSIC_ENABLED = "apple_music_search_fill.enabled";
    public static final String APPLE_MUSIC_MEDIA_USER_TOKEN =
            "apple_music_search_fill.media_user_token";
    public static final String APPLE_MUSIC_STOREFRONT = "apple_music_search_fill.storefront";
    public static final String NET_EASE_ENABLED = "netease_search_fill.enabled";
    public static final String NET_EASE_COOKIE = "netease_search_fill.cookie";
    public static final String NET_EASE_QUALITY = "netease_search_fill.quality";
    public static final String NET_EASE_TIMEOUT = "netease_search_fill.http_timeout_seconds";
    public static final String NET_EASE_PARALLEL = "netease_search_fill.max_parallel_fills";
    public static final String QQ_ENABLED = "qq_search_fill.enabled";
    public static final String QQ_COOKIE = "qq_search_fill.cookie";
    public static final String CONTENT_BLACKLIST = "content_filter.blacklist";

    private volatile boolean appleMusicEnabled = true;
    private volatile String appleMusicMediaUserToken = "";
    private volatile String appleMusicStorefront = "auto";
    private volatile boolean neteaseEnabled = true;
    private volatile String neteaseCookie = "";
    private volatile String neteaseQuality = "hires";
    private volatile int neteaseHttpTimeoutSeconds = 45;
    private volatile int neteaseMaxParallelFills = 10;
    private volatile boolean qqEnabled = true;
    private volatile String qqCookie = "";
    private volatile List<String> contentBlacklist = List.of();

    public synchronized void apply(Map<String, String> values) {
        if (values == null) {
            return;
        }
        appleMusicEnabled = bool(values, APPLE_MUSIC_ENABLED, appleMusicEnabled);
        appleMusicMediaUserToken = text(
                values, APPLE_MUSIC_MEDIA_USER_TOKEN, appleMusicMediaUserToken);
        appleMusicStorefront = text(values, APPLE_MUSIC_STOREFRONT, appleMusicStorefront);
        neteaseEnabled = bool(values, NET_EASE_ENABLED, neteaseEnabled);
        neteaseCookie = text(values, NET_EASE_COOKIE, neteaseCookie);
        neteaseQuality = text(values, NET_EASE_QUALITY, neteaseQuality).trim();
        neteaseHttpTimeoutSeconds = clamp(number(values, NET_EASE_TIMEOUT, neteaseHttpTimeoutSeconds), 5, 300);
        neteaseMaxParallelFills = clamp(number(values, NET_EASE_PARALLEL, neteaseMaxParallelFills), 1, 10);
        qqEnabled = bool(values, QQ_ENABLED, qqEnabled);
        qqCookie = text(values, QQ_COOKIE, qqCookie);
        contentBlacklist = lines(values.get(CONTENT_BLACKLIST), contentBlacklist);
        if (neteaseQuality.isBlank()) {
            neteaseQuality = "hires";
        }
        if (appleMusicStorefront.isBlank()) {
            appleMusicStorefront = "auto";
        }
    }

    public boolean isAppleMusicEnabled() {
        return appleMusicEnabled;
    }

    public String getAppleMusicMediaUserToken() {
        return appleMusicMediaUserToken;
    }

    public String getAppleMusicStorefront() {
        return appleMusicStorefront;
    }

    public boolean isNeteaseSearchFillEnabled() {
        return neteaseEnabled;
    }

    public String getNeteaseCookie() {
        return neteaseCookie;
    }

    public String getNeteaseQuality() {
        return neteaseQuality;
    }

    public int getNeteaseHttpTimeoutSeconds() {
        return neteaseHttpTimeoutSeconds;
    }

    public int getNeteaseMaxParallelFills() {
        return neteaseMaxParallelFills;
    }

    public boolean isQqSearchFillEnabled() {
        return qqEnabled;
    }

    public String getQqCookie() {
        return qqCookie;
    }

    public List<String> getContentBlacklistKeywords() {
        return contentBlacklist;
    }

    public Integer getNeteaseFillUploadUserId() {
        return null;
    }

    public String getNeteaseFillLanguage() {
        return "";
    }

    public synchronized Map<String, String> publicValues() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(APPLE_MUSIC_ENABLED, Boolean.toString(appleMusicEnabled));
        values.put(APPLE_MUSIC_STOREFRONT, appleMusicStorefront);
        values.put(NET_EASE_ENABLED, Boolean.toString(neteaseEnabled));
        values.put(NET_EASE_QUALITY, neteaseQuality);
        values.put(NET_EASE_TIMEOUT, Integer.toString(neteaseHttpTimeoutSeconds));
        values.put(NET_EASE_PARALLEL, Integer.toString(neteaseMaxParallelFills));
        values.put(QQ_ENABLED, Boolean.toString(qqEnabled));
        values.put(CONTENT_BLACKLIST, String.join("\n", contentBlacklist));
        return values;
    }

    public static Map<String, String> defaults() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(APPLE_MUSIC_ENABLED, "true");
        values.put(APPLE_MUSIC_MEDIA_USER_TOKEN, "");
        values.put(APPLE_MUSIC_STOREFRONT, "auto");
        values.put(NET_EASE_ENABLED, "true");
        values.put(NET_EASE_COOKIE, "");
        values.put(NET_EASE_QUALITY, "hires");
        values.put(NET_EASE_TIMEOUT, "45");
        values.put(NET_EASE_PARALLEL, "10");
        values.put(QQ_ENABLED, "true");
        values.put(QQ_COOKIE, "");
        values.put(CONTENT_BLACKLIST, "");
        return values;
    }

    private static String text(Map<String, String> values, String key, String fallback) {
        String value = values.get(key);
        return value == null ? fallback : value.trim();
    }

    private static boolean bool(Map<String, String> values, String key, boolean fallback) {
        String value = values.get(key);
        if (value == null) {
            return fallback;
        }
        return Boolean.parseBoolean(value);
    }

    private static int number(Map<String, String> values, String key, int fallback) {
        String value = values.get(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static List<String> lines(String raw, List<String> fallback) {
        if (raw == null) {
            return fallback;
        }
        List<String> result = new ArrayList<>();
        for (String line : raw.split("\\R")) {
            String value = line.trim();
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return List.copyOf(result);
    }
}
