package com.coreeng.supportbot.docanalysis.contextmode;

import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.DocumentationSession;
import com.coreeng.supportbot.docanalysis.OpenResult;
import java.util.List;

/**
 * How pages are chosen for a thread, for a source that holds pages. The one selected by {@code
 * documentation-analysis.context-mode} exists from startup.
 */
public interface ContextMode {

    /**
     * Tokens of {@code target-input-tokens} kept for the thread and the prompt. Each ticket's budget is
     * the limit less those two, so documentation that only just fits the limit would open and then
     * fail every ticket.
     */
    int THREAD_AND_PROMPT_RESERVE = 10_000;

    /** The value of {@code documentation-analysis.context-mode} that selects this mode. */
    String label();

    /**
     * Changes whenever the mode would choose differently from the same pages: its prompts and the
     * settings that change its choice. Known before any page is read. A source folds it, with {@link
     * #label()}, into its own fingerprint each time it is asked for one, so a prompt put in use
     * while the bot runs counts.
     *
     * @throws AnalysisPromptLoadException when a prompt the mode sends is not in use or cannot be read
     */
    String fingerprint();

    /** The prompts the mode sends, which {@link #fingerprint()} counts. Empty when it sends none. */
    List<AnalysisPromptType> prompts();

    /**
     * Called each time the source opens, once it has read its pages.
     *
     * @param pages every page the source holds, in the order the source gives them; never empty
     * @param version reported as the session's {@link DocumentationSession#version()}
     * @param targetInputTokens {@code documentation-analysis.target-input-tokens}
     * @return {@link OpenResult.Unavailable} when the mode cannot work with these pages
     */
    OpenResult open(List<DocumentationPage> pages, String version, int targetInputTokens);
}
