package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import java.util.List;
import java.util.Optional;

public interface DocumentationSource {

    /** Called once at the start of a run; this is where a source refreshes whatever it keeps. */
    OpenResult open();

    /**
     * What the source holds now, for showing without starting a run. Never refreshes and never
     * touches the network. Empty when the source holds nothing yet.
     */
    Optional<SourceStatus> status();

    /**
     * Changes whenever the source would answer the same thread differently: its type, its prompts
     * and the settings that change its answers. Results made under another fingerprint are stale.
     *
     * @throws AnalysisPromptLoadException when a prompt the source or its context mode sends is not in
     *     use or cannot be read
     */
    String fingerprint();

    /**
     * The prompts the source and its context mode send, which {@link #fingerprint()} counts. Empty
     * when they send none.
     */
    List<AnalysisPromptType> prompts();

    /**
     * How the source supplies documentation, as a short fixed label: for a source of pages, the value
     * of {@code documentation-analysis.context-mode} that selected its context mode. One of a small
     * set and never free text, so it can be shown and labelled with as it is.
     * Metrics are labelled with it too.
     */
    String mode();
}
