/**
 * Context modes: how the pages of a source that holds pages are chosen for a thread.
 *
 * <p>Each mode is a package-private bean behind {@link
 * com.coreeng.supportbot.docanalysis.contextmode.ContextMode}, registered when {@code
 * documentation-analysis.context-mode} names it. A mode refers to no source, and a source refers to
 * no mode but through that interface.
 */
@NullMarked
package com.coreeng.supportbot.docanalysis.contextmode;

import org.jspecify.annotations.NullMarked;
