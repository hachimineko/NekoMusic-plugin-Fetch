package com.claude.fetch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.claude.fetch.client.AppleMusicClient;
import com.claude.fetch.client.AppleNativeAuth;
import com.claude.fetch.client.NeteaseCloudMusicClient;
import com.claude.fetch.client.QQMusicClient;
import com.claude.fetch.client.QQMusicLoginService;
import com.neko.music.plugin.api.ExternalFetchProgress;
import com.neko.music.plugin.api.ExternalFetchRequest;
import com.neko.music.plugin.api.ExternalFetchResult;
import com.neko.music.plugin.api.HookResult;
import com.neko.music.plugin.api.MethodInvocation;
import com.neko.music.plugin.api.NekoPlugin;
import com.neko.music.plugin.api.PluginContext;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

/** 第三方音频取链、下载、登录凭据与设置。 */
public final class FetchPlugin implements NekoPlugin {

    private PluginContext context;
    private FetchConfig config;
    private AppleNativeAuth appleNative;
    private NeteaseCloudMusicClient netease;
    private QQMusicClient qq;
    private final ThreadLocal<Boolean> searchFallbackInProgress = new ThreadLocal<>();

    @Override
    public void onLoad(PluginContext context) throws Exception {
        this.context = context;
        ObjectMapper mapper = context.objectMapper();
        this.config = new FetchConfig();

        FetchSettingsRepository repository = new FetchSettingsRepository(context.dataSource());
        repository.ensureSchema();
        config.apply(repository.loadAll());

        this.appleNative = new AppleNativeAuth(mapper, context.dataDirectory());
        AppleMusicClient apple = new AppleMusicClient(mapper, config, appleNative);
        this.netease = new NeteaseCloudMusicClient(config, mapper);
        this.qq = new QQMusicClient(mapper, config);
        QQMusicLoginService qqLogin = new QQMusicLoginService(mapper);
        FetchHandler fetchHandler = new FetchHandler(context, config, apple, netease, qq);
        FetchAdminApi api = new FetchAdminApi(
                context, config, repository, apple, appleNative, netease, qq, qqLogin);
        NeteaseAdminApi neteaseApi = new NeteaseAdminApi(context, netease);

        context.routes().get("/settings", (request, response) -> api.settings(request, response, false));
        context.routes().put("/settings", (request, response) -> api.settings(request, response, true));
        context.routes().get("/apple/status", api::appleStatus);
        context.routes().post("/apple/native/login/start", api::appleNativeLoginStart);
        context.routes().post("/apple/native/login/verify", api::appleNativeLoginVerify);
        context.routes().post("/apple/native/login/cancel", api::appleNativeLoginCancel);
        context.routes().post("/apple/logout", api::appleLogout);
        context.routes().get("/netease/status", api::neteaseStatus);
        context.routes().post("/netease/qr/key", api::neteaseQrKey);
        context.routes().get("/netease/qr/check", api::neteaseQrCheck);
        context.routes().post("/netease/logout", api::neteaseLogout);
        context.routes().get("/netease/search", neteaseApi::search);
        context.routes().get("/netease/song", neteaseApi::song);
        context.routes().get("/netease/lyric", neteaseApi::lyric);
        context.routes().get("/netease/playlist", neteaseApi::playlist);
        context.routes().get("/netease/album", neteaseApi::album);
        context.routes().get("/netease/artist", neteaseApi::artist);
        context.routes().get("/netease/comments", neteaseApi::comments);
        context.routes().get("/netease/discover", neteaseApi::discover);
        context.routes().get("/netease/library", neteaseApi::library);
        context.routes().get("/netease/url", neteaseApi::url);
        context.routes().get("/qq/status", api::qqStatus);
        context.routes().post("/qq/qr/key", api::qqQrKey);
        context.routes().get("/qq/qr/check", api::qqQrCheck);
        context.routes().post("/qq/logout", api::qqLogout);

        context.hooks()
                .target("com.neko.music.service.ExternalFetchBridge")
                .method("fetch", ExternalFetchRequest.class, ExternalFetchProgress.class)
                .before(invocation -> {
                    ExternalFetchRequest request = (ExternalFetchRequest) invocation.arguments()[0];
                    ExternalFetchProgress progress = (ExternalFetchProgress) invocation.arguments()[1];
                    return HookResult.replace(fetchHandler.fetch(request, progress));
                })
                .install();
        context.hooks()
                .target("com.neko.music.handlers.MusicSearchHandler")
                .method("searchMusic", String.class)
                .after((invocation, result) -> searchMissingTrack(invocation, result, fetchHandler))
                .install();
        context.logger().info("Fetch 插件已加载：第三方下载、登录凭据与设置页面可用");
    }

    /**
     * 普通后台搜索只查站内索引，未命中时原先不会进入 ExternalFetchBridge。
     * 在搜索方法返回空结果后补一次第三方取链；入库完成后重放一次原搜索，
     * 这样后台搜索可以直接拿到刚入库的曲目，同时不会改变宿主搜索的响应格式。
     */
    private Object searchMissingTrack(MethodInvocation invocation, Object result, FetchHandler fetchHandler)
            throws Throwable {
        if (!(result instanceof List<?> rows) || !rows.isEmpty()
                || Boolean.TRUE.equals(searchFallbackInProgress.get())) {
            return result;
        }
        Object[] arguments = invocation.arguments();
        if (arguments.length == 0 || !(arguments[0] instanceof String query) || query.isBlank()) {
            return result;
        }

        searchFallbackInProgress.set(true);
        try {
            context.logger().info("站内搜索未命中，开始第三方补全 query={}", query);
            ExternalFetchResult fetched = fetchHandler.fetch(
                    new ExternalFetchRequest("search", "", query.trim(), "", "", 0), null);
            if (!fetched.success()) {
                context.logger().warn("第三方搜索补全失败 query={}: {}", query, fetched.message());
                return result;
            }

            context.logger().info("第三方搜索补全成功 query={} musicId={}，重放站内搜索",
                    query, fetched.musicId());
            Method method = invocation.method();
            if (method == null || invocation.receiver() == null) {
                context.logger().warn("第三方搜索补全成功但无法重放站内搜索 query={}", query);
                return result;
            }
            try {
                method.setAccessible(true);
                return method.invoke(invocation.receiver(), arguments);
            } catch (InvocationTargetException e) {
                throw e.getCause() == null ? e : e.getCause();
            }
        } finally {
            searchFallbackInProgress.remove();
        }
    }

    @Override
    public void onDisable() {
        if (context != null) {
            context.logger().info("Fetch 插件已停用");
        }
        if (appleNative != null) {
            appleNative.close();
        }
    }
}
