package com.coreeng.supportbot.docanalysis.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.coreeng.supportbot.docanalysis.DocAnalysisReportService;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class DocAnalysisEnabledControllerTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(DocAnalysisEnabledController.class, DocAnalysisController.class)
            .withBean(DocAnalysisReportService.class, () -> mock(DocAnalysisReportService.class))
            .withBean(DocAnalysisMapper.class, () -> mock(DocAnalysisMapper.class))
            .withBean(Clock.class, Clock::systemUTC);

    @Test
    void isEnabledWhenAProviderIsSelectedAndTheFeatureSwitchedOn() {
        assertThat(enabled("llm.provider=vertex", "documentation-analysis.enabled=true"))
                .isTrue();
    }

    @Test
    void isDisabledWhenTheFeatureIsNotSwitchedOn() {
        assertThat(enabled("llm.provider=vertex")).isFalse();
        assertThat(enabled("llm.provider=vertex", "documentation-analysis.enabled=false"))
                .isFalse();
    }

    @Test
    void isDisabledWithoutAProviderEvenWhenTheFeatureIsSwitchedOn() {
        assertThat(enabled("llm.provider=none", "documentation-analysis.enabled=true"))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"on", "yes", "1"})
    void agreesWithTheResultsEndpointOnAValueThatOnlyReadsAsTrue(String value) {
        context.withPropertyValues("llm.provider=vertex", "documentation-analysis.enabled=" + value)
                .run(running -> assertThat(enabled(running.getBean(DocAnalysisEnabledController.class)))
                        .isEqualTo(running.containsBean("docAnalysisController")));
    }

    private boolean enabled(String... properties) {
        boolean[] enabled = new boolean[1];
        context.withPropertyValues(properties)
                .run(running -> enabled[0] = enabled(running.getBean(DocAnalysisEnabledController.class)));
        return enabled[0];
    }

    private static boolean enabled(DocAnalysisEnabledController controller) {
        ResponseEntity<DocAnalysisStatusUI> response = controller.getDocumentationAnalysisEnabled();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody().enabled();
    }
}
