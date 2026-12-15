package com.coreeng.supportbot.docanalysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.analysis.llm.LlmConfig;
import com.coreeng.supportbot.analysis.llm.StubChatModel;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.config.LlmProps;
import com.coreeng.supportbot.config.LlmProvider;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.vertexai.gemini.VertexAiGeminiChatModel;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class DocClassificationModelConfigTest {

    private static final Duration CALL_TIMEOUT = Duration.ofMinutes(5);

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class, LlmConfig.class, DocClassificationModelConfig.class);

    // RETURNS_SELF keeps the fluent setter chain working however the client composes it.
    private final HttpClientBuilder httpClientBuilder = mock(HttpClientBuilder.class, RETURNS_SELF);
    private final HttpClient httpClient = mock(HttpClient.class);

    @ParameterizedTest
    @EnumSource(
            value = LlmProvider.class,
            names = {"PROXY", "ANTHROPIC"})
    void makesOneCallWhenTheProviderFailsAndLeavesTheRetryToTheRun(LlmProvider provider) {
        when(httpClient.execute(any(HttpRequest.class))).thenThrow(new HttpException(503, "unavailable"));
        ChatModel model = classificationModel(provider);

        assertThatThrownBy(() -> model.chat("classify this")).isNotNull();

        verify(httpClient, times(1)).execute(any(HttpRequest.class));
    }

    @ParameterizedTest
    @EnumSource(
            value = LlmProvider.class,
            names = {"PROXY", "ANTHROPIC"})
    void appliesTheCallTimeoutInPlaceOfTheProvidersTimeout(LlmProvider provider) {
        classificationModel(provider);

        verify(httpClientBuilder).connectTimeout(CALL_TIMEOUT);
        verify(httpClientBuilder).readTimeout(CALL_TIMEOUT);
    }

    @Test
    void buildsAClientOfItsOwnForTheConfiguredProviderAndLeavesTheSharedOneAlone() {
        contextRunner
                .withPropertyValues(
                        "llm.provider=proxy",
                        "llm.model-name=gemini-2.5-flash",
                        "llm.proxy.base-url=http://localhost:9999/platform/google-vertex/proxy/v1beta",
                        "llm.proxy.auth.basic-auth-token=dXNlcjpwYXNz",
                        "documentation-analysis.enabled=true",
                        "documentation-analysis.source.github.repository=example-org/docs")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ChatModel.class);
                    ChatModel classification =
                            context.getBean(DocClassificationModel.class).chatModel();
                    assertThat(classification)
                            .isInstanceOf(GoogleAiGeminiChatModel.class)
                            .isNotSameAs(context.getBean(ChatModel.class));
                    assertThat(classification.supportedCapabilities()).contains(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
                });
    }

    @Test
    void buildsAVertexClient() {
        contextRunner
                .withPropertyValues(
                        "llm.provider=vertex",
                        "llm.model-name=gemini-2.5-flash",
                        "llm.vertex.project-id=test-project",
                        "llm.vertex.location=europe-west2",
                        "documentation-analysis.enabled=true",
                        "documentation-analysis.source.github.repository=example-org/docs")
                .run(context -> assertThat(
                                context.getBean(DocClassificationModel.class).chatModel())
                        .isInstanceOf(VertexAiGeminiChatModel.class));
    }

    @Test
    void usesTheStubWithTheStubProvider() {
        contextRunner
                .withPropertyValues(
                        "llm.provider=stub",
                        "llm.stub.acknowledge-synthetic-data=true",
                        "documentation-analysis.enabled=true",
                        "documentation-analysis.source.github.repository=example-org/docs")
                .run(context -> assertThat(
                                context.getBean(DocClassificationModel.class).chatModel())
                        .isInstanceOf(StubChatModel.class));
    }

    @Test
    void buildsNothingWhileTheFeatureIsOff() {
        contextRunner
                .withPropertyValues("llm.provider=stub", "llm.stub.acknowledge-synthetic-data=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(DocClassificationModel.class);
                });
    }

    private ChatModel classificationModel(LlmProvider provider) {
        when(httpClientBuilder.build()).thenReturn(httpClient);
        LlmProps llmProps = new LlmProps(
                provider,
                provider == LlmProvider.ANTHROPIC ? "claude-opus-5-5" : "gemini-2.5-flash",
                Duration.ofMillis(1),
                new LlmProps.Vertex("", ""),
                new LlmProps.Proxy(
                        "https://llm-proxy.example.test/v1beta",
                        new LlmProps.Proxy.Auth("dXNlcjpwYXNz"),
                        Duration.ofSeconds(20)),
                new LlmProps.Anthropic("test-anthropic-key", "", Duration.ofSeconds(60), 16000),
                new LlmProps.Stub(false));
        ChatModel model = new DocClassificationModelConfig()
                .docClassificationModel(llmProps, CALL_TIMEOUT, httpClientBuilder)
                .chatModel();
        assertThat(model)
                .isInstanceOf(
                        provider == LlmProvider.ANTHROPIC ? AnthropicChatModel.class : GoogleAiGeminiChatModel.class);
        return model;
    }

    @Configuration
    @EnableConfigurationProperties({LlmProps.class, DocumentationAnalysisProps.class})
    static class TestConfig {}
}
