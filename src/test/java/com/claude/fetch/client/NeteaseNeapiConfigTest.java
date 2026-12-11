package com.claude.fetch.client;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeteaseNeapiConfigTest {

    @Test
    void requestAndResponsePayloadsUseTheConfiguredKeys() throws Exception {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        NeteaseNeapiConfig config = new NeteaseNeapiConfig(22627, key, key, key, 0, 1_000);

        String encrypted = NeteaseNeapiCodec.encryptRequest("s=test&limit=3", config);

        assertEquals("s=test&limit=3", NeteaseNeapiCodec.decryptResponse(encrypted, config));
    }

    @Test
    void copiesKeyMaterialAndHonorsTheRefreshWindow() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 3);
        NeteaseNeapiConfig config = new NeteaseNeapiConfig(1, key, key, key, 60_000, 1_000);
        key[0] = 99;

        assertEquals(3, config.keyBlob()[0]);
        assertFalse(config.expired(60_999));
        assertTrue(config.expired(61_000));
    }
}
