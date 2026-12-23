package com.claude.fetch;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchConfigTest {

    @Test
    void appleMusicDefaultsAndSecretHiding() {
        Map<String, String> defaults = FetchConfig.defaults();
        assertEquals("true", defaults.get(FetchConfig.APPLE_MUSIC_ENABLED));
        assertEquals("auto", defaults.get(FetchConfig.APPLE_MUSIC_STOREFRONT));
        assertTrue(defaults.containsKey(FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN));

        FetchConfig config = new FetchConfig();
        config.apply(Map.of(
                FetchConfig.APPLE_MUSIC_ENABLED, "true",
                FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN, "secret-token",
                FetchConfig.APPLE_MUSIC_STOREFRONT, "cn"));

        assertTrue(config.isAppleMusicEnabled());
        assertEquals("secret-token", config.getAppleMusicMediaUserToken());
        assertEquals("cn", config.getAppleMusicStorefront());
        assertFalse(config.publicValues().containsKey(FetchConfig.APPLE_MUSIC_MEDIA_USER_TOKEN));
    }
}
