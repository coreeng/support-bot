package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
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
     * How the source supplies documentation, as a short fixed label such as a setting's value.
     * Metrics are labelled with it, so it is one of a small set and never free text.
     */
    String mode();
}
