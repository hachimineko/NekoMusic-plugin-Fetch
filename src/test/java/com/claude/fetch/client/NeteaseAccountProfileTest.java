package com.claude.fetch.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeteaseAccountProfileTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void parsesVipLevelAndAccountStatistics() throws Exception {
        var root = mapper.readTree("""
                {
                  "code": 200,
                  "account": { "vipType": 11 },
                  "profile": {
                    "userId": 42,
                    "nickname": "Neko",
                    "avatarUrl": "https://example.com/avatar.jpg",
                    "backgroundUrl": "https://example.com/bg.jpg",
                    "signature": "hello",
                    "vipType": 11,
                    "level": 9,
                    "listenSongs": 321,
                    "follows": 12,
                    "followeds": 34,
                    "playlistCount": 5,
                    "createTime": 1600000000000,
                    "vipRights": {
                      "redVipLevel": 3,
                      "redVipAnnualCount": 1,
                      "musicPackage": {
                        "vipCode": 100,
                        "rights": true,
                        "expireTime": 1900000000000
                      }
                    }
                  }
                }
                """);

        NeteaseCloudMusicClient.AccountProfile profile =
                NeteaseCloudMusicClient.parseAccountProfile(root);

        assertEquals(42L, profile.userId());
        assertEquals("Neko", profile.nickname());
        assertEquals(3, profile.vipLevel());
        assertTrue(profile.vip());
        assertTrue(profile.svip());
        assertEquals(1_900_000_000_000L, profile.vipExpireTime());
        assertEquals(9L, profile.level());
        assertEquals(321L, profile.listenSongs());
        assertEquals(12L, profile.follows());
        assertEquals(34L, profile.followeds());
        assertEquals(5L, profile.playlistCount());
    }

    @Test
    void treatsMissingVipRightsAsNormalAccount() throws Exception {
        var root = mapper.readTree("""
                {
                  "code": 200,
                  "profile": {
                    "userId": 7,
                    "nickname": "Guest",
                    "avatarUrl": "",
                    "vipType": 0
                  }
                }
                """);

        NeteaseCloudMusicClient.AccountProfile profile =
                NeteaseCloudMusicClient.parseAccountProfile(root);

        assertFalse(profile.vip());
        assertFalse(profile.svip());
        assertEquals(0L, profile.vipExpireTime());
    }
}
