package com.claude.fetch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.claude.fetch.client.AppleMusicClient;
import com.claude.fetch.client.AppleNativeAuth;
import com.claude.fetch.client.NeteaseCloudMusicClient;
import com.claude.fetch.client.QQMusicClient;
import com.claude.fetch.client.QQMusicLoginService;
import com.neko.music.plugin.api.PluginAdmin;
import com.neko.music.plugin.api.PluginContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 插件设置与第三方扫码登录接口。 */
public final class FetchAdminApi {

    private static final Map<String, String> ALLOWED_KEYS = Map.ofEntries(
            Map.entry(FetchConfig.APPLE_MUSIC_ENABLED, "bool"),
            Map.entry(FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN, "secret"),
            Map.entry(FetchConfig.APPLE_MUSIC_STOREFRONT, "text"),
            Map.entry(FetchConfig.NET_EASE_ENABLED, "bool"),
            Map.entry(FetchConfig.NET_EASE_COOKIE, "secret"),
            Map.entry(FetchConfig.NET_EASE_QUALITY, "text"),
            Map.entry(FetchConfig.NET_EASE_TIMEOUT, "int"),
            Map.entry(FetchConfig.NET_EASE_PARALLEL, "int"),
            Map.entry(FetchConfig.QQ_ENABLED, "bool"),
            Map.entry(FetchConfig.QQ_COOKIE, "secret"),
            Map.entry(FetchConfig.CONTENT_BLACKLIST, "text"));

    private final PluginContext context;
    private final FetchConfig config;
    private final FetchSettingsRepository repository;
    private final AppleMusicClient apple;
    private final AppleNativeAuth appleNative;
    private final NeteaseCloudMusicClient netease;
    private final QQMusicClient qq;
    private final QQMusicLoginService qqLogin;
    private final ObjectMapper mapper;
    private final PluginAdmin admin;

    public FetchAdminApi(PluginContext context, FetchConfig config, FetchSettingsRepository repository,
                         AppleMusicClient apple, AppleNativeAuth appleNative,
                         NeteaseCloudMusicClient netease, QQMusicClient qq,
                         QQMusicLoginService qqLogin) {
        this.context = context;
        this.config = config;
        this.repository = repository;
        this.apple = apple;
        this.appleNative = appleNative;
        this.netease = netease;
        this.qq = qq;
        this.qqLogin = qqLogin;
        this.mapper = context.objectMapper();
        this.admin = context.admin();
    }

    public void settings(HttpServletRequest request, HttpServletResponse response, boolean write)
            throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            if (write) {
                JsonNode root = mapper.readTree(request.getReader());
                JsonNode values = root.path("values");
                if (!values.isObject()) {
                    error(response, 400, "values 必须是对象");
                    return;
                }
                Map<String, String> updates = new LinkedHashMap<>();
                var fields = values.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = fields.next();
                    String type = ALLOWED_KEYS.get(entry.getKey());
                    if (type == null) {
                        error(response, 400, "未知设置项: " + entry.getKey());
                        return;
                    }
                    String value = entry.getValue().asText("");
                    if (!valid(type, value)) {
                        error(response, 400, "设置值格式错误: " + entry.getKey());
                        return;
                    }
                    updates.put(entry.getKey(), value.trim());
                }
                repository.saveAll(updates);
                config.apply(repository.loadAll());
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("values", config.publicValues());
            data.put("secrets", Map.of(
                    FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN,
                    !config.getAppleMusicMediaUserToken().isBlank(),
                    FetchConfig.NET_EASE_COOKIE, !config.getNeteaseCookie().isBlank(),
                    FetchConfig.QQ_COOKIE, !config.getQqCookie().isBlank()));
            success(response, data);
        } catch (Exception e) {
            context.logger().warn("保存 Fetch 插件设置失败: {}", e.getMessage(), e);
            error(response, 500, "保存设置失败");
        }
    }

    public void appleStatus(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        AppleNativeAuth.AccountData nativeData = appleNative.accountDataOrUnavailable();
        AppleMusicClient.AppleAccountStatus status =
                nativeData.available() && nativeData.ready()
                        ? statusFromNative(nativeData)
                        : apple.fetchAccountStatus();
        success(response, appleStatusPayload(status, nativeData));
    }

    public void appleNativeLoginStart(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            JsonNode root = mapper.readTree(request.getReader());
            String appleId = root.path("appleId").asText("").trim();
            String password = root.path("password").asText("");
            if (appleId.isBlank() || password.isBlank()) {
                error(response, 400, "请输入 Apple ID 和密码");
                return;
            }
            AppleNativeAuth.LoginResult result = appleNative.startLogin(appleId, password);
            if (result.needsTwoFactor()) {
                success(response, Map.of(
                        "status", "2fa",
                        "loginId", result.loginId()));
                return;
            }
            success(response, appleLoginSuccess(result.token()));
        } catch (AppleNativeAuth.NativeAuthException e) {
            context.logger().info("Apple ID 登录开始失败: code={} message={}", e.code(), e.getMessage());
            appleNativeError(response, e);
        } catch (Exception e) {
            context.logger().warn("Apple ID 登录开始异常: {}", e.getMessage());
            error(response, 502, "Apple ID 登录服务暂不可用");
        }
    }

    public void appleNativeLoginVerify(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            JsonNode root = mapper.readTree(request.getReader());
            String loginId = root.path("loginId").asText("").trim();
            String code = root.path("code").asText("").trim();
            if (code.isBlank()) {
                error(response, 400, "请输入双重认证验证码");
                return;
            }
            AppleNativeAuth.LoginResult result = appleNative.verifyTwoFactor(loginId, code);
            if (result.needsTwoFactor()) {
                error(response, 400, "验证码未通过，请重试");
                return;
            }
            success(response, appleLoginSuccess(result.token()));
        } catch (AppleNativeAuth.NativeAuthException e) {
            context.logger().info("Apple ID 2FA 验证失败: code={} message={}", e.code(), e.getMessage());
            appleNativeError(response, e);
        } catch (Exception e) {
            context.logger().warn("Apple ID 2FA 验证异常: {}", e.getMessage());
            error(response, 502, "Apple ID 双重认证服务暂不可用");
        }
    }

    public void appleNativeLoginCancel(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            JsonNode root = mapper.readTree(request.getReader());
            appleNative.cancelLogin(root.path("loginId").asText(""));
            success(response, Map.of("status", "cancelled"));
        } catch (Exception e) {
            error(response, 502, "取消 Apple ID 登录失败");
        }
    }

    public void appleLogout(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            try {
                appleNative.logout();
            } catch (Exception e) {
                context.logger().info("清理 Apple ID 原生会话失败: {}", e.getMessage());
            }
            persist(Map.of(FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN, ""));
            success(response, Map.of("loggedIn", false));
        } catch (Exception e) {
            error(response, 500, "清除 Apple Music 凭据失败");
        }
    }

    public void neteaseStatus(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        NeteaseCloudMusicClient.AccountProfile profile = null;
        if (!config.getNeteaseCookie().isBlank()) {
            try {
                profile = netease.fetchAccountProfile();
            } catch (IOException e) {
                context.logger().warn("查询网易云账号资料失败: {}", e.getMessage());
            }
        }
        success(response, profileData(!config.getNeteaseCookie().isBlank(), profile));
    }

    public void neteaseQrKey(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            String key = netease.fetchQrKey();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("key", key);
            data.put("qrUrl", "https://music.163.com/login?codekey=" + key);
            success(response, data);
        } catch (IOException e) {
            error(response, 502, "申请网易云二维码失败");
        }
    }

    public void neteaseQrCheck(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        String key = request.getParameter("key");
        if (key == null || !key.matches("[0-9A-Za-z-]{8,128}")) {
            error(response, 400, "二维码 key 无效");
            return;
        }
        try {
            NeteaseCloudMusicClient.QrLoginCheck check = netease.checkQrLogin(key);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("code", check.code());
            data.put("status", neteaseStatusName(check.code()));
            if (check.code() == 803) {
                String cookie = check.cookie();
                if (cookie == null || cookie.isBlank()) {
                    error(response, 502, "网易云未返回登录凭据");
                    return;
                }
                persist(Map.of(FetchConfig.NET_EASE_COOKIE, cookie));
                NeteaseCloudMusicClient.AccountProfile profile = netease.fetchAccountProfile();
                data.putAll(profileData(true, profile));
                data.put("nickname", profile == null ? check.nickname() : profile.nickname());
            } else {
                data.put("loggedIn", false);
            }
            success(response, data);
        } catch (Exception e) {
            context.logger().warn("轮询网易云扫码状态失败: {}", e.getMessage(), e);
            error(response, 502, "查询网易云扫码状态失败");
        }
    }

    public void neteaseLogout(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            persist(Map.of(FetchConfig.NET_EASE_COOKIE, ""));
            success(response, Map.of("loggedIn", false));
        } catch (Exception e) {
            error(response, 500, "退出网易云失败");
        }
    }

    public void qqStatus(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        QQMusicClient.AccountProfile profile = null;
        if (!config.getQqCookie().isBlank()) {
            try {
                profile = qq.fetchAccountProfile();
            } catch (IOException e) {
                context.logger().warn("查询 QQ 音乐账号资料失败: {}", e.getMessage());
            }
        }
        success(response, profileData(!config.getQqCookie().isBlank(), profile));
    }

    public void qqQrKey(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            QQMusicLoginService.QrKey key = qqLogin.fetchQrKey();
            success(response, Map.of("key", key.key(), "qrImage", key.imageDataUrl()));
        } catch (IOException e) {
            error(response, 502, "申请 QQ 二维码失败");
        }
    }

    public void qqQrCheck(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        String key = request.getParameter("key");
        if (key == null || key.isBlank()) {
            error(response, 400, "二维码 key 无效");
            return;
        }
        try {
            QQMusicLoginService.QrCheck check = qqLogin.checkQr(key.trim());
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("code", check.status());
            data.put("status", qqStatusName(check.status()));
            if (check.status() == 4) {
                if (check.cookie() == null || check.cookie().isBlank()) {
                    error(response, 502, "QQ 音乐未返回登录凭据");
                    return;
                }
                persist(Map.of(FetchConfig.QQ_COOKIE, check.cookie()));
                QQMusicClient.AccountProfile profile = qq.fetchAccountProfile();
                data.putAll(profileData(true, profile));
                data.put("nickname", profile == null || profile.nickname().isBlank()
                        ? check.nickname() : profile.nickname());
            } else {
                data.put("loggedIn", false);
                data.put("nickname", check.nickname());
            }
            success(response, data);
        } catch (Exception e) {
            context.logger().warn("轮询 QQ 扫码状态失败: {}", e.getMessage(), e);
            error(response, 502, "查询 QQ 扫码状态失败");
        }
    }

    public void qqLogout(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!admin.requireAdmin(request, response)) {
            return;
        }
        noStore(response);
        try {
            persist(Map.of(FetchConfig.QQ_COOKIE, ""));
            success(response, Map.of("loggedIn", false));
        } catch (Exception e) {
            error(response, 500, "退出 QQ 音乐失败");
        }
    }

    private void persist(Map<String, String> values) throws Exception {
        repository.saveAll(values);
        config.apply(repository.loadAll());
    }

    private Map<String, Object> appleLoginSuccess(AppleNativeAuth.TokenInfo token) throws Exception {
        persist(Map.of(FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN, token.token()));
        AppleMusicClient.AppleAccountStatus status = apple.fetchAccountStatus();
        AppleNativeAuth.AccountData nativeData = appleNative.accountDataOrUnavailable();
        Map<String, Object> data = appleStatusPayload(status, nativeData);
        if (!token.account().isBlank()
                && String.valueOf(data.getOrDefault("nickname", "")).isBlank()) {
            data.put("nickname", token.account());
        }
        data.put("status", "ok");
        data.put("nativeReady", true);
        return data;
    }

    private static AppleMusicClient.AppleAccountStatus statusFromNative(
            AppleNativeAuth.AccountData nativeData) {
        AppleNativeAuth.Profile profile = nativeData.profile();
        AppleNativeAuth.Subscription subscription = nativeData.subscription();
        String nickname = firstNonBlank(
                profile == null ? "" : profile.name(),
                nativeData.account());
        String handle = profile == null ? "" : profile.handle();
        String avatar = profile == null ? "" : profile.avatarUrl();
        Boolean subscriptionActive = subscription != null ? subscription.active() : null;
        if (subscriptionActive == null && profile != null) {
            subscriptionActive = profile.subscriptionActive();
        }
        return new AppleMusicClient.AppleAccountStatus(
                true,
                true,
                nativeData.region(),
                nickname,
                handle,
                avatar,
                subscriptionActive);
    }

    private static Map<String, Object> appleStatusPayload(
            AppleMusicClient.AppleAccountStatus status,
            AppleNativeAuth.AccountData nativeData) {
        String nickname = firstNonBlank(status.nickname());
        String handle = firstNonBlank(status.handle());
        String avatarUrl = firstNonBlank(status.avatarUrl());
        String storefront = firstNonBlank(status.storefront());
        Boolean subscriptionActive = status.subscriptionActive();
        String accountId = "";
        String profileId = "";

        if (nativeData.available() && nativeData.ready()) {
            if (nativeData.profile() != null) {
                AppleNativeAuth.Profile profile = nativeData.profile();
                nickname = firstNonBlank(nickname, profile.name());
                handle = firstNonBlank(handle, profile.handle());
                avatarUrl = firstNonBlank(avatarUrl, profile.avatarUrl());
                profileId = profile.id();
                if (subscriptionActive == null) {
                    subscriptionActive = profile.subscriptionActive();
                }
            }
            nickname = firstNonBlank(nickname, nativeData.account());
            accountId = firstNonBlank(nativeData.accountId(), profileId);
            storefront = firstNonBlank(storefront, nativeData.region());
            if (subscriptionActive == null && nativeData.subscription() != null) {
                subscriptionActive = nativeData.subscription().active();
            }
        }

        boolean loggedIn = status.loggedIn()
                || (nativeData.ready() && nativeData.profile() != null);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("configured", status.configured() || nativeData.ready());
        data.put("loggedIn", loggedIn);
        data.put("nickname", nickname.isBlank()
                ? (loggedIn ? "Apple Music" : "未登录") : nickname);
        data.put("avatarUrl", avatarUrl);
        data.put("handle", handle);
        data.put("userId", 0L);
        data.put("accountId", accountId);
        data.put("storefront", storefront);
        if (subscriptionActive != null) {
            data.put("subscriptionActive", subscriptionActive);
        }
        if (nativeData.subscription() != null) {
            AppleNativeAuth.Subscription subscription = nativeData.subscription();
            if (!subscription.state().isBlank()) {
                data.put("subscriptionState", subscription.state());
            }
            if (!subscription.rawStatus().isBlank()) {
                data.put("subscriptionRawStatus", subscription.rawStatus());
            }
            if (subscription.expiresAtMillis() != null) {
                data.put("subscriptionExpiresAt", subscription.expiresAtMillis());
            }
            if (subscription.family()) {
                data.put("subscriptionFamily", true);
            }
            if (!subscription.reason().isBlank()) {
                data.put("subscriptionReason", subscription.reason());
            }
        }
        data.put("nativeAvailable", nativeData.available());
        data.put("nativeReady", nativeData.ready());
        data.put("nativeLoginPending", nativeData.loginPending());
        return data;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static void appleNativeError(HttpServletResponse response,
                                         AppleNativeAuth.NativeAuthException failure) throws IOException {
        int status = switch (failure.code()) {
            case "credentials", "invalid_code", "code", "session_expired",
                    "need_2fa", "no_account" -> 400;
            case "device_limit", "subscription", "account_limit" -> 409;
            case "unsupported" -> 501;
            default -> 502;
        };
        error(response, status, failure.getMessage());
    }

    private static boolean valid(String type, String value) {
        if ("bool".equals(type)) {
            return "true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value);
        }
        if ("int".equals(type)) {
            try {
                Integer.parseInt(value);
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> profileData(boolean configured, Object profile) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("configured", configured);
        data.put("loggedIn", profile != null);
        if (profile instanceof NeteaseCloudMusicClient.AccountProfile item) {
            data.put("nickname", item.nickname());
            data.put("avatarUrl", item.avatarUrl());
            data.put("userId", item.userId());
            data.put("vipType", item.vipType());
            data.put("vipLevel", item.vipLevel());
            data.put("vip", item.vip());
            data.put("svip", item.svip());
            data.put("vipExpireTime", item.vipExpireTime());
            data.put("createTime", item.createTime());
            data.put("level", item.level());
            data.put("listenSongs", item.listenSongs());
            data.put("follows", item.follows());
            data.put("followeds", item.followeds());
            data.put("playlistCount", item.playlistCount());
            data.put("signature", item.signature());
            data.put("backgroundUrl", item.backgroundUrl());
        } else if (profile instanceof QQMusicClient.AccountProfile item) {
            data.put("nickname", item.nickname());
            data.put("avatarUrl", item.avatarUrl());
            data.put("userId", item.userId());
            data.put("vip", item.vip());
            data.put("svip", item.svip());
            data.put("vipLevel", item.vipLevel());
            data.put("vipExpireTime", item.vipExpireTime());
            if (!item.vipExpireText().isBlank()) {
                data.put("vipExpireText", item.vipExpireText());
            }
            data.put("level", item.level());
            if (item.listenSongs() >= 0) {
                data.put("listenSongs", item.listenSongs());
            }
            if (item.follows() >= 0) {
                data.put("follows", item.follows());
            }
            if (item.followeds() >= 0) {
                data.put("followeds", item.followeds());
            }
            if (item.playlistCount() >= 0) {
                data.put("playlistCount", item.playlistCount());
            }
            data.put("signature", item.signature());
            data.put("backgroundUrl", item.backgroundUrl());
        } else {
            data.put("nickname", "");
            data.put("avatarUrl", "");
            data.put("userId", 0L);
        }
        return data;
    }

    private void success(HttpServletResponse response, Object data) throws IOException {
        response.setStatus(200);
        response.setContentType("application/json;charset=UTF-8");
        mapper.writeValue(response.getWriter(), Map.of(
                "success", true,
                "message", "ok",
                "data", data));
    }

    private static void error(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(new ObjectMapper().writeValueAsString(Map.of(
                "success", false,
                "message", message)));
    }

    private static void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
    }

    private static String neteaseStatusName(int code) {
        return switch (code) {
            case 800 -> "expired";
            case 802 -> "scanned";
            case 803 -> "confirmed";
            default -> "waiting";
        };
    }

    private static String qqStatusName(int status) {
        return switch (status) {
            case 0 -> "expired";
            case 2 -> "scanned";
            case 4 -> "confirmed";
            default -> "waiting";
        };
    }
}
