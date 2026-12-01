package com.coreeng.supportbot.docanalysis.contextmode;

import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.DocumentationSession;
import com.coreeng.supportbot.docanalysis.TokenEstimator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.en.EnglishAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;

/**
 * Ranks every page against each thread with BM25, in an index held in memory and built once when
 * the session opened, and returns the best-ranked pages that fit the budget. Makes no model call.
 */
final class Bm25DocumentationSession implements DocumentationSession {

    /** No page shares a word with the thread. Neither changes for the ticket, so neither will this. */
    static final String NO_MATCHING_PAGE = "no_matching_page";

    /** The mode's fingerprint. Change it with any change that would rank the same pages differently. */
    static final String RANKING = "lucene-bm25-english-analyzer-whole-pages-1";

    private static final String ID = "id";
    private static final String TEXT = "text";
    private static final Pattern ROLE_LABEL = Pattern.compile("(?m)^\\[(?:tenant|support|bot)\\] ");
    private static final Comparator<Ranked> BY_RANK = Comparator.comparingDouble(Ranked::score)
            .reversed()
            .thenComparing(ranked -> ranked.page().id());

    private final String version;
    private final SortedMap<String, DocumentationPage> pages;
    private final List<String> areas;
    private final int notSuppliedReserve;
    private final Directory index;

    private Bm25DocumentationSession(
            String version, SortedMap<String, DocumentationPage> pages, int notSuppliedReserve, Directory index) {
        this.version = version;
        this.pages = pages;
        this.areas = pages.values().stream()
                .map(DocumentationPage::area)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        this.notSuppliedReserve = notSuppliedReserve;
        this.index = index;
    }

    static Bm25DocumentationSession of(String version, List<DocumentationPage> pages) {
        SortedMap<String, DocumentationPage> byId = new TreeMap<>();
        pages.forEach(page -> byId.put(page.id(), page));
        // Every page may go unsent, so the list of them is set aside from the budget before any page is chosen.
        int notSuppliedReserve = TokenEstimator.estimate(String.join("\n", byId.keySet()));
        Directory index = new ByteBuffersDirectory();
        try (Analyzer analyzer = new EnglishAnalyzer();
                IndexWriter writer = new IndexWriter(index, new IndexWriterConfig(analyzer))) {
            for (DocumentationPage page : byId.values()) {
                Document document = new Document();
                document.add(new StringField(ID, page.id(), Field.Store.YES));
                document.add(new TextField(TEXT, page.text(), Field.Store.NO));
                writer.addDocument(document);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not index the documentation in memory", e);
        }
        return new Bm25DocumentationSession(
                version, Collections.unmodifiableSortedMap(byId), notSuppliedReserve, index);
    }

    @Override
    public String version() {
        return version;
    }

    @Override
    public ContextAnswer findContext(String thread, int budget) {
        List<Ranked> ranked;
        try {
            ranked = rank(ROLE_LABEL.matcher(thread).replaceAll(""));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not search the documentation index", e);
        }
        if (ranked.isEmpty()) {
            return new ContextAnswer.Failed(NO_MATCHING_PAGE, false);
        }
        List<DocumentationPage> chosen = new ArrayList<>();
        int left = budget - notSuppliedReserve;
        for (Ranked each : ranked) {
            int tokens = TokenEstimator.estimate(each.page().text());
            if (tokens <= left) {
                chosen.add(each.page());
                left -= tokens;
            }
        }
        if (chosen.isEmpty()) {
            return new ContextAnswer.Failed(ContextAnswer.Failed.CONTEXT_TOO_LARGE, false);
        }
        List<String> areasSupplied = chosen.stream()
                .map(DocumentationPage::area)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Set<String> chosenIds = new HashSet<>();
        chosen.forEach(page -> chosenIds.add(page.id()));
        return new ContextAnswer.Pages(
                chosen.stream()
                        .sorted(Comparator.comparing(DocumentationPage::id))
                        .toList(),
                areasSupplied,
                areas.stream().filter(area -> !areasSupplied.contains(area)).toList(),
                pages.keySet().stream().filter(id -> !chosenIds.contains(id)).toList(),
                List.of(),
                null);
    }

    /** The pages that share a term with the query, best first; a tie goes to the earlier id. */
    private List<Ranked> rank(String query) throws IOException {
        try (DirectoryReader reader = DirectoryReader.open(index)) {
            Set<String> terms;
            try (Analyzer analyzer = new EnglishAnalyzer()) {
                terms = terms(analyzer, query);
            }
            List<Term> clauses = clauses(reader, terms);
            if (clauses.isEmpty()) {
                return List.of();
            }
            BooleanQuery.Builder builder = new BooleanQuery.Builder();
            clauses.forEach(term -> builder.add(new TermQuery(term), BooleanClause.Occur.SHOULD));
            IndexSearcher searcher = new IndexSearcher(reader);
            StoredFields stored = searcher.storedFields();
            List<Ranked> ranked = new ArrayList<>();
            for (ScoreDoc hit : searcher.search(builder.build(), reader.maxDoc()).scoreDocs) {
                if (hit.score > 0) {
                    String id = stored.document(hit.doc).get(ID);
                    ranked.add(new Ranked(Objects.requireNonNull(pages.get(id)), hit.score));
                }
            }
            ranked.sort(BY_RANK);
            return ranked;
        }
    }

    private static Set<String> terms(Analyzer analyzer, String text) throws IOException {
        Set<String> terms = new LinkedHashSet<>();
        try (TokenStream stream = analyzer.tokenStream(TEXT, text)) {
            CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
            stream.reset();
            while (stream.incrementToken()) {
                terms.add(term.toString());
            }
            stream.end();
        }
        return terms;
    }

    /**
     * The query's terms that some page holds. A search takes at most {@link IndexSearcher#getMaxClauseCount()}
     * of them, so a thread with more keeps the rarest, which weigh most in the ranking.
     */
    private static List<Term> clauses(DirectoryReader reader, Set<String> terms) throws IOException {
        List<HeldTerm> held = new ArrayList<>();
        for (String text : terms) {
            Term term = new Term(TEXT, text);
            int pagesHolding = reader.docFreq(term);
            if (pagesHolding > 0) {
                held.add(new HeldTerm(term, pagesHolding));
            }
        }
        return held.stream()
                .sorted(Comparator.comparingInt(HeldTerm::pagesHolding))
                .limit(IndexSearcher.getMaxClauseCount())
                .map(HeldTerm::term)
                .toList();
    }

    private record HeldTerm(Term term, int pagesHolding) {}

    private record Ranked(DocumentationPage page, float score) {}
}
