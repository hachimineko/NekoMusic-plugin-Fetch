package com.claude.fetch.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricsSanitizerTest {

    @Test
    void removesKnownWatermarkLinesFromLrc() {
        String lrc = """
                [00:01.000]正常歌词
                [00:02.000]QQ音乐享有本翻译作品的著作权
                [00:03.000]TME享有本翻译作品的著作权
                [00:04.000]未经著作权人许可，不得翻唱、翻录或使用
                [00:05.000]本字幕由TME AI技术生成
                [00:06.000]听歌就在中国酷狗…星曜计划
                [00:07.000]下一句歌词
                """;

        String cleaned = LyricsSanitizer.sanitizeLrc(lrc);

        assertTrue(cleaned.contains("[00:01.000]正常歌词"));
        assertTrue(cleaned.contains("[00:07.000]下一句歌词"));
        assertFalse(cleaned.contains("QQ音乐享有"));
        assertFalse(cleaned.contains("TME享有"));
        assertFalse(cleaned.contains("不得翻唱"));
        assertFalse(cleaned.contains("字幕由"));
        assertFalse(cleaned.contains("星曜计划"));
    }

    @Test
    void removesWatermarkTranslationButKeepsMainLine() {
        RichLyrics.Document document = RichLyrics.document(List.of(
                new RichLyrics.Line(1_000, 2_000, "正常歌词", "QQ音乐享有本翻译作品的著作权",
                        null, false, List.of()),
                new RichLyrics.Line(2_000, 3_000, "Second line", "Second translation",
                        null, false, List.of())));

        RichLyrics.Document cleaned = LyricsSanitizer.sanitize(document);

        assertEquals(2, cleaned.lines().size());
        assertEquals("正常歌词", cleaned.lines().get(0).text());
        assertNull(cleaned.lines().get(0).translation());
        assertEquals("Second translation", cleaned.lines().get(1).translation());
    }

    @Test
    void removesWholeWordLevelWatermarkLine() {
        RichLyrics.Document document = new RichLyrics.Document(RichLyrics.VERSION, List.of(
                new RichLyrics.Line(0, 2_000, "QQ音乐享有本翻译作品的著作权", null, null, false,
                        List.of(
                                new RichLyrics.Word(0, 500, "QQ"),
                                new RichLyrics.Word(500, 1_000, "音乐享有"),
                                new RichLyrics.Word(1_000, 1_500, "本翻译作品的"),
                                new RichLyrics.Word(1_500, 2_000, "著作权"))),
                new RichLyrics.Line(2_000, 4_000, "正常歌词", null, null, false,
                        List.of(new RichLyrics.Word(2_000, 4_000, "正常歌词")))));

        RichLyrics.Document cleaned = LyricsSanitizer.sanitize(document);

        assertEquals(1, cleaned.lines().size());
        assertEquals("正常歌词", cleaned.lines().get(0).text());
    }

    @Test
    void removesGenericAiSubtitleNotice() {
        RichLyrics.Document document = RichLyrics.document(List.of(
                new RichLyrics.Line(0, 1_000, "本字幕由QQ音乐独家AI字幕技术生成", null, null, false, List.of()),
                new RichLyrics.Line(1_000, 2_000, "本字幕由TME AI技术生成", null, null, false, List.of()),
                new RichLyrics.Line(2_000, 3_000, "Keep me", null, null, false, List.of())));

        RichLyrics.Document cleaned = LyricsSanitizer.sanitize(document);

        assertEquals(1, cleaned.lines().size());
        assertEquals("Keep me", cleaned.lines().get(0).text());
    }
}
