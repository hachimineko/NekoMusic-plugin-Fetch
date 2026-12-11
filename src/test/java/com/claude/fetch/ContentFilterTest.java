package com.claude.fetch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentFilterTest {

    @Test
    void matchesTitleArtistAndAlbumCaseInsensitively() {
        List<String> keywords = List.of("翻唱", "unknown");

        assertEquals("翻唱", ContentFilter.match(keywords, "某首歌（翻唱）", "", "").orElseThrow());
        assertEquals("unknown", ContentFilter.match(keywords, "", "Unknown Artist", "").orElseThrow());
        assertEquals("unknown", ContentFilter.match(keywords, "", "", "Unknown Album").orElseThrow());
    }

    @Test
    void ignoresBlankKeywordsAndUnrelatedContent() {
        assertTrue(ContentFilter.match(List.of("", " "), "正常歌曲", "正常歌手", "").isEmpty());
        assertTrue(ContentFilter.match(List.of("翻唱"), "原创歌曲", "原创歌手", "").isEmpty());
    }
}
