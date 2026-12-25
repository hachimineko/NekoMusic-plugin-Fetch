package com.claude.fetch.client;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MusicSourceQualityTest {

    @Test
    void neteaseStartsFromHiresAndOnlyDowngrades() {
        List<String> expected = List.of("hires", "lossless", "exhigh", "higher", "standard");
        assertEquals(expected, NeteaseCloudMusicClient.qualityFallbackChain("hires"));
        assertEquals(expected, NeteaseCloudMusicClient.qualityFallbackChain("jymaster"));
        assertEquals(expected, NeteaseCloudMusicClient.qualityFallbackChain(""));
        assertEquals(List.of("lossless", "exhigh", "higher", "standard"),
                NeteaseCloudMusicClient.qualityFallbackChain("lossless"));
        assertEquals(List.of("exhigh", "higher", "standard"),
                NeteaseCloudMusicClient.qualityFallbackChain("exhigh"));
        assertEquals(List.of("standard"),
                NeteaseCloudMusicClient.qualityFallbackChain("standard"));
    }

    @Test
    void qqStartsFromHiresAndOnlyDowngrades() {
        List<String> expected = List.of("Q000", "F000", "M800", "M500");
        assertEquals(expected, QQMusicClient.qualityFallbackPrefixes("hires"));
        assertEquals(expected, QQMusicClient.qualityFallbackPrefixes("jymaster"));
        assertEquals(expected, QQMusicClient.qualityFallbackPrefixes(""));
        assertEquals(List.of("F000", "M800", "M500"),
                QQMusicClient.qualityFallbackPrefixes("lossless"));
        assertEquals(List.of("M800", "M500"),
                QQMusicClient.qualityFallbackPrefixes("exhigh"));
        assertEquals(List.of("M500"),
                QQMusicClient.qualityFallbackPrefixes("standard"));
    }
}
