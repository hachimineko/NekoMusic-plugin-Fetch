package com.claude.fetch.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 网易云歌词解析：把 lyric_new 返回的 YRC / LRC / 翻译统一转换成富歌词字级格式。
 *
 * <p>新版 YRC 的
 * {@code [start,dur](start,dur,flag)text} 与旧版 YRC 的
 * {@code [mm:ss.xxx]<offset,dur>text} 都会保留字级时间，并同时提供普通 LRC 兼容文本。</p>
 */
public final class NeteaseLyricParser {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern NEW_YRC_LINE = Pattern.compile("^\\[(\\d+),(\\d+)\\](.*)$");
    private static final Pattern NEW_YRC_FRAGMENT =
            Pattern.compile("\\((\\d+),(\\d+),\\d+\\)([^(\\r\\n]*)");
    private static final Pattern OLD_YRC_FRAGMENT =
            Pattern.compile("<(\\d+),(\\d+)>([^<\\r\\n]*)");
    private static final Pattern TIMED_LINE =
            Pattern.compile("^\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,5}))?\\](.*)$");
    private static final int TRANSLATION_TOLERANCE_MS = 4_000;
    /** 网易云用 99:00 起的伪时间轴承载歌曲无关的片尾推广。 */
    private static final long NETEASE_FOOTER_SENTINEL_MS = 99 * 60_000L;
    private static final Pattern PRODUCTION_CREDIT = Pattern.compile(
            "^(?:总策划|制作人|制作统筹|监制|企划|编曲|录音(?:工程师)?|混音(?:工程师)?|"
                    + "母带(?:工程师)?|艺人统筹|封面设计|视觉设计|出品人|发行|作词|作曲|"
                    + "词|曲|OP|SP)\\s*[:：]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NETEASE_CREDIT =
            Pattern.compile("网易音乐人.*(?:独家)?出品", Pattern.CASE_INSENSITIVE);
    private static final Pattern NETEASE_PROMOTION = Pattern.compile(
            "(?:本歌曲来自.*网易音乐人|10亿现金激励|千亿流量扶持|"
                    + "合作\\s*[:：].*@vip\\.163\\.com)",
            Pattern.CASE_INSENSITIVE);

    private NeteaseLyricParser() {
    }

    public record ParsedLyrics(String lrc, String rawMain, RichLyrics.Document rich) {
        public static ParsedLyrics empty() {
            return new ParsedLyrics("", "", new RichLyrics.Document(
                    RichLyrics.VERSION, List.of()));
        }
    }

    /**
     * 解析 lyric_new 完整响应。主歌词优先使用 YRC，无法形成时间轴时回退 LRC；
     * 翻译优先使用与 YRC 配套的 ytlrc，再回退 tlyric。
     */
    public static ParsedLyrics parse(JsonNode root) {
        if (root == null || !root.isObject()) {
            return ParsedLyrics.empty();
        }

        String rawYrc = lyricText(root.path("yrc"));
        String rawLrc = lyricText(root.path("lrc"));
        boolean useYrc = hasActualTimedLyric(rawYrc);
        boolean useLrc = hasActualTimedLyric(rawLrc);
        if (!useYrc && !useLrc) {
            return ParsedLyrics.empty();
        }
        RichLyrics.Document yrcDocument = parseDocument(rawYrc);
        RichLyrics.Document lrcDocument = parseDocument(rawLrc);

        RichLyrics.Document main = useYrc ? yrcDocument : lrcDocument;
        String rawMain = useYrc ? rawYrc : rawLrc;
        if (main.isEmpty()) {
            return ParsedLyrics.empty();
        }

        RichLyrics.Document pairedTranslation = parseDocument(lyricText(root.path("ytlrc")));
        RichLyrics.Document plainTranslation = parseDocument(lyricText(root.path("tlyric")));
        RichLyrics.Document translation = !pairedTranslation.isEmpty()
                ? pairedTranslation
                : plainTranslation;
        RichLyrics.Document pairedRomaji = parseDocument(lyricText(root.path("yromalrc")));
        RichLyrics.Document plainRomaji = parseDocument(lyricText(root.path("romalrc")));
        RichLyrics.Document romaji = !pairedRomaji.isEmpty() ? pairedRomaji : plainRomaji;

        RichLyrics.Document rich = attachSubLyrics(main, translation, romaji);
        return new ParsedLyrics(RichLyrics.toLrc(rich), rawMain, rich);
    }

    /**
     * 把网易云的任一种歌词文本转换成标准逐行 LRC。
     *
     * <p>普通 LRC 原样保留时间标签；新版 YRC 与旧版字级标签会被还原为纯文本，
     * 随后复用 {@link LrcValidator#normalizeNeteaseTimestamps(String)} 修正网易云
     * 偶发的冒号毫秒、缺失毫秒和多时间戳行。</p>
     */
    static String convertToLrc(String content) {
        return RichLyrics.toLrc(parseDocument(content));
    }

    /**
     * 解析任一网易云歌词文本为富歌词字级文档。
     */
    private static RichLyrics.Document parseDocument(String content) {
        if (content == null || content.isBlank()) {
            return new RichLyrics.Document(RichLyrics.VERSION, List.of());
        }
        List<RichLyrics.Line> lines = new ArrayList<>();
        for (String raw : content.split("\\R", -1)) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("{")) {
                RichLyrics.Line metadata = parseJsonMetadata(line);
                if (metadata != null) {
                    lines.add(metadata);
                }
                continue;
            }
            Matcher newYrc = NEW_YRC_LINE.matcher(line);
            if (newYrc.matches()) {
                RichLyrics.Line parsed = parseNewYrcLine(newYrc);
                if (parsed != null) {
                    lines.add(parsed);
                }
                continue;
            }
            String normalized = LrcValidator.normalizeNeteaseTimestamps(line);
            for (String timed : normalized.split("\\R", -1)) {
                RichLyrics.Line parsed = parseTimedLine(timed);
                if (parsed != null) {
                    lines.add(parsed);
                }
            }
        }
        return stripNeteaseFooter(RichLyrics.document(lines));
    }

    /**
     * 判断歌词源里是否存在真实的带时间轴正文。JSON 制作信息和没有时间轴的残片
     * （例如网易云偶发返回的裸文本 {@code d的}）都不算歌词。
     */
    private static boolean hasActualTimedLyric(String content) {
        if (content == null || content.isBlank()) {
            return false;
        }
        for (String raw : content.split("\\R", -1)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("{")) {
                continue;
            }
            Matcher newYrc = NEW_YRC_LINE.matcher(line);
            if (newYrc.matches()
                    && !isNeteaseFooterSentinel(parseLong(newYrc.group(1)))
                    && !newYrc.group(3).isBlank()) {
                return true;
            }
            String normalized = LrcValidator.normalizeNeteaseTimestamps(line);
            for (String timed : normalized.split("\\R", -1)) {
                Matcher matcher = TIMED_LINE.matcher(timed.trim());
                if (matcher.matches()
                        && !isNeteaseFooterSentinel(timestampToMs(matcher))
                        && !matcher.group(4).isBlank()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 去掉网易云片尾的无用内容。99:00 起的时间轴属于平台占位段，不属于歌曲；
     * 制作人员与“网易音乐人”推广只在位于歌词末尾时裁剪，避免误删正文。
     */
    private static RichLyrics.Document stripNeteaseFooter(RichLyrics.Document document) {
        if (document == null || document.isEmpty()) {
            return document;
        }

        List<RichLyrics.Line> lines = new ArrayList<>(document.lines());
        lines.removeIf(line -> isNeteaseFooterSentinel(line.startMs()));

        int tailStart = lines.size();
        int creditCount = 0;
        boolean neteaseFooter = false;
        for (int i = lines.size() - 1; i >= 0; i--) {
            String text = lines.get(i).text();
            if (PRODUCTION_CREDIT.matcher(text).find()) {
                creditCount++;
            } else if (NETEASE_CREDIT.matcher(text).find()
                    || NETEASE_PROMOTION.matcher(text).find()) {
                neteaseFooter = true;
            } else {
                break;
            }
            tailStart = i;
        }

        if (creditCount >= 2 || neteaseFooter) {
            lines = new ArrayList<>(lines.subList(0, tailStart));
        }
        return RichLyrics.document(lines);
    }

    private static boolean isNeteaseFooterSentinel(long timeMs) {
        return timeMs >= NETEASE_FOOTER_SENTINEL_MS;
    }

    private static RichLyrics.Line parseJsonMetadata(String line) {
        try {
            JsonNode metadata = OBJECT_MAPPER.readTree(line);
            long timeMs = Math.max(0, metadata.path("t").asLong(0));
            JsonNode contents = metadata.path("c");
            if (!contents.isArray()) {
                return null;
            }
            StringBuilder text = new StringBuilder();
            for (JsonNode item : contents) {
                text.append(item.path("tx").asText(""));
            }
            String value = text.toString().trim();
            return value.isEmpty()
                    ? null
                    : new RichLyrics.Line(timeMs, 0, value, null, null, false, List.of());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static RichLyrics.Line parseNewYrcLine(Matcher lineMatcher) {
        long lineStart = parseLong(lineMatcher.group(1));
        long lineDuration = parseLong(lineMatcher.group(2));
        String body = lineMatcher.group(3);
        StringBuilder text = new StringBuilder();
        List<RichLyrics.Word> words = new ArrayList<>();
        int cursor = 0;
        long previousEnd = lineStart;
        Matcher fragment = NEW_YRC_FRAGMENT.matcher(body);
        while (fragment.find()) {
            String plain = body.substring(cursor, fragment.start());
            if (!plain.isEmpty()) {
                text.append(plain);
                if (!plain.isBlank()) {
                    words.add(new RichLyrics.Word(previousEnd, parseLong(fragment.group(1)), plain));
                }
            }
            long wordStart = parseLong(fragment.group(1));
            long wordEnd = wordStart + parseLong(fragment.group(2));
            String wordText = fragment.group(3);
            text.append(wordText);
            if (!wordText.isEmpty()) {
                words.add(new RichLyrics.Word(wordStart, wordEnd, wordText));
            }
            previousEnd = wordEnd;
            cursor = fragment.end();
        }
        String tail = body.substring(cursor);
        if (!tail.isEmpty()) {
            text.append(tail);
            if (!tail.isBlank()) {
                words.add(new RichLyrics.Word(previousEnd, lineStart + lineDuration, tail));
            }
        }
        String value = text.toString().trim();
        if (value.isEmpty()) {
            return null;
        }
        return new RichLyrics.Line(
                lineStart,
                lineStart + lineDuration,
                value,
                null,
                null,
                false,
                words
        );
    }

    private static RichLyrics.Line parseTimedLine(String rawLine) {
        Matcher matcher = TIMED_LINE.matcher(rawLine.trim());
        if (!matcher.matches()) {
            return null;
        }
        long lineStart = timestampToMs(matcher);
        String body = matcher.group(4);
        List<RichLyrics.Word> words = new ArrayList<>();
        Matcher fragment = OLD_YRC_FRAGMENT.matcher(body);
        while (fragment.find()) {
            String wordText = fragment.group(3);
            if (wordText.isEmpty()) {
                continue;
            }
            long wordStart = lineStart + parseLong(fragment.group(1));
            words.add(new RichLyrics.Word(
                    wordStart,
                    wordStart + parseLong(fragment.group(2)),
                    wordText
            ));
        }
        String text = words.isEmpty()
                ? body.trim()
                : words.stream().map(RichLyrics.Word::text).reduce("", String::concat).trim();
        if (text.isEmpty()) {
            return null;
        }
        return new RichLyrics.Line(lineStart, 0, text, null, null, false, words);
    }

    private static RichLyrics.Document attachSubLyrics(
            RichLyrics.Document main,
            RichLyrics.Document translation,
            RichLyrics.Document romaji
    ) {
        if (main.isEmpty()) {
            return main;
        }
        List<RichLyrics.Line> translated = new ArrayList<>(main.lines().size());
        for (RichLyrics.Line line : main.lines()) {
            RichLyrics.Line trans = nearestLine(translation, line.startMs());
            RichLyrics.Line roma = nearestLine(romaji, line.startMs());
            translated.add(new RichLyrics.Line(
                    line.startMs(),
                    line.endMs(),
                    line.text(),
                    trans != null && !trans.text().equals(line.text()) ? trans.text() : null,
                    roma != null && !roma.text().equals(line.text()) ? roma.text() : null,
                    line.background(),
                    line.words()
            ));
        }
        return RichLyrics.document(translated);
    }

    private static RichLyrics.Line nearestLine(RichLyrics.Document document, long timeMs) {
        if (document == null || document.lines().isEmpty()) {
            return null;
        }
        List<RichLyrics.Line> lines = document.lines();
        int low = 0;
        int high = lines.size() - 1;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (lines.get(mid).startMs() < timeMs) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        RichLyrics.Line best = lines.get(low);
        if (low > 0) {
            RichLyrics.Line previous = lines.get(low - 1);
            if (Math.abs(previous.startMs() - timeMs) < Math.abs(best.startMs() - timeMs)) {
                best = previous;
            }
        }
        return Math.abs(best.startMs() - timeMs) <= TRANSLATION_TOLERANCE_MS ? best : null;
    }

    private static long timestampToMs(Matcher matcher) {
        long minutes = parseLong(matcher.group(1));
        long seconds = parseLong(matcher.group(2));
        String fraction = matcher.group(3) == null ? "" : matcher.group(3);
        long millis = fraction.isEmpty()
                ? 0
                : parseLong(fraction.length() >= 3
                        ? fraction.substring(0, 3)
                        : fraction + "0".repeat(3 - fraction.length()));
        return minutes * 60_000 + seconds * 1_000 + millis;
    }

    private static String lyricText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        if (node.isTextual()) {
            return node.asText("");
        }
        return node.path("lyric").asText("");
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

}
