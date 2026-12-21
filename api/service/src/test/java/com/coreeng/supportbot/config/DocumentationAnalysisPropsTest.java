package com.coreeng.supportbot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

class DocumentationAnalysisPropsTest {

    private final ApplicationContextRunner contextRunner =
            new ApplicationContextRunner().withUserConfiguration(PropsConfig.class);

    @Test
    void isOffByDefaultWithTheDesignDefaults() {
        DocumentationAnalysisProps props = bind(new HashMap<>());

        assertThat(props.enabled()).isFalse();
        assertThat(props.targetInputTokens()).isEqualTo(150_000);
        assertThat(props.maxTicketsPerDay()).isEqualTo(500);
        assertThat(props.maxPromptSavesPerDay()).isEqualTo(5);
        assertThat(props.failureRetryDelay()).isEqualTo(Duration.ofHours(24));
        assertThat(props.maxAttempts()).isEqualTo(3);
        assertThat(props.runRetryDelay()).isEqualTo(Duration.ofMinutes(15));
        assertThat(props.callTimeout()).isEqualTo(Duration.ofMinutes(5));
        assertThat(props.contextMode()).isEqualTo("whole");
        assertThat(props.source().type()).isEqualTo("github");
        DocumentationAnalysisProps.GitHub github = props.source().github();
        assertThat(github.repository()).isEmpty();
        assertThat(github.branch()).isEqualTo("main");
        assertThat(github.path()).isEqualTo("docs");
        assertThat(github.fileExtensions()).containsExactly(".md", ".mdx");
        assertThat(github.copyLocation()).isEqualTo("/tmp/documentation-analysis");
        assertThat(github.maxCopyAge()).isEqualTo(Duration.ofHours(24));
        assertThat(github.maxCopySize()).isEqualTo(DataSize.ofMegabytes(50));
        assertThat(github.maxFiles()).isEqualTo(5000);
    }

    @Test
    void validatesNothingWhileOff() {
        Map<String, Object> values = new HashMap<>();
        values.put("documentation-analysis.source.type", "confluence");
        values.put("documentation-analysis.target-input-tokens", "0");
        values.put("documentation-analysis.source.github.repository", "not-a-repository");
        values.put("documentation-analysis.context-mode", "unknown");

        assertThat(bind(values).enabled()).isFalse();
    }

    @Test
    void failsOnAValueThatCannotBeReadEvenWhileOff() {
        Map<String, Object> values = new HashMap<>();
        values.put("documentation-analysis.target-input-tokens", "abc");

        assertThatThrownBy(() -> bind(values)).hasStackTraceContaining("target-input-tokens");
    }

    @Test
    void bindsAnEnabledGitHubSource() {
        Map<String, Object> values = enabledGitHub();

        DocumentationAnalysisProps props = bind(values);

        assertThat(props.enabled()).isTrue();
        assertThat(props.source().selectedType()).isEqualTo(DocumentationSourceType.GITHUB);
        assertThat(props.source().github().repository()).isEqualTo("example-org/docs");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "example-org/docs   | main",
                "Example0/docs.site | release/2026-12",
                "example-org/.docs  | feature_x.y",
                "a/_                | v1",
                "example-org/docs   | v1.2.3/docs.x"
            })
    void acceptsAValidRepositoryAndBranch(String repository, String branch) {
        Map<String, Object> values = enabledGitHub();
        values.put("documentation-analysis.source.github.repository", repository);
        values.put("documentation-analysis.source.github.branch", branch);

        DocumentationAnalysisProps.GitHub github = bind(values).source().github();

        assertThat(github.repository()).isEqualTo(repository);
        assertThat(github.branch()).isEqualTo(branch);
    }

    @ParameterizedTest
    @ValueSource(strings = {"github", "GITHUB"})
    void selectsTheSourceCaseInsensitively(String type) {
        Map<String, Object> values = enabledGitHub();
        values.put("documentation-analysis.source.type", type);

        assertThat(bind(values).source().selectedType()).isEqualTo(DocumentationSourceType.GITHUB);
    }

    @ParameterizedTest
    @ValueSource(strings = {"confluence", "", " github "})
    void failsWhenEnabledWithAnUnknownSource(String type) {
        Map<String, Object> values = enabledGitHub();
        values.put("documentation-analysis.source.type", type);

        assertThatThrownBy(() -> bind(values))
                .hasStackTraceContaining(
                        "documentation-analysis.source.type must be one of github but was '" + type + "'");
    }

    @ParameterizedTest
    @CsvSource({"whole, WHOLE", "WHOLE, WHOLE", "routed, ROUTED", "Routed, ROUTED"})
    void selectsTheContextModeCaseInsensitively(String mode, ContextModeType selected) {
        Map<String, Object> values = enabledGitHub();
        values.put("documentation-analysis.context-mode", mode);

        assertThat(ContextModeType.parse(bind(values).contextMode())).isEqualTo(selected);
    }

    @Test
    void failsWhenEnabledWithTheGitHubSourceAndNoRepository() {
        Map<String, Object> values = enabledGitHub();
        values.put("documentation-analysis.source.github.repository", " ");

        assertThatThrownBy(() -> bind(values))
                .hasStackTraceContaining("documentation-analysis.source.github.repository is required"
                        + " when documentation-analysis.source.type=github");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "source.github.repository | example-org     | source.github.repository must be in owner/name format",
                "source.github.repository | a/b/c           | source.github.repository must be in owner/name format",
                "source.github.repository | example org/docs | source.github.repository must be in owner/name format",
                "source.github.repository | example-org/my docs | source.github.repository must be in owner/name format",
                "source.github.repository | -org/docs       | source.github.repository must be in owner/name format",
                "source.github.repository | example-org/..  | source.github.repository must be in owner/name format",
                "source.github.repository | ../..           | source.github.repository must be in owner/name format",
                "source.github.branch     | ' '             | source.github.branch is required",
                "source.github.branch     | -main           | source.github.branch must not start with '-'",
                "source.github.branch     | --upload-pack=x | source.github.branch must not start with '-'",
                "source.github.branch     | my branch       | source.github.branch must not start with '-' or contain whitespace",
                "source.github.branch     | ..              | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | .               | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | ../../x         | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | release/../main | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | release/./main  | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | main/..         | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | v1..v2          | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | release/.hidden | source.github.branch must not contain '..' or a part starting with '.'",
                "source.github.branch     | my\tbranch      | source.github.branch must not start with '-' or contain whitespace",
                "source.github.path       | /docs           | source.github.path must be relative to the repository root",
                "source.github.path       | ../docs         | source.github.path must be relative to the repository root",
                "source.github.path       | docs/../secrets | source.github.path must be relative to the repository root",
                "source.github.file-extensions | ''         | source.github.file-extensions must not be empty",
                "source.github.file-extensions | md         | source.github.file-extensions must each start with '.'",
                "source.github.file-extensions | .md,.      | source.github.file-extensions must each start with '.'",
                "source.github.copy-location | tmp/copy    | source.github.copy-location must be an absolute path",
                "source.github.copy-location | /           | source.github.copy-location must be an absolute path",
                "source.github.copy-location | /tmp/..     | source.github.copy-location must be an absolute path",
                "source.github.max-copy-age | 0s            | source.github.max-copy-age must be positive",
                "source.github.max-copy-size | 0B           | source.github.max-copy-size must be positive",
                "source.github.max-files  | 0               | source.github.max-files must be positive",
                "context-mode             | search          | context-mode must be one of whole, routed but was 'search'",
                "context-mode             | ' whole'        | context-mode must be one of whole, routed but was ' whole'",
                "context-mode             | ''              | context-mode must be one of whole, routed but was ''",
                "target-input-tokens         | 0               | target-input-tokens must be positive",
                "max-tickets-per-day      | -1              | max-tickets-per-day must be positive",
                "max-prompt-saves-per-day | 0               | max-prompt-saves-per-day must be positive",
                "failure-retry-delay      | 0s              | failure-retry-delay must be positive",
                "max-attempts             | 0               | max-attempts must be positive",
                "run-retry-delay          | -1m             | run-retry-delay must be positive",
                "call-timeout             | 0s              | call-timeout must be positive"
            })
    void failsWhenEnabledWithAnInvalidSetting(String setting, String value, String message) {
        Map<String, Object> values = enabledGitHub();
        values.put("documentation-analysis." + setting, value);

        assertThatThrownBy(() -> bind(values)).hasStackTraceContaining("documentation-analysis." + message);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {"'' | ''", ". | ''", "./ | ''", "docs/ | docs", "./docs//guides | docs/guides"})
    void writesTheDocumentationPathInOneForm(String path, String normalised) {
        Map<String, Object> values = enabledGitHub();
        values.put("documentation-analysis.source.github.path", path);

        assertThat(bind(values).source().github().path()).isEqualTo(normalised);
    }

    @Test
    void doesNotStartWhenEnabledWithAnUnknownSource() {
        contextRunner
                .withPropertyValues(
                        "llm.provider=vertex",
                        "documentation-analysis.enabled=true",
                        "documentation-analysis.source.type=confluence")
                .run(context -> assertThat(context)
                        .getFailure()
                        .hasStackTraceContaining(
                                "documentation-analysis.source.type must be one of github but was 'confluence'"));
    }

    @Test
    void doesNotStartWhenEnabledWithAnUnknownContextMode() {
        contextRunner
                .withPropertyValues(
                        "llm.provider=vertex",
                        "documentation-analysis.enabled=true",
                        "documentation-analysis.source.github.repository=example-org/docs",
                        "documentation-analysis.context-mode=search")
                .run(context -> assertThat(context)
                        .getFailure()
                        .hasStackTraceContaining(
                                "documentation-analysis.context-mode must be one of whole, routed but was 'search'"));
    }

    @Test
    void doesNotStartWhenEnabledWithTheGitHubSourceAndNoRepository() {
        contextRunner
                .withPropertyValues("llm.provider=vertex", "documentation-analysis.enabled=true")
                .run(context -> assertThat(context)
                        .getFailure()
                        .hasStackTraceContaining("documentation-analysis.source.github.repository is required"));
    }

    @Test
    void doesNotStartWhenEnabledWithoutAnLlmProviderAndNoRepository() {
        contextRunner
                .withPropertyValues("llm.provider=none", "documentation-analysis.enabled=true")
                .run(context -> assertThat(context)
                        .getFailure()
                        .hasStackTraceContaining("documentation-analysis.source.github.repository is required"));
    }

    private static Map<String, Object> enabledGitHub() {
        Map<String, Object> values = new HashMap<>();
        values.put("documentation-analysis.enabled", "true");
        values.put("documentation-analysis.source.type", "github");
        values.put("documentation-analysis.source.github.repository", "example-org/docs");
        return values;
    }

    private static DocumentationAnalysisProps bind(Map<String, Object> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bindOrCreate("documentation-analysis", DocumentationAnalysisProps.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(DocumentationAnalysisProps.class)
    static class PropsConfig {}
}
