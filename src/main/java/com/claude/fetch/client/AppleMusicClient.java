package com.claude.fetch.client;

import com.claude.fetch.FetchConfig;
import com.claude.fetch.util.AppleMusicLyricsParser;
import com.claude.fetch.util.HttpTransport;
import com.claude.fetch.util.OutboundUrlGuard;
import com.claude.fetch.util.RichLyrics;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Apple Music 取链、歌词与下载客户端。
 *
 * <p>完整音频来自 Apple Music 网页播放接口：
 * {@code webPlayback -> 28:ctrp256 HLS -> Widevine license -> CENC fMP4}。
 * 本地使用 FFmpeg 解密并封装为普通 M4A。歌词走 Apple 的 TTML 逐字歌词接口。</p>
 */
public class AppleMusicClient {

    private static final Logger logger = LoggerFactory.getLogger(AppleMusicClient.class);
    private static final String WEB_ORIGIN = "https://music.apple.com";
    private static final String AMP_ORIGIN = "https://amp-api.music.apple.com";
    private static final List<String> PLAYBACK_URLS = List.of(
            "https://play.music.apple.com/WebObjects/MZPlay.woa/wa/webPlayback",
            "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/webPlayback");
    private static final String DEFAULT_LICENSE_URL =
            "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense";
    private static final Set<String> ALLOWED_HOSTS = Set.of("apple.com", "mzstatic.com");
    private static final String USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/18.0 Safari/605.1.15";
    private static final String LYRICS_LANGUAGE = "zh-Hans-CN";
    private static final String AAC_FLAVOR = "28:ctrp256";
    private static final int MAX_REDIRECTS = 5;
    private static final Pattern JWT = Pattern.compile(
            "eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    private static final Pattern INDEX_SCRIPT = Pattern.compile(
            "/assets/index[~-][^\"'\\s]+\\.js");
    private static final Pattern FALLBACK_INDEX_SCRIPT = Pattern.compile(
            "/assets/index[^\"'\\s]+\\.js");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private final ObjectMapper objectMapper;
    private final FetchConfig config;
    private final AppleNativeAuth nativeAuth;
    private final HttpClient httpClient;
    private final Object tokenLock = new Object();

    private volatile String developerToken = "";
    private volatile String cachedStorefront = "";
    private volatile String cachedStorefrontToken = "";
    private volatile String ffmpegPath = "";

    public AppleMusicClient(ObjectMapper objectMapper, FetchConfig config) {
        this(objectMapper, config, null);
    }

    public AppleMusicClient(ObjectMapper objectMapper, FetchConfig config,
                            AppleNativeAuth nativeAuth) {
        this.objectMapper = objectMapper;
        this.config = config;
        this.nativeAuth = nativeAuth;
        this.httpClient = HttpTransport.createWithoutRedirects(
                Duration.ofSeconds(Math.max(10, config.getNeteaseHttpTimeoutSeconds())));
    }

    public record AppleSongCandidate(long id, String title, String artist, String album,
                                     String coverUrl, int durationMs) {
    }

    public record AppleAccountStatus(boolean configured, boolean loggedIn,
                                     String storefront, String nickname, String handle,
                                     String avatarUrl, Boolean subscriptionActive) {
        public AppleAccountStatus(boolean configured, boolean loggedIn,
                                  String storefront, String nickname) {
            this(configured, loggedIn, storefront, nickname, "", "", null);
        }
    }

    public record DownloadedAudio(Path audioFile, int durationSeconds) {
    }

    @FunctionalInterface
    public interface DownloadProgressListener {
        void onProgress(long bytesRead, long totalBytes);
    }

    public static class AuthenticationException extends IOException {
        public AuthenticationException(String message) {
            super(message);
        }
    }

    public static class UnavailableException extends IOException {
        public UnavailableException(String message) {
            super(message);
        }
    }

    public boolean isConfigured() {
        return !userToken().isBlank();
    }

    /** 按关键词搜索 Apple Music 曲目。 */
    public List<AppleSongCandidate> searchSongs(String keywords, int limit) throws IOException {
        if (keywords == null || keywords.isBlank()) {
            return List.of();
        }
        String storefront = resolveStorefront();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("term", keywords.trim());
        query.put("types", "songs");
        query.put("limit", Integer.toString(Math.max(1, Math.min(25, limit))));
        query.put("l", LYRICS_LANGUAGE);
        JsonNode root = ampGet("/v1/catalog/" + storefront + "/search", query, false);
        return searchCandidates(root);
    }

    public Optional<AppleSongCandidate> fetchSong(long songId) throws IOException {
        if (songId <= 0) {
            return Optional.empty();
        }
        String storefront = resolveStorefront();
        JsonNode root = ampGet("/v1/catalog/" + storefront + "/songs/" + songId,
                Map.of("l", LYRICS_LANGUAGE), false);
        if (root == null) {
            return Optional.empty();
        }
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(toCandidate(data.get(0)));
    }

    public RichLyrics.Document fetchLyrics(long songId) throws IOException {
        if (songId <= 0) {
            return emptyLyrics();
        }
        String storefront = resolveStorefront();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("l[lyrics]", LYRICS_LANGUAGE);
        query.put("extend", "ttmlLocalizations");
        query.put("l[script]", "en-Latn");
        for (String kind : List.of("syllable-lyrics", "lyrics")) {
            try {
                JsonNode root = ampGet(
                        "/v1/catalog/" + storefront + "/songs/" + songId + "/" + kind,
                        query, true);
                if (root == null) {
                    continue;
                }
                JsonNode attributes = root.path("data").path(0).path("attributes");
                String ttml = text(attributes, "ttmlLocalizations");
                if (ttml.isBlank()) {
                    ttml = text(attributes, "ttml");
                }
                if (ttml.isBlank()) {
                    continue;
                }
                RichLyrics.Document document =
                        AppleMusicLyricsParser.parse(ttml, LYRICS_LANGUAGE, true);
                if (!document.isEmpty()) {
                    return document;
                }
            } catch (AuthenticationException e) {
                logger.info("Apple Music 歌词需要有效登录态 songId={}: {}", songId, e.getMessage());
                return emptyLyrics();
            } catch (IOException e) {
                logger.info("Apple Music 歌词接口失败 songId={} kind={}: {}",
                        songId, kind, e.getMessage());
            }
        }
        return emptyLyrics();
    }

    public AppleAccountStatus fetchAccountStatus() {
        String token = userToken();
        if (token.isBlank()) {
            return new AppleAccountStatus(false, false, "", "", "", "", null);
        }
        try {
            String storefront = fetchStorefrontForToken(token);
            String nickname = "";
            String handle = "";
            String avatarUrl = "";
            Boolean subscriptionActive = null;
            try {
                JsonNode profile = ampGet("/v1/me/social-profile", Map.of("l", LYRICS_LANGUAGE), true);
                if (profile != null) {
                    JsonNode attributes = profile.path("data").path(0).path("attributes");
                    nickname = text(attributes, "name");
                    handle = text(attributes, "handle");
                    avatarUrl = normalizeArtworkUrl(text(attributes.path("artwork"), "url"));
                }
            } catch (IOException ignored) {
            }
            try {
                JsonNode account = ampGet("/v1/me/account", Map.of("meta", "subscription"), true);
                if (account != null) {
                    JsonNode active = account.path("meta").path("subscription").path("active");
                    if (active.isBoolean()) {
                        subscriptionActive = active.asBoolean();
                    } else if (active.isTextual()) {
                        String value = active.asText("").trim().toLowerCase(Locale.ROOT);
                        if ("true".equals(value) || "1".equals(value)) {
                            subscriptionActive = true;
                        } else if ("false".equals(value) || "0".equals(value)) {
                            subscriptionActive = false;
                        }
                    }
                    if (avatarUrl.isBlank()) {
                        JsonNode attributes = account.path("data").path(0).path("attributes");
                        avatarUrl = normalizeArtworkUrl(text(attributes.path("avatarArtwork"), "url"));
                    }
                }
            } catch (IOException ignored) {
            }
            return new AppleAccountStatus(true, true, storefront, nickname, handle,
                    avatarUrl, subscriptionActive);
        } catch (IOException | RuntimeException e) {
            logger.info("Apple Music 凭据状态检查失败: {}", e.getMessage());
            return new AppleAccountStatus(true, false, "", "", "", "", null);
        }
    }

    /** Apple 原生下载档位顺位：优先杜比全景声，其次 Hi-Res 无损、无损 ALAC。 */
    static final List<String> NATIVE_QUALITY_CHAIN =
            List.of("atmos", "hires", "lossless");

    /**
     * 优先通过原生会话下载杜比全景声（不可用时依次降级 Hi-Res 无损、无损 ALAC），
     * 全部不可用时回退 Apple Music 网页播放的加密 AAC 256。
     */
    public DownloadedAudio downloadAudio(long songId, Path workDir,
                                         DownloadProgressListener listener) throws IOException {
        if (nativeAuth != null && !nativeAuth.tryCurrentMediaUserToken(false).isBlank()) {
            Path nativeAudio = workDir.resolve("apple-" + songId + "-native.m4a");
            try {
                AppleNativeAuth.DownloadedTrack track = nativeAuth.downloadTrack(
                        Long.toString(songId),
                        nativeAudio,
                        NATIVE_QUALITY_CHAIN);
                logger.info("Apple Music 原生下载完成 songId={} requested={} actual={} codec={} "
                                + "sampleRate={} bitDepth={} bitRate={}",
                        songId,
                        track.requestedQuality(),
                        track.actualQuality(),
                        track.codec(),
                        track.sampleRate(),
                        track.bitDepth(),
                        track.bitRate());
                return new DownloadedAudio(nativeAudio, 0);
            } catch (IOException e) {
                logger.info("Apple Music 原生下载失败，回退 AAC 256 songId={}: {}",
                        songId, e.getMessage());
                try {
                    Files.deleteIfExists(nativeAudio);
                } catch (IOException ignored) {
                }
            }
        }
        Playback playback = resolvePlayback(songId);
        Path encrypted = workDir.resolve("apple-" + songId + ".encrypted.mp4");
        Path decrypted = workDir.resolve("apple-" + songId + ".m4a");
        downloadToFile(playback.mediaUrl(), encrypted, listener);
        try {
            decryptWithFfmpeg(encrypted, decrypted, playback.contentKey());
        } finally {
            try {
                Files.deleteIfExists(encrypted);
            } catch (IOException ignored) {
            }
        }
        int duration = playback.durationSeconds() > 0
                ? Math.max(1, (int) Math.round(playback.durationSeconds())) : 0;
        return new DownloadedAudio(decrypted, duration);
    }

    public void downloadToFile(String url, Path destination,
                               DownloadProgressListener listener) throws IOException {
        HttpResponse<InputStream> response = openStream(
                url, cdnHeaders(), Duration.ofMinutes(15));
        if (response.statusCode() != 200) {
            response.body().close();
            throw new IOException("Apple Music 下载失败 HTTP " + response.statusCode());
        }
        long totalBytes = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        Path parent = destination.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        long bytesRead = 0;
        long lastReported = 0;
        try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(destination)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                bytesRead += read;
                if (listener != null && (bytesRead - lastReported >= 512 * 1024
                        || bytesRead == totalBytes)) {
                    lastReported = bytesRead;
                    listener.onProgress(bytesRead, totalBytes);
                }
            }
            if (listener != null && lastReported != bytesRead) {
                listener.onProgress(bytesRead, totalBytes);
            }
        }
        if (totalBytes >= 0 && bytesRead != totalBytes) {
            throw new IOException("Apple Music 下载不完整：期望 " + totalBytes
                    + " 字节，实际 " + bytesRead);
        }
    }

    private Playback resolvePlayback(long songId) throws IOException {
        String userToken = userToken();
        if (userToken.isBlank()) {
            throw new AuthenticationException("Apple Music 未配置 media-user-token");
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("salableAdamId", Long.toString(songId));
        body.put("language", "en-US");

        JsonNode song = null;
        String lastError = "";
        for (String endpoint : PLAYBACK_URLS) {
            JsonNodeResponse response = postJsonResponse(endpoint, body, userToken);
            if (response.status() == 401 || response.status() == 403) {
                throw new AuthenticationException("Apple Music 登录凭据已失效");
            }
            if (response.status() == 404 || response.status() == 405
                    || response.status() < 200 || response.status() >= 300) {
                lastError = "HTTP " + response.status();
                continue;
            }
            JsonNode json = response.json();
            if (json == null) {
                lastError = "空响应";
                continue;
            }
            String failure = json.path("failureType").asText("");
            if (!failure.isBlank() && !"0".equals(failure)) {
                if ("2002".equals(failure)) {
                    throw new AuthenticationException("Apple Music 登录凭据已失效");
                }
                throw new UnavailableException("Apple Music 暂不可播放（" + failure + "）");
            }
            JsonNode songList = json.path("songList");
            if (songList.isArray() && !songList.isEmpty()) {
                song = songList.get(0);
                break;
            }
        }
        if (song == null) {
            throw new UnavailableException("Apple Music 没有返回可播放资源"
                    + (lastError.isBlank() ? "" : ": " + lastError));
        }

        String licenseUrl = text(song, "hls-key-server-url");
        if (licenseUrl.isBlank() || !licenseUrl.startsWith("https://")) {
            licenseUrl = DEFAULT_LICENSE_URL;
        }

        String playlistUrl = "";
        for (JsonNode asset : song.path("assets")) {
            if (AAC_FLAVOR.equals(asset.path("flavor").asText(""))) {
                String candidate = asset.path("URL").asText("");
                if (!candidate.isBlank()) {
                    playlistUrl = candidate;
                    String assetLicense = asset.path("license-url").asText("");
                    if (!assetLicense.isBlank() && assetLicense.startsWith("https://")) {
                        licenseUrl = assetLicense;
                    }
                    break;
                }
            }
        }
        if (playlistUrl.isBlank()) {
            playlistUrl = text(song, "hls-playlist-url");
        }
        if (playlistUrl.isBlank()) {
            throw new UnavailableException("Apple Music 没有 AAC 256k 播放资源");
        }

        Playlist playlist = resolveMediaPlaylist(playlistUrl, 0);
        AppleWidevineCdm.Challenge challenge = AppleWidevineCdm.challenge(playlist.kid());
        ObjectNode licenseBody = objectMapper.createObjectNode();
        licenseBody.put("challenge",
                Base64.getEncoder().encodeToString(challenge.bytes()));
        licenseBody.put("key-system", "com.widevine.alpha");
        licenseBody.put("uri", playlist.keyUri());
        licenseBody.put("adamId", Long.toString(songId));
        licenseBody.put("isLibrary", false);
        licenseBody.put("user-initiated", true);

        JsonNodeResponse licenseResponse = postJsonResponse(licenseUrl, licenseBody, userToken);
        if (licenseResponse.status() == 401 || licenseResponse.status() == 403) {
            throw new AuthenticationException("Apple Music 许可证认证失败");
        }
        if (licenseResponse.status() < 200 || licenseResponse.status() >= 300) {
            throw new IOException("Apple Music 许可证接口 HTTP " + licenseResponse.status());
        }
        JsonNode licenseJson = licenseResponse.json();
        if (licenseJson == null) {
            throw new IOException("Apple Music 许可证响应为空");
        }
        String failure = licenseJson.path("failureType").asText("");
        if (!failure.isBlank() && !"0".equals(failure)) {
            if ("2002".equals(failure)) {
                throw new AuthenticationException("Apple Music 登录凭据已失效");
            }
            throw new UnavailableException("Apple Music 拒绝许可证（" + failure + "）");
        }
        if (licenseJson.has("errorCode") && licenseJson.path("errorCode").asInt(0) != 0
                || licenseJson.has("status") && licenseJson.path("status").asInt(0) != 0) {
            throw new UnavailableException("Apple Music 拒绝许可证");
        }
        String licenseB64 = licenseJson.path("license").asText("");
        if (licenseB64.isBlank()) {
            throw new UnavailableException("Apple Music 未返回许可证");
        }
        byte[] licenseBytes;
        try {
            licenseBytes = Base64.getMimeDecoder().decode(licenseB64);
        } catch (IllegalArgumentException e) {
            throw new IOException("Apple Music 许可证 Base64 无效", e);
        }
        byte[] contentKey = AppleWidevineCdm.contentKey(
                challenge, licenseBytes, playlist.kid());
        return new Playback(playlist.mediaUrl(), contentKey, playlist.durationSeconds());
    }

    private Playlist resolveMediaPlaylist(String url, int depth) throws IOException {
        if (depth > 2) {
            throw new UnavailableException("Apple Music 播放列表嵌套过深");
        }
        String content = getText(url, cdnHeaders());
        if (content.contains("#EXT-X-STREAM-INF")) {
            Variant best = selectAacVariant(content, url);
            if (best == null) {
                throw new UnavailableException("Apple Music 播放列表没有 AAC 音质");
            }
            return resolveMediaPlaylist(best.url(), depth + 1);
        }

        String mediaUrl = "";
        String keyUri = "";
        int keyScore = 0;
        double duration = 0;
        for (String rawLine : content.split("\\R")) {
            String line = rawLine.trim();
            if (line.startsWith("#EXTINF:")) {
                String value = line.substring(8);
                int comma = value.indexOf(',');
                if (comma >= 0) {
                    value = value.substring(0, comma);
                }
                try {
                    double seconds = Double.parseDouble(value.trim());
                    if (seconds > 0) {
                        duration += seconds;
                    }
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Map<String, String> attrs = parseAttributes(line.substring(11));
                String uri = attrs.getOrDefault("URI", "");
                if (!uri.isBlank()) {
                    mediaUrl = resolveUri(url, uri);
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                Map<String, String> attrs = parseAttributes(line.substring(11));
                String method = attrs.getOrDefault("METHOD", "").toUpperCase(Locale.ROOT);
                String keyFormat = attrs.getOrDefault("KEYFORMAT", "").toUpperCase(Locale.ROOT);
                String uri = attrs.getOrDefault("URI", "");
                if (uri.isBlank() || "NONE".equals(method) || !uri.startsWith("data:")) {
                    continue;
                }
                int score = 0;
                if (keyFormat.contains("EDEF8BA9")) {
                    score = method.contains("CTR") ? 100 : 90;
                } else if (method.contains("SAMPLE-AES-CTR")
                        || method.contains("ISO-23001-7")) {
                    score = 80;
                } else {
                    // Apple 的 AAC 网页播放通常只在 data URI 里携带 KID；
                    // 没有其他 Widevine 标记时仍优先尝试该密钥。
                    score = 1;
                }
                if (score > keyScore) {
                    keyScore = score;
                    keyUri = uri;
                }
            }
        }
        if (mediaUrl.isBlank()) {
            throw new UnavailableException("Apple Music 播放列表缺少媒体地址");
        }
        if (keyUri.isBlank()) {
            throw new UnavailableException("Apple Music 没有可用的 Widevine 密钥");
        }
        int comma = keyUri.indexOf(',');
        if (comma < 0 || comma + 1 >= keyUri.length()) {
            throw new UnavailableException("Apple Music 密钥 URI 无效");
        }
        byte[] kid;
        try {
            kid = Base64.getDecoder().decode(keyUri.substring(comma + 1).trim());
        } catch (IllegalArgumentException e) {
            throw new IOException("Apple Music KID 解码失败", e);
        }
        if (kid.length == 0) {
            throw new UnavailableException("Apple Music KID 为空");
        }
        return new Playlist(mediaUrl, keyUri, kid, duration);
    }

    static Variant selectAacVariant(String master, String baseUrl) {
        List<Variant> variants = new ArrayList<>();
        Map<String, String> pending = null;
        for (String rawLine : master.split("\\R")) {
            String line = rawLine.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pending = parseAttributes(line.substring(18));
            } else if (pending != null && !line.isBlank() && !line.startsWith("#")) {
                String audio = pending.getOrDefault("AUDIO", "").toUpperCase(Locale.ROOT);
                String codecs = pending.getOrDefault("CODECS", "").toUpperCase(Locale.ROOT);
                long bandwidth = parseLong(pending.getOrDefault("BANDWIDTH",
                        pending.getOrDefault("AVERAGE-BANDWIDTH", "0")));
                int score = 0;
                if (audio.contains("ALAC") || audio.contains("ATMOS")
                        || audio.contains("AC3") || audio.contains("HE-")) {
                    score = -1;
                } else if (audio.contains("AUDIO-STEREO-256")) {
                    score = 1000;
                } else if (audio.contains("AUDIO-STEREO-")) {
                    score = 800;
                } else if (codecs.contains("MP4A.40.2")) {
                    score = 500;
                } else if (codecs.contains("MP4A")) {
                    score = 300;
                }
                if (score > 0) {
                    variants.add(new Variant(resolveUri(baseUrl, line), score, bandwidth));
                }
                pending = null;
            }
        }
        return variants.stream()
                .max((left, right) -> {
                    int score = Integer.compare(left.score(), right.score());
                    return score != 0 ? score : Long.compare(left.bandwidth(), right.bandwidth());
                })
                .orElse(null);
    }

    private List<AppleSongCandidate> searchCandidates(JsonNode root) {
        List<AppleSongCandidate> songs = new ArrayList<>();
        if (root == null) {
            return songs;
        }
        for (JsonNode item : root.path("results").path("songs").path("data")) {
            AppleSongCandidate candidate = toCandidate(item);
            if (candidate != null) {
                songs.add(candidate);
            }
        }
        return songs;
    }

    static AppleSongCandidate toCandidate(JsonNode item) {
        if (item == null) {
            return null;
        }
        String type = item.path("type").asText("");
        if (!type.isBlank() && !"songs".equals(type)) {
            return null;
        }
        String idText = item.path("id").asText("");
        if (!NUMBER.matcher(idText).matches()) {
            return null;
        }
        JsonNode attributes = item.path("attributes");
        String title = text(attributes, "name").trim();
        if (title.isBlank()) {
            return null;
        }
        String artist = text(attributes, "artistName").trim();
        String album = text(attributes, "albumName").trim();
        String artwork = text(attributes.path("artwork"), "url");
        if (!artwork.isBlank()) {
            artwork = artwork.replace("{w}", "600").replace("{h}", "600")
                    .replace("{c}", "bb");
        }
        long id;
        try {
            id = Long.parseLong(idText);
        } catch (NumberFormatException e) {
            return null;
        }
        return new AppleSongCandidate(
                id,
                title,
                artist,
                album,
                artwork,
                attributes.path("durationInMillis").asInt(0));
    }

    private JsonNode ampGet(String path, Map<String, String> query, boolean personal)
            throws IOException {
        String url = buildQueryUri(AMP_ORIGIN + path, query);
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = developerToken(attempt > 0);
            Map<String, String> headers = ampHeaders(token, personal ? userToken() : "");
            HttpResponse<String> response = sendString(
                    url, "GET", null, headers, requestTimeout());
            if (response.statusCode() == 401 && attempt == 0) {
                continue;
            }
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new AuthenticationException("Apple Music 接口认证失败");
            }
            if (response.statusCode() == 404) {
                return null;
            }
            if (!HttpTransport.isSuccess(response.statusCode())) {
                throw new IOException("Apple Music 接口 HTTP " + response.statusCode());
            }
            return objectMapper.readTree(response.body());
        }
        throw new AuthenticationException("Apple Music 接口认证失败");
    }

    private JsonNodeResponse postJsonResponse(String url, JsonNode body, String userToken)
            throws IOException {
        String payload = objectMapper.writeValueAsString(body);
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = developerToken(attempt > 0);
            Map<String, String> headers = playbackHeaders(token, userToken);
            HttpResponse<String> response = sendString(
                    url, "POST", payload, headers, requestTimeout());
            if (response.statusCode() == 401 && attempt == 0) {
                continue;
            }
            JsonNode json = null;
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    json = objectMapper.readTree(response.body());
                } catch (Exception ignored) {
                }
            }
            return new JsonNodeResponse(response.statusCode(), json);
        }
        return new JsonNodeResponse(401, null);
    }

    private String developerToken(boolean refresh) throws IOException {
        String cached = developerToken;
        if (!refresh && isValidDeveloperToken(cached)) {
            return cached;
        }
        synchronized (tokenLock) {
            if (!refresh && isValidDeveloperToken(developerToken)) {
                return developerToken;
            }
            String fetched = fetchDeveloperTokenFromWeb();
            developerToken = fetched;
            return fetched;
        }
    }

    private boolean isValidDeveloperToken(String token) {
        if (token == null || token.isBlank() || token.length() > 4096
                || !token.matches("[\\w-]+\\.[\\w-]+\\.[\\w-]+")) {
            return false;
        }
        long expiry = jwtExpiryMillis(token);
        return expiry > System.currentTimeMillis() + 5 * 60_000L;
    }

    private long jwtExpiryMillis(String token) {
        String[] parts = token == null ? new String[0] : token.split("\\.");
        if (parts.length < 2) {
            return 0;
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(padBase64(parts[1]));
            JsonNode json = objectMapper.readTree(payload);
            return json.path("exp").asLong(0) * 1_000L;
        } catch (Exception e) {
            return 0;
        }
    }

    private String fetchDeveloperTokenFromWeb() throws IOException {
        String page = getText(WEB_ORIGIN + "/us/browse", browserHeaders());
        String token = findDeveloperToken(page);
        if (token != null) {
            return token;
        }
        List<String> scripts = new ArrayList<>();
        Matcher matcher = INDEX_SCRIPT.matcher(page);
        while (matcher.find() && scripts.size() < 12) {
            scripts.add(matcher.group());
        }
        matcher = FALLBACK_INDEX_SCRIPT.matcher(page);
        while (matcher.find() && scripts.size() < 16) {
            String path = matcher.group();
            if (!scripts.contains(path)) {
                scripts.add(path);
            }
        }
        for (String script : scripts) {
            try {
                String content = getText(WEB_ORIGIN + script, browserHeaders());
                token = findDeveloperToken(content);
                if (token != null) {
                    return token;
                }
            } catch (IOException ignored) {
            }
        }
        throw new IOException("无法从 Apple Music 网页获取开发者令牌");
    }

    private String findDeveloperToken(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher matcher = JWT.matcher(text);
        while (matcher.find()) {
            if (isValidDeveloperToken(matcher.group())) {
                return matcher.group();
            }
        }
        return null;
    }

    private String resolveStorefront() throws IOException {
        String configured = normalizeStorefront(config.getAppleMusicStorefront());
        if (!configured.isBlank() && !"auto".equals(configured)) {
            return configured;
        }
        String token = userToken();
        if (token.isBlank()) {
            return "us";
        }
        if (token.equals(cachedStorefrontToken) && !cachedStorefront.isBlank()) {
            return cachedStorefront;
        }
        try {
            String storefront = fetchStorefrontForToken(token);
            cachedStorefront = storefront;
            cachedStorefrontToken = token;
            return storefront;
        } catch (IOException e) {
            logger.info("无法解析 Apple Music 账号地区，回退 US: {}", e.getMessage());
            return "us";
        }
    }

    private String fetchStorefrontForToken(String token) throws IOException {
        String url = buildQueryUri(AMP_ORIGIN + "/v1/me/storefront", Map.of());
        for (int attempt = 0; attempt < 2; attempt++) {
            String dev = developerToken(attempt > 0);
            HttpResponse<String> response = sendString(
                    url, "GET", null, ampHeaders(dev, token), requestTimeout());
            if (response.statusCode() == 401 && attempt == 0) {
                continue;
            }
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new AuthenticationException("Apple Music 登录凭据无效");
            }
            if (!HttpTransport.isSuccess(response.statusCode())) {
                throw new IOException("Apple Music 地区接口 HTTP " + response.statusCode());
            }
            JsonNode root = objectMapper.readTree(response.body());
            String id = root.path("data").path(0).path("id").asText("");
            if (!id.matches("[a-zA-Z]{2}")) {
                throw new IOException("Apple Music 未返回账号地区");
            }
            return id.toLowerCase(Locale.ROOT);
        }
        throw new AuthenticationException("Apple Music 登录凭据无效");
    }

    private String getText(String url, Map<String, String> headers) throws IOException {
        HttpResponse<String> response = sendString(
                url, "GET", null, headers, requestTimeout());
        if (!HttpTransport.isSuccess(response.statusCode())) {
            throw new IOException("Apple Music 请求 HTTP " + response.statusCode());
        }
        return response.body();
    }

    private HttpResponse<String> sendString(
            String url,
            String method,
            String body,
            Map<String, String> headers,
            Duration timeout
    ) throws IOException {
        URI target = OutboundUrlGuard.requireAllowedHttpUrl(url, ALLOWED_HOSTS);
        for (int hop = 0; ; hop++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(target)
                    .timeout(timeout)
                    .GET();
            if ("POST".equals(method)) {
                builder.POST(HttpRequest.BodyPublishers.ofString(
                        body == null ? "" : body, StandardCharsets.UTF_8));
            }
            headers.forEach(builder::header);
            HttpResponse<String> response = HttpTransport.sendString(
                    httpClient, builder.build(), "请求 Apple Music 被中断");
            if (!isRedirect(response.statusCode())) {
                return response;
            }
            if (hop >= MAX_REDIRECTS) {
                throw new IOException("Apple Music 重定向次数过多");
            }
            String location = response.headers().firstValue("location").orElse("");
            if (location.isBlank()) {
                throw new IOException("Apple Music 重定向缺少地址");
            }
            target = OutboundUrlGuard.requireAllowedHttpUrl(
                    target.resolve(location.trim()).toString(), ALLOWED_HOSTS);
        }
    }

    private HttpResponse<InputStream> openStream(
            String url, Map<String, String> headers, Duration timeout) throws IOException {
        URI target = OutboundUrlGuard.requireAllowedHttpUrl(url, ALLOWED_HOSTS);
        for (int hop = 0; ; hop++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(target)
                    .timeout(timeout)
                    .GET();
            headers.forEach(builder::header);
            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(builder.build(),
                        HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("下载 Apple Music 音频被中断", e);
            }
            if (!isRedirect(response.statusCode())) {
                return response;
            }
            String location = response.headers().firstValue("location").orElse("");
            response.body().close();
            if (hop >= MAX_REDIRECTS) {
                throw new IOException("Apple Music 音频重定向次数过多");
            }
            if (location.isBlank()) {
                throw new IOException("Apple Music 音频重定向缺少地址");
            }
            target = OutboundUrlGuard.requireAllowedHttpUrl(
                    target.resolve(location.trim()).toString(), ALLOWED_HOSTS);
        }
    }

    private void decryptWithFfmpeg(Path encrypted, Path decrypted, byte[] contentKey)
            throws IOException {
        String ffmpeg = findFfmpeg();
        String keyHex = hex(contentKey);
        ProcessBuilder builder = new ProcessBuilder(
                ffmpeg,
                "-hide_banner",
                "-loglevel", "error",
                "-nostdin",
                "-y",
                "-decryption_key", keyHex,
                "-i", encrypted.toAbsolutePath().toString(),
                "-map", "0:a:0",
                "-c", "copy",
                "-movflags", "+faststart",
                decrypted.toAbsolutePath().toString());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = Thread.startVirtualThread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = in.read(buffer)) != -1 && output.size() < 64 * 1024) {
                    output.write(buffer, 0, read);
                }
                while (in.read(buffer) != -1) {
                    // 丢弃超出上限的 FFmpeg 日志，避免管道阻塞。
                }
            } catch (IOException ignored) {
            }
        });
        try {
            boolean finished = process.waitFor(180, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new IOException("FFmpeg 解密 Apple Music 音频超时");
            }
            reader.join(3_000);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("FFmpeg 解密 Apple Music 音频被中断", e);
        }
        if (process.exitValue() != 0 || !Files.isRegularFile(decrypted)
                || Files.size(decrypted) < 1024) {
            String detail = output.toString(StandardCharsets.UTF_8).trim();
            throw new IOException("FFmpeg 解密 Apple Music 音频失败"
                    + (detail.isBlank() ? "" : ": " + detail));
        }
    }

    private String findFfmpeg() throws IOException {
        String cached = ffmpegPath;
        if (!cached.isBlank()) {
            return cached;
        }
        synchronized (this) {
            if (!ffmpegPath.isBlank()) {
                return ffmpegPath;
            }
            List<String> candidates = new ArrayList<>();
            String env = System.getenv("FFMPEG_PATH");
            if (env != null && !env.isBlank()) {
                candidates.add(env.trim());
            }
            String property = System.getProperty("neko.ffmpeg");
            if (property != null && !property.isBlank()) {
                candidates.add(property.trim());
            }
            candidates.addAll(List.of(
                    "ffmpeg", "/usr/bin/ffmpeg", "/usr/local/bin/ffmpeg", "/bin/ffmpeg"));
            for (String candidate : candidates) {
                if (probeExecutable(candidate)) {
                    ffmpegPath = candidate;
                    return candidate;
                }
            }
            throw new IOException("未找到 FFmpeg，无法解密 Apple Music 音频");
        }
    }

    private static boolean probeExecutable(String command) {
        try {
            Process process = new ProcessBuilder(command, "-version")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Map<String, String> browserHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", USER_AGENT);
        headers.put("Origin", WEB_ORIGIN);
        headers.put("Referer", WEB_ORIGIN + "/");
        headers.put("Accept", "application/json, text/plain, */*");
        return headers;
    }

    private Map<String, String> cdnHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", USER_AGENT);
        headers.put("Origin", WEB_ORIGIN);
        headers.put("Referer", WEB_ORIGIN + "/");
        headers.put("Accept", "*/*");
        return headers;
    }

    private Map<String, String> ampHeaders(String token, String mediaUserToken) {
        Map<String, String> headers = browserHeaders();
        headers.put("Accept", "application/json");
        headers.put("Authorization", "Bearer " + token);
        if (mediaUserToken != null && !mediaUserToken.isBlank()) {
            headers.put("media-user-token", mediaUserToken);
        }
        return headers;
    }

    private Map<String, String> playbackHeaders(String token, String mediaUserToken) {
        Map<String, String> headers = browserHeaders();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");
        headers.put("Authorization", "Bearer " + token);
        headers.put("X-Apple-Music-User-Token", mediaUserToken);
        headers.put("media-user-token", mediaUserToken);
        return headers;
    }

    private String userToken() {
        if (nativeAuth != null) {
            String nativeToken = nativeAuth.tryCurrentMediaUserToken(false);
            if (nativeToken != null && !nativeToken.isBlank()) {
                return nativeToken;
            }
        }
        return configuredUserToken();
    }

    private String configuredUserToken() {
        String raw = config.getAppleMusicMediaUserToken();
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.contains("media-user-token")) {
            for (String part : trimmed.split(";")) {
                String item = part.trim();
                int equals = item.indexOf('=');
                if (equals <= 0) {
                    continue;
                }
                String name = item.substring(0, equals).trim();
                if (!"media-user-token".equalsIgnoreCase(name)) {
                    continue;
                }
                String value = item.substring(equals + 1).trim();
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1);
                }
                try {
                    return URLDecoder.decode(value, StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return value;
                }
            }
            return "";
        }
        return trimmed.contains(";") ? "" : trimmed;
    }

    private static String buildQueryUri(String base, Map<String, String> query) {
        if (query == null || query.isEmpty()) {
            return base;
        }
        StringBuilder out = new StringBuilder(base);
        boolean first = true;
        for (Map.Entry<String, String> entry : query.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            out.append(first ? '?' : '&');
            first = false;
            out.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
            out.append('=');
            out.append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return out.toString();
    }

    static Map<String, String> parseAttributes(String raw) {
        Map<String, String> attrs = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return attrs;
        }
        StringBuilder key = new StringBuilder();
        StringBuilder value = new StringBuilder();
        boolean inKey = true;
        boolean quoted = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (inKey && c == '=') {
                inKey = false;
            } else if (!inKey && c == '"') {
                quoted = !quoted;
                value.append(c);
            } else if (!inKey && c == ',' && !quoted) {
                putAttribute(attrs, key, value);
                key.setLength(0);
                value.setLength(0);
                inKey = true;
            } else if (inKey) {
                key.append(c);
            } else {
                value.append(c);
            }
        }
        putAttribute(attrs, key, value);
        return attrs;
    }

    private static void putAttribute(Map<String, String> attrs,
                                     StringBuilder key, StringBuilder value) {
        String name = key.toString().trim();
        if (name.isEmpty()) {
            return;
        }
        String text = value.toString().trim();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        attrs.put(name, text);
    }

    private static String resolveUri(String baseUrl, String reference) {
        if (reference == null || reference.isBlank()) {
            return "";
        }
        if (reference.startsWith("http://") || reference.startsWith("https://")) {
            return reference;
        }
        return URI.create(baseUrl).resolve(reference.trim()).toString();
    }

    private static String normalizeStorefront(String value) {
        if (value == null || value.isBlank()) {
            return "auto";
        }
        String trimmed = value.trim().toLowerCase(Locale.ROOT);
        return trimmed.matches("[a-z]{2}") || "auto".equals(trimmed) ? trimmed : "auto";
    }

    private static boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303
                || statusCode == 307 || statusCode == 308;
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return "";
        }
        JsonNode value = node.path(field);
        return value.isTextual() ? value.asText("") : "";
    }

    private static String normalizeArtworkUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.trim()
                .replace("{w}", "300")
                .replace("{h}", "300")
                .replace("{size}", "300")
                .replace("{c}", "bb");
    }

    private static String text(String raw) {
        return raw == null ? "" : raw.trim();
    }

    private static String padBase64(String value) {
        int remainder = value.length() % 4;
        return remainder == 0 ? value : value + "=".repeat(4 - remainder);
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            out.append(String.format("%02x", value));
        }
        return out.toString();
    }

    private static RichLyrics.Document emptyLyrics() {
        return new RichLyrics.Document(RichLyrics.VERSION, List.of());
    }

    private Duration requestTimeout() {
        return Duration.ofSeconds(Math.max(10, config.getNeteaseHttpTimeoutSeconds()));
    }

    private record Playback(String mediaUrl, byte[] contentKey, double durationSeconds) {
    }

    private record Playlist(String mediaUrl, String keyUri, byte[] kid, double durationSeconds) {
    }

    record Variant(String url, int score, long bandwidth) {
    }

    private record JsonNodeResponse(int status, JsonNode json) {
    }
}
