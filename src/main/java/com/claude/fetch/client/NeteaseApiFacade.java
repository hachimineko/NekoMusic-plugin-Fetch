package com.claude.fetch.client;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网易云接口门面。
 *
 * <p>只负责把参考实现的接口参数整理成稳定的 Java 调用形式，具体请求加密、
 * Cookie、匿名会话和 neapi 配置轮换由 {@link NeteaseCloudMusicClient} 统一处理。
 * 所有方法都返回原始 {@link JsonNode}，方便后续按业务逐步收敛成强类型模型，
 * 不在这里复制网易云频繁变化的响应结构。</p>
 */
public final class NeteaseApiFacade {

    private final NeteaseCloudMusicClient client;

    public NeteaseApiFacade(NeteaseCloudMusicClient client) {
        if (client == null) {
            throw new IllegalArgumentException("网易云 client 不能为空");
        }
        this.client = client;
    }

    public NeteaseCloudMusicClient client() {
        return client;
    }

    /** 通用请求入口，允许调用方为尚未封装的接口指定通道。 */
    public JsonNode request(String path, Map<String, Object> data, NeteaseCloudMusicClient.Crypto crypto)
            throws IOException {
        return client.request(path, data, crypto);
    }

    // ---------------------------------------------------------------------
    // 账号与用户
    // ---------------------------------------------------------------------

    public JsonNode account() throws IOException {
        return weapi("/api/nuser/account/get", Map.of());
    }

    public JsonNode loginStatus() throws IOException {
        return weapi("/api/w/nuser/account/get", Map.of());
    }

    public JsonNode logout() throws IOException {
        return api("/api/logout", Map.of());
    }

    public JsonNode userDetail(long userId) throws IOException {
        requireId(userId, "用户 ID");
        return weapi("/api/v1/user/detail/" + userId, Map.of());
    }

    public JsonNode userPlaylist(long userId, int limit, int offset) throws IOException {
        requireId(userId, "用户 ID");
        return weapi("/api/user/playlist", params(
                "uid", userId,
                "limit", positiveLimit(limit, 30),
                "offset", nonNegative(offset),
                "includeVideo", true));
    }

    public JsonNode userPlaylistCollect(long userId, int limit, int offset) throws IOException {
        requireId(userId, "用户 ID");
        return api("/api/user/playlist/collect", params(
                "limit", positiveLimit(limit, 100),
                "offset", nonNegative(offset),
                "userId", userId,
                "isWebview", "true",
                "includeRedHeart", "true",
                "includeTop", "true"));
    }

    public JsonNode userRecord(long userId, int type) throws IOException {
        requireId(userId, "用户 ID");
        return weapi("/api/v1/play/record", params("uid", userId, "type", type == 1 ? 1 : 0));
    }

    public JsonNode userFollows(long userId, int limit, int offset) throws IOException {
        requireId(userId, "用户 ID");
        return weapi("/api/user/getfollows/" + userId, params(
                "limit", positiveLimit(limit, 30), "offset", nonNegative(offset), "order", true));
    }

    public JsonNode userFolloweds(long userId, int limit, int offset) throws IOException {
        requireId(userId, "用户 ID");
        return api("/api/user/getfolloweds/" + userId, params(
                "userId", userId, "time", "0", "limit", positiveLimit(limit, 20),
                "offset", nonNegative(offset), "getcounts", "true"));
    }

    public JsonNode userSubcount() throws IOException {
        return api("/api/user/subcount", Map.of());
    }

    public JsonNode userLevel() throws IOException {
        return api("/api/user/level", Map.of());
    }

    public JsonNode userBinding() throws IOException {
        return api("/api/v1/user/binding", Map.of());
    }

    public JsonNode userSocialStatus() throws IOException {
        return api("/api/user/social/status", Map.of());
    }

    public JsonNode userCloud(int limit, int offset) throws IOException {
        return weapi("/api/v1/cloud/get", params(
                "limit", positiveLimit(limit, 30), "offset", nonNegative(offset)));
    }

    public JsonNode userCloudDetail(long songId) throws IOException {
        requireId(songId, "云盘歌曲 ID");
        return weapi("/api/v1/cloud/get/byids", params("songIds", "[" + songId + "]"));
    }

    public JsonNode userCloudDelete(long songId) throws IOException {
        requireId(songId, "云盘歌曲 ID");
        return weapi("/api/cloud/del", params("songIds", "[" + songId + "]"));
    }

    public JsonNode userCloudMatch(long userId, long songId, long adjustSongId) throws IOException {
        requireId(userId, "用户 ID");
        requireId(songId, "云盘歌曲 ID");
        return weapi("/api/cloud/user/song/match", params(
                "userId", userId, "songId", songId, "adjustSongId", adjustSongId));
    }

    public JsonNode userCloudImport(long songId, String song, String artist, String album,
                                    String md5, long fileSize, String fileType, String bitrate)
            throws IOException {
        JsonNode check = cloudUploadCheck(songId, md5, fileSize, bitrate);
        JsonNode checked = check.path("data");
        long checkedSongId = checked.isArray() && !checked.isEmpty()
                ? checked.get(0).path("songId").asLong(songId) : songId;
        String safeSong = safeText(song);
        String safeArtist = safeText(artist).isEmpty() ? "未知" : artist;
        String safeAlbum = safeText(album).isEmpty() ? "未知" : album;
        if (safeSong.isEmpty() || safeText(md5).isEmpty()) {
            throw new IllegalArgumentException("云盘导入缺少歌曲名或文件 MD5");
        }
        return api("/api/cloud/user/song/import", params(
                "uploadType", 0,
                "songs", jsonArray(
                        "songId", checkedSongId,
                        "bitrate", safeText(bitrate).isEmpty() ? "999000" : bitrate,
                        "song", safeSong,
                        "artist", safeArtist,
                        "album", safeAlbum,
                        "fileName", safeSong + "." + safeText(fileType).replace(".", ""))));
    }

    public JsonNode cloudUploadCheck(long songId, String md5, long fileSize, String bitrate)
            throws IOException {
        requireId(songId, "云盘歌曲 ID");
        if (safeText(md5).isEmpty() || fileSize <= 0) {
            throw new IllegalArgumentException("云盘检查缺少 MD5 或文件大小");
        }
        return api("/api/cloud/upload/check/v2", params(
                "uploadType", 0,
                "songs", jsonArray(
                        "md5", md5,
                        "songId", songId,
                        "bitrate", bitrate,
                        "fileSize", fileSize)));
    }

    public JsonNode cloudLyric(long userId, long songId) throws IOException {
        requireId(userId, "用户 ID");
        requireId(songId, "云盘歌曲 ID");
        return eapi("/api/cloud/lyric/get", params(
                "userId", userId, "songId", songId, "lv", -1, "kv", -1));
    }

    // ---------------------------------------------------------------------
    // 搜索与发现
    // ---------------------------------------------------------------------

    public JsonNode search(String keywords, int type, int limit, int offset) throws IOException {
        return neapi("/api/search/get", params(
                "s", safeText(keywords),
                "type", type <= 0 ? 1 : type,
                "limit", positiveLimit(limit, 30),
                "offset", nonNegative(offset)));
    }

    public JsonNode cloudSearch(String keywords, int type, int limit, int offset) throws IOException {
        return neapi("/api/cloudsearch/pc", params(
                "s", safeText(keywords),
                "type", type <= 0 ? 1 : type,
                "limit", positiveLimit(limit, 30),
                "offset", nonNegative(offset),
                "total", true));
    }

    public JsonNode searchSuggest(String keywords, boolean mobile) throws IOException {
        return weapi("/api/search/suggest/" + (mobile ? "keyword" : "web"),
                params("s", safeText(keywords)));
    }

    public JsonNode searchMultimatch(String keywords, int type) throws IOException {
        return weapi("/api/search/suggest/multimatch",
                params("type", type <= 0 ? 1 : type, "s", safeText(keywords)));
    }

    public JsonNode searchHot() throws IOException {
        return api("/api/search/hot", params("type", 1111));
    }

    public JsonNode searchHotDetail() throws IOException {
        return weapi("/api/hotsearchlist/get", Map.of());
    }

    public JsonNode searchDefault() throws IOException {
        return api("/api/search/defaultkeyword/get", Map.of());
    }

    public JsonNode searchLyric(String keywords, int limit, int offset) throws IOException {
        return api("/api/search/lyric", params(
                "s", safeText(keywords),
                "limit", positiveLimit(limit, 30),
                "offset", nonNegative(offset)));
    }

    public JsonNode searchVoice(String keywords, int limit, int offset) throws IOException {
        return api("/api/search/voice/get", params(
                "keyword", safeText(keywords),
                "scene", "normal",
                "limit", positiveLimit(limit, 30),
                "offset", nonNegative(offset)));
    }

    public JsonNode recommendResource() throws IOException {
        return weapi("/api/v1/discovery/recommend/resource", Map.of());
    }

    public JsonNode recommendSongs(boolean refresh) throws IOException {
        return weapi("/api/v3/discovery/recommend/songs", params("afresh", refresh));
    }

    public JsonNode personalized(int limit) throws IOException {
        return weapi("/api/personalized/playlist", params(
                "limit", positiveLimit(limit, 30), "total", true, "n", 1000));
    }

    public JsonNode personalizedNewSong(int limit) throws IOException {
        return weapi("/api/personalized/newsong", params(
                "type", "recommend", "limit", positiveLimit(limit, 10), "areaId", 0));
    }

    public JsonNode personalizedPrivateContent() throws IOException {
        return weapi("/api/personalized/privatecontent", Map.of());
    }

    public JsonNode personalizedDjProgram() throws IOException {
        return weapi("/api/personalized/djprogram", Map.of());
    }

    public JsonNode newSongs(int areaId) throws IOException {
        return weapi("/api/v1/discovery/new/songs", params(
                "areaId", Math.max(0, areaId), "total", true));
    }

    public JsonNode banner(String type) throws IOException {
        return api("/api/banner", params("type", safeText(type)));
    }

    // ---------------------------------------------------------------------
    // 歌曲、歌词与媒体
    // ---------------------------------------------------------------------

    public JsonNode songDetail(Collection<Long> songIds) throws IOException {
        requireIds(songIds, "歌曲 ID");
        return weapi("/api/v3/song/detail", params("c", idDetails(songIds)));
    }

    public JsonNode songUrl(long songId, String level) throws IOException {
        return songUrl(songId, level, null);
    }

    public JsonNode songUrl(long songId, String level, String immerseType) throws IOException {
        requireId(songId, "歌曲 ID");
        Map<String, Object> data = params(
                "ids", "[" + songId + "]",
                "level", safeLevel(level),
                "encodeType", "flac");
        if ("sky".equals(safeLevel(level))) {
            data.put("immerseType", safeText(immerseType).isEmpty() ? "c51" : immerseType);
        }
        return eapi("/api/song/enhance/player/url/v1", data);
    }

    public JsonNode songDownloadUrl(long songId, String level) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/song/enhance/download/url/v1", params(
                "id", songId, "immerseType", "c51", "level", safeLevel(level)));
    }

    public JsonNode songLyric(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return eapi("/api/song/lyric", params(
                "id", songId, "tv", -1, "lv", -1, "rv", -1, "kv", -1, "_nmclfl", 1));
    }

    public JsonNode songLyricNew(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return eapi("/api/song/lyric/v1", params(
                "id", songId, "cp", false, "tv", 0, "lv", 0, "rv", 0,
                "kv", 0, "yv", 0, "ytv", 0, "yrv", 0));
    }

    public JsonNode songLike(long songId, boolean like) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/song/like", params("trackId", songId, "like", like));
    }

    public JsonNode songLike(long songId, long userId, boolean like) throws IOException {
        requireId(songId, "歌曲 ID");
        requireId(userId, "用户 ID");
        return api("/api/song/like", params(
                "trackId", songId, "userid", userId, "like", like));
    }

    public JsonNode songLikeCheck(Collection<Long> songIds) throws IOException {
        requireIds(songIds, "歌曲 ID");
        return api("/api/song/like/check", params("trackIds", joinedIds(songIds)));
    }

    public JsonNode likelist(long userId) throws IOException {
        requireId(userId, "用户 ID");
        return api("/api/song/like/get", params("uid", userId));
    }

    public JsonNode songSimi(long songId, int limit, int offset) throws IOException {
        requireId(songId, "歌曲 ID");
        return weapi("/api/v1/discovery/simiSong", params(
                "songid", songId, "limit", positiveLimit(limit, 50), "offset", nonNegative(offset)));
    }

    public JsonNode songChorus(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/song/chorus", params("ids", "[" + songId + "]"));
    }

    public JsonNode songWikiInfo(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return eapi("/api/link/page/parent/relation/construct/info", params(
                "extJson", "{\"states\":{\"playingResource\":{\"current\":" + songId
                        + ",\"scene\":\"songWiki\"}}}",
                "positionCode", "songWikiMainPosition"));
    }

    public JsonNode songWikiSummary(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/song/play/about/block/page", params("songId", songId));
    }

    public JsonNode songCreators(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/song/creators", params("songId", songId));
    }

    public JsonNode songDynamicCover(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/songplay/dynamic-cover", params("songId", songId));
    }

    public JsonNode songMusicDetail(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/song/music/detail/get", params("songId", songId));
    }

    public JsonNode songRedCount(long songId) throws IOException {
        requireId(songId, "歌曲 ID");
        return api("/api/song/red/count", params("songId", songId));
    }

    public JsonNode songDownloadList(int limit, int offset) throws IOException {
        return api("/api/member/song/downlist", params(
                "limit", positiveLimit(limit, 20), "offset", nonNegative(offset), "total", true));
    }

    public JsonNode recentSongs(int limit) throws IOException {
        return weapi("/api/play-record/song/list", params("limit", positiveLimit(limit, 100)));
    }

    // ---------------------------------------------------------------------
    // 歌单
    // ---------------------------------------------------------------------

    public JsonNode playlistDetail(long playlistId) throws IOException {
        requireId(playlistId, "歌单 ID");
        return api("/api/v6/playlist/detail", params("id", playlistId, "n", 100000, "s", 8));
    }

    public JsonNode playlistDetailDynamic(long playlistId) throws IOException {
        requireId(playlistId, "歌单 ID");
        return api("/api/playlist/detail/dynamic", params("id", playlistId, "n", 100000, "s", 8));
    }

    public JsonNode playlistTrackAll(long playlistId, int limit, int offset) throws IOException {
        requireId(playlistId, "歌单 ID");
        return client.fetchPlaylistTrackAll(playlistId, limit, offset);
    }

    public JsonNode playlistTracks(long playlistId, Collection<Long> songIds, boolean add)
            throws IOException {
        requireId(playlistId, "歌单 ID");
        requireIds(songIds, "歌曲 ID");
        return api("/api/playlist/manipulate/tracks", params(
                "op", add ? "add" : "del",
                "pid", playlistId,
                "trackIds", jsonArray(songIds),
                "imme", "true"));
    }

    public JsonNode playlistCreate(String name, int privacy, String type) throws IOException {
        String safeName = safeText(name);
        if (safeName.isEmpty()) {
            throw new IllegalArgumentException("歌单名称不能为空");
        }
        return weapi("/api/playlist/create", params(
                "name", safeName,
                "privacy", privacy == 10 ? 10 : 0,
                "type", safeText(type).isEmpty() ? "NORMAL" : type));
    }

    public JsonNode playlistDelete(long playlistId) throws IOException {
        requireId(playlistId, "歌单 ID");
        return weapi("/api/playlist/remove", params("ids", "[" + playlistId + "]"));
    }

    public JsonNode playlistUpdate(long playlistId, String name, String desc, String tags)
            throws IOException {
        requireId(playlistId, "歌单 ID");
        return weapi("/api/batch", params(
                "/api/playlist/desc/update", "{\"id\":" + playlistId + ",\"desc\":\""
                        + jsonEscape(safeText(desc)) + "\"}",
                "/api/playlist/tags/update", "{\"id\":" + playlistId + ",\"tags\":\""
                        + jsonEscape(safeText(tags)) + "\"}",
                "/api/playlist/update/name", "{\"id\":" + playlistId + ",\"name\":\""
                        + jsonEscape(safeText(name)) + "\"}"));
    }

    public JsonNode playlistSubscribe(long playlistId, boolean subscribe) throws IOException {
        requireId(playlistId, "歌单 ID");
        return eapi("/api/playlist/" + (subscribe ? "subscribe" : "unsubscribe"),
                params("id", playlistId, "t", subscribe ? 1 : 0));
    }

    public JsonNode playlistOrderUpdate(long playlistId, Collection<Long> songIds) throws IOException {
        requireId(playlistId, "歌单 ID");
        requireIds(songIds, "歌曲 ID");
        return weapi("/api/playlist/order/update", params("ids", jsonArray(songIds)));
    }

    public JsonNode playlistPrivacy(long playlistId, boolean privacy) throws IOException {
        requireId(playlistId, "歌单 ID");
        return weapi("/api/playlist/update/privacy", params(
                "id", playlistId, "privacy", privacy ? 10 : 0));
    }

    public JsonNode playlistNameUpdate(long playlistId, String name) throws IOException {
        requireId(playlistId, "歌单 ID");
        return api("/api/playlist/update/name",
                params("id", playlistId, "name", safeText(name)));
    }

    public JsonNode playlistDescUpdate(long playlistId, String desc) throws IOException {
        requireId(playlistId, "歌单 ID");
        return api("/api/playlist/desc/update",
                params("id", playlistId, "desc", safeText(desc)));
    }

    public JsonNode playlistTagsUpdate(long playlistId, String tags) throws IOException {
        requireId(playlistId, "歌单 ID");
        return api("/api/playlist/tags/update",
                params("id", playlistId, "tags", safeText(tags)));
    }

    public JsonNode playlistCoverUpdate(long playlistId, long coverImgId) throws IOException {
        requireId(playlistId, "歌单 ID");
        requireId(coverImgId, "封面 ID");
        return api("/api/playlist/cover/update", params("id", playlistId, "coverImgId", coverImgId));
    }

    public JsonNode playlistSubscribers(long playlistId, int limit, int offset) throws IOException {
        requireId(playlistId, "歌单 ID");
        return api("/api/playlist/subscribers", params(
                "id", playlistId, "limit", positiveLimit(limit, 20), "offset", nonNegative(offset)));
    }

    public JsonNode playlistCategoryList(String cat, int limit) throws IOException {
        return api("/api/playlist/category/list", params(
                "cat", safeText(cat).isEmpty() ? "全部" : cat,
                "limit", positiveLimit(limit, 24),
                "newStyle", true));
    }

    public JsonNode playlistHotTags() throws IOException {
        return weapi("/api/playlist/hottags", Map.of());
    }

    public JsonNode playlistCatalogue() throws IOException {
        return eapi("/api/playlist/catalogue", Map.of());
    }

    public JsonNode playlistMylike(int limit, int offset) throws IOException {
        return weapi("/api/mlog/playlist/mylike/bytime/get", params(
                "time", -1, "limit", positiveLimit(limit, 12)));
    }

    public JsonNode playlistHighQualityTags() throws IOException {
        return weapi("/api/playlist/highquality/tags", Map.of());
    }

    // ---------------------------------------------------------------------
    // 专辑、歌手
    // ---------------------------------------------------------------------

    public JsonNode album(long albumId) throws IOException {
        requireId(albumId, "专辑 ID");
        return weapi("/api/v1/album/" + albumId, Map.of());
    }

    public JsonNode albumDynamic(long albumId) throws IOException {
        requireId(albumId, "专辑 ID");
        return weapi("/api/album/detail/dynamic", params("id", albumId));
    }

    public JsonNode albumPrivilege(long albumId) throws IOException {
        requireId(albumId, "专辑 ID");
        return api("/api/album/privilege", params("id", albumId));
    }

    public JsonNode albumSublist(int limit, int offset) throws IOException {
        return weapi("/api/album/sublist", params(
                "limit", positiveLimit(limit, 25), "offset", nonNegative(offset), "total", true));
    }

    public JsonNode albumNewest() throws IOException {
        return weapi("/api/discovery/newAlbum", Map.of());
    }

    public JsonNode albumNew(String area, int limit, int offset) throws IOException {
        return weapi("/api/album/new", params(
                "area", safeText(area).isEmpty() ? "ALL" : area,
                "limit", positiveLimit(limit, 30),
                "offset", nonNegative(offset)));
    }

    public JsonNode albumSub(long albumId, boolean subscribe) throws IOException {
        requireId(albumId, "专辑 ID");
        return weapi("/api/album/" + (subscribe ? "sub" : "unsub"), params("id", albumId));
    }

    public JsonNode albumList(int limit, int offset) throws IOException {
        return api("/api/album/list", params(
                "limit", positiveLimit(limit, 20), "offset", nonNegative(offset)));
    }

    public JsonNode artistDetail(long artistId) throws IOException {
        requireId(artistId, "歌手 ID");
        return api("/api/artist/head/info/get", params("id", artistId));
    }

    public JsonNode artistDynamic(long artistId) throws IOException {
        requireId(artistId, "歌手 ID");
        return api("/api/artist/detail/dynamic", params("id", artistId));
    }

    public JsonNode artistSongs(long artistId, int limit, int offset) throws IOException {
        requireId(artistId, "歌手 ID");
        return api("/api/v1/artist/songs", params(
                "id", artistId, "private_cloud", true, "work_type", 1,
                "order", "hot", "offset", nonNegative(offset), "limit", positiveLimit(limit, 100)));
    }

    public JsonNode artistAlbums(long artistId, int limit, int offset) throws IOException {
        requireId(artistId, "歌手 ID");
        return weapi("/api/artist/albums/" + artistId, params(
                "limit", positiveLimit(limit, 30), "offset", nonNegative(offset), "total", true));
    }

    public JsonNode artistTopSongs(long artistId) throws IOException {
        requireId(artistId, "歌手 ID");
        return weapi("/api/artist/top/song", params("id", artistId));
    }

    public JsonNode artistFollowCount(long artistId) throws IOException {
        requireId(artistId, "歌手 ID");
        return weapi("/api/artist/follow/count/get", params("id", artistId));
    }

    public JsonNode artistFans(long artistId, int limit, int offset) throws IOException {
        requireId(artistId, "歌手 ID");
        return weapi("/api/artist/fans/get", params(
                "id", artistId, "limit", positiveLimit(limit, 30), "offset", nonNegative(offset)));
    }

    public JsonNode artistSub(long artistId, boolean subscribe) throws IOException {
        requireId(artistId, "歌手 ID");
        return weapi("/api/artist/" + (subscribe ? "sub" : "unsub"), params(
                "artistId", artistId, "artistIds", "[" + artistId + "]"));
    }

    public JsonNode artistSublist(int limit, int offset) throws IOException {
        return api("/api/artist/sublist", params(
                "limit", positiveLimit(limit, 25), "offset", nonNegative(offset)));
    }

    public JsonNode artistDesc(long artistId) throws IOException {
        requireId(artistId, "歌手 ID");
        return api("/api/artist/desc", params("id", artistId));
    }

    public JsonNode artistMvs(long artistId, int limit, int offset) throws IOException {
        requireId(artistId, "歌手 ID");
        return api("/api/artist/mv", params(
                "id", artistId, "limit", positiveLimit(limit, 30), "offset", nonNegative(offset)));
    }

    public JsonNode artistNewMvs(long artistId, int limit) throws IOException {
        requireId(artistId, "歌手 ID");
        return api("/api/artist/new/mv", params("id", artistId, "limit", positiveLimit(limit, 30)));
    }

    public JsonNode artistVideo(long artistId, int limit, int offset) throws IOException {
        requireId(artistId, "歌手 ID");
        return api("/api/artist/video", params(
                "id", artistId, "limit", positiveLimit(limit, 30), "offset", nonNegative(offset)));
    }

    public JsonNode similarArtists(long artistId) throws IOException {
        requireId(artistId, "歌手 ID");
        return weapi("/api/discovery/simiArtist", params("artistid", artistId));
    }

    // ---------------------------------------------------------------------
    // 榜单、评论
    // ---------------------------------------------------------------------

    public JsonNode toplist() throws IOException {
        return api("/api/toplist", Map.of());
    }

    public JsonNode toplistDetail() throws IOException {
        return weapi("/api/toplist/detail", Map.of());
    }

    public JsonNode topSongs(int areaId) throws IOException {
        return weapi("/api/v1/discovery/new/songs", params(
                "areaId", Math.max(0, areaId), "total", true));
    }

    public JsonNode topPlaylist(String cat, String order, int limit, int offset) throws IOException {
        return weapi("/api/playlist/list", params(
                "cat", safeText(cat).isEmpty() ? "全部" : cat,
                "order", safeText(order).isEmpty() ? "hot" : order,
                "limit", positiveLimit(limit, 50),
                "offset", nonNegative(offset),
                "total", true));
    }

    public JsonNode topAlbums(String area, int limit, int offset) throws IOException {
        return weapi("/api/discovery/new/albums/area", params(
                "area", safeText(area).isEmpty() ? "ALL" : area,
                "limit", positiveLimit(limit, 50),
                "offset", nonNegative(offset),
                "type", "new",
                "total", false,
                "rcmd", true));
    }

    public JsonNode topArtists(int limit, int offset) throws IOException {
        return weapi("/api/artist/top", params(
                "limit", positiveLimit(limit, 50),
                "offset", nonNegative(offset),
                "total", true));
    }

    public JsonNode comments(String resource, long resourceId, int limit, int offset, long beforeTime)
            throws IOException {
        if (!validCommentResource(resource)) {
            throw new IllegalArgumentException("评论资源类型无效");
        }
        requireId(resourceId, "评论资源 ID");
        return weapi("/api/v1/resource/comments/" + resource + resourceId, params(
                "rid", resourceId, "limit", positiveLimit(limit, 20),
                "offset", nonNegative(offset), "beforeTime", Math.max(0, beforeTime)));
    }

    public JsonNode songComments(long songId, int limit, int offset, long beforeTime) throws IOException {
        return comments("R_SO_4_", songId, limit, offset, beforeTime);
    }

    public JsonNode albumComments(long albumId, int limit, int offset, long beforeTime) throws IOException {
        return comments("R_AL_3_", albumId, limit, offset, beforeTime);
    }

    public JsonNode playlistComments(long playlistId, int limit, int offset, long beforeTime)
            throws IOException {
        return comments("A_PL_0_", playlistId, limit, offset, beforeTime);
    }

    public JsonNode commentHot(String resource, long resourceId, int limit, long beforeTime)
            throws IOException {
        if (!validCommentResource(resource)) {
            throw new IllegalArgumentException("评论资源类型无效");
        }
        requireId(resourceId, "评论资源 ID");
        return weapi("/api/v1/resource/hotcomments/" + resource + resourceId, params(
                "rid", resourceId, "limit", positiveLimit(limit, 20),
                "offset", 0, "beforeTime", Math.max(0, beforeTime)));
    }

    public JsonNode commentFloor(String resource, long resourceId, long parentCommentId,
                                 int limit, long time) throws IOException {
        requireId(parentCommentId, "父评论 ID");
        if (!validCommentResource(resource)) {
            throw new IllegalArgumentException("评论资源类型无效");
        }
        requireId(resourceId, "评论资源 ID");
        return weapi("/api/resource/comment/floor/get", params(
                "parentCommentId", parentCommentId,
                "threadId", resource + resourceId,
                "time", time,
                "limit", positiveLimit(limit, 20)));
    }

    public JsonNode commentReply(String resource, long resourceId, long commentId, String content)
            throws IOException {
        requireId(commentId, "评论 ID");
        if (!validCommentResource(resource)) {
            throw new IllegalArgumentException("评论资源类型无效");
        }
        requireId(resourceId, "评论资源 ID");
        String text = safeText(content);
        if (text.isEmpty()) {
            throw new IllegalArgumentException("回复内容不能为空");
        }
        return xeapi("/api/v1/resource/comments/reply", params(
                "threadId", resource + resourceId,
                "commentId", commentId,
                "content", text,
                "resourceType", "0"));
    }

    public JsonNode commentLike(String resource, long resourceId, long commentId, boolean like)
            throws IOException {
        requireId(commentId, "评论 ID");
        if (!validCommentResource(resource)) {
            throw new IllegalArgumentException("评论资源类型无效");
        }
        requireId(resourceId, "评论资源 ID");
        return weapi("/api/v1/comment/" + (like ? "like" : "unlike"), params(
                "threadId", resource + resourceId, "commentId", commentId));
    }

    public JsonNode commentAdd(String resource, long resourceId, String content) throws IOException {
        if (!validCommentResource(resource)) {
            throw new IllegalArgumentException("评论资源类型无效");
        }
        requireId(resourceId, "评论资源 ID");
        String text = safeText(content);
        if (text.isEmpty()) {
            throw new IllegalArgumentException("评论内容不能为空");
        }
        return xeapi("/api/resource/comments/add", params(
                "threadId", resource + resourceId,
                "content", text,
                "resourceType", "0",
                "expressionPicId", "-1",
                "bubbleId", "-1"));
    }

    public JsonNode commentDelete(String resource, long resourceId, long commentId) throws IOException {
        requireId(commentId, "评论 ID");
        if (!validCommentResource(resource)) {
            throw new IllegalArgumentException("评论资源类型无效");
        }
        requireId(resourceId, "评论资源 ID");
        return xeapi("/api/resource/comments/delete", params(
                "commentId", commentId, "threadId", resource + resourceId));
    }

    // ---------------------------------------------------------------------
    // 请求通道与参数工具
    // ---------------------------------------------------------------------

    private JsonNode api(String path, Map<String, Object> data) throws IOException {
        return client.request(path, data, NeteaseCloudMusicClient.Crypto.API);
    }

    private JsonNode weapi(String path, Map<String, Object> data) throws IOException {
        return client.request(path, data, NeteaseCloudMusicClient.Crypto.WEAPI);
    }

    private JsonNode eapi(String path, Map<String, Object> data) throws IOException {
        return client.request(path, data, NeteaseCloudMusicClient.Crypto.EAPI);
    }

    private JsonNode neapi(String path, Map<String, Object> data) throws IOException {
        return client.request(path, data, NeteaseCloudMusicClient.Crypto.NEAPI);
    }

    private JsonNode xeapi(String path, Map<String, Object> data) throws IOException {
        return client.request(path, data, NeteaseCloudMusicClient.Crypto.XEAPI);
    }

    private static Map<String, Object> params(Object... pairs) {
        if (pairs == null || pairs.length % 2 != 0) {
            throw new IllegalArgumentException("参数必须成对提供");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return result;
    }

    private static String idDetails(Collection<Long> songIds) {
        StringBuilder result = new StringBuilder("[");
        boolean first = true;
        for (Long id : songIds) {
            requireId(id == null ? 0 : id, "歌曲 ID");
            if (!first) {
                result.append(',');
            }
            result.append("{\"id\":").append(id).append('}');
            first = false;
        }
        return result.append(']').toString();
    }

    private static String jsonArray(Collection<Long> values) {
        StringBuilder result = new StringBuilder("[");
        boolean first = true;
        for (Long value : values) {
            requireId(value == null ? 0 : value, "歌曲 ID");
            if (!first) {
                result.append(',');
            }
            result.append(value);
            first = false;
        }
        return result.append(']').toString();
    }

    private static String joinedIds(Collection<Long> values) {
        StringBuilder result = new StringBuilder();
        for (Long value : values) {
            requireId(value == null ? 0 : value, "歌曲 ID");
            if (!result.isEmpty()) {
                result.append(',');
            }
            result.append(value);
        }
        return result.toString();
    }

    private static String jsonArray(Object... pairs) {
        if (pairs.length % 2 != 0) {
            throw new IllegalArgumentException("JSON 数组参数必须成对提供");
        }
        StringBuilder result = new StringBuilder("[{");
        for (int i = 0; i < pairs.length; i += 2) {
            if (i > 0) {
                result.append(',');
            }
            result.append('"').append(jsonEscape(String.valueOf(pairs[i]))).append("\":");
            Object value = pairs[i + 1];
            if (value instanceof Number || value instanceof Boolean) {
                result.append(value);
            } else {
                result.append('"').append(jsonEscape(String.valueOf(value))).append('"');
            }
        }
        return result.append("}]").toString();
    }

    private static String jsonEscape(String value) {
        String text = value == null ? "" : value;
        return text.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    private static String safeText(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean validCommentResource(String resource) {
        return resource != null && resource.matches("(?:R_[A-Z]{2}_[0-9]+_|A_PL_[0-9]+_)");
    }

    private static String safeLevel(String level) {
        String value = safeText(level).toLowerCase();
        return value.isEmpty() ? "standard" : value;
    }

    private static int positiveLimit(int value, int fallback) {
        return value > 0 ? Math.min(value, 1000) : fallback;
    }

    private static int nonNegative(int value) {
        return Math.max(0, value);
    }

    private static void requireId(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + "必须为正数");
        }
    }

    private static void requireIds(Collection<Long> values, String name) {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException(name + "不能为空");
        }
        for (Long value : values) {
            requireId(value == null ? 0 : value, name);
        }
    }
}
