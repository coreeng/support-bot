package com.coreeng.supportbot.docanalysis.contextmode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.coreeng.supportbot.analysis.AnalysisService;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.docanalysis.DocAnalysisUsage;
import com.coreeng.supportbot.docanalysis.DocClassificationModel;
import dev.langchain4j.model.chat.ChatModel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

class RoutedContextModeConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class)
            .withPropertyValues(
                    "llm.provider=vertex",
                    "documentation-analysis.enabled=true",
                    "documentation-analysis.source.github.repository=example-org/docs");

    @Test
    void isTheOnlyContextModeWhenItIsNamed() {
        contextRunner
                .withPropertyValues("documentation-analysis.context-mode=routed")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ContextMode.class);
                    assertThat(context.getBean(ContextMode.class).label()).isEqualTo("routed");
                });
    }

    @Test
    void checksItsSettingsOnlyWhenItIsNamed() {
        contextRunner
                .withPropertyValues(
                        "documentation-analysis.context-mode=whole",
                        "documentation-analysis.routed.max-areas-per-ticket=0")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ContextMode.class).label()).isEqualTo("whole");
                });
        contextRunner
                .withPropertyValues(
                        "documentation-analysis.context-mode=routed",
                        "documentation-analysis.routed.max-areas-per-ticket=0")
                .run(context -> assertThat(context)
                        .getFailure()
                        .hasStackTraceContaining(
                                "documentation-analysis.routed.max-areas-per-ticket must be positive"));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(DocumentationAnalysisProps.class)
    @ComponentScan(basePackageClasses = ContextMode.class)
    static class TestConfig {

        @Bean
        DocClassificationModel docClassificationModel() {
            return new DocClassificationModel(mock(ChatModel.class));
        }

        @Bean
        AnalysisService analysisService() {
            return mock(AnalysisService.class);
        }

        @Bean
        DocAnalysisUsage docAnalysisUsage() {
            return new DocAnalysisUsage(new SimpleMeterRegistry());
        }
    }
}
