package com.coreeng.supportbot.docanalysis;

import static dev.langchain4j.model.chat.Capability.RESPONSE_FORMAT_JSON_SCHEMA;

import com.coreeng.supportbot.analysis.llm.StubChatModel;
import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.config.LlmProps;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.vertexai.gemini.VertexAiGeminiChatModel;
import java.time.Duration;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Builds the {@link DocClassificationModel}: a client of its own for the provider {@code llm.provider}
 * names, from the same provider settings as the shared client, but with no retries and with
 * {@code documentation-analysis.call-timeout} in place of the provider's timeout.
 */
@Configuration
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@Slf4j
public class DocClassificationModelConfig {

    /** The run retries a failed call itself; see {@code DocAnalysisRunService}. */
    static final int MAX_RETRIES = 0;

    @Bean
    public DocClassificationModel docClassificationModel(LlmProps llm, DocumentationAnalysisProps props) {
        return docClassificationModel(llm, props.callTimeout(), null);
    }

    // Test seam: a capturing HttpClientBuilder lets a test assert the client's retries and timeout
    // without a server. Null means the client's default HTTP transport.
    DocClassificationModel docClassificationModel(
            LlmProps llm, Duration callTimeout, @Nullable HttpClientBuilder httpClientBuilder) {
        ChatModel chatModel =
                switch (llm.provider()) {
                    case VERTEX -> vertex(llm);
                    case PROXY -> proxy(llm, callTimeout, httpClientBuilder);
                    case ANTHROPIC -> anthropic(llm, callTimeout, httpClientBuilder);
                    case STUB -> new StubChatModel();
                    case NONE -> throw new IllegalStateException("No LLM provider is configured");
                };
        log.info(
                "Configuring the documentation classification model: provider={}, model={}, timeout={}, maxRetries={}",
                llm.provider(),
                llm.modelName(),
                callTimeout,
                MAX_RETRIES);
        return new DocClassificationModel(chatModel);
    }

    /** The Vertex AI client takes no timeout setting, so only the retries differ from the shared client. */
    private static ChatModel vertex(LlmProps llm) {
        return VertexAiGeminiChatModel.builder()
                .project(llm.vertex().projectId())
                .location(llm.vertex().location())
                .apiEndpoint(llm.vertex().apiEndpoint())
                .modelName(llm.modelName())
                .maxRetries(MAX_RETRIES)
                .supportedCapabilities(RESPONSE_FORMAT_JSON_SCHEMA)
                .build();
    }

    private static ChatModel proxy(LlmProps llm, Duration callTimeout, @Nullable HttpClientBuilder httpClientBuilder) {
        var builder = GoogleAiGeminiChatModel.builder()
                .baseUrl(llm.proxy().baseUrl())
                .modelName(llm.modelName())
                .customHeaders(
                        Map.of("Authorization", "Basic " + llm.proxy().auth().basicAuthToken()))
                .timeout(callTimeout)
                .maxRetries(MAX_RETRIES)
                .supportedCapabilities(RESPONSE_FORMAT_JSON_SCHEMA);
        if (httpClientBuilder != null) {
            builder.httpClientBuilder(httpClientBuilder);
        }
        return builder.build();
    }

    private static ChatModel anthropic(
            LlmProps llm, Duration callTimeout, @Nullable HttpClientBuilder httpClientBuilder) {
        LlmProps.Anthropic anthropic = llm.anthropic();
        var builder = AnthropicChatModel.builder()
                .apiKey(anthropic.apiKey())
                .modelName(llm.modelName())
                .maxTokens(anthropic.maxTokens())
                .timeout(callTimeout)
                .maxRetries(MAX_RETRIES)
                .supportedCapabilities(RESPONSE_FORMAT_JSON_SCHEMA);
        if (!anthropic.baseUrl().isEmpty()) {
            builder.baseUrl(anthropic.baseUrl());
        }
        if (httpClientBuilder != null) {
            builder.httpClientBuilder(httpClientBuilder);
        }
        return builder.build();
    }
}
