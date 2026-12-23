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
        assertEquals("你好世界", main.translation());
        assertFalse(main.background());
        assertEquals(2, main.words().size());
        assertEquals("Hello ", main.words().get(0).text());
        assertEquals("world", main.words().get(1).text());

        RichLyrics.Line background = document.lines().get(1);
        assertEquals(2500, background.startMs());
        assertEquals(2900, background.endMs());
        assertEquals("(yeah)", background.text());
        assertTrue(background.background());

        RichLyrics.Line last = document.lines().get(2);
        assertEquals(62_250, last.startMs());
        assertEquals(64_000, last.endMs());
        assertEquals("Line & two", last.text());
        assertTrue(last.words().isEmpty());
    }

    @Test
    void preservesWordTimingWhenNoBackgroundOrTranslation() {
        String ttml = """
                <tt><body><p begin="1.500" end="3.000">
                  <span begin="1.500" end="2.000">Hello</span>
                  <span begin="2.000" end="3.000"> world</span>
                </p></body></tt>
                """;

        RichLyrics.Document document = AppleMusicLyricsParser.parse(ttml);

        assertEquals(1, document.lines().size());
        RichLyrics.Line line = document.lines().get(0);
        assertEquals("Hello world", line.text());
        assertEquals(2, line.words().size());
        assertEquals("Hello ", line.words().get(0).text());
        assertEquals("world", line.words().get(1).text());
        assertFalse(RichLyrics.toEnhancedLrc(document).isBlank());
    }

    @Test
    void keepsBackgroundLineAndPreventsMainOverlap() {
        String ttml = """
                <tt><body>
                  <p begin="1.000" end="3.000">第一句<span ttm:role="x-bg"><span begin="2.0" end="2.5">(和声)</span></span></p>
                  <p begin="2.500" end="4.000">第二句</p>
                </body></tt>
                """;

        RichLyrics.Document document = AppleMusicLyricsParser.parse(ttml);

        assertEquals(3, document.lines().size());
        assertEquals("第一句", document.lines().get(0).text());
        assertEquals(1000, document.lines().get(0).startMs());
        assertEquals(2500, document.lines().get(0).endMs());
        assertFalse(document.lines().get(0).background());

        RichLyrics.Line background = document.lines().get(1);
        assertEquals("(和声)", background.text());
        assertEquals(2000, background.startMs());
        assertEquals(2500, background.endMs());
        assertTrue(background.background());

        assertEquals("第二句", document.lines().get(2).text());
        assertEquals(2500, document.lines().get(2).startMs());
    }

    @Test
    void keepsBackgroundVocalsWhenPromotingTranslatedLyrics() {
        String ttml = """
                <tt><head><metadata><translations>
                  <translation xml:lang="zh-Hans"><text for="L1">
                    <span begin="1" end="2">所以</span><span begin="2" end="3">爱错</span>
                    <span ttm:role="x-bg"><span begin="2" end="3">(所以爱错)</span></span>
                  </text></translation>
                </translations></metadata></head>
                <body><p begin="1" end="3" itunes:key="L1">
                  <span begin="1" end="2">所以</span><span begin="2" end="3">愛錯</span>
                  <span ttm:role="x-bg"><span begin="2" end="3">(所以愛錯)</span></span>
                </p></body></tt>
                """;

        RichLyrics.Document document =
                AppleMusicLyricsParser.parse(ttml, "zh-Hans-CN", true);

        assertEquals(2, document.lines().size());
        RichLyrics.Line main = document.lines().get(0);
        assertEquals("所以爱错", main.text());
        assertNull(main.translation());
        assertFalse(main.background());
        assertEquals(2, main.words().size());

        RichLyrics.Line background = document.lines().get(1);
        assertEquals("(所以爱错)", background.text());
        assertNull(background.translation());
        assertTrue(background.background());
        assertEquals(2000, background.startMs());
        assertEquals(3000, background.endMs());
    }

    @Test
    void keepsBackgroundTimingPastNextMainLine() {
        String ttml = """
                <tt><head><metadata><translations>
                  <translation xml:lang="zh-Hans">
                    <text for="L11">
                      <span begin="56.024" end="56.916">所以</span><span begin="56.916" end="57.264">爱</span><span begin="57.264" end="58.689">错</span>
                      <span ttm:role="x-bg"><span begin="57.719" end="58.592">(所以</span><span begin="58.592" end="58.926">爱</span><span begin="58.926" end="1:01.553">错)</span></span>
                    </text>
                    <text for="L12"><span begin="58.947" end="1:02.534">我从哪里起飞</span></text>
                  </translation>
                </translations></metadata></head>
                <body>
                  <p begin="56.024" end="1:01.553" itunes:key="L11"><span begin="56.024" end="56.916">所以</span><span begin="56.916" end="57.264">愛</span><span begin="57.264" end="58.689">錯</span> <span ttm:role="x-bg"><span begin="57.719" end="58.592">(所以</span><span begin="58.592" end="58.926">愛</span><span begin="58.926" end="1:01.553">錯)</span></span></p>
                  <p begin="58.947" end="1:02.534" itunes:key="L12"><span begin="58.947" end="1:02.534">我從哪裡起飛</span></p>
                </body></tt>
                """;

        RichLyrics.Document document =
                AppleMusicLyricsParser.parse(ttml, "zh-Hans-CN", true);

        assertEquals(3, document.lines().size());
        RichLyrics.Line main = document.lines().get(0);
        assertEquals("所以爱错", main.text());
        assertEquals(56_024, main.startMs());
        assertEquals(58_689, main.endMs());
        assertEquals(3, main.words().size());

        RichLyrics.Line background = document.lines().get(1);
        assertEquals("(所以爱错)", background.text());
        assertEquals(57_719, background.startMs());
        assertEquals(61_553, background.endMs());
        assertTrue(background.background());

        RichLyrics.Line next = document.lines().get(2);
        assertEquals("我从哪里起飞", next.text());
        assertEquals(58_947, next.startMs());
    }

    @Test
    void cleansCjkSpacesWhileKeepingWordTiming() {
        String ttml = """
                <tt><head><metadata><translations>
                  <translation xml:lang="zh-Hans">
                    <text for="L1">
                      <span begin="1.0" end="1.2">对这个</span><span begin="1.2" end="1.4">世</span><span begin="1.4" end="1.6">界</span> <span begin="1.6" end="2.0">如果你有太多的抱怨</span>
                    </text>
                  </translation>
                </translations></metadata></head>
                <body><p begin="1.0" end="2.0" itunes:key="L1">對這個世界 如果你有太多的抱怨</p></body></tt>
                """;

        RichLyrics.Document document =
                AppleMusicLyricsParser.parse(ttml, "zh-Hans-CN", true);

        RichLyrics.Line line = document.lines().get(0);
        assertEquals("对这个世界如果你有太多的抱怨", line.text());
        assertNull(line.translation());
        assertFalse(line.words().isEmpty());
        assertEquals("对这个世界如果你有太多的抱怨",
                line.words().stream().map(RichLyrics.Word::text)
                        .reduce("", String::concat));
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
    void localizesChineseMainAndKeepsOriginalForNonChinese() {
        String ttml = """
                <tt><head><metadata><translations>
                  <translation xml:lang="zh-Hans">
                    <text for="L1">对这个 世 界　如 果你有太多的 抱 怨</text>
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
        assertNull(document.lines().get(0).translation());
        assertTrue(document.lines().get(0).words().isEmpty());
        assertEquals("One more time", document.lines().get(1).text());
        assertEquals("再来一遍", document.lines().get(1).translation());
        assertEquals(1, document.lines().get(1).words().size());
    }
}
