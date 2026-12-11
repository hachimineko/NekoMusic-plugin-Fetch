package com.claude.fetch.client;

import java.util.Arrays;

/** neapi 运行时配置。 */
final class NeteaseNeapiConfig {

    private final int version;
    private final byte[] keyBlob;
    private final byte[] encryptKey;
    private final byte[] decryptKey;
    private final long circleTime;
    private final long fetchedAt;

    NeteaseNeapiConfig(int version, byte[] keyBlob, byte[] encryptKey, byte[] decryptKey,
                       long circleTime, long fetchedAt) {
        this.version = version;
        this.keyBlob = Arrays.copyOf(keyBlob, keyBlob.length);
        this.encryptKey = Arrays.copyOf(encryptKey, encryptKey.length);
        this.decryptKey = Arrays.copyOf(decryptKey, decryptKey.length);
        this.circleTime = Math.max(0, circleTime);
        this.fetchedAt = fetchedAt;
    }

    int version() {
        return version;
    }

    byte[] keyBlob() {
        return Arrays.copyOf(keyBlob, keyBlob.length);
    }

    byte[] encryptKey() {
        return Arrays.copyOf(encryptKey, encryptKey.length);
    }

    byte[] decryptKey() {
        return Arrays.copyOf(decryptKey, decryptKey.length);
    }

    long circleTime() {
        return circleTime;
    }

    long fetchedAt() {
        return fetchedAt;
    }

    boolean expired(long now) {
        return circleTime > 0 && now - fetchedAt >= circleTime;
    }
}
