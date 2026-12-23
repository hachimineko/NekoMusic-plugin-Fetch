package com.claude.fetch;

import com.claude.fetch.client.AppleMusicClient;
import com.claude.fetch.client.NeteaseCloudMusicClient;
import com.claude.fetch.client.QQMusicClient;
import com.claude.fetch.util.RichLyrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.neko.music.plugin.api.ExternalFetchProgress;
import com.neko.music.plugin.api.ExternalFetchRequest;
import com.neko.music.plugin.api.ExternalFetchResult;
import com.neko.music.plugin.api.PluginAdmin;
import com.neko.music.plugin.api.PluginContext;
import com.neko.music.plugin.api.PluginEventBus;
import com.neko.music.plugin.api.PluginHooks;
import com.neko.music.plugin.api.PluginMusicIngest;
import com.neko.music.plugin.api.PluginRoutes;
import com.neko.music.plugin.api.PluginScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchHandlerPriorityTest {

    @TempDir
    Path tempDir;

    @Test
    void usesAppleMusicBeforeNeteaseAndQq() throws Exception {
        FetchConfig config = appleConfig();
        AtomicBoolean neteaseCalled = new AtomicBoolean();
        AtomicBoolean qqCalled = new AtomicBoolean();
        FakeNetease netease = new FakeNetease(config, neteaseCalled);
        FakeQq qq = new FakeQq(config, qqCalled);
        FakeApple apple = new FakeApple(config, true);
        FakeContext context = new FakeContext(tempDir);

        ExternalFetchResult result = new FetchHandler(context, config, apple, netease, qq)
                .fetch(new ExternalFetchRequest("search", "", "Apple Song", "Apple Artist", "", 0), null);

        assertTrue(result.success());
        assertEquals(42, result.musicId());
        assertTrue(apple.downloadCalled);
        assertFalse(neteaseCalled.get());
        assertFalse(qqCalled.get());
        assertEquals("neko-v1", context.lastLyricsFormat);
    }

    @Test
    void fallsBackToNeteaseWhenAppleMusicHasNoMatch() throws Exception {
        FetchConfig config = appleConfig();
        AtomicBoolean neteaseCalled = new AtomicBoolean();
        AtomicBoolean qqCalled = new AtomicBoolean();
        FakeNetease netease = new FakeNetease(config, neteaseCalled);
        FakeQq qq = new FakeQq(config, qqCalled);
        FakeApple apple = new FakeApple(config, false);
        FakeContext context = new FakeContext(tempDir);

        ExternalFetchResult result = new FetchHandler(context, config, apple, netease, qq)
                .fetch(new ExternalFetchRequest("search", "", "Song", "Artist", "", 0), null);

        assertTrue(result.success());
        assertEquals(42, result.musicId());
        assertTrue(neteaseCalled.get());
        assertFalse(qqCalled.get());
    }

    private static FetchConfig appleConfig() {
        FetchConfig config = new FetchConfig();
        config.apply(Map.of(
                FetchConfig.APPLE_MUSIC_ENABLED, "true",
                FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN, "test-token",
                FetchConfig.APPLE_MUSIC_STOREFRONT, "us"));
        return config;
    }

    private static final class FakeApple extends AppleMusicClient {
        private final boolean returnsMatch;
        private boolean downloadCalled;

        private FakeApple(FetchConfig config, boolean returnsMatch) {
            super(new ObjectMapper(), config);
            this.returnsMatch = returnsMatch;
        }

        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public List<AppleSongCandidate> searchSongs(String keywords, int limit) {
            if (!returnsMatch) {
                return List.of();
            }
            return List.of(new AppleSongCandidate(
                    1001L, "Apple Song", "Apple Artist", "Apple Album", "", 1_000));
        }

        @Override
        public DownloadedAudio downloadAudio(long songId, Path workDir,
                                             DownloadProgressListener listener) throws java.io.IOException {
            downloadCalled = true;
            Path audio = Files.createTempFile(workDir, "apple-", ".m4a");
            Files.writeString(audio, "test-audio");
            return new DownloadedAudio(audio, 1);
        }

        @Override
        public RichLyrics.Document fetchLyrics(long songId) {
            return RichLyrics.document(List.of(new RichLyrics.Line(
                    0, 1_000, "Apple lyric", null, null, false, List.of())));
        }
    }

    private static final class FakeNetease extends NeteaseCloudMusicClient {
        private final AtomicBoolean called;

        private FakeNetease(FetchConfig config, AtomicBoolean called) {
            super(config, new ObjectMapper());
            this.called = called;
        }

        @Override
        public List<NeteaseSongCandidate> searchSongs(String keywords, int limit) {
            called.set(true);
            return List.of(new NeteaseSongCandidate(
                    2002L, "Song", "Artist", "Album", 1_000));
        }

        @Override
        public Optional<SongDetail> fetchSongDetail(long songId) {
            return Optional.of(new SongDetail("Song", "Artist", "Album", "", 1_000));
        }

        @Override
        public Optional<SongPlayUrl> resolvePlayUrl(long songId, String preferredLevel) {
            return Optional.of(new SongPlayUrl(
                    "https://example.com/netease.mp3", "mp3", 1_000, "standard"));
        }

        @Override
        public void downloadToFile(String url, Path destination,
                                   DownloadProgressListener listener) throws java.io.IOException {
            Files.writeString(destination, "test-audio");
            if (listener != null) {
                listener.onProgress(10, 10);
            }
        }

        @Override
        public LyricApiPayload fetchLyricPayload(long songId) {
            return new LyricApiPayload("[00:00.00]Netease lyric", "", RichLyrics.document(List.of(
                    new RichLyrics.Line(0, 1_000, "Netease lyric", null, null, false, List.of()))));
        }
    }

    private static final class FakeQq extends QQMusicClient {
        private final AtomicBoolean called;

        private FakeQq(FetchConfig config, AtomicBoolean called) {
            super(new ObjectMapper(), config);
            this.called = called;
        }

        @Override
        public List<QqSongCandidate> searchSongs(String keywords, int limit) {
            called.set(true);
            return List.of();
        }
    }

    private static final class FakeContext implements PluginContext {
        private final Path dataDir;
        private final ObjectMapper mapper = new ObjectMapper();
        private String lastLyricsFormat = "";

        private FakeContext(Path dataDir) {
            this.dataDir = dataDir;
        }

        @Override
        public String pluginId() {
            return "fetch";
        }

        @Override
        public Path dataDirectory() {
            return dataDir;
        }

        @Override
        public org.slf4j.Logger logger() {
            return LoggerFactory.getLogger(FetchHandlerPriorityTest.class);
        }

        @Override
        public ObjectMapper objectMapper() {
            return mapper;
        }

        @Override
        public DataSource dataSource() {
            return null;
        }

        @Override
        public PluginHooks hooks() {
            return null;
        }

        @Override
        public PluginRoutes routes() {
            return null;
        }

        @Override
        public PluginScheduler scheduler() {
            return null;
        }

        @Override
        public PluginEventBus events() {
            return null;
        }

        @Override
        public ClassLoader classLoader() {
            return getClass().getClassLoader();
        }

        @Override
        public PluginAdmin admin() {
            return null;
        }

        @Override
        public PluginMusicIngest musicIngest() {
            return new PluginMusicIngest() {
                @Override
                public Optional<PluginMusicIngest.Result> ingest(PluginMusicIngest.Request request) {
                    lastLyricsFormat = request.lyricsFormat();
                    return Optional.of(new PluginMusicIngest.Result(
                            42, request.title(), request.artist(), request.album(),
                            request.durationSeconds(), "", false));
                }

                @Override
                public boolean hasCapacity() {
                    return true;
                }
            };
        }
    }
}
