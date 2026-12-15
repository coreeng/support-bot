package com.coreeng.supportbot.docanalysis.contextmode;

import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DistilledQuestion;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The documentation as routing sees it: the pages that belong to no area, which go with every
 * answer, the pages of each area, and the index the routing call reads.
 */
final class PageIndex {

    /** The heading the index lists the pages that belong to no area under. It is not an area. */
    static final String NO_AREA = "(no area)";

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final Pattern FRONTMATTER = Pattern.compile(
            "\\A\\uFEFF?---[ \\t]*+\\R(.*?)^(?:---|\\.\\.\\.)[ \\t]*+$\\R?", Pattern.DOTALL | Pattern.MULTILINE);
    // DOTALL: a line is already split at \n and \r, and the rest of it, a Unicode line separator
    // included, is the heading.
    private static final Pattern HEADING = Pattern.compile(" {0,3}#{1,6}[ \\t]++(.*+)", Pattern.DOTALL);
    // Any break, separator or control character, not only ASCII whitespace: a title holding a line
    // separator could otherwise start a line of its own that reads as a heading or a page.
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}\\p{Cc}\\p{Cf}]+");
    static final int MAX_TITLE_LENGTH = 200;
    static final int MAX_DESCRIPTION_LENGTH = 300;
    private static final Comparator<DocumentationPage> BY_PATH = Comparator.comparing(DocumentationPage::id);

    private final List<DocumentationPage> pagesWithoutArea;
    private final Map<String, List<DocumentationPage>> areas;
    private final String text;
    private final int unreadableFrontmatter;

    private PageIndex(
            List<DocumentationPage> pagesWithoutArea,
            Map<String, List<DocumentationPage>> areas,
            String text,
            int unreadableFrontmatter) {
        this.pagesWithoutArea = pagesWithoutArea;
        this.areas = areas;
        this.text = text;
        this.unreadableFrontmatter = unreadableFrontmatter;
    }

    static PageIndex of(List<DocumentationPage> pages) {
        List<DocumentationPage> withoutArea = new ArrayList<>();
        Map<String, List<DocumentationPage>> areas = new TreeMap<>();
        for (DocumentationPage page : pages.stream().sorted(BY_PATH).toList()) {
            String area = page.area();
            if (area == null) {
                withoutArea.add(page);
            } else {
                areas.computeIfAbsent(area, name -> new ArrayList<>()).add(page);
            }
        }
        Map<String, List<DocumentationPage>> sections = new LinkedHashMap<>();
        if (!withoutArea.isEmpty()) {
            sections.put(NO_AREA, withoutArea);
        }
        sections.putAll(areas);
        StringBuilder text = new StringBuilder();
        int unreadable = 0;
        for (Map.Entry<String, List<DocumentationPage>> section : sections.entrySet()) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append("## ").append(section.getKey()).append('\n');
            for (DocumentationPage page : section.getValue()) {
                Entry entry = Entry.of(page.text());
                if (!entry.readable()) {
                    unreadable++;
                }
                text.append(String.join(" | ", page.id(), entry.title(), entry.description())
                                .stripTrailing())
                        .append('\n');
            }
        }
        areas.replaceAll((name, areaPages) -> List.copyOf(areaPages));
        return new PageIndex(List.copyOf(withoutArea), areas, text.toString(), unreadable);
    }

    /**
     * Every page, a line {@code path | title | description}: the pages that belong to no area under
     * the heading {@link #NO_AREA}, then the pages of each area under a heading naming the area.
     */
    String text() {
        return text;
    }

    boolean hasPagesWithoutArea() {
        return !pagesWithoutArea.isEmpty();
    }

    Set<String> areaNames() {
        return areas.keySet();
    }

    /** Pages indexed by their first heading because their frontmatter could not be read. */
    int unreadableFrontmatter() {
        return unreadableFrontmatter;
    }

    int tokensWithoutArea() {
        return tokens(pagesWithoutArea);
    }

    int areaTokens(String area) {
        return tokens(areas.getOrDefault(area, List.of()));
    }

    /**
     * The pages that belong to no area, then the pages of {@code chosen} by area name and path, so
     * that answers for the same areas start with the same text.
     *
     * @param chosen areas of the index, most likely first; may be empty when the index has pages
     *     that belong to no area
     */
    ContextAnswer.Pages answer(List<String> chosen, DistilledQuestion question) {
        List<DocumentationPage> pages = new ArrayList<>(pagesWithoutArea);
        chosen.stream().sorted().forEach(area -> pages.addAll(areas.get(area)));
        List<String> notSupplied =
                areas.keySet().stream().filter(area -> !chosen.contains(area)).toList();
        return new ContextAnswer.Pages(pages, chosen, notSupplied, chosen, question);
    }

    private static int tokens(List<DocumentationPage> pages) {
        return pages.stream().mapToInt(DocumentationPage::estimatedTokens).sum();
    }

    /**
     * @param readable false when the page opens with frontmatter that is not valid YAML; its title
     *     then comes from its first heading
     */
    record Entry(String title, String description, boolean readable) {

        static Entry of(String text) {
            Matcher frontmatter = FRONTMATTER.matcher(text);
            if (!frontmatter.find()) {
                return new Entry(firstHeading(text), "", true);
            }
            String body = text.substring(frontmatter.end());
            JsonNode fields;
            try {
                fields = YAML.readTree(frontmatter.group(1));
            } catch (JacksonException e) {
                return new Entry(firstHeading(body), "", false);
            }
            String title = field(fields, "title", MAX_TITLE_LENGTH);
            return new Entry(
                    title.isEmpty() ? firstHeading(body) : title,
                    field(fields, "description", MAX_DESCRIPTION_LENGTH),
                    true);
        }

        private static String field(@Nullable JsonNode fields, String name, int maxLength) {
            JsonNode value = fields == null ? null : fields.get(name);
            return value != null && value.isValueNode() && !value.isNull() ? oneLine(value.asText(), maxLength) : "";
        }

        private static String firstHeading(String text) {
            boolean inCode = false;
            for (String line : text.lines().toList()) {
                String trimmed = line.strip();
                if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                    inCode = !inCode;
                    continue;
                }
                Matcher heading = HEADING.matcher(line);
                if (!inCode && heading.matches()) {
                    String title = withoutClosingHashes(heading.group(1).strip());
                    if (!title.isEmpty()) {
                        return oneLine(title, MAX_TITLE_LENGTH);
                    }
                }
            }
            return "";
        }

        private static String withoutClosingHashes(String heading) {
            int end = heading.length();
            while (end > 0 && heading.charAt(end - 1) == '#') {
                end--;
            }
            return end == 0 || Character.isWhitespace(heading.charAt(end - 1))
                    ? heading.substring(0, end).strip()
                    : heading;
        }

        /** On one line, and cut to {@code maxLength} characters, ending in an ellipsis when cut. */
        private static String oneLine(String text, int maxLength) {
            String line = WHITESPACE.matcher(text).replaceAll(" ").strip();
            if (line.length() <= maxLength) {
                return line;
            }
            int end = maxLength - 1;
            if (Character.isHighSurrogate(line.charAt(end - 1))) {
                end--;
            }
            return line.substring(0, end).stripTrailing() + "\u2026";
        }
    }
}
