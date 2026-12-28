package com.coreeng.supportbot.docanalysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.analysis.AnalysisPromptConflictException;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptSaveLimit;
import com.coreeng.supportbot.analysis.AnalysisPromptSaveLimitException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.analysis.AnalysisService;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DocAnalysisPromptServiceTest {

    private static final String CLASSIFICATION = "documentation_classification";
    private static final String ROUTING = "documentation_routing";

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final int MAX_SAVES_PER_DAY = 3;
    private static final AnalysisPromptSaveLimit LIMIT =
            new AnalysisPromptSaveLimit(MAX_SAVES_PER_DAY, NOW.minus(Duration.ofHours(24)));

    private final AnalysisService analysisService = mock(AnalysisService.class);
    private final StubDocumentationSource source = new StubDocumentationSource();
    private final DocumentationAnalysisProps props = mock(DocumentationAnalysisProps.class);
    private final DocAnalysisPromptService service =
            new DocAnalysisPromptService(analysisService, source, props, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void limitSaves() {
        when(props.maxPromptSavesPerDay()).thenReturn(MAX_SAVES_PER_DAY);
    }

    @Test
    void listsTheClassificationPromptThenThoseTheSourceSends() {
        source.prompts(List.of(AnalysisPromptType.DOCUMENTATION_ROUTING));
        AnalysisPrompt classification = new AnalysisPrompt(4, "Classify the thread.");
        AnalysisPrompt routing = new AnalysisPrompt(2, "Route the thread.");
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION))
                .thenReturn(classification);
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_ROUTING))
                .thenReturn(routing);

        assertThat(service.prompts())
                .containsExactly(
                        new DocAnalysisPrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, classification),
                        new DocAnalysisPrompt(AnalysisPromptType.DOCUMENTATION_ROUTING, routing));
        assertThat(service.prompts()).extracting(DocAnalysisPrompt::key).containsExactly(CLASSIFICATION, ROUTING);
    }

    @Test
    void listsOnlyTheClassificationPromptWhenTheSourceSendsNone() {
        assertThat(service.prompts())
                .extracting(DocAnalysisPrompt::type)
                .containsExactly(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION);
    }

    @Test
    void listsAPromptWithNoVersionInUse() {
        assertThat(service.prompts())
                .containsExactly(new DocAnalysisPrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, null));
    }

    @Test
    void passesOnAFailureToReadThePrompts() {
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION))
                .thenThrow(new AnalysisPromptLoadException("db down"));

        assertThatThrownBy(service::prompts).isInstanceOf(AnalysisPromptLoadException.class);
    }

    @Test
    void savesTheTextAgainstTheVersionItWasWrittenAgainst() {
        source.prompts(List.of(AnalysisPromptType.DOCUMENTATION_ROUTING));
        AnalysisPrompt saved = new AnalysisPrompt(3, "Route the thread better.");
        when(analysisService.replaceInUsePrompt(
                        AnalysisPromptType.DOCUMENTATION_ROUTING, 2, "Route the thread better.", LIMIT))
                .thenReturn(saved);

        assertThat(service.save(ROUTING, 2, "Route the thread better."))
                .isEqualTo(new DocAnalysisPrompt(AnalysisPromptType.DOCUMENTATION_ROUTING, saved));
    }

    @Test
    void savesTheTextAsItIsWritten() {
        String content = "  Classify the thread.\n\n";
        when(analysisService.replaceInUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, null, content, LIMIT))
                .thenReturn(new AnalysisPrompt(1, content));

        assertThat(service.save(CLASSIFICATION, null, content).inUse()).isEqualTo(new AnalysisPrompt(1, content));
    }

    @Test
    void savesAPromptOfTheGreatestLength() {
        String content = "x".repeat(DocAnalysisPromptService.MAX_CHARACTERS);
        when(analysisService.replaceInUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, 1, content, LIMIT))
                .thenReturn(new AnalysisPrompt(2, content));

        assertThat(service.save(CLASSIFICATION, 1, content).inUse()).isEqualTo(new AnalysisPrompt(2, content));
    }

    @Test
    void refusesAPromptTheAnalysisDoesNotSend() {
        // The routing prompt exists, but only the routed context mode sends it.
        assertThatThrownBy(() -> service.save(ROUTING, 1, "Route the thread."))
                .isInstanceOf(UnknownDocAnalysisPromptException.class)
                .hasMessageContaining(ROUTING);
        assertThatThrownBy(() -> service.save("summary", 1, "Summarise the window."))
                .isInstanceOf(UnknownDocAnalysisPromptException.class);
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }

    @Test
    void refusesABlankPrompt() {
        assertThatThrownBy(() -> service.save(CLASSIFICATION, 1, " \n\t"))
                .isInstanceOf(InvalidDocAnalysisPromptException.class)
                .hasMessage("The prompt must not be empty.");
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }

    @Test
    void refusesAPromptHoldingANullCharacter() {
        assertThatThrownBy(() -> service.save(CLASSIFICATION, 1, "Classify.\u0000"))
                .isInstanceOf(InvalidDocAnalysisPromptException.class)
                .hasMessage("The prompt must not contain a null character.");
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }

    @Test
    void refusesAPromptOverTheGreatestLength() {
        String content = "x".repeat(DocAnalysisPromptService.MAX_CHARACTERS + 1);

        assertThatThrownBy(() -> service.save(CLASSIFICATION, 1, content))
                .isInstanceOf(InvalidDocAnalysisPromptException.class)
                .hasMessage("The prompt is 20001 characters long; it must not be longer than 20000.");
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }

    @Test
    void passesOnThatAnotherVersionWasPutInUseSince() {
        when(analysisService.replaceInUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, 1, "edited", LIMIT))
                .thenThrow(new AnalysisPromptConflictException("version 2 is in use"));

        assertThatThrownBy(() -> service.save(CLASSIFICATION, 1, "edited"))
                .isInstanceOf(AnalysisPromptConflictException.class);
    }

    @Test
    void tellsTheMostSavesOfAPromptInADay() {
        assertThat(service.maxSavesPerDay()).isEqualTo(MAX_SAVES_PER_DAY);
    }

    @Test
    void refusesASaveOverTheDaysLimit_andSaysWhenTheNextFits() {
        Instant blocking = NOW.minus(Duration.ofHours(20));
        when(analysisService.replaceInUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, 1, "edited", LIMIT))
                .thenThrow(new AnalysisPromptSaveLimitException(
                        AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, blocking));

        assertThatThrownBy(() -> service.save(CLASSIFICATION, 1, "edited"))
                .isInstanceOfSatisfying(DocAnalysisPromptSaveLimitException.class, refused -> {
                    assertThat(refused.maxSavesPerDay()).isEqualTo(MAX_SAVES_PER_DAY);
                    assertThat(refused.nextSaveAt()).isEqualTo(NOW.plus(Duration.ofHours(4)));
                });
    }
}
