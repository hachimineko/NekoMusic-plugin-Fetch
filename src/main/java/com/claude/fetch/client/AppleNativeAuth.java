package com.claude.fetch.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Apple ID + 2FA 原生登录助手。
 *
 * <p>助手使用 amcore-hiro-go 完成 Apple 原生认证，并把会话保存在插件数据目录。
 * Java 侧只通过 JSONL RPC 请求登录、2FA 校验和 media-user-token，不保存密码。</p>
 */
public final class AppleNativeAuth implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(AppleNativeAuth.class);
    private static final String HELPER_REVISION = "amcore-1.7.1-3";
    private static final String LINUX_AMD64_RESOURCE = "/apple/bin/amlogin-linux-amd64";
    private static final long TOKEN_CACHE_MILLIS = 30_000L;

    private final ObjectMapper mapper;
    private final Path pluginDataDirectory;
    private final Object ioLock = new Object();

    private Process process;
    private BufferedWriter stdin;
    private BufferedReader stdout;
    private int nextId = 1;
    private volatile CachedToken cachedToken;

    public AppleNativeAuth(ObjectMapper mapper, Path pluginDataDirectory) {
        this.mapper = mapper;
        this.pluginDataDirectory = pluginDataDirectory;
    }

    public boolean isPlatformSupported() {
        return !helperResourcePath().isBlank();
    }

    public Status status() throws IOException {
        if (!isPlatformSupported()) {
            return Status.unavailable();
        }
        JsonNode result = rpc("status", null);
        boolean ready = result.path("ready").asBoolean(false);
        boolean loginPending = result.path("loginPending").asBoolean(false);
        List<Account> accounts = new ArrayList<>();
        for (JsonNode item : result.path("accounts")) {
            accounts.add(new Account(
                    item.path("id").asText(""),
                    item.path("name").asText(""),
                    item.path("region").asText(""),
                    item.path("ready").asBoolean(false),
                    item.path("default").asBoolean(false)));
        }
        List<String> regions = new ArrayList<>();
        for (JsonNode item : result.path("regions")) {
            String region = item.asText("");
            if (!region.isBlank()) {
                regions.add(region.toLowerCase(Locale.ROOT));
            }
        }
        return new Status(true, ready, loginPending, List.copyOf(accounts), List.copyOf(regions));
    }

    public Status statusOrUnavailable() {
        if (!isPlatformSupported()) {
            return Status.unavailable();
        }
        try {
            return status();
        } catch (IOException e) {
            logger.warn("Apple ID 登录助手状态检查失败: {}", e.getMessage());
            return Status.unavailable();
        }
    }

    public AccountData accountData() throws IOException {
        if (!isPlatformSupported()) {
            return AccountData.unavailable();
        }
        JsonNode result = rpc("account", null);
        boolean ready = result.path("ready").asBoolean(false);
        boolean loginPending = result.path("loginPending").asBoolean(false);
        List<Account> accounts = parseAccounts(result);
        String region = result.path("region").asText("").toLowerCase(Locale.ROOT);
        String account = result.path("account").asText("");
        String accountId = result.path("accountId").asText("");

        Profile profile = null;
        JsonNode profileNode = result.path("profile");
        if (profileNode.isObject() && !profileNode.isEmpty()) {
            Boolean subscriptionActive = null;
            if (profileNode.path("subscriptionActive").isBoolean()) {
                subscriptionActive = profileNode.path("subscriptionActive").asBoolean();
            }
            profile = new Profile(
                    profileNode.path("id").asText(""),
                    profileNode.path("name").asText(""),
                    profileNode.path("handle").asText(""),
                    profileNode.path("avatarUrl").asText(""),
                    subscriptionActive);
        }

        Subscription subscription = null;
        JsonNode subscriptionNode = result.path("subscription");
        if (subscriptionNode.isObject() && !subscriptionNode.isEmpty()) {
            Boolean active = null;
            if (subscriptionNode.path("active").isBoolean()) {
                active = subscriptionNode.path("active").asBoolean();
            } else if (subscriptionNode.path("active").isNull()) {
                active = null;
            }
            Long expiresAt = parseIsoMillis(subscriptionNode.path("expires_at").asText(""));
            subscription = new Subscription(
                    active,
                    subscriptionNode.path("state").asText(""),
                    subscriptionNode.path("raw_status").asText(""),
                    expiresAt,
                    subscriptionNode.path("is_family").asBoolean(false),
                    subscriptionNode.path("reason").asText(""),
                    subscriptionNode.path("source").asText(""));
        }

        return new AccountData(
                true,
                ready,
                loginPending,
                List.copyOf(accounts),
                region,
                account,
                accountId,
                profile,
                subscription);
    }

    public AccountData accountDataOrUnavailable() {
        if (!isPlatformSupported()) {
            return AccountData.unavailable();
        }
        try {
            return accountData();
        } catch (IOException e) {
            logger.warn("Apple ID 账号数据查询失败: {}", e.getMessage());
            return AccountData.unavailable();
        }
    }

    public LoginResult startLogin(String username, String password) throws IOException {
        ObjectNode params = mapper.createObjectNode();
        params.put("username", username == null ? "" : username.trim());
        params.put("password", password == null ? "" : password);
        return parseLoginResult(rpc("login_start", params));
    }

    public LoginResult verifyTwoFactor(String loginId, String code) throws IOException {
        ObjectNode params = mapper.createObjectNode();
        params.put("loginId", loginId == null ? "" : loginId.trim());
        params.put("code", code == null ? "" : code.trim());
        return parseLoginResult(rpc("login_verify", params));
    }

    public void cancelLogin(String loginId) throws IOException {
        ObjectNode params = mapper.createObjectNode();
        params.put("loginId", loginId == null ? "" : loginId.trim());
        rpc("login_cancel", params);
    }

    public TokenInfo currentToken(boolean refresh) throws IOException {
        ObjectNode params = mapper.createObjectNode();
        params.put("account", "");
        params.put("refresh", refresh);
        TokenInfo token = parseTokenInfo(rpc("token", params));
        cacheToken(token);
        return token;
    }

    /**
     * 供 AppleMusicClient 使用：没有原生会话或当前平台不支持时返回空串，
     * 由调用方继续回退到手动保存的 media-user-token。
     */
    public String tryCurrentMediaUserToken(boolean refresh) {
        if (!isPlatformSupported()) {
            return "";
        }
        if (!refresh) {
            CachedToken cached = cachedToken;
            if (cached != null && System.currentTimeMillis() < cached.expiresAtMillis()) {
                return cached.token();
            }
        }
        try {
            TokenInfo token = currentToken(refresh);
            return token.token();
        } catch (NativeAuthException e) {
            if ("no_account".equals(e.code()) || "unsupported".equals(e.code())) {
                cachedToken = null;
                return "";
            }
            logger.debug("Apple ID 原生令牌暂不可用: {}", e.getMessage());
            return "";
        } catch (IOException e) {
            logger.debug("Apple ID 原生令牌获取失败: {}", e.getMessage());
            return "";
        }
    }

    public void logout() throws IOException {
        cachedToken = null;
        if (isPlatformSupported()) {
            rpc("logout", null);
        }
    }

    public DownloadedTrack downloadTrack(String adamId, Path outputPath, List<String> qualities)
            throws IOException {
        ObjectNode params = mapper.createObjectNode();
        params.put("adamId", adamId == null ? "" : adamId.trim());
        params.put("output", outputPath == null ? "" : outputPath.toAbsolutePath().toString());
        var qualityArray = params.putArray("qualities");
        if (qualities != null) {
            for (String quality : qualities) {
                if (quality != null && !quality.isBlank()) {
                    qualityArray.add(quality.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        JsonNode result = rpc("download", params);
        return new DownloadedTrack(
                result.path("path").asText(""),
                result.path("bytes").asLong(0),
                result.path("title").asText(""),
                result.path("requestedQuality").asText(""),
                result.path("actualQuality").asText(""),
                result.path("codec").asText(""),
                result.path("sampleRate").asInt(0),
                result.path("bitDepth").asInt(0),
                result.path("bitRate").asInt(0),
                result.path("accountId").asText(""),
                result.path("region").asText(""));
    }

    @Override
    public void close() {
        synchronized (ioLock) {
            if (process == null) {
                return;
            }
            try {
                if (process.isAlive() && stdin != null) {
                    ObjectNode request = mapper.createObjectNode();
                    request.put("id", nextId++);
                    request.put("method", "shutdown");
                    writeLine(request);
                    process.waitFor(1, TimeUnit.SECONDS);
                }
            } catch (Exception ignored) {
            } finally {
                stopProcess();
            }
        }
    }

    private JsonNode rpc(String method, ObjectNode params) throws IOException {
        synchronized (ioLock) {
            ensureProcess();
            int id = nextId++;
            ObjectNode request = mapper.createObjectNode();
            request.put("id", id);
            request.put("method", method);
            if (params != null) {
                request.set("params", params);
            }
            try {
                writeLine(request);
                String line = stdout.readLine();
                if (line == null) {
                    stopProcess();
                    throw new NativeAuthException("helper_exited", "Apple ID 登录助手已退出，请重试");
                }
                JsonNode response = mapper.readTree(line);
                if (response == null || response.isMissingNode()) {
                    throw new IOException("Apple ID 登录助手返回为空");
                }
                if (!response.path("ok").asBoolean(false)) {
                    JsonNode error = response.path("error");
                    throw new NativeAuthException(
                            error.path("code").asText("failed"),
                            error.path("message").asText("Apple Music 操作失败"));
                }
                return response.path("result");
            } catch (NativeAuthException e) {
                throw e;
            } catch (IOException e) {
                stopProcess();
                throw new IOException("Apple ID 登录助手通信失败: " + e.getMessage(), e);
            }
        }
    }

    private List<Account> parseAccounts(JsonNode result) {
        List<Account> accounts = new ArrayList<>();
        for (JsonNode item : result.path("accounts")) {
            accounts.add(new Account(
                    item.path("id").asText(""),
                    item.path("name").asText(""),
                    item.path("region").asText(""),
                    item.path("ready").asBoolean(false),
                    item.path("default").asBoolean(false)));
        }
        return accounts;
    }

    private static Long parseIsoMillis(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return java.time.Instant.parse(value.trim()).toEpochMilli();
        } catch (Exception e) {
            return null;
        }
    }

    private void ensureProcess() throws IOException {
        if (process != null && process.isAlive() && stdin != null && stdout != null) {
            return;
        }
        stopProcess();
        Path helper = extractHelper();
        if (helper == null) {
            throw new NativeAuthException("unsupported", "当前平台不支持 Apple ID 原生登录");
        }
        ProcessBuilder builder = new ProcessBuilder(helper.toAbsolutePath().toString());
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        process = builder.start();
        stdin = new BufferedWriter(new OutputStreamWriter(
                process.getOutputStream(), StandardCharsets.UTF_8));
        stdout = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8));
        ObjectNode config = mapper.createObjectNode();
        config.put("stateDir", helperDirectory().toAbsolutePath().toString());
        try {
            writeLine(config);
        } catch (IOException e) {
            stopProcess();
            throw e;
        }
    }

    private void writeLine(JsonNode node) throws IOException {
        stdin.write(mapper.writeValueAsString(node));
        stdin.newLine();
        stdin.flush();
    }

    private void stopProcess() {
        try {
            if (stdin != null) {
                stdin.close();
            }
        } catch (IOException ignored) {
        }
        try {
            if (stdout != null) {
                stdout.close();
            }
        } catch (IOException ignored) {
        }
        if (process != null) {
            if (process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(1, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
        }
        process = null;
        stdin = null;
        stdout = null;
    }

    private Path extractHelper() throws IOException {
        String resource = helperResourcePath();
        if (resource.isBlank()) {
            return null;
        }
        Path directory = helperDirectory();
        Files.createDirectories(directory);
        Path target = directory.resolve("amlogin");
        Path version = directory.resolve("amlogin.version");
        if (Files.isRegularFile(target) && Files.isExecutable(target)
                && Files.isRegularFile(version)) {
            String installed = Files.readString(version, StandardCharsets.UTF_8).trim();
            if (HELPER_REVISION.equals(installed)) {
                return target;
            }
        }
        try (InputStream in = AppleNativeAuth.class.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            Path temporary = Files.createTempFile(directory, "amlogin-", ".tmp");
            try {
                Files.copy(in, temporary, StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.setPosixFilePermissions(temporary, Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE,
                            PosixFilePermission.GROUP_READ,
                            PosixFilePermission.GROUP_EXECUTE,
                            PosixFilePermission.OTHERS_READ,
                            PosixFilePermission.OTHERS_EXECUTE));
                } catch (UnsupportedOperationException ignored) {
                    temporary.toFile().setExecutable(true, false);
                }
                try {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
                Files.writeString(version, HELPER_REVISION + "\n", StandardCharsets.UTF_8);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        return target;
    }

    private Path helperDirectory() {
        return pluginDataDirectory.resolve("apple-auth");
    }

    private static String helperResourcePath() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (os.contains("linux") && ("amd64".equals(arch) || "x86_64".equals(arch))) {
            return LINUX_AMD64_RESOURCE;
        }
        return "";
    }

    private LoginResult parseLoginResult(JsonNode result) throws IOException {
        String status = result.path("status").asText("");
        if ("2fa".equals(status)) {
            return new LoginResult(true, result.path("loginId").asText(""), null);
        }
        TokenInfo token = parseTokenInfo(result);
        cacheToken(token);
        return new LoginResult(false, "", token);
    }

    private static TokenInfo parseTokenInfo(JsonNode result) throws NativeAuthException {
        String token = result.path("token").asText("");
        if (token.isBlank()) {
            throw new NativeAuthException("no_token", "Apple Music 未返回登录令牌");
        }
        return new TokenInfo(
                token,
                result.path("region").asText("").toLowerCase(Locale.ROOT),
                result.path("account").asText("Apple Music"),
                result.path("accountId").asText(""),
                result.path("next").asLong(0));
    }

    private void cacheToken(TokenInfo token) {
        cachedToken = new CachedToken(
                token.token(),
                System.currentTimeMillis() + TOKEN_CACHE_MILLIS);
    }

    public record Status(boolean available, boolean ready, boolean loginPending,
                         List<Account> accounts, List<String> regions) {
        public static Status unavailable() {
            return new Status(false, false, false, List.of(), List.of());
        }
    }

    public record Account(String id, String name, String region,
                          boolean ready, boolean defaultAccount) {
    }

    public record AccountData(boolean available, boolean ready, boolean loginPending,
                              List<Account> accounts, String region, String account,
                              String accountId, Profile profile, Subscription subscription) {
        public static AccountData unavailable() {
            return new AccountData(false, false, false, List.of(), "", "", "", null, null);
        }
    }

    public record Profile(String id, String name, String handle, String avatarUrl,
                          Boolean subscriptionActive) {
    }

    public record Subscription(Boolean active, String state, String rawStatus,
                               Long expiresAtMillis, boolean family, String reason,
                               String source) {
    }

    public record LoginResult(boolean needsTwoFactor, String loginId, TokenInfo token) {
    }

    public record TokenInfo(String token, String region, String account,
                            String accountId, long nextRefreshEpochSeconds) {
    }

    public record DownloadedTrack(String path, long bytes, String title,
                                  String requestedQuality, String actualQuality,
                                  String codec, int sampleRate, int bitDepth, int bitRate,
                                  String accountId, String region) {
    }

    private record CachedToken(String token, long expiresAtMillis) {
    }

    public static class NativeAuthException extends IOException {
        private final String code;

        public NativeAuthException(String code, String message) {
            super(message);
            this.code = code == null ? "failed" : code;
        }

        public String code() {
            return code;
        }
    }
}
