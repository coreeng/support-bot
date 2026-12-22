package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.analysis.AnalysisPromptType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

public final class StubDocumentationSource implements DocumentationSource {

    public static final String DEFAULT_VERSION = "stub-version-1";
    public static final String DEFAULT_FINGERPRINT = "stub-fingerprint-1";
    public static final String DEFAULT_MODE = "stub";

    private @Nullable String unavailableReason;
    private String version = DEFAULT_VERSION;
    private String fingerprint = DEFAULT_FINGERPRINT;
    private String mode = DEFAULT_MODE;
    private List<AnalysisPromptType> prompts = List.of();
    private @Nullable SourceStatus status;
    private ContextAnswer defaultAnswer = new ContextAnswer.Failed("no_canned_answer", true);
    private final Map<String, ContextAnswer> answersByThread = new HashMap<>();
    private final List<Request> requests = new ArrayList<>();
    private int ticketsDone;

    public record Request(String thread, int budget) {}

    public static StubDocumentationSource answering(ContextAnswer answer) {
        return new StubDocumentationSource().answer(answer);
    }

    public static StubDocumentationSource unavailable(String reason) {
        StubDocumentationSource source = new StubDocumentationSource();
        source.unavailableReason = reason;
        return source;
    }

    public StubDocumentationSource answer(ContextAnswer answer) {
        this.defaultAnswer = answer;
        return this;
    }

    public StubDocumentationSource answerFor(String thread, ContextAnswer answer) {
        answersByThread.put(thread, answer);
        return this;
    }

    public StubDocumentationSource version(String version) {
        this.version = version;
        return this;
    }

    public StubDocumentationSource fingerprint(String fingerprint) {
        this.fingerprint = fingerprint;
        return this;
    }

    public StubDocumentationSource prompts(List<AnalysisPromptType> prompts) {
        this.prompts = List.copyOf(prompts);
        return this;
    }

    public StubDocumentationSource mode(String mode) {
        this.mode = mode;
        return this;
    }

    public StubDocumentationSource status(@Nullable SourceStatus status) {
        this.status = status;
        return this;
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    /** How many times a session it opened was told a ticket is done. */
    public int ticketsDone() {
        return ticketsDone;
    }

    @Override
    public OpenResult open() {
        if (unavailableReason != null) {
            return new OpenResult.Unavailable(unavailableReason);
        }
        String sessionVersion = version;
        return new OpenResult.Opened(new DocumentationSession() {
            @Override
            public String version() {
                return sessionVersion;
            }

            @Override
            public ContextAnswer findContext(String thread, int budget) {
                requests.add(new Request(thread, budget));
                return answersByThread.getOrDefault(thread, defaultAnswer);
            }

            @Override
            public void ticketDone() {
                ticketsDone++;
            }
        });
    }

    @Override
    public Optional<SourceStatus> status() {
        return Optional.ofNullable(status);
    }

    @Override
    public String fingerprint() {
        return fingerprint;
    }

    @Override
    public List<AnalysisPromptType> prompts() {
        return prompts;
    }

    @Override
    public String mode() {
        return mode;
    }

    public static DocumentationPage page(String id, @Nullable String area, String text) {
        return new DocumentationPage(id, area, text);
    }

    /** Pages of a source without areas. */
    public static ContextAnswer.Pages pages(DocumentationPage... pages) {
        return new ContextAnswer.Pages(List.of(pages), List.of(), List.of(), List.of(), null);
    }

    public static DistilledQuestion question(String text, String... tags) {
        return new DistilledQuestion(text, List.of(tags));
    }
}
