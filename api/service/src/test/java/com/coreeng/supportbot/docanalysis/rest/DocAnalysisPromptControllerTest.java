package com.coreeng.supportbot.docanalysis.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.analysis.AnalysisPromptConflictException;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptSaveLimit;
import com.coreeng.supportbot.analysis.AnalysisPromptSaveLimitException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.analysis.AnalysisService;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.docanalysis.DocAnalysisPromptService;
import com.coreeng.supportbot.docanalysis.StubDocumentationSource;
import com.coreeng.supportbot.security.AllowListService;
import com.coreeng.supportbot.security.AuthCodeStore;
import com.coreeng.supportbot.security.JwtAuthenticationToken;
import com.coreeng.supportbot.security.JwtGroupTeamMerger;
import com.coreeng.supportbot.security.JwtService;
import com.coreeng.supportbot.security.OAuth2AvailabilityChecker;
import com.coreeng.supportbot.security.Role;
import com.coreeng.supportbot.security.SecurityConfig;
import com.coreeng.supportbot.security.UserPrincipal;
import com.coreeng.supportbot.teams.SupportTeamService;
import com.coreeng.supportbot.teams.Team;
import com.coreeng.supportbot.teams.TeamService;
import com.coreeng.supportbot.teams.TeamType;
import com.google.common.collect.ImmutableList;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@WebMvcTest(
        controllers = DocAnalysisPromptController.class,
        properties = {
            "llm.provider=vertex",
            "documentation-analysis.enabled=true",
            "documentation-analysis.source.github.repository=owner/docs",
            "documentation-analysis.max-prompt-saves-per-day=3",
            "security.jwt.secret=test-jwt-secret-for-unit-tests-minimum-256-bits",
            "security.test-bypass.enabled=false"
        })
@Import({SecurityConfig.class, DocAnalysisPromptService.class, DocAnalysisExceptionHandler.class})
class DocAnalysisPromptControllerTest {

    private static final String PROMPTS = "/documentation-analysis/prompts";
    private static final String CLASSIFICATION = PROMPTS + "/documentation_classification";
    private static final String ROUTING = PROMPTS + "/documentation_routing";
    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final AnalysisPromptSaveLimit LIMIT =
            new AnalysisPromptSaveLimit(3, NOW.minus(Duration.ofHours(24)));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StubDocumentationSource source;

    @MockitoBean
    private AnalysisService analysisService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private AuthCodeStore authCodeStore;

    @MockitoBean
    private TeamService teamService;

    @MockitoBean
    private SupportTeamService supportTeamService;

    @MockitoBean
    private OAuth2AvailabilityChecker oauth2AvailabilityChecker;

    @MockitoBean
    private AllowListService allowListService;

    @MockitoBean
    private JwtGroupTeamMerger jwtGroupTeamMerger;

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(DocumentationAnalysisProps.class)
    static class TestConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        // Not a @MockitoBean: HandlerMappingIntrospector implements CorsConfigurationSource, so a
        // by-type mock override would replace that MVC bean and break the slice.
        @Bean
        CorsConfigurationSource corsConfigurationSource() {
            return new UrlBasedCorsConfigurationSource();
        }

        @Bean
        StubDocumentationSource documentationSource() {
            return new StubDocumentationSource();
        }
    }

    @BeforeEach
    void routedSourceWithBothPromptsInUse() {
        source.prompts(List.of(AnalysisPromptType.DOCUMENTATION_ROUTING));
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION))
                .thenReturn(new AnalysisPrompt(4, "Classify the thread."));
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_ROUTING))
                .thenReturn(new AnalysisPrompt(2, "Route the thread."));
    }

    private static JwtAuthenticationToken authTokenWithRoles(Role... roles) {
        var principal = new UserPrincipal(
                "user@example.com",
                "Test User",
                ImmutableList.of(new Team("Test Tenant", "test-tenant", ImmutableList.of(TeamType.TENANT))),
                ImmutableList.copyOf(roles));
        return new JwtAuthenticationToken(principal, "test-token");
    }

    private static MockHttpServletRequestBuilder asSupportEngineer(MockHttpServletRequestBuilder request) {
        return request.with(authentication(authTokenWithRoles(Role.USER, Role.SUPPORT_ENGINEER)));
    }

    private static MockHttpServletRequestBuilder save(String path, String body) {
        return put(path).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void listsThePromptsTheAnalysisSendsWithTheGreatestLengthASaveAccepts() throws Exception {
        mockMvc.perform(asSupportEngineer(get(PROMPTS)))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                                {
                                  "prompts": [
                                    {"key": "documentation_classification", "version": 4, "content": "Classify the thread."},
                                    {"key": "documentation_routing", "version": 2, "content": "Route the thread."}
                                  ],
                                  "maxCharacters": 20000,
                                  "maxSavesPerDay": 3
                                }
                                """, JsonCompareMode.STRICT));
    }

    @Test
    void listsOnlyTheClassificationPromptWhenTheSourceSendsNoOther() throws Exception {
        source.prompts(List.of());

        mockMvc.perform(asSupportEngineer(get(PROMPTS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.prompts.length()").value(1))
                .andExpect(jsonPath("$.prompts[0].key").value("documentation_classification"));
    }

    @Test
    void listsAPromptWithNoVersionInUseAsEmptyAndWithoutAVersion() throws Exception {
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_ROUTING))
                .thenReturn(null);

        mockMvc.perform(asSupportEngineer(get(PROMPTS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.prompts[1].key").value("documentation_routing"))
                .andExpect(jsonPath("$.prompts[1].content").value(""))
                .andExpect(jsonPath("$.prompts[1].version").doesNotExist());
    }

    @Test
    void reportsThatThePromptsCouldNotBeRead() throws Exception {
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION))
                .thenThrow(new AnalysisPromptLoadException("db down"));

        mockMvc.perform(asSupportEngineer(get(PROMPTS)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("ANALYSIS_PROMPT_LOAD_FAILED"));
    }

    @Test
    void savesAPromptAndAnswersWithTheVersionNowInUse() throws Exception {
        when(analysisService.replaceInUsePrompt(
                        AnalysisPromptType.DOCUMENTATION_ROUTING, 2, "Route the thread\nbetter.", LIMIT))
                .thenReturn(new AnalysisPrompt(3, "Route the thread\nbetter."));

        mockMvc.perform(asSupportEngineer(save(ROUTING, """
                        {"version": 2, "content": "Route the thread\\nbetter."}
                        """)))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                                {"key": "documentation_routing", "version": 3, "content": "Route the thread\\nbetter."}
                                """, JsonCompareMode.STRICT));
    }

    @Test
    void savesAPromptThatHadNoVersionInUse() throws Exception {
        when(analysisService.replaceInUsePrompt(
                        AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, null, "Classify.", LIMIT))
                .thenReturn(new AnalysisPrompt(5, "Classify."));

        mockMvc.perform(asSupportEngineer(save(CLASSIFICATION, """
                        {"content": "Classify."}
                        """)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(5));
    }

    @Test
    void letsLeadershipListAndSave() throws Exception {
        when(analysisService.replaceInUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, 4, "Classify.", LIMIT))
                .thenReturn(new AnalysisPrompt(5, "Classify."));

        mockMvc.perform(get(PROMPTS).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk());
        mockMvc.perform(save(CLASSIFICATION, """
                        {"version": 4, "content": "Classify."}
                        """).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk());
    }

    @Test
    void refusesAnEmptyOrAbsentPrompt() throws Exception {
        for (String body : new String[] {"{\"version\": 4, \"content\": \"  \"}", "{\"version\": 4}"}) {
            mockMvc.perform(asSupportEngineer(save(CLASSIFICATION, body)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_PROMPT_INVALID"))
                    .andExpect(jsonPath("$.detail").value("The prompt must not be empty."));
        }
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }

    @Test
    void refusesAPromptOverTheGreatestLength() throws Exception {
        String body = "{\"version\": 4, \"content\": \"" + "x".repeat(20_001) + "\"}";

        mockMvc.perform(asSupportEngineer(save(CLASSIFICATION, body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_PROMPT_INVALID"))
                .andExpect(jsonPath("$.detail")
                        .value("The prompt is 20001 characters long; it must not be longer than 20000."));
    }

    @Test
    void refusesAPromptTheAnalysisDoesNotSend() throws Exception {
        source.prompts(List.of());

        for (String path : new String[] {ROUTING, PROMPTS + "/summary", PROMPTS + "/classification"}) {
            mockMvc.perform(asSupportEngineer(save(path, """
                            {"version": 2, "content": "Another prompt."}
                            """)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_PROMPT_UNKNOWN"));
        }
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }

    @Test
    void reportsAPromptChangedSinceItWasLoadedAsAConflict() throws Exception {
        when(analysisService.replaceInUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, 3, "Classify.", LIMIT))
                .thenThrow(new AnalysisPromptConflictException("version 4 is in use, not version 3"));

        mockMvc.perform(asSupportEngineer(save(CLASSIFICATION, """
                        {"version": 3, "content": "Classify."}
                        """)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT"));
    }

    @Test
    void refusesASaveOverTheDaysLimitAndSaysWhenTheNextIsPossible() throws Exception {
        when(analysisService.replaceInUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, 4, "Classify.", LIMIT))
                .thenThrow(new AnalysisPromptSaveLimitException(
                        AnalysisPromptType.DOCUMENTATION_CLASSIFICATION, Instant.parse("2026-12-20T14:31:20Z")));

        mockMvc.perform(asSupportEngineer(save(CLASSIFICATION, """
                        {"version": 4, "content": "Classify."}
                        """)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_PROMPT_SAVE_LIMIT"))
                .andExpect(jsonPath("$.detail")
                        .value("This prompt has been saved 3 times in the last 24 hours, the most allowed."
                                + " It can be saved again after 2026-12-21 14:32 UTC."))
                .andExpect(jsonPath("$.nextSaveAt").value("2026-12-21T14:31:20Z"));
    }

    @Test
    void forbidsUsersWithoutAPageRoleWithAJsonBody() throws Exception {
        for (Role[] roles : new Role[][] {{Role.USER}, {Role.USER, Role.ESCALATION}}) {
            mockMvc.perform(get(PROMPTS).with(authentication(authTokenWithRoles(roles))))
                    .andExpect(status().isForbidden())
                    .andExpect(content().json("{\"error\":\"Forbidden\"}"));
            mockMvc.perform(save(CLASSIFICATION, """
                            {"version": 4, "content": "Classify."}
                            """).with(authentication(authTokenWithRoles(roles))))
                    .andExpect(status().isForbidden())
                    .andExpect(content().json("{\"error\":\"Forbidden\"}"));
        }
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }

    @Test
    void rejectsUnauthenticatedRequests() throws Exception {
        mockMvc.perform(get(PROMPTS)).andExpect(status().isUnauthorized());
        mockMvc.perform(save(CLASSIFICATION, """
                        {"version": 4, "content": "Classify."}
                        """)).andExpect(status().isUnauthorized());
        verify(analysisService, never()).replaceInUsePrompt(any(), any(), any(), any());
    }
}
