package com.coreeng.supportbot;

import static com.coreeng.supportbot.testkit.UserRole.tenant;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.coreeng.supportbot.testkit.Config;
import com.coreeng.supportbot.testkit.SlackWiremock;
import com.coreeng.supportbot.testkit.SupportBotClient;
import com.coreeng.supportbot.testkit.TestKit;
import com.coreeng.supportbot.testkit.TestKitExtension;
import com.google.common.collect.ImmutableList;
import io.restassured.filter.log.LogDetail;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.awaitility.Awaitility;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Exercises {@code GET /documentation-analysis} against a booted app: the real security rules, the
 * window validation, and a run started by the request that fetches the documentation from the GitHub
 * source, classifies the window's closed tickets through the LLM proxy and saves them, read back
 * through the window query and the mapper. GitHub, Slack and the LLM are WireMock stubs.
 *
 * <p>The prompt tests save nothing: the classification stub matches the seeded prompt, and every
 * other test here shares it.
 */
@ExtendWith(TestKitExtension.class)
public class DocumentationAnalysisApiTests {

    private static final String TEST_BYPASS_USER = "test@functional.test";
    private static final String SUPPORT_ENGINEER_ROLE = "support";
    private static final String LEADERSHIP_ROLE = "leadership";
    // Neither LEADERSHIP nor SUPPORT_ENGINEER (see SummaryApiTests).
    private static final String NON_PAGE_ROLE = "escalation";

    /** No prompt has this version, so a save sent with it stores nothing even if a refusal under test fails. */
    private static final int NEVER_IN_USE = 0;

    // Configured in application-functionaltests.yaml.
    private static final String REPOSITORY = "test-org/documentation";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private static final String PAGE = "deploying/keys.md";
    private static final String QUESTION = "How does a tenant rotate a deploy key?";
    private static final String GAP_TITLE = "Rotating a deploy key";

    // First line of the seeded documentation classification prompt (V52).
    private static final String CLASSIFICATION_PROMPT_TITLE = "Documentation Gap Classification Prompt";

    private Config config;
    private SupportBotClient supportBotClient;
    private TestKit testKit;
    private SlackWiremock slackWiremock;

    @Test
    void enabled_returnsTrue_forAnyAuthenticatedRole() {
        var response = getAs(NON_PAGE_ROLE, "/documentation-analysis/enabled");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.jsonPath().getBoolean("enabled")).isTrue();
    }

    @Test
    void documentationAnalysis_returns403_forARoleWithoutThePage() {
        assertThat(supportBotClient.getStatusCodeAsRole("/documentation-analysis", NON_PAGE_ROLE))
                .isEqualTo(403);
    }

    @Test
    void prompts_listsTheClassificationPromptInUse_forEitherPageRole() {
        for (String role : List.of(SUPPORT_ENGINEER_ROLE, LEADERSHIP_ROLE)) {
            var response = getAs(role, "/documentation-analysis/prompts");

            assertThat(response.statusCode()).isEqualTo(200);
            // The default context mode, whole, sends no routing prompt.
            assertThat(response.jsonPath().getList("prompts.key")).containsExactly("documentation_classification");
            assertThat(response.jsonPath().getString("prompts[0].content")).startsWith(CLASSIFICATION_PROMPT_TITLE);
            assertThat(response.jsonPath().getInt("prompts[0].version")).isPositive();
            assertThat(response.jsonPath().getInt("maxCharacters")).isEqualTo(20_000);
        }
    }

    @Test
    void prompts_return403_forARoleWithoutThePage() {
        assertThat(supportBotClient.getStatusCodeAsRole("/documentation-analysis/prompts", NON_PAGE_ROLE))
                .isEqualTo(403);
        assertThat(savePromptAs(NON_PAGE_ROLE, "documentation_classification", NEVER_IN_USE, "Another prompt.")
                        .statusCode())
                .isEqualTo(403);
    }

    @Test
    void savingAPrompt_returns409_whenWrittenAgainstAVersionNotInUse() {
        int inUse = getAs(SUPPORT_ENGINEER_ROLE, "/documentation-analysis/prompts")
                .jsonPath()
                .getInt("prompts[0].version");

        var response =
                savePromptAs(SUPPORT_ENGINEER_ROLE, "documentation_classification", inUse + 1, "Another prompt.");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.jsonPath().getString("code")).isEqualTo("DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT");
        assertThat(getAs(SUPPORT_ENGINEER_ROLE, "/documentation-analysis/prompts")
                        .jsonPath()
                        .getInt("prompts[0].version"))
                .isEqualTo(inUse);
    }

    @Test
    void savingAPrompt_returns400_forAnEmptyOne_and404_forOneTheAnalysisDoesNotSend() {
        var empty = savePromptAs(SUPPORT_ENGINEER_ROLE, "documentation_classification", NEVER_IN_USE, "  ");
        var notSent = savePromptAs(SUPPORT_ENGINEER_ROLE, "documentation_routing", NEVER_IN_USE, "Another prompt.");

        assertThat(empty.statusCode()).isEqualTo(400);
        assertThat(empty.jsonPath().getString("code")).isEqualTo("DOCUMENTATION_ANALYSIS_PROMPT_INVALID");
        assertThat(notSent.statusCode()).isEqualTo(404);
        assertThat(notSent.jsonPath().getString("code")).isEqualTo("DOCUMENTATION_ANALYSIS_PROMPT_UNKNOWN");
    }

    @Test
    void documentationAnalysis_returns400_forAWindowEndingAfterToday() {
        LocalDate tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1);

        var response = getAs(SUPPORT_ENGINEER_ROLE, "/documentation-analysis?from=" + tomorrow + "&to=" + tomorrow);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.jsonPath().getString("code")).isEqualTo("DOCUMENTATION_ANALYSIS_WINDOW_INVALID");
    }

    @Test
    void documentationAnalysis_classifiesTheWindowsClosedTickets_andServesTheResults() {
        long ticketId = closeTicket();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String path = "/documentation-analysis?from=" + today + "&to=" + today;

        // The window also holds the tickets other tests closed today; the stubs answer for them too.
        stubDocumentationRepository();
        stubThreadReplies();
        stubClassification();
        try {
            // The first request starts the run; the page polls until it has finished.
            Awaitility.await()
                    .atMost(Duration.ofSeconds(60))
                    .pollInterval(Duration.ofSeconds(1))
                    .untilAsserted(() -> {
                        var polled = getAs(LEADERSHIP_ROLE, path);
                        assertThat(polled.statusCode()).isEqualTo(200);
                        JsonPath body = polled.jsonPath();
                        assertThat(body.getString("run.state"))
                                .as("run: %s", body.getMap("run"))
                                .isEqualTo("idle");
                        assertThat(result(body, ticketId))
                                .as("result of ticket %s", ticketId)
                                .isNotNull();
                    });

            JsonPath body = getAs(SUPPORT_ENGINEER_ROLE, path).jsonPath();
            assertThat(body.getString("from")).isEqualTo(today.toString());
            assertThat(body.getString("documentation.version")).isEqualTo(COMMIT);
            assertThat(body.getLong("counts.total")).isPositive();
            assertThat(body.getLong("counts.missing")).isPositive();

            Map<String, Object> result = result(body, ticketId);
            assertThat(result)
                    .containsEntry("classification", "missing")
                    .containsEntry("question", QUESTION)
                    .containsEntry("docsVersion", COMMIT)
                    .containsEntry("docsChanged", false)
                    .containsEntry("area", "deploying")
                    .containsEntry("gapPage", PAGE)
                    .containsEntry("gapTitle", GAP_TITLE);
            assertThat(result.get("docPaths")).isEqualTo(ImmutableList.of(PAGE));
            assertThat(body.getList("missingByArea.area", String.class)).contains("deploying");
            List<Map<String, Object>> gaps = body.getList("gaps");
            assertThat(gaps).as("the gap of ticket %s", ticketId).anySatisfy(gap -> assertThat(gap)
                    .containsEntry("kind", "missing")
                    .containsEntry("page", PAGE)
                    .extractingByKey("ticketIds", InstanceOfAssertFactories.LIST)
                    .contains(String.valueOf(ticketId)));
        } finally {
            slackWiremock.cleanupTestStubs();
        }
    }

    /** The ticket's entry of {@code results}, or null when it has none. */
    private static @Nullable Map<String, Object> result(JsonPath body, long ticketId) {
        List<Map<String, Object>> results = body.getList("results");
        return results.stream()
                .filter(result -> String.valueOf(ticketId).equals(result.get("ticketId")))
                .findFirst()
                .orElse(null);
    }

    private long closeTicket() {
        var ticket = testKit.as(tenant).ticket().create(builder -> builder.message(QUESTION));
        var closeStubs = ticket.stubCloseFlow("documentation analysis ticket closed");
        supportBotClient.updateTicket(
                ticket.id(),
                SupportBotClient.UpdateTicketRequest.builder()
                        .status("closed")
                        .authorsTeam("wow")
                        .tags(ImmutableList.of("ingresses"))
                        .impact("productionBlocking")
                        .build());
        closeStubs.awaitAllCalled(Duration.ofSeconds(1));
        return ticket.id();
    }

    /** The branch the source follows and the archive of its commit, as GitHub serves them. */
    private void stubDocumentationRepository() {
        slackWiremock.stubFor(get(urlPathEqualTo("/repos/" + REPOSITORY + "/branches/main"))
                .withName("documentation analysis: branch lookup")
                .willReturn(okJson("{\"name\": \"main\", \"commit\": {\"sha\": \"" + COMMIT + "\"}}")));
        slackWiremock.stubFor(get(urlPathEqualTo("/repos/" + REPOSITORY + "/tarball/" + COMMIT))
                .withName("documentation analysis: repository archive")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/x-gzip")
                        .withBody(archive(Map.of(
                                "docs/" + PAGE,
                                "# Deploy keys\n\nA deploy key gives a pipeline read access.\n",
                                "README.md",
                                "Not documentation: outside the docs path.\n")))));
    }

    private void stubThreadReplies() {
        slackWiremock.stubFor(post("/api/conversations.replies")
                .withName("documentation analysis: thread replies for the window's closed tickets")
                .willReturn(okJson("""
                        {
                            "ok": true,
                            "messages": [
                                {"type": "message", "user": "U0123456789", "text": "%s", "ts": "1700000000.000100"}
                            ],
                            "has_more": false
                        }
                        """.formatted(QUESTION))));
    }

    /** Answers the classification requests only, ahead of the permanent stub that answers the rest. */
    private void stubClassification() {
        String answer = """
                {"classification": "missing", "question": "%s", "tags": ["deploy-key", "rotate-credentials"], \
                "answer_summary": "", "doc_paths": ["%s"], "gap_page": "%s", "gap_title": "%s", \
                "evidence_quote": "", \
                "rationale": "The deploy keys page does not say how to rotate one."}""".formatted(QUESTION, PAGE, PAGE, GAP_TITLE);
        slackWiremock.stubFor(post(urlPathMatching("/llm-proxy/v1beta/models/[^/]+:generateContent"))
                .atPriority(1)
                .withName("documentation analysis: classification answer")
                .withRequestBody(containing(CLASSIFICATION_PROMPT_TITLE))
                .willReturn(okJson("""
                        {
                          "candidates": [{
                            "content": {"role": "model", "parts": [{"text": %s}]},
                            "finishReason": "STOP"
                          }],
                          "usageMetadata": {"promptTokenCount": 1, "candidatesTokenCount": 1, "totalTokenCount": 2}
                        }
                        """.formatted(jsonString(answer)))));
    }

    /** A gzipped tar with every entry under one top-level directory, as GitHub builds them. */
    private static byte[] archive(Map<String, String> files) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GzipCompressorOutputStream(bytes))) {
            for (Map.Entry<String, String> file : files.entrySet()) {
                byte[] content = file.getValue().getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry entry = new TarArchiveEntry("test-org-documentation-0123456/" + file.getKey());
                entry.setSize(content.length);
                tar.putArchiveEntry(entry);
                tar.write(content);
                tar.closeArchiveEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private static String jsonString(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    // Built the way SummaryApiTests builds them (TestAuthBypassFilter headers).
    private Response savePromptAs(String role, String key, int version, String content) {
        return given().header("X-Test-User", TEST_BYPASS_USER)
                .header("X-Test-Role", role)
                .contentType("application/json")
                .body(Map.of("version", version, "content", content))
                .when()
                .put(config.supportBot().baseUrl() + "/documentation-analysis/prompts/" + key)
                .then()
                .log()
                .ifValidationFails(LogDetail.ALL, true)
                .extract()
                .response();
    }

    private Response getAs(String role, String path) {
        return given().header("X-Test-User", TEST_BYPASS_USER)
                .header("X-Test-Role", role)
                .when()
                .get(config.supportBot().baseUrl() + path)
                .then()
                .log()
                .ifValidationFails(LogDetail.ALL, true)
                .extract()
                .response();
    }
}
