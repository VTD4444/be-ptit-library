package vn.edu.ptit.library.search.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Tiện ích xử lý câu truy vấn và tạo trích đoạn có highlight cho tìm kiếm nội dung.
 * Tách từ theo âm tiết (khớp với to_tsvector('simple', ...) mà Python Worker dùng khi đánh chỉ mục).
 */
public final class SearchTextUtils {

    private static final int MAX_TERMS = 32;
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{N}]+");

    // Hư từ phổ biến: bỏ khỏi phần từ khoá để tránh khớp tràn lan khi truy vấn là cả đoạn văn
    private static final Set<String> STOPWORDS = Set.of(
            "và", "là", "của", "có", "các", "những", "được", "trong", "cho", "với", "một", "này", "đó",
            "để", "không", "thì", "ở", "về", "khi", "theo", "từ", "như", "đến", "cũng", "nhưng", "hay",
            "hoặc", "nào", "gì", "bị", "do", "vì", "nên", "mà", "ra", "vào", "lại", "đã", "đang", "sẽ",
            "the", "a", "an", "of", "and", "or", "to", "in", "on", "for", "is", "are", "with", "by");

    private SearchTextUtils() {
    }

    /** Chuẩn hoá Unicode NFC và cắt khoảng trắng hai đầu (null -> chuỗi rỗng). */
    public static String normalize(String text) {
        return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFC).trim();
    }

    /**
     * Danh sách từ khoá (chữ thường, không trùng lặp) dùng cho tsquery và highlight.
     * Bỏ hư từ; nếu truy vấn chỉ toàn hư từ thì giữ nguyên tất cả.
     */
    public static List<String> extractTerms(String query) {
        Set<String> allTokens = new LinkedHashSet<>();
        for (String token : TOKEN_SPLIT.split(normalize(query).toLowerCase(Locale.ROOT))) {
            if (!token.isBlank()) {
                allTokens.add(token);
            }
        }

        List<String> meaningful = allTokens.stream()
                .filter(token -> !STOPWORDS.contains(token))
                .toList();
        List<String> terms = meaningful.isEmpty() ? new ArrayList<>(allTokens) : meaningful;
        return terms.size() > MAX_TERMS ? terms.subList(0, MAX_TERMS) : terms;
    }

    /**
     * Ghép từ khoá bằng toán tử OR: truy vấn có thể là cả đoạn văn, AND sẽ gần như không khớp.
     * ts_rank_cd vẫn ưu tiên đoạn chứa nhiều từ khoá và đứng gần nhau hơn.
     * Token chỉ gồm chữ/số nên an toàn khi đưa vào to_tsquery.
     */
    public static String toTsQuery(List<String> terms) {
        return terms.isEmpty() ? null : String.join(" | ", terms);
    }

    /**
     * Trích đoạn ~windowSize ký tự chứa nhiều từ khoá nhất; nội dung được escape HTML trước khi bọc &lt;mark&gt;.
     */
    public static String buildSnippet(String text, List<String> terms, int windowSize) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String source = normalize(text).replaceAll("\\s+", " ");
        if (terms.isEmpty()) {
            return escapeHtml(truncate(source, 0, windowSize));
        }

        List<int[]> matches = findMatches(source, terms);
        if (matches.isEmpty()) {
            return escapeHtml(truncate(source, 0, windowSize));
        }

        int bestStart = bestWindowStart(matches, windowSize);
        int start = snippetStart(source, bestStart, windowSize);
        int end = snippetEnd(source, start, windowSize);
        return highlight(source, matches, start, end);
    }

    /** Vị trí [đầu, cuối) của mọi lần khớp từ khoá trong văn bản. */
    private static List<int[]> findMatches(String source, List<String> terms) {
        List<int[]> matches = new ArrayList<>();
        Matcher matcher = termPattern(terms).matcher(source);
        while (matcher.find()) {
            matches.add(new int[]{matcher.start(), matcher.end()});
        }
        return matches;
    }

    /** Điểm bắt đầu của cửa sổ dài windowSize chứa nhiều lần khớp nhất. */
    private static int bestWindowStart(List<int[]> matches, int windowSize) {
        int bestStart = matches.get(0)[0];
        int bestCount = 0;
        for (int i = 0; i < matches.size(); i++) {
            int windowEnd = matches.get(i)[0] + windowSize;
            int count = 0;
            for (int j = i; j < matches.size() && matches.get(j)[1] <= windowEnd; j++) {
                count++;
            }
            if (count > bestCount) {
                bestCount = count;
                bestStart = matches.get(i)[0];
            }
        }
        return bestStart;
    }

    /** Lùi lại 1/5 cửa sổ trước lần khớp đầu để có ngữ cảnh, rồi căn về đầu một từ. */
    private static int snippetStart(String source, int bestStart, int windowSize) {
        int start = Math.max(0, bestStart - windowSize / 5);
        if (start > 0) {
            int space = source.indexOf(' ', start);
            if (space >= 0 && space < bestStart) {
                start = space + 1;
            }
        }
        return start;
    }

    /** Cuối trích đoạn: start + windowSize, căn về cuối một từ. */
    private static int snippetEnd(String source, int start, int windowSize) {
        int end = Math.min(source.length(), start + windowSize);
        if (end < source.length()) {
            int space = source.lastIndexOf(' ', end);
            if (space > start) {
                end = space;
            }
        }
        return end;
    }

    /** Ghép trích đoạn source[start, end): escape HTML và bọc &lt;mark&gt; quanh các lần khớp nằm trọn bên trong. */
    private static String highlight(String source, List<int[]> matches, int start, int end) {
        StringBuilder sb = new StringBuilder();
        if (start > 0) {
            sb.append("… ");
        }
        int cursor = start;
        for (int[] match : matches) {
            if (match[0] < start || match[1] > end) {
                continue;
            }
            sb.append(escapeHtml(source.substring(cursor, match[0])))
                    .append("<mark>")
                    .append(escapeHtml(source.substring(match[0], match[1])))
                    .append("</mark>");
            cursor = match[1];
        }
        sb.append(escapeHtml(source.substring(cursor, end)));
        if (end < source.length()) {
            sb.append(" …");
        }
        return sb.toString();
    }

    /** Regex khớp nguyên từ, không phân biệt hoa thường; từ dài thử trước để ưu tiên khớp dài nhất. */
    private static Pattern termPattern(List<String> terms) {
        String alternatives = terms.stream()
                .sorted((a, b) -> b.length() - a.length())
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));
        return Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + alternatives + ")(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** Cắt văn bản còn khoảng length ký tự tính từ start, dừng ở ranh giới từ và thêm " …". */
    private static String truncate(String text, int start, int length) {
        if (text.length() <= start + length) {
            return text.substring(start);
        }
        int end = text.lastIndexOf(' ', start + length);
        return text.substring(start, end > start ? end : start + length) + " …";
    }

    private static String escapeHtml(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (char ch : text.toCharArray()) {
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }
}
