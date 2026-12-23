package com.claude.fetch.client;

import com.claude.fetch.FetchConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QQMusicAccountProfileTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void loadsProfileVipLevelsRelationsAndPlaylists() throws Exception {
        FetchConfig config = new FetchConfig();
        config.apply(Map.of(
                FetchConfig.QQ_COOKIE,
                "uin=123456; qm_str_musicid=123456; qm_keyst=test-key; "
                        + "qqmusic_key=test-key; euin=ENC123"));
        QQMusicClient client = new FixtureClient(config, mapper);

        QQMusicClient.AccountProfile profile = client.fetchAccountProfile();

        assertNotNull(profile);
        assertEquals(123456L, profile.userId());
        assertEquals("QQ Nick", profile.nickname());
        assertEquals("https://q.qlogo.cn/big.jpg", profile.avatarUrl());
        assertTrue(profile.vip());
        assertTrue(profile.svip());
        assertEquals(7, profile.vipLevel());
        assertEquals("2027-12-31", profile.vipExpireText());
        assertEquals(9L, profile.level());
        assertEquals(12L, profile.follows());
        assertEquals(34L, profile.followeds());
        assertEquals(5L, profile.playlistCount());
        assertEquals("hello qq", profile.signature());
        assertEquals("https://q.qlogo.cn/bg.jpg", profile.backgroundUrl());
        assertEquals(-1L, profile.listenSongs());
        assertFalse(profile.vipExpireTime() > 0);
    }

    private final class FixtureClient extends QQMusicClient {
        FixtureClient(FetchConfig config, ObjectMapper mapper) {
            super(mapper, config);
        }

        @Override
        protected JsonNode cgiCall(String module, String method, ObjectNode param) throws java.io.IOException {
            String key = module + "/" + method;
            return switch (key) {
                case "music.UserInfo.userInfoServer/GetLoginUserInfo" -> mapper.readTree("""
                        {"code":0,"data":{"info":{
                          "nick":"QQ Nick",
                          "logo":"http://q.qlogo.cn/a.jpg",
                          "encrypt_uin":"ENC123"
                        }}}
                        """);
                case "music.UnifiedHomepage.UnifiedHomepageSrv/GetHomepageHeader" -> mapper.readTree("""
                        {"code":0,"data":{"Info":{
                          "BaseInfo":{
                            "Name":"QQ Nick",
                            "BigAvatar":"//q.qlogo.cn/big.jpg",
                            "BackgroundImage":"//q.qlogo.cn/bg.jpg",
                            "EncryptedUin":"ENC123"
                          },
                          "FollowNum":{"Num":12},
                          "FansNum":{"Num":34},
                          "VipInfo":{"IsVip":1}
                        }}}
                        """);
                case "VipLogin.VipLoginInter/vip_login_base" -> mapper.readTree("""
                        {"code":0,"data":{
                          "svip":1,
                          "identity":{"vip":1,"HugeVip":1,"level":7,"HugeVipEnd":"2027-12-31"},
                          "userinfo":{"music_level":9}
                        }}
                        """);
                case "music.recommend.UserProfileSettingSvr/GetProfileReport" -> mapper.readTree("""
                        {"code":0,"data":{"UserInfoCard":{
                          "NickName":"QQ Nick",
                          "HeadUrl":"https://q.qlogo.cn/head.jpg",
                          "Signature":"hello qq"
                        }}}
                        """);
                case "music.musicasset.PlaylistBaseRead/GetPlaylistByUin" -> mapper.readTree("""
                        {"code":0,"data":{"total":5}}
                        """);
                default -> mapper.createObjectNode().put("code", 404);
            };
        }
    }
}
