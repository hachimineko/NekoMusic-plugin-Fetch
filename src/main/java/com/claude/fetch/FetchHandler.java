package com.claude.fetch;

import com.claude.fetch.client.AppleMusicClient;
import com.claude.fetch.client.NeteaseCloudMusicClient;
import com.claude.fetch.client.QQMusicClient;
import com.claude.fetch.util.RichLyrics;
import com.neko.music.plugin.api.ExternalFetchProgress;
import com.neko.music.plugin.api.ExternalFetchRequest;
import com.neko.music.plugin.api.ExternalFetchResult;
import com.neko.music.plugin.api.PluginContext;
import com.neko.music.plugin.api.PluginMusicIngest;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 从第三方来源取链、下载并调用入库服务。 */
public final class FetchHandler {

    private static final String PLACEHOLDER_LYRICS = "[00:00.00]暂无歌词\n";
    private static final Pattern VERSION_QUALIFIER = Pattern.compile(
            "(?iu)\\s*[\\(（\\[【](?:live|remix|cover|翻唱|伴奏|instrumental|off\\s*vocal|karaoke)[\\)）\\]】]");

    private final PluginContext context;
    private final FetchConfig config;
    private final AppleMusicClient apple;
    private final NeteaseCloudMusicClient netease;
    private final QQMusicClient qq;
    private final Logger logger;

    public FetchHandler(PluginContext context, FetchConfig config,
                        AppleMusicClient apple, NeteaseCloudMusicClient netease, QQMusicClient qq) {
        this.context = context;
        this.config = config;
        this.apple = apple;
        this.netease = netease;
        this.qq = qq;
        this.logger = context.logger();
    }

    public ExternalFetchResult fetch(ExternalFetchRequest request, ExternalFetchProgress progress) {
        if (request == null) {
            return ExternalFetchResult.failure("Fetch 请求为空");
        }
        logger.info("Fetch 请求开始 source={} id={} title={} artist={}",
                request.source(), request.sourceId(), request.title(), request.artist());
        if (!context.musicIngest().hasCapacity()) {
            logger.warn("Fetch 请求被跳过：存储空间不足 title={}", request.title());
            return ExternalFetchResult.failure("存储空间不足，已暂停第三方下载入库");
        }
        Optional<String> blocked = ContentFilter.match(
                config.getContentBlacklistKeywords(), request.title(), request.artist(), request.album());
        if (blocked.isPresent()) {
            logger.info("Fetch 请求被内容过滤拦截 title={} keyword={}", request.title(), blocked.get());
            return ExternalFetchResult.failure("内容命中过滤规则: " + blocked.get());
        }
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory(context.dataDirectory(), "fetch-");
            ExternalFetchResult exactApple = tryExactApple(request, workDir, progress);
            if (exactApple != null && exactApple.success()) {
                return exactApple;
            }
            if (exactApple != null) {
                logger.info("Apple Music 歌曲 ID 直取未成功，继续执行关键词搜索 source={} id={} title={}: {}",
                        request.source(), request.sourceId(), request.title(), exactApple.message());
            }
            ExternalFetchResult appleResult = searchAndFetchApple(request, workDir, progress);
            if (appleResult.success()) {
                return appleResult;
            }
            if (!appleResult.message().isBlank()) {
                logger.info("Apple Music 未取得可入库曲目，继续回退 title={} artist={}: {}",
                        request.title(), request.artist(), appleResult.message());
            }
            ExternalFetchResult exact = tryExactNetease(request, workDir, progress);
            if (exact != null && exact.success()) {
                return exact;
            }
            if (exact != null) {
                logger.info("网易云歌曲 ID 直取未成功，继续执行关键词搜索 source={} id={} title={}: {}",
                        request.source(), request.sourceId(), request.title(), exact.message());
            }
            ExternalFetchResult neteaseResult = searchAndFetchNetease(request, workDir, progress);
            if (neteaseResult.success()) {
                return neteaseResult;
            }
            if (config.isQqSearchFillEnabled()) {
                ExternalFetchResult qqResult = searchAndFetchQq(request, workDir, progress);
                if (qqResult.success()) {
                    return qqResult;
                }
                if (qqResult.handled()) {
                    return qqResult;
                }
            }
            logger.warn("Fetch 请求未取得可入库曲目 source={} id={} title={} apple={} netease={} qqEnabled={}",
                    request.source(), request.sourceId(), request.title(),
                    appleResult.message(), neteaseResult.message(), config.isQqSearchFillEnabled());
            if (config.isNeteaseSearchFillEnabled() && neteaseResult.handled()) {
                return neteaseResult;
            }
            if (appleResult.handled()) {
                return appleResult;
            }
            return neteaseResult.handled()
                    ? neteaseResult
                    : ExternalFetchResult.failure("站内未命中，且 Fetch 插件未能从外部来源取得可下载曲目");
        } catch (Exception e) {
            logger.warn("Fetch 下载入库失败 source={} id={} title={}: {}",
                    request.source(), request.sourceId(), request.title(), e.getMessage(), e);
            return ExternalFetchResult.failure(rootMessage(e));
        } finally {
            deleteRecursively(workDir);
        }
    }

    private ExternalFetchResult tryExactApple(
            ExternalFetchRequest request, Path workDir, ExternalFetchProgress progress) throws Exception {
        if (!config.isAppleMusicEnabled()
                || !isAppleSource(request.source())
                || request.sourceId() == null
                || !request.sourceId().matches("[0-9]{1,20}")) {
            return null;
        }
        if (!apple.isConfigured()) {
            return ExternalFetchResult.failure("Apple Music 未配置 media-user-token");
        }
        long songId = Long.parseLong(request.sourceId());
        AppleMusicClient.AppleSongCandidate candidate = apple.fetchSong(songId)
                .orElse(new AppleMusicClient.AppleSongCandidate(
                        songId,
                        firstNonBlank(request.title(), ""),
                        firstNonBlank(request.artist(), ""),
                        firstNonBlank(request.album(), ""),
                        "",
                        request.durationMs()));
        Optional<PluginMusicIngest.Result> result =
                downloadApple(candidate, workDir, progress, true);
        return toResult(result, request, "Apple Music 按歌曲 ID 下载失败");
    }

    private ExternalFetchResult searchAndFetchApple(
            ExternalFetchRequest request, Path workDir, ExternalFetchProgress progress) {
        if (!config.isAppleMusicEnabled()) {
            return ExternalFetchResult.failure("Apple Music 下载未启用");
        }
        if (!apple.isConfigured()) {
            return ExternalFetchResult.failure("Apple Music 未配置 media-user-token");
        }
        if (request.title().isBlank()) {
            return ExternalFetchResult.failure("Apple Music 缺少歌名");
        }
        try {
            List<AppleMusicClient.AppleSongCandidate> candidates =
                    searchAppleCandidates(request.title(), request.artist());
            logger.info("Apple Music 搜索完成 title={} artist={} candidates={}",
                    request.title(), request.artist(), candidates.size());
            for (AppleMusicClient.AppleSongCandidate candidate : candidates) {
                try {
                    Optional<PluginMusicIngest.Result> result =
                            downloadApple(candidate, workDir, progress, false);
                    if (result.isPresent()) {
                        return toResult(result, request, "");
                    }
                } catch (AppleMusicClient.AuthenticationException e) {
                    logger.warn("Apple Music 凭据不可用，停止 Apple 候选尝试 title={}: {}",
                            request.title(), e.getMessage());
                    break;
                } catch (Exception e) {
                    logger.info("Apple Music 候选下载失败，继续尝试下一首 id={} title={}: {}",
                            candidate.id(), candidate.title(), e.getMessage());
                }
            }
            return ExternalFetchResult.failure("Apple Music 未找到可下载曲目");
        } catch (Exception e) {
            logger.warn("Apple Music 搜索失败 title={} artist={}: {}",
                    request.title(), request.artist(), e.getMessage());
            return ExternalFetchResult.failure("Apple Music 搜索失败: " + rootMessage(e));
        }
    }

    private Optional<PluginMusicIngest.Result> downloadApple(
            AppleMusicClient.AppleSongCandidate candidate,
            Path workDir,
            ExternalFetchProgress progress,
            boolean exactTitleOnly) throws Exception {
        String title = candidate.title();
        String artist = candidate.artist();
        String album = candidate.album();
        Optional<String> blocked = ContentFilter.match(
                config.getContentBlacklistKeywords(), title, artist, album);
        if (blocked.isPresent()) {
            logger.info("跳过命中内容过滤的 Apple Music 曲目 id={} title={} keyword={}",
                    candidate.id(), title, blocked.get());
            return Optional.empty();
        }
        if (title.isBlank() || NonMusicContentFilter.match(title, artist, album).isPresent()) {
            return Optional.empty();
        }

        AppleMusicClient.DownloadedAudio audio = apple.downloadAudio(
                candidate.id(), workDir,
                progress == null ? null : progress::onProgress);

        String lyrics = PLACEHOLDER_LYRICS;
        String lyricsFormat = "lrc";
        try {
            RichLyrics.Document rich = apple.fetchLyrics(candidate.id());
            if (!rich.isEmpty()) {
                lyrics = RichLyrics.serialize(rich);
                lyricsFormat = RichLyrics.FORMAT;
            }
        } catch (IOException e) {
            logger.info("Apple Music 歌词获取失败 songId={}: {}", candidate.id(), e.getMessage());
        }
        if (PLACEHOLDER_LYRICS.equals(lyrics)) {
            LyricsPayload fallback = fetchFallbackLyrics(title, artist);
            if (fallback != null) {
                lyrics = fallback.content();
                lyricsFormat = fallback.format();
                logger.info("Apple Music 缺少歌词，已回退歌词源 songId={} format={}",
                        candidate.id(), lyricsFormat);
            }
        }

        Path cover = null;
        if (candidate.coverUrl() != null && !candidate.coverUrl().isBlank()) {
            Path attempt = workDir.resolve("apple-cover-" + candidate.id() + ".jpg");
            try {
                apple.downloadToFile(candidate.coverUrl(), attempt, null);
                cover = attempt;
            } catch (IOException e) {
                logger.info("Apple Music 封面下载失败 songId={}: {}", candidate.id(), e.getMessage());
            }
        }

        int durationSeconds = audio.durationSeconds() > 0
                ? audio.durationSeconds()
                : candidate.durationMs() / 1000;
        return context.musicIngest().ingest(new PluginMusicIngest.Request(
                audio.audioFile(),
                cover,
                title,
                artist,
                album,
                "",
                "",
                durationSeconds,
                config.getNeteaseFillUploadUserId(),
                exactTitleOnly,
                lyrics,
                lyricsFormat));
    }

    private LyricsPayload fetchFallbackLyrics(String title, String artist) {
        if (title == null || title.isBlank()) {
            return null;
        }
        if (config.isNeteaseSearchFillEnabled()) {
            try {
                List<NeteaseCloudMusicClient.NeteaseSongCandidate> candidates =
                        searchCandidates(title, artist);
                for (int i = 0; i < Math.min(3, candidates.size()); i++) {
                    NeteaseCloudMusicClient.NeteaseSongCandidate candidate = candidates.get(i);
                    try {
                        NeteaseCloudMusicClient.LyricApiPayload payload =
                                netease.fetchLyricPayload(candidate.id());
                        if (payload.rich() != null && !payload.rich().isEmpty()) {
                            return new LyricsPayload(
                                    RichLyrics.serialize(payload.rich()), RichLyrics.FORMAT);
                        }
                        if (payload.primaryLrc() != null && !payload.primaryLrc().isBlank()) {
                            String lrc = RichLyrics.toLrc(payload.primaryLrc(), "lrc");
                            if (!lrc.isBlank()) {
                                return new LyricsPayload(lrc, "lrc");
                            }
                        }
                    } catch (IOException e) {
                        logger.info("Apple Music 回退网易云歌词失败 songId={}: {}",
                                candidate.id(), e.getMessage());
                    }
                }
            } catch (IOException e) {
                logger.info("Apple Music 回退网易云歌词搜索失败 title={}: {}", title, e.getMessage());
            }
        }
        if (config.isQqSearchFillEnabled()) {
            try {
                List<QQMusicClient.QqSongCandidate> candidates = searchQqCandidates(title, artist);
                for (int i = 0; i < Math.min(3, candidates.size()); i++) {
                    QQMusicClient.QqSongCandidate candidate = candidates.get(i);
                    try {
                        RichLyrics.Document rich = qq.fetchRichLyrics(candidate);
                        if (rich != null && !rich.isEmpty()) {
                            return new LyricsPayload(
                                    RichLyrics.serialize(rich), RichLyrics.FORMAT);
                        }
                    } catch (IOException e) {
                        logger.info("Apple Music 回退 QQ 歌词失败 mid={}: {}",
                                candidate.mid(), e.getMessage());
                    }
                }
            } catch (IOException e) {
                logger.info("Apple Music 回退 QQ 歌词搜索失败 title={}: {}", title, e.getMessage());
            }
        }
        return null;
    }

    private ExternalFetchResult tryExactNetease(
            ExternalFetchRequest request, Path workDir, ExternalFetchProgress progress) throws Exception {
        if (!config.isNeteaseSearchFillEnabled()
                || !"netease".equalsIgnoreCase(request.source())
                || request.sourceId() == null
                || !request.sourceId().matches("[0-9]{1,20}")) {
            return null;
        }
        long songId = Long.parseLong(request.sourceId());
        NeteaseCloudMusicClient.NeteaseSongCandidate candidate =
                new NeteaseCloudMusicClient.NeteaseSongCandidate(
                        songId, request.title(), request.artist(), request.album(), request.durationMs());
        Optional<PluginMusicIngest.Result> result =
                downloadNetease(candidate, workDir, progress, true);
        return toResult(result, request, "网易云按歌曲 ID 下载失败");
    }

    private ExternalFetchResult searchAndFetchNetease(
            ExternalFetchRequest request, Path workDir, ExternalFetchProgress progress) {
        if (!config.isNeteaseSearchFillEnabled() || request.title().isBlank()) {
            return ExternalFetchResult.failure("网易云下载未启用或缺少歌名");
        }
        try {
            List<NeteaseCloudMusicClient.NeteaseSongCandidate> candidates =
                    searchCandidates(request.title(), request.artist());
            logger.info("网易云搜索完成 title={} artist={} candidates={}",
                    request.title(), request.artist(), candidates.size());
            for (NeteaseCloudMusicClient.NeteaseSongCandidate candidate : candidates) {
                try {
                    Optional<PluginMusicIngest.Result> result =
                            downloadNetease(candidate, workDir, progress, false);
                    if (result.isPresent()) {
                        return toResult(result, request, "");
                    }
                } catch (Exception e) {
                    logger.info("网易云候选下载失败，继续尝试下一首 id={} title={}: {}",
                            candidate.id(), candidate.title(), e.getMessage());
                }
            }
            return ExternalFetchResult.failure("网易云未找到可下载曲目");
        } catch (Exception e) {
            logger.warn("网易云搜索失败 title={} artist={}: {}",
                    request.title(), request.artist(), e.getMessage());
            return ExternalFetchResult.failure("网易云搜索失败: " + rootMessage(e));
        }
    }

    private Optional<PluginMusicIngest.Result> downloadNetease(
            NeteaseCloudMusicClient.NeteaseSongCandidate candidate,
            Path workDir,
            ExternalFetchProgress progress,
            boolean exactTitleOnly) throws Exception {
        NeteaseCloudMusicClient.SongDetail detail = netease.fetchSongDetail(candidate.id())
                .orElse(new NeteaseCloudMusicClient.SongDetail(
                        candidate.title(), candidate.artist(), candidate.album(), "", candidate.durationMs()));
        String title = firstNonBlank(detail.title(), candidate.title());
        String artist = firstNonBlank(detail.artist(), candidate.artist());
        String album = firstNonBlank(detail.album(), candidate.album());
        if (title.isBlank()) {
            return Optional.empty();
        }
        Optional<String> blocked = ContentFilter.match(
                config.getContentBlacklistKeywords(), title, artist, album);
        if (blocked.isPresent()) {
            logger.info("跳过命中内容过滤的网易云曲目 id={} title={} keyword={}",
                    candidate.id(), title, blocked.get());
            return Optional.empty();
        }
        if (NonMusicContentFilter.match(title, artist, album).isPresent()) {
            return Optional.empty();
        }
        NeteaseCloudMusicClient.SongPlayUrl playUrl =
                netease.resolvePlayUrl(candidate.id(), config.getNeteaseQuality()).orElse(null);
        if (playUrl == null || playUrl.url().isBlank()) {
            return Optional.empty();
        }

        String ext = normalizeExtension(playUrl.type());
        Path audio = workDir.resolve("audio-" + candidate.id() + "." + ext);
        netease.downloadToFile(playUrl.url(), audio,
                progress == null ? null : progress::onProgress);

        String lyrics = PLACEHOLDER_LYRICS;
        String lyricsFormat = "lrc";
        try {
            NeteaseCloudMusicClient.LyricApiPayload payload = netease.fetchLyricPayload(candidate.id());
            if (payload.primaryLrc() != null && !payload.primaryLrc().isBlank()) {
                lyrics = payload.primaryLrc();
            }
            if (payload.rich() != null && !payload.rich().isEmpty()) {
                lyrics = RichLyrics.serialize(payload.rich());
                lyricsFormat = RichLyrics.FORMAT;
            }
        } catch (IOException e) {
            logger.info("网易云歌词获取失败 songId={}: {}", candidate.id(), e.getMessage());
        }

        Path cover = null;
        if (detail.coverUrl() != null && !detail.coverUrl().isBlank()) {
            Path coverAttempt = workDir.resolve("cover-" + candidate.id() + ".jpg");
            try {
                netease.downloadToFile(detail.coverUrl(), coverAttempt);
                cover = coverAttempt;
            } catch (IOException e) {
                logger.info("网易云封面下载失败 songId={}: {}", candidate.id(), e.getMessage());
            }
        }

        return context.musicIngest().ingest(new PluginMusicIngest.Request(
                audio,
                cover,
                title,
                artist,
                album,
                "",
                "",
                playUrl.durationMs() > 0 ? playUrl.durationMs() / 1000 : detail.durationMs() / 1000,
                config.getNeteaseFillUploadUserId(),
                exactTitleOnly,
                lyrics,
                lyricsFormat));
    }

    private ExternalFetchResult searchAndFetchQq(
            ExternalFetchRequest request, Path workDir, ExternalFetchProgress progress) {
        if (request.title().isBlank()) {
            return ExternalFetchResult.failure("缺少歌名");
        }
        try {
            List<QQMusicClient.QqSongCandidate> candidates = searchQqCandidates(request.title(), request.artist());
            logger.info("QQ 音乐搜索完成 title={} artist={} candidates={}",
                    request.title(), request.artist(), candidates.size());
            for (QQMusicClient.QqSongCandidate candidate : candidates) {
                try {
                    Optional<PluginMusicIngest.Result> result =
                            downloadQq(candidate, request.sourceId(), workDir, progress);
                    if (result.isPresent()) {
                        return toResult(result, request, "");
                    }
                } catch (Exception e) {
                    logger.info("QQ 候选下载失败，继续尝试下一首 mid={} title={}: {}",
                            candidate.mid(), candidate.title(), e.getMessage());
                }
            }
            return ExternalFetchResult.failure("QQ 音乐未找到可下载曲目");
        } catch (Exception e) {
            logger.warn("QQ 音乐搜索失败 title={} artist={}: {}",
                    request.title(), request.artist(), e.getMessage());
            return ExternalFetchResult.failure("QQ 音乐搜索失败: " + rootMessage(e));
        }
    }

    private Optional<PluginMusicIngest.Result> downloadQq(
            QQMusicClient.QqSongCandidate candidate,
            String preferredSourceId,
            Path workDir,
            ExternalFetchProgress progress) throws Exception {
        String title = candidate.title();
        String artist = candidate.artist();
        String album = candidate.album();
        Optional<String> blocked = ContentFilter.match(
                config.getContentBlacklistKeywords(), title, artist, album);
        if (blocked.isPresent()) {
            logger.info("跳过命中内容过滤的 QQ 曲目 mid={} title={} keyword={}",
                    candidate.mid(), title, blocked.get());
            return Optional.empty();
        }
        if (title.isBlank() || NonMusicContentFilter.match(title, artist, album).isPresent()) {
            return Optional.empty();
        }

        List<QQMusicClient.QqPlayUrl> urls =
                qq.resolvePlayUrls(candidate.mid(), candidate.mediaMid(), config.getNeteaseQuality());
        Path audio = null;
        Exception lastError = null;
        for (QQMusicClient.QqPlayUrl url : urls) {
            String ext = "flac".equalsIgnoreCase(url.type()) ? "flac" : "mp3";
            Path attempt = workDir.resolve("audio-" + candidate.mid() + "." + ext);
            try {
                qq.downloadToFile(url.url(), attempt,
                        progress == null ? null : progress::onProgress);
                audio = attempt;
                break;
            } catch (Exception e) {
                lastError = e;
                Files.deleteIfExists(attempt);
            }
        }
        if (audio == null) {
            if (lastError != null) {
                throw lastError;
            }
            return Optional.empty();
        }

        String lyrics = PLACEHOLDER_LYRICS;
        String lyricsFormat = "lrc";
        try {
            RichLyrics.Document rich = qq.fetchRichLyrics(candidate);
            if (rich != null && !rich.isEmpty()) {
                lyrics = RichLyrics.serialize(rich);
                lyricsFormat = RichLyrics.FORMAT;
            }
        } catch (IOException e) {
            logger.info("QQ 歌词获取失败 mid={}: {}", candidate.mid(), e.getMessage());
        }

        Path cover = null;
        if (candidate.coverUrl() != null && !candidate.coverUrl().isBlank()) {
            Path attempt = workDir.resolve("cover-" + candidate.mid() + ".jpg");
            try {
                qq.downloadToFile(candidate.coverUrl(), attempt, null);
                cover = attempt;
            } catch (IOException e) {
                logger.info("QQ 封面下载失败 mid={}: {}", candidate.mid(), e.getMessage());
            }
        }

        return context.musicIngest().ingest(new PluginMusicIngest.Request(
                audio,
                cover,
                title,
                artist,
                album,
                "",
                "",
                candidate.durationMs() > 0 ? candidate.durationMs() / 1000 : 0,
                config.getNeteaseFillUploadUserId(),
                false,
                lyrics,
                lyricsFormat));
    }

    private List<NeteaseCloudMusicClient.NeteaseSongCandidate> searchCandidates(
            String title, String artist) throws IOException {
        List<NeteaseCloudMusicClient.NeteaseSongCandidate> merged = new ArrayList<>();
        for (String query : searchQueries(title, artist)) {
            for (NeteaseCloudMusicClient.NeteaseSongCandidate candidate : netease.searchSongs(query, 12)) {
                if (isRelevant(candidate.title(), candidate.artist(), candidate.album(), title, artist)
                        && merged.stream().noneMatch(item -> item.id() == candidate.id())) {
                    merged.add(candidate);
                }
            }
            if (!merged.isEmpty()) {
                break;
            }
        }
        merged.sort((a, b) -> Integer.compare(score(b, title, artist), score(a, title, artist)));
        return merged;
    }

    private List<AppleMusicClient.AppleSongCandidate> searchAppleCandidates(
            String title, String artist) throws IOException {
        List<AppleMusicClient.AppleSongCandidate> merged = new ArrayList<>();
        for (String query : searchQueries(title, artist)) {
            for (AppleMusicClient.AppleSongCandidate candidate : apple.searchSongs(query, 12)) {
                if (isRelevant(candidate.title(), candidate.artist(), candidate.album(), title, artist)
                        && merged.stream().noneMatch(item -> item.id() == candidate.id())) {
                    merged.add(candidate);
                }
            }
            if (!merged.isEmpty()) {
                break;
            }
        }
        merged.sort((a, b) -> Integer.compare(score(b, title, artist), score(a, title, artist)));
        return merged;
    }

    private List<QQMusicClient.QqSongCandidate> searchQqCandidates(String title, String artist)
            throws IOException {
        List<QQMusicClient.QqSongCandidate> merged = new ArrayList<>();
        for (String query : searchQueries(title, artist)) {
            for (QQMusicClient.QqSongCandidate candidate : qq.searchSongs(query, 12)) {
                if (isRelevant(candidate.title(), candidate.artist(), candidate.album(), title, artist)
                        && merged.stream().noneMatch(item -> item.mid().equals(candidate.mid()))) {
                    merged.add(candidate);
                }
            }
            if (!merged.isEmpty()) {
                break;
            }
        }
        merged.sort((a, b) -> Integer.compare(score(b, title, artist), score(a, title, artist)));
        return merged;
    }

    private static List<String> searchQueries(String title, String artist) {
        String cleanTitle = normalize(title);
        String cleanArtist = normalize(artist);
        List<String> queries = new ArrayList<>();
        if (!cleanTitle.isBlank() && !cleanArtist.isBlank()) {
            queries.add(cleanTitle + " " + cleanArtist);
        }
        if (!cleanTitle.isBlank()) {
            queries.add(cleanTitle);
        }
        return queries;
    }

    static boolean isRelevant(String candidateTitle, String candidateArtist, String candidateAlbum,
                              String requestTitle, String requestArtist) {
        String title = normalize(requestTitle);
        String artist = normalize(requestArtist);
        String cTitle = normalize(candidateTitle);
        String cArtist = normalize(candidateArtist);
        String cAlbum = normalize(candidateAlbum);
        if (cTitle.isBlank()) {
            return false;
        }
        boolean titleMatch = containsEquivalent(cTitle, title)
                || containsEquivalent(cAlbum, title);
        if (!titleMatch) {
            return false;
        }
        return artist.isBlank() || cArtist.isBlank() || containsEquivalent(cArtist, artist);
    }

    private static boolean containsEquivalent(String container, String value) {
        if (container.isBlank() || value.isBlank()) {
            return false;
        }
        String compactContainer = compact(container);
        String compactValue = compact(value);
        return container.equals(value)
                || container.contains(value)
                || value.contains(container)
                || (!compactContainer.isBlank() && !compactValue.isBlank()
                && (compactContainer.contains(compactValue) || compactValue.contains(compactContainer)));
    }

    private static String compact(String value) {
        return value.replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }

    private static int score(Object candidate, String requestTitle, String requestArtist) {
        String title;
        String artist;
        if (candidate instanceof NeteaseCloudMusicClient.NeteaseSongCandidate item) {
            title = item.title();
            artist = item.artist();
        } else if (candidate instanceof AppleMusicClient.AppleSongCandidate item) {
            title = item.title();
            artist = item.artist();
        } else if (candidate instanceof QQMusicClient.QqSongCandidate item) {
            title = item.title();
            artist = item.artist();
        } else {
            return 0;
        }
        int score = normalize(title).equals(normalize(requestTitle)) ? 1000 : 500;
        if (normalize(artist).contains(normalize(requestArtist))) {
            score += 100;
        }
        return score;
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String normalized = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC);
        normalized = VERSION_QUALIFIER.matcher(normalized).replaceAll(" ");
        return normalized.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String normalizeExtension(String type) {
        String value = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "flac", "mp3", "m4a", "aac", "ogg", "opus", "wav" -> value;
            default -> "mp3";
        };
    }

    private static ExternalFetchResult toResult(
            Optional<PluginMusicIngest.Result> result, ExternalFetchRequest request, String fallbackMessage) {
        if (result.isEmpty()) {
            return ExternalFetchResult.failure(fallbackMessage.isBlank() ? "未取得可入库曲目" : fallbackMessage);
        }
        PluginMusicIngest.Result row = result.get();
        return ExternalFetchResult.success(row.musicId(), row.title(), row.artist());
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        return fallback == null ? "" : fallback.trim();
    }

    private static boolean isAppleSource(String source) {
        if (source == null) {
            return false;
        }
        String value = source.trim().toLowerCase(Locale.ROOT);
        return "apple".equals(value) || "apple_music".equals(value)
                || "apple-music".equals(value) || "applemusic".equals(value);
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static void deleteRecursively(Path root) {
        if (root == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private record LyricsPayload(String content, String format) {
    }
}
