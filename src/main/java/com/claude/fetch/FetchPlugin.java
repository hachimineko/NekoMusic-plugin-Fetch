package com.claude.fetch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.claude.fetch.client.NeteaseCloudMusicClient;
import com.claude.fetch.client.QQMusicClient;
import com.claude.fetch.client.QQMusicLoginService;
import com.neko.music.plugin.api.ExternalFetchProgress;
import com.neko.music.plugin.api.ExternalFetchRequest;
import com.neko.music.plugin.api.HookResult;
import com.neko.music.plugin.api.NekoPlugin;
import com.neko.music.plugin.api.PluginContext;

/** 第三方音频取链、下载、登录凭据与设置。 */
public final class FetchPlugin implements NekoPlugin {

    private PluginContext context;
    private FetchConfig config;
    private NeteaseCloudMusicClient netease;
    private QQMusicClient qq;

    @Override
    public void onLoad(PluginContext context) throws Exception {
        this.context = context;
        ObjectMapper mapper = context.objectMapper();
        this.config = new FetchConfig();

        FetchSettingsRepository repository = new FetchSettingsRepository(context.dataSource());
        repository.ensureSchema();
        config.apply(repository.loadAll());

        this.netease = new NeteaseCloudMusicClient(config, mapper);
        this.qq = new QQMusicClient(mapper, config);
        QQMusicLoginService qqLogin = new QQMusicLoginService(mapper);
        FetchHandler fetchHandler = new FetchHandler(context, config, netease, qq);
        FetchAdminApi api = new FetchAdminApi(context, config, repository, netease, qq, qqLogin);
        NeteaseAdminApi neteaseApi = new NeteaseAdminApi(context, netease);

        context.routes().get("/settings", (request, response) -> api.settings(request, response, false));
        context.routes().put("/settings", (request, response) -> api.settings(request, response, true));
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
        context.logger().info("Fetch 插件已加载：第三方下载、登录凭据与设置页面可用");
    }

    @Override
    public void onDisable() {
        if (context != null) {
            context.logger().info("Fetch 插件已停用");
        }
    }
}
