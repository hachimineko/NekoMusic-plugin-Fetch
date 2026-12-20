package com.claude.fetch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchHandlerTest {

    @Test
    void matchesGameTitleThroughNeteaseAlbumMetadata() {
        assertTrue(FetchHandler.isRelevant(
                "恋ひ恋ふ縁",
                "Famishin / KOTOKO",
                "千恋＊万花 オリジナル・サウンドトラック",
                "千恋万花",
                ""));
    }

    @Test
    void rejectsUnrelatedAlbum() {
        assertFalse(FetchHandler.isRelevant(
                "恋ひ恋ふ縁",
                "Famishin / KOTOKO",
                "ゆずソフト歌曲集",
                "千恋万花",
                ""));
    }
}
