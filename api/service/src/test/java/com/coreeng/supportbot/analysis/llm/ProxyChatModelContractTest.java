package com.coreeng.supportbot.analysis.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.config.LlmProps;
import com.coreeng.supportbot.config.LlmProvider;
import com.coreeng.supportbot.docanalysis.ClassificationResponseFormat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpMethod;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import java.time.Duration;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Pins the wire contract with the LLM proxy at langchain4j's {@link HttpClient} boundary: the
 * request the client would put on the wire (URL, auth header, native Gemini body) and how our
 * single timeout setting maps onto the transport. No server involved; actually sending the
 * request is the HTTP client's responsibility.
 */
class ProxyChatModelContractTest {

    private static final String BASE64_TOKEN = "dXNlcjpwYXNz";
    private static final String BASE_URL = "https://llm-proxy.example.test/platform/google-vertex/proxy/v1beta";

    private static final String GEMINI_RESPONSE = """
            {
              "candidates": [{
                "content": {"role": "model", "parts": [{"text": "Primary Driver: Knowledge Gap"}]},
                "finishReason": "STOP"
              }],
              "usageMetadata": {"promptTokenCount": 1, "candidatesTokenCount": 1, "totalTokenCount": 2}
            }
            """;

    // RETURNS_SELF keeps the fluent setter chain working however the client composes it.
    private final HttpClientBuilder httpClientBuilder = mock(HttpClientBuilder.class, RETURNS_SELF);
    private final HttpClient httpClient = mock(HttpClient.class);

    @Test
    void sendsNativeGeminiRequestWithSingleBasicAuthHeaderAndNoApiKey() throws Exception {
        when(httpClient.execute(any(HttpRequest.class)))
                .thenReturn(SuccessfulHttpResponse.builder()
                        .statusCode(200)
                        .body(GEMINI_RESPONSE)
                        .build());
        ChatModel model = proxyModel(Duration.ofSeconds(5));

        String response = model.chat("hello proxy");

        assertThat(response).contains("Primary Driver: Knowledge Gap");

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).execute(requestCaptor.capture());
        HttpRequest request = requestCaptor.getValue();
        assertThat(request.method()).isEqualTo(HttpMethod.POST);
        assertThat(request.url()).isEqualTo(BASE_URL + "/models/gemini-2.5-flash:generateContent");
        assertThat(request.headers().get("Authorization")).containsExactly("Basic " + BASE64_TOKEN);
        assertThat(request.headers().keySet()).noneSatisfy(header -> assertThat(header.toLowerCase(Locale.ROOT))
                .isEqualTo("x-goog-api-key"));

        JsonNode body = new ObjectMapper().readTree(request.body());
        assertThat(body.at("/contents/0/role").asText()).isEqualTo("user");
        assertThat(body.at("/contents/0/parts/0/text").asText()).contains("hello proxy");
        // Only the documentation classification asks for structured output.
        assertThat(body.at("/generationConfig/responseMimeType").asText()).isEqualTo("text/plain");
        assertThat(body.at("/generationConfig/responseSchema").isMissingNode()).isTrue();
    }

    @Test
    void asksForTheDocumentationClassificationSchema() throws Exception {
        when(httpClient.execute(any(HttpRequest.class)))
                .thenReturn(SuccessfulHttpResponse.builder()
                        .statusCode(200)
                        .body(GEMINI_RESPONSE)
                        .build());

        proxyModel(Duration.ofSeconds(5))
                .chat(ChatRequest.builder()
                        .messages(UserMessage.from("classify this"))
                        .responseFormat(ClassificationResponseFormat.get())
                        .build());

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).execute(requestCaptor.capture());
        ObjectMapper json = new ObjectMapper();
        JsonNode generationConfig =
                json.readTree(requestCaptor.getValue().body()).at("/generationConfig");
        assertThat(generationConfig.at("/responseMimeType").asText()).isEqualTo("application/json");
        assertThat(generationConfig.at("/responseSchema")).isEqualTo(json.readTree("""
                {
                  "type": "OBJECT",
                  "properties": {
                    "classification": {
                      "type": "STRING",
                      "enum": ["correct", "missing", "incorrect", "not_applicable", "undetermined"]
                    },
                    "question": {"type": "STRING"},
                    "tags": {"type": "ARRAY", "items": {"type": "STRING"}},
                    "answer_summary": {"type": "STRING"},
                    "doc_paths": {"type": "ARRAY", "items": {"type": "STRING"}},
                    "gap_page": {"type": "STRING"},
                    "gap_title": {"type": "STRING"},
                    "evidence_quote": {"type": "STRING"},
                    "rationale": {"type": "STRING"}
                  },
                  "required": [
                    "classification", "question", "tags", "answer_summary", "doc_paths", "gap_page", "gap_title",
                    "evidence_quote", "rationale"
                  ]
                }
                """));
    }

    @Test
    void appliesConfiguredTimeoutToConnectAndRead() {
        proxyModel(Duration.ofMillis(200));

        // Our single timeout setting must reach both transport knobs; whether the transport then
        // enforces them is the HTTP client's responsibility, not asserted here.
        verify(httpClientBuilder).connectTimeout(Duration.ofMillis(200));
        verify(httpClientBuilder).readTimeout(Duration.ofMillis(200));
    }

    private ChatModel proxyModel(Duration timeout) {
        when(httpClientBuilder.build()).thenReturn(httpClient);
        LlmProps llmProps = new LlmProps(
                LlmProvider.PROXY,
                "gemini-2.5-flash",
                Duration.ofMillis(1),
                new LlmProps.Vertex("", ""),
                new LlmProps.Proxy(BASE_URL, new LlmProps.Proxy.Auth(BASE64_TOKEN), timeout),
                new LlmProps.Anthropic("", "", Duration.ofSeconds(60), 16000),
                new LlmProps.Stub(false));
        return new LlmConfig().proxyChatModel(llmProps, httpClientBuilder);
    }
}
