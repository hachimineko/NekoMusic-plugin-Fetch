package com.claude.fetch.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppleMusicLyricsParserTest {

    @Test
    void parsesWordTimingTranslationsBackgroundAndEntities() {
        String ttml = """
                <tt xmlns="http://www.w3.org/ns/ttml" itunes:timing="Word">
                  <head><metadata><iTunesMetadata><translations>
                    <translation type="subtitle" xml:lang="zh-Hans">
                      <text for="L1">你好 世界</text>
                    </translation>
                  </translations></iTunesMetadata></metadata></head>
                  <body><div>
                    <p begin="1.5" end="3.000" itunes:key="L1"><span begin="1.5" end="2.0">Hello</span> <span begin="2.0" end="3.0">world</span><span ttm:role="x-bg"><span begin="2.5" end="2.9">(yeah)</span></span></p>
                    <p begin="1:02.25" end="1:04">Line &amp; two</p>
                  </div></body>
                </tt>
                """;

        RichLyrics.Document document = AppleMusicLyricsParser.parse(ttml, "zh-Hans-CN");

        assertEquals(3, document.lines().size());
        RichLyrics.Line main = document.lines().get(0);
        assertEquals(1500, main.startMs());
        assertEquals(3000, main.endMs());
        assertEquals("Hello world", main.text());
        assertEquals("你好 世界", main.translation());
        assertFalse(main.background());
        assertEquals(2, main.words().size());
        assertEquals("Hello ", main.words().get(0).text());
        assertEquals(1500, main.words().get(0).startMs());
        assertEquals("world", main.words().get(1).text());
        assertEquals(2000, main.words().get(1).startMs());

        RichLyrics.Line background = document.lines().get(1);
        assertTrue(background.background());
        assertEquals("(yeah)", background.text());
        assertEquals(2500, background.startMs());
        assertEquals(2900, background.endMs());

        RichLyrics.Line last = document.lines().get(2);
        assertEquals(62_250, last.startMs());
        assertEquals(64_000, last.endMs());
        assertEquals("Line & two", last.text());
        assertTrue(last.words().isEmpty());
        assertFalse(RichLyrics.toEnhancedLrc(document).isBlank());
    }

    @Test
    void omitsTranslationWhenLanguageDoesNotMatch() {
        String ttml = """
                <tt><head><metadata><translations>
                  <translation xml:lang="zh-Hans"><text for="L1">你好</text></translation>
                </translations></metadata></head>
                <body><p begin="1" end="2" itunes:key="L1">Hello</p></body></tt>
                """;

        RichLyrics.Document document = AppleMusicLyricsParser.parse(ttml, "en-US");

        assertEquals(1, document.lines().size());
        assertEquals("Hello", document.lines().get(0).text());
        assertNull(document.lines().get(0).translation());
    }

    @Test
    void handlesEmptyBodyAndWhitespaceOnlyLines() {
        assertTrue(AppleMusicLyricsParser.parse("<tt><body></body></tt>").isEmpty());
        assertTrue(AppleMusicLyricsParser.parse("").isEmpty());
        RichLyrics.Document document = AppleMusicLyricsParser.parse(
                "<tt><body><p begin=\"0\" end=\"1\">  </p></body></tt>");
        assertTrue(document.isEmpty());
    }

    @Test
    void promotesSimplifiedChineseTranslationAsMainLyrics() {
        String ttml = """
                <tt><head><metadata><translations>
                  <translation xml:lang="zh-Hans">
                    <text for="L1">对这个 世 界 如 果你有太多的 抱 怨</text>
                    <text for="L2">再来一遍</text>
                  </translation>
                </translations></metadata></head>
                <body>
                  <p begin="1" end="2" itunes:key="L1"><span begin="1" end="2">對這個世界 如果你有太多的抱怨</span></p>
                  <p begin="3" end="4" itunes:key="L2"><span begin="3" end="4">One more time</span></p>
                </body></tt>
                """;

        RichLyrics.Document document =
                AppleMusicLyricsParser.parse(ttml, "zh-Hans-CN", true);

        assertEquals("对这个世界如果你有太多的抱怨", document.lines().get(0).text());
        assertEquals("對這個世界如果你有太多的抱怨", document.lines().get(0).translation());
        assertTrue(document.lines().get(0).words().isEmpty());
        assertEquals("再来一遍", document.lines().get(1).text());
        assertEquals("One more time", document.lines().get(1).translation());
        assertTrue(document.lines().get(1).words().isEmpty());
    }
}
