package com.claude.fetch.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Apple Music TTML 歌词解析：保留逐字/逐词时间、翻译和背景和声。
 *
 * <p>Apple Music 的主歌词接口返回 TTML，其中 {@code <p>} 为行、
 * {@code <span begin end>} 为字词时间，{@code ttm:role="x-bg"} 为背景和声，
 * {@code <translation>} 为本地化翻译。这里转换成宿主的 {@link RichLyrics} 格式。</p>
 */
public final class AppleMusicLyricsParser {

    public static final String DEFAULT_LANGUAGE = "zh-Hans-CN";

    private static final Pattern TRANSLATION_BLOCK = Pattern.compile(
            "(?s)<translation\\b([^>]*)>(.*?)</translation\\s*>");
    private static final Pattern TEXT_ELEMENT = Pattern.compile(
            "(?s)<text\\b([^>]*)>(.*?)</text\\s*>");
    private static final Pattern BODY = Pattern.compile(
            "(?s)<body\\b[^>]*>(.*?)</body\\s*>");
    private static final Pattern PARAGRAPH = Pattern.compile(
            "(?s)<p\\b([^>]*)>(.*?)</p\\s*>");
    private static final Pattern TOKEN = Pattern.compile(
            "(?s)<!--.*?-->|<!\\[CDATA\\[.*?\\]\\]>|<[^>]+>|[^<]+");
    private static final Pattern TAGS = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern NUMERIC_ENTITY = Pattern.compile(
            "&#([xX][0-9a-fA-F]+|[0-9]+);");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern CJK_CHAR = Pattern.compile(
            "[\\u3400-\\u9FFF\\uF900-\\uFAFF\\u3040-\\u30FF]");
    private static final Pattern CJK_SPACE = Pattern.compile(
            "(?<=[\\u3400-\\u9FFF\\uF900-\\uFAFF\\u3040-\\u30FF])[\\s\\p{Z}]+"
                    + "(?=[\\u3400-\\u9FFF\\uF900-\\uFAFF\\u3040-\\u30FF])");

    private AppleMusicLyricsParser() {
    }

    public static RichLyrics.Document parse(String ttml) {
        return parse(ttml, DEFAULT_LANGUAGE);
    }

    public static RichLyrics.Document parse(String ttml, String preferredLanguage) {
        return parse(ttml, preferredLanguage, false);
    }

    public static RichLyrics.Document parse(
            String ttml, String preferredLanguage, boolean preferSimplifiedChinese) {
        if (ttml == null || ttml.isBlank()) {
            return empty();
        }
        Map<String, String> translations = parseTranslations(ttml, preferredLanguage);
        String body = extractBody(ttml);
        List<RichLyrics.Line> lines = new ArrayList<>();
        Matcher paragraph = PARAGRAPH.matcher(body);
        while (paragraph.find()) {
            String attrs = paragraph.group(1);
            String content = paragraph.group(2);
            long lineStart = parseTime(attribute(attrs, "begin"));
            long lineEnd = parseTime(attribute(attrs, "end"));
            String key = attribute(attrs, "itunes:key");
            String rawTranslation = key == null ? null : translations.get(key);
            ParsedParagraph original = parseParagraph(content, lineStart, lineEnd);
            if (original.main() == null) {
                continue;
            }

            ParsedParagraph chosen = original;
            String translatedText = null;
            if (rawTranslation != null && !rawTranslation.isBlank()) {
                ParsedParagraph translated =
                        parseParagraph(rawTranslation, lineStart, lineEnd);
                if (translated.main() != null) {
                    String candidate = normalizeCjkSpacing(translated.main().text());
                    if (CJK_CHAR.matcher(candidate).find()) {
                        translatedText = candidate;
                        if (preferSimplifiedChinese
                                && isChineseOnly(normalizeCjkSpacing(original.main().text()))) {
                            chosen = translated;
                        }
                    }
                }
            }

            RichLyrics.Line mainLine = chosen.main();
            if (chosen != original) {
                String normalizedText = normalizeCjkSpacing(mainLine.text());
                List<RichLyrics.Word> words =
                        normalizeCjkWords(mainLine.words(), normalizedText);
                mainLine = new RichLyrics.Line(
                        mainLine.startMs(),
                        mainLine.endMs(),
                        normalizedText,
                        null,
                        mainLine.romanization(),
                        false,
                        words);
            } else {
                String translation = translatedText;
                if (translation == null && rawTranslation != null
                        && !rawTranslation.isBlank()) {
                    translation = plainTranslation(rawTranslation);
                }
                mainLine = withTranslation(mainLine, translation);
            }

            lines.add(mainLine);
            lines.addAll(chosen.backgrounds());
        }
        if (lines.isEmpty()) {
            return empty();
        }
        return RichLyrics.document(normalizeTimeline(lines));
    }

    private static List<RichLyrics.Line> normalizeTimeline(List<RichLyrics.Line> lines) {
        List<RichLyrics.Line> sorted = new ArrayList<>(lines);
        sorted.sort(java.util.Comparator
                .comparingLong(RichLyrics.Line::startMs)
                .thenComparingLong(RichLyrics.Line::endMs));
        List<RichLyrics.Line> normalized = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            RichLyrics.Line line = sorted.get(i);
            long start = Math.max(0, line.startMs());
            long end = line.endMs();
            if (!line.background()) {
                long nextMainStart = nextMainStart(sorted, i);
                if (nextMainStart > start && (end <= start || end > nextMainStart)) {
                    end = nextMainStart;
                }
            }
            if (end <= start) {
                end = start + 4_000;
            }
            normalized.add(new RichLyrics.Line(
                    start,
                    end,
                    line.text(),
                    line.translation(),
                    line.romanization(),
                    line.background(),
                    line.words()));
        }
        return normalized;
    }

    private static long nextMainStart(List<RichLyrics.Line> lines, int index) {
        for (int i = index + 1; i < lines.size(); i++) {
            if (!lines.get(i).background()) {
                return lines.get(i).startMs();
            }
        }
        return -1;
    }

    private static RichLyrics.Line withTranslation(
            RichLyrics.Line line, String translation) {
        String value = normalizeCjkSpacing(translation);
        if (value.isBlank() || value.equals(line.text())) {
            return line;
        }
        return new RichLyrics.Line(
                line.startMs(),
                line.endMs(),
                line.text(),
                value,
                line.romanization(),
                line.background(),
                line.words());
    }

    private static ParsedParagraph parseParagraph(
            String content, long lineStart, long lineEnd) {
        StringBuilder mainText = new StringBuilder();
        StringBuilder pendingBeforeFirstWord = new StringBuilder();
        List<WordBuilder> words = new ArrayList<>();
        List<BackgroundBuilder> backgrounds = new ArrayList<>();
        Deque<Frame> stack = new ArrayDeque<>();
        WordBuilder currentWord = null;

        Matcher token = TOKEN.matcher(content);
        while (token.find()) {
            String value = token.group();
            if (value.startsWith("<!--")) {
                continue;
            }
            if (value.startsWith("<![CDATA[")) {
                String text = value.length() >= 12
                        ? value.substring(9, value.length() - 3)
                        : "";
                currentWord = appendText(text, stack, mainText, pendingBeforeFirstWord,
                        words, currentWord);
                continue;
            }
            if (value.startsWith("<")) {
                if (value.startsWith("</")) {
                    if (!stack.isEmpty()) {
                        Frame closed = stack.pop();
                        if (closed.word != null) {
                            currentWord = nearestWord(stack);
                        }
                    }
                    continue;
                }
                if (value.matches("(?is)<br\\b[^>]*>")) {
                    currentWord = appendText(" ", stack, mainText, pendingBeforeFirstWord,
                            words, currentWord);
                    continue;
                }
                if (!value.matches("(?is)<span\\b[^>]*>")) {
                    continue;
                }
                if (value.matches("(?s)<span\\b[^>]*/>")) {
                    continue;
                }
                String attrs = value.substring(5, value.length() - 1);
                boolean parentBackground = !stack.isEmpty() && stack.peek().background;
                String role = attribute(attrs, "ttm:role");
                if (role == null) {
                    role = attribute(attrs, "role");
                }
                boolean roleBackground = role != null && "x-bg".equalsIgnoreCase(role);
                boolean background = parentBackground || roleBackground;
                long begin = parseTime(attribute(attrs, "begin"));
                long end = parseTime(attribute(attrs, "end"));

                Frame frame = new Frame();
                frame.background = background;

                if (background) {
                    if (!parentBackground) {
                        BackgroundBuilder builder = new BackgroundBuilder();
                        builder.start = begin;
                        builder.end = end;
                        backgrounds.add(builder);
                        frame.backgroundBuilder = builder;
                    } else {
                        frame.backgroundBuilder = stack.peek().backgroundBuilder;
                    }
                    BackgroundBuilder builder = frame.backgroundBuilder;
                    if (builder != null) {
                        if (builder.start < 0 && begin >= 0) {
                            builder.start = begin;
                        }
                        if (end > builder.end) {
                            builder.end = end;
                        }
                    }
                } else if (currentWord == null && begin >= 0 && end > begin) {
                    WordBuilder word = new WordBuilder(begin, end);
                    if (words.isEmpty() && !pendingBeforeFirstWord.isEmpty()
                            && !pendingBeforeFirstWord.toString().isBlank()) {
                        appendWordPart(word.text, pendingBeforeFirstWord.toString());
                        pendingBeforeFirstWord.setLength(0);
                    }
                    words.add(word);
                    currentWord = word;
                    frame.word = word;
                }
                stack.push(frame);
                continue;
            }

            currentWord = appendText(decodeXml(value), stack, mainText,
                    pendingBeforeFirstWord, words, currentWord);
        }

        String normalizedMain = normalizeText(mainText.toString());
        List<RichLyrics.Word> richWords = new ArrayList<>();
        StringBuilder joinedWords = new StringBuilder();
        List<WordBuilder> nonEmptyWords = words.stream()
                .filter(word -> !word.text.isEmpty())
                .toList();
        for (int i = 0; i < nonEmptyWords.size(); i++) {
            WordBuilder word = nonEmptyWords.get(i);
            String text = word.text.toString();
            if (i == nonEmptyWords.size() - 1) {
                text = text.stripTrailing();
            }
            if (text.isEmpty()) {
                continue;
            }
            joinedWords.append(text);
            richWords.add(new RichLyrics.Word(word.start, word.end, text));
        }
        String joined = normalizeText(joinedWords.toString());
        String lineText = richWords.isEmpty() ? normalizedMain : joined;
        if (lineText.isBlank()) {
            lineText = normalizedMain;
        }

        long start = lineStart >= 0 ? lineStart
                : (!richWords.isEmpty() ? richWords.getFirst().startMs() : 0);
        long end = lineEnd > start ? lineEnd
                : (!richWords.isEmpty() ? richWords.getLast().endMs() : 0);
        if (!backgrounds.isEmpty() && !richWords.isEmpty()
                && richWords.getLast().endMs() > start) {
            end = richWords.getLast().endMs();
        }

        RichLyrics.Line main = null;
        if (!lineText.isBlank()) {
            main = new RichLyrics.Line(
                    start,
                    end,
                    lineText,
                    null,
                    null,
                    false,
                    richWords);
        }

        List<RichLyrics.Line> backgroundLines = new ArrayList<>();
        for (BackgroundBuilder background : backgrounds) {
            String text = normalizeCjkSpacing(background.text.toString());
            if (text.isBlank()) {
                continue;
            }
            long backgroundStart = Math.max(
                    start, background.start >= 0 ? background.start : start);
            long backgroundEnd = background.end > backgroundStart
                    ? background.end
                    : (lineEnd > backgroundStart ? lineEnd : backgroundStart + 1);
            backgroundLines.add(new RichLyrics.Line(
                    backgroundStart,
                    backgroundEnd,
                    text,
                    null,
                    null,
                    true,
                    List.of()));
        }
        return new ParsedParagraph(main, backgroundLines);
    }

    private static WordBuilder appendText(
            String text,
            Deque<Frame> stack,
            StringBuilder mainText,
            StringBuilder pendingBeforeFirstWord,
            List<WordBuilder> words,
            WordBuilder currentWord) {
        if (!stack.isEmpty() && stack.peek().background) {
            BackgroundBuilder background = stack.peek().backgroundBuilder;
            if (background != null) {
                background.text.append(text);
            }
            return currentWord;
        }
        mainText.append(text);
        String wordPart = WHITESPACE.matcher(text).replaceAll(" ");
        if (currentWord != null) {
            appendWordPart(currentWord.text, wordPart);
        } else if (!words.isEmpty()) {
            appendWordPart(words.getLast().text, wordPart);
        } else {
            pendingBeforeFirstWord.append(wordPart);
        }
        return currentWord;
    }

    private static void appendWordPart(StringBuilder target, String part) {
        if (part == null || part.isEmpty()) {
            return;
        }
        if (part.isBlank()) {
            if (!target.isEmpty() && target.charAt(target.length() - 1) != ' ') {
                target.append(' ');
            }
            return;
        }
        String value = part;
        if (value.startsWith(" ") && (target.isEmpty()
                || target.charAt(target.length() - 1) == ' ')) {
            value = value.substring(1);
        }
        target.append(value);
    }

    private static WordBuilder nearestWord(Deque<Frame> stack) {
        for (Frame frame : stack) {
            if (frame.word != null) {
                return frame.word;
            }
        }
        return null;
    }

    private static Map<String, String> parseTranslations(String ttml, String preferredLanguage) {
        Map<String, String> result = new LinkedHashMap<>();
        Matcher blocks = TRANSLATION_BLOCK.matcher(ttml);
        String bestContent = null;
        int bestScore = 0;
        while (blocks.find()) {
            String attrs = blocks.group(1);
            String language = attribute(attrs, "xml:lang");
            if (language == null) {
                language = attribute(attrs, "lang");
            }
            int score = languageScore(language, preferredLanguage);
            if (score > bestScore) {
                bestScore = score;
                bestContent = blocks.group(2);
            }
        }
        if (bestContent == null) {
            return result;
        }
        Matcher items = TEXT_ELEMENT.matcher(bestContent);
        while (items.find()) {
            String key = attribute(items.group(1), "for");
            if (key == null || key.isBlank()) {
                continue;
            }
            String raw = items.group(2);
            if (!raw.isBlank()) {
                result.put(key.trim(), raw);
            }
        }
        return result;
    }

    private static String plainTranslation(String raw) {
        return normalizeText(decodeXml(TAGS.matcher(raw).replaceAll(" ")));
    }

    private static int languageScore(String language, String preferred) {
        if (language == null || language.isBlank()) {
            return 0;
        }
        String candidate = language.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        String target = (preferred == null ? DEFAULT_LANGUAGE : preferred)
                .trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (candidate.equals(target)) {
            return 4;
        }
        if (candidate.startsWith(target) || target.startsWith(candidate)) {
            return 3;
        }
        String candidateBase = candidate.split("-")[0];
        String targetBase = target.split("-")[0];
        if (!candidateBase.equals(targetBase)) {
            return 0;
        }
        if (target.contains("hans") && candidate.contains("hans")) {
            return 2;
        }
        return 1;
    }

    private static String extractBody(String ttml) {
        Matcher body = BODY.matcher(ttml);
        return body.find() ? body.group(1) : ttml;
    }

    private static String attribute(String attrs, String name) {
        if (attrs == null || attrs.isBlank()) {
            return null;
        }
        Pattern pattern = Pattern.compile(
                "(?is)(?:^|\\s)" + Pattern.quote(name) + "\\s*=\\s*([\"'])(.*?)\\1");
        Matcher matcher = pattern.matcher(attrs);
        return matcher.find() ? matcher.group(2) : null;
    }

    private static long parseTime(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        String text = value.trim().toLowerCase(Locale.ROOT);
        try {
            if (text.endsWith("ms")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 2)));
            }
            if (text.endsWith("h")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 1))
                        * 3_600_000.0);
            }
            if (text.endsWith("m")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 1))
                        * 60_000.0);
            }
            if (text.endsWith("s")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 1))
                        * 1_000.0);
            }
            if (!text.contains(":")) {
                return Math.round(Double.parseDouble(text) * 1_000.0);
            }
            double seconds = 0;
            for (String part : text.split(":")) {
                seconds = seconds * 60.0 + Double.parseDouble(part);
            }
            return Math.round(seconds * 1_000.0);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String decodeXml(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String decoded = value
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ");
        Matcher numeric = NUMERIC_ENTITY.matcher(decoded);
        StringBuilder out = new StringBuilder(decoded.length());
        while (numeric.find()) {
            String raw = numeric.group(1);
            int codePoint;
            try {
                codePoint = raw.startsWith("x") || raw.startsWith("X")
                        ? Integer.parseInt(raw.substring(1), 16)
                        : Integer.parseInt(raw);
            } catch (NumberFormatException e) {
                codePoint = -1;
            }
            String replacement = codePoint >= 0 && codePoint <= Character.MAX_CODE_POINT
                    ? new String(Character.toChars(codePoint)) : numeric.group();
            numeric.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        numeric.appendTail(out);
        return out.toString().replace("&amp;", "&");
    }

    private static String normalizeText(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return WHITESPACE.matcher(value).replaceAll(" ").trim();
    }

    private static String normalizeCjkSpacing(String value) {
        String normalized = normalizeText(value);
        return normalized.isBlank() ? "" : CJK_SPACE.matcher(normalized).replaceAll("");
    }

    private static boolean isChineseOnly(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        boolean hasHan = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '\u3040' && c <= '\u30FF') {
                return false;
            }
            if (c >= '\uAC00' && c <= '\uD7AF') {
                return false;
            }
            if ((c >= '\u3400' && c <= '\u9FFF') || (c >= '\uF900' && c <= '\uFAFF')) {
                hasHan = true;
            }
        }
        return hasHan;
    }

    private static List<RichLyrics.Word> normalizeCjkWords(
            List<RichLyrics.Word> words, String targetText) {
        if (words == null || words.isEmpty()) {
            return List.of();
        }
        List<RichLyrics.Word> cleaned = new ArrayList<>(words.size());
        for (RichLyrics.Word word : words) {
            String text = WHITESPACE.matcher(word.text()).replaceAll(" ");
            text = CJK_SPACE.matcher(text).replaceAll("");
            if (!text.isEmpty()) {
                cleaned.add(new RichLyrics.Word(
                        word.startMs(), word.endMs(), text));
            }
        }
        for (int i = 0; i < cleaned.size(); i++) {
            RichLyrics.Word word = cleaned.get(i);
            String text = word.text();
            String previous = i > 0 ? cleaned.get(i - 1).text() : null;
            String next = i + 1 < cleaned.size() ? cleaned.get(i + 1).text() : null;
            if (text.isBlank() && previous != null && next != null
                    && endsWithCjk(previous) && startsWithCjk(next)) {
                text = "";
            } else {
                if (previous != null && endsWithCjk(previous) && startsWithCjk(text)) {
                    text = text.stripLeading();
                }
                if (next != null && endsWithCjk(text) && startsWithCjk(next)) {
                    text = text.stripTrailing();
                }
            }
            cleaned.set(i, new RichLyrics.Word(
                    word.startMs(), word.endMs(), text));
        }
        cleaned.removeIf(word -> word.text().isEmpty());
        String joined = cleaned.stream().map(RichLyrics.Word::text)
                .reduce("", String::concat).trim();
        if (targetText == null || joined.equals(targetText)) {
            return List.copyOf(cleaned);
        }
        return List.of();
    }

    private static boolean startsWithCjk(String value) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                return isCjkChar(c);
            }
        }
        return false;
    }

    private static boolean endsWithCjk(String value) {
        if (value == null) {
            return false;
        }
        for (int i = value.length() - 1; i >= 0; i--) {
            char c = value.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                return isCjkChar(c);
            }
        }
        return false;
    }

    private static boolean isCjkChar(char c) {
        return (c >= '\u3400' && c <= '\u9FFF')
                || (c >= '\uF900' && c <= '\uFAFF')
                || (c >= '\u3040' && c <= '\u30FF');
    }

    private static RichLyrics.Document empty() {
        return new RichLyrics.Document(RichLyrics.VERSION, List.of());
    }

    private record ParsedParagraph(RichLyrics.Line main, List<RichLyrics.Line> backgrounds) {
    }

    private static final class Frame {
        private boolean background;
        private WordBuilder word;
        private BackgroundBuilder backgroundBuilder;
    }

    private static final class WordBuilder {
        private final long start;
        private final long end;
        private final StringBuilder text = new StringBuilder();

        private WordBuilder(long start, long end) {
            this.start = start;
            this.end = end;
        }
    }

    private static final class BackgroundBuilder {
        private long start = -1;
        private long end = -1;
        private final StringBuilder text = new StringBuilder();
    }
}
