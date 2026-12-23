package com.claude.fetch.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 清理第三方歌词中的平台版权声明、翻译水印与 AI 字幕广告。
 *
 * <p>同时处理正文、译文、罗马音和字级 words。水印整行会被删除；混在正常歌词中的水印片段会被
 * 剥离，剩余正文和时间轴继续保留。</p>
 */
public final class LyricsSanitizer {

    private static final Pattern WATERMARK = Pattern.compile(String.join("|",
            "(?iu)QQ\\s*音乐\\s*享有\\s*本翻译作品的著作权",
            "(?iu)TME\\s*享有\\s*本翻译作品的著作权",
            "(?iu).{0,12}享有\\s*本翻译作品的著作权",
            "(?iu)未经\\s*著作权人\\s*许可\\s*[，,、\\s]*不得\\s*翻唱\\s*[、，,\\s]*翻录\\s*或\\s*使用",
            "(?iu)未经\\s*(?:著作权人\\s*)?许可\\s*[，,、\\s]*不得\\s*翻唱\\s*或\\s*使用",
            "(?iu)未经\\s*(?:许可|授权).{0,18}(?:不得|禁止).{0,18}(?:翻唱|翻录|使用)",
            "(?iu)听歌就在\\s*中国酷狗.{0,16}星曜计划",
            "(?iu)本字幕由\\s*TME\\s*AI\\s*技术生成",
            "(?iu)本字幕由\\s*QQ\\s*音乐\\s*独家\\s*AI\\s*字幕技术生成",
            "(?iu)本(?:字幕|翻译).{0,24}(?:由|来自).{0,36}(?:AI|人工智能|TME|QQ\\s*音乐|酷狗).{0,24}(?:生成|制作)",
            "(?iu)(?:TME|腾讯音乐|QQ\\s*音乐|酷狗音乐).{0,20}(?:独家|AI).{0,20}(?:字幕|翻译).{0,20}(?:生成|制作)",
            "(?iu)听歌就在.{0,18}(?:酷狗|QQ\\s*音乐|网易云).{0,24}(?:星曜计划|广告|推广)"
    ));

    private static final Pattern EDGE_PUNCTUATION = Pattern.compile(
            "^[\\s,，、;；:：\\-—|/]+|[\\s,，、;；:：\\-—|/]+$");
    private static final Pattern ONLY_PUNCTUATION = Pattern.compile(
            "^[\\s\\p{P}\\p{S}]+$");
    private static final Pattern LRC_TIME_PREFIX = Pattern.compile(
            "^(\\s*(?:\\[\\d{1,3}:\\d{1,3}(?:[.:]\\d{1,5})?\\])+)(.*)$");

    private LyricsSanitizer() {
    }

    public static RichLyrics.Document sanitize(RichLyrics.Document document) {
        if (document == null || document.lines().isEmpty()) {
            return document;
        }
        List<RichLyrics.Line> cleaned = new ArrayList<>(document.lines().size());
        for (RichLyrics.Line line : document.lines()) {
            RichLyrics.Line result = sanitize(line);
            if (result != null) {
                cleaned.add(result);
            }
        }
        return new RichLyrics.Document(document.version(), cleaned);
    }

    public static RichLyrics.Line sanitize(RichLyrics.Line line) {
        if (line == null) {
            return null;
        }
        String text = cleanField(line.text());
        if (line.text() != null && !line.text().isBlank() && text.isBlank()) {
            return null;
        }
        String translation = cleanField(line.translation());
        String romanization = cleanField(line.romanization());
        List<RichLyrics.Word> words = sanitizeWords(line.words());

        if (words.isEmpty() && !line.words().isEmpty()) {
            text = cleanField(text);
        } else if (!words.isEmpty()) {
            String joined = words.stream().map(RichLyrics.Word::text)
                    .reduce("", String::concat).trim();
            if (!joined.isBlank()) {
                text = joined;
            }
        }
        if (text.isBlank() && translation.isBlank() && romanization.isBlank() && words.isEmpty()) {
            return null;
        }
        return new RichLyrics.Line(
                line.startMs(),
                line.endMs(),
                text,
                blankToNull(translation),
                blankToNull(romanization),
                line.background(),
                words);
    }

    public static String sanitizeLrc(String lrc) {
        if (lrc == null || lrc.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String raw : lrc.split("\\R", -1)) {
            Matcher timed = LRC_TIME_PREFIX.matcher(raw);
            if (timed.matches()) {
                String body = cleanField(timed.group(2));
                if (body.isBlank()) {
                    continue;
                }
                out.append(timed.group(1)).append(body).append('\n');
            } else {
                String line = cleanField(raw);
                if (!raw.isBlank() && line.isBlank()) {
                    continue;
                }
                out.append(line).append('\n');
            }
        }
        return out.toString().trim();
    }

    static boolean containsWatermark(String text) {
        return text != null && WATERMARK.matcher(normalize(text)).find();
    }

    private static List<RichLyrics.Word> sanitizeWords(List<RichLyrics.Word> words) {
        if (words == null || words.isEmpty()) {
            return List.of();
        }
        List<RichLyrics.Word> cleaned = new ArrayList<>(words.size());
        for (RichLyrics.Word word : words) {
            String text = cleanWordField(word.text());
            if (!text.isBlank()) {
                cleaned.add(new RichLyrics.Word(word.startMs(), word.endMs(), text));
            }
        }
        if (cleaned.isEmpty()) {
            return List.of();
        }
        String joined = cleaned.stream().map(RichLyrics.Word::text)
                .reduce("", String::concat);
        if (!containsWatermark(joined)) {
            return List.copyOf(cleaned);
        }
        List<RichLyrics.Word> kept = removeWordsOverlappingWatermarks(cleaned, joined);
        return List.copyOf(kept);
    }

    private static List<RichLyrics.Word> removeWordsOverlappingWatermarks(
            List<RichLyrics.Word> words, String joined) {
        Matcher matcher = WATERMARK.matcher(joined);
        List<int[]> matches = new ArrayList<>();
        while (matcher.find()) {
            matches.add(new int[]{matcher.start(), matcher.end()});
        }
        if (matches.isEmpty()) {
            return List.copyOf(words);
        }
        List<RichLyrics.Word> kept = new ArrayList<>(words.size());
        int offset = 0;
        for (RichLyrics.Word word : words) {
            int start = offset;
            int end = start + word.text().length();
            offset = end;
            boolean overlaps = false;
            for (int[] match : matches) {
                if (start < match[1] && end > match[0]) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) {
                kept.add(word);
            }
        }
        return kept;
    }

    private static String cleanField(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = normalize(value);
        Matcher matcher = WATERMARK.matcher(normalized);
        String cleaned = matcher.replaceAll(" ");
        cleaned = EDGE_PUNCTUATION.matcher(cleaned).replaceAll("");
        return ONLY_PUNCTUATION.matcher(cleaned).matches() ? "" : cleaned;
    }

    /**
     * 字级歌词需要保留词边界空格，否则英文逐词时间轴拼接后会丢失空格。
     * 内部连续空白仍归一化，平台水印也照常清理。
     */
    private static String cleanWordField(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        boolean leading = Character.isWhitespace(value.charAt(0));
        boolean trailing = Character.isWhitespace(value.charAt(value.length() - 1));
        String cleaned = cleanField(value);
        if (cleaned.isEmpty()) {
            return "";
        }
        return (leading ? " " : "") + cleaned + (trailing ? " " : "");
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
