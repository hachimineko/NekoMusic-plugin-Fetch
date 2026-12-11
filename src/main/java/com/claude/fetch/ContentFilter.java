package com.claude.fetch;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 第三方来源入库前的内容关键词过滤。 */
final class ContentFilter {

    private ContentFilter() {
    }

    static Optional<String> match(List<String> keywords, String title, String artist, String album) {
        if (keywords == null || keywords.isEmpty()) {
            return Optional.empty();
        }
        String normalizedTitle = normalize(title);
        String normalizedArtist = normalize(artist);
        String normalizedAlbum = normalize(album);
        for (String raw : keywords) {
            String keyword = normalize(raw);
            if (!keyword.isEmpty()
                    && (normalizedTitle.contains(keyword)
                    || normalizedArtist.contains(keyword)
                    || normalizedAlbum.contains(keyword))) {
                return Optional.of(raw);
            }
        }
        return Optional.empty();
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ");
    }
}
