package com.claude.fetch;

import com.claude.fetch.client.NeteaseApiFacade;
import com.claude.fetch.client.NeteaseCloudMusicClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.neko.music.plugin.api.PluginAdmin;
import com.neko.music.plugin.api.PluginContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 插件后台的网易云浏览接口，只对管理员开放。 */
public final class NeteaseAdminApi {

    private final PluginContext context;
    private final NeteaseApiFacade api;
    private final ObjectMapper mapper;
    private final PluginAdmin admin;

    public NeteaseAdminApi(PluginContext context, NeteaseCloudMusicClient client) {
        this.context = context;
        this.api = new NeteaseApiFacade(client);
        this.mapper = context.objectMapper();
        this.admin = context.admin();
    }

    public void search(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            String keywords = text(request, "keywords");
            if (keywords.isBlank()) {
                error(response, 400, "搜索关键词不能为空");
                return;
            }
            int type = integer(request, "type", 1);
            success(response, api.search(keywords, type,
                    integer(request, "limit", 30), integer(request, "offset", 0)));
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void song(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            long id = id(request);
            ObjectNode result = mapper.createObjectNode();
            result.set("detail", api.songDetail(java.util.List.of(id)));
            if (flag(request, "withUrl")) {
                result.set("url", api.songUrl(id, text(request, "level")));
            }
            if (flag(request, "withLyric")) {
                result.set("lyric", api.songLyricNew(id));
            }
            success(response, result);
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void lyric(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            success(response, api.songLyricNew(id(request)));
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void playlist(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            long id = id(request);
            ObjectNode result = mapper.createObjectNode();
            result.set("detail", api.playlistDetail(id));
            if (flag(request, "tracks")) {
                result.set("tracks", api.playlistTrackAll(id,
                        integer(request, "limit", 500), integer(request, "offset", 0)));
            }
            success(response, result);
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void album(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            success(response, api.album(id(request)));
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void artist(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            long id = id(request);
            ObjectNode result = mapper.createObjectNode();
            result.set("detail", api.artistDetail(id));
            if (flag(request, "songs")) {
                result.set("songs", api.artistSongs(id,
                        integer(request, "songLimit", 50), integer(request, "offset", 0)));
            }
            if (flag(request, "albums")) {
                result.set("albums", api.artistAlbums(id,
                        integer(request, "albumLimit", 30), integer(request, "offset", 0)));
            }
            success(response, result);
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void comments(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            String resource = text(request, "resource");
            long resourceId = id(request);
            int limit = integer(request, "limit", 20);
            int offset = integer(request, "offset", 0);
            long before = longValue(request, "before", 0);
            if (flag(request, "hot")) {
                success(response, api.commentHot(resource, resourceId, limit, before));
            } else {
                success(response, api.comments(resource, resourceId, limit, offset, before));
            }
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void discover(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            String kind = text(request, "kind");
            int limit = integer(request, "limit", 30);
            int offset = integer(request, "offset", 0);
            JsonNode result = switch (kind) {
                case "recommend-resource" -> api.recommendResource();
                case "recommend-songs" -> api.recommendSongs(flag(request, "refresh"));
                case "personalized" -> api.personalized(limit);
                case "personalized-new-song" -> api.personalizedNewSong(limit);
                case "new-songs" -> api.newSongs(integer(request, "areaId", 0));
                case "toplist" -> api.toplistDetail();
                case "top-artists" -> api.topArtists(limit, offset);
                case "top-playlists" -> api.topPlaylist(text(request, "cat"), text(request, "order"), limit, offset);
                case "top-albums" -> api.topAlbums(text(request, "area"), limit, offset);
                default -> throw new IllegalArgumentException("未知发现类型");
            };
            success(response, result);
        } catch (Exception e) {
            failure(response, e);
        }
    }

    public void url(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!authorized(request, response)) return;
        try {
            success(response, api.songUrl(id(request), text(request, "level")));
        } catch (Exception e) {
            failure(response, e);
        }
    }

    private boolean authorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "private, no-store");
        return admin.requireAdmin(request, response);
    }

    private void success(HttpServletResponse response, Object data) throws IOException {
        response.setStatus(200);
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("message", "ok");
        body.put("data", data);
        mapper.writeValue(response.getWriter(), body);
    }

    private void failure(HttpServletResponse response, Exception error) throws IOException {
        if (error instanceof IllegalArgumentException) {
            error(response, 400, error.getMessage());
            return;
        }
        context.logger().warn("网易云后台接口失败: {}", error.getMessage());
        error(response, 502, "网易云接口暂时不可用");
    }

    private void error(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        mapper.writeValue(response.getWriter(), Map.of(
                "success", false,
                "message", message == null ? "请求失败" : message));
    }

    private static long id(HttpServletRequest request) {
        long value = longValue(request, "id", 0);
        if (value <= 0) throw new IllegalArgumentException("id 必须为正数");
        return value;
    }

    private static String text(HttpServletRequest request, String name) {
        String value = request.getParameter(name);
        return value == null ? "" : value.trim();
    }

    private static int integer(HttpServletRequest request, String name, int fallback) {
        String value = text(request, name);
        if (value.isEmpty()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 必须是整数");
        }
    }

    private static long longValue(HttpServletRequest request, String name, long fallback) {
        String value = text(request, name);
        if (value.isEmpty()) return fallback;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 必须是整数");
        }
    }

    private static boolean flag(HttpServletRequest request, String name) {
        String value = text(request, name);
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }
}
