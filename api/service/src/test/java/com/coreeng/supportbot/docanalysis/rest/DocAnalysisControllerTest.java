package com.coreeng.supportbot.docanalysis.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.config.SlackChannelRegistry;
import com.coreeng.supportbot.config.SummaryAreaProps;
import com.coreeng.supportbot.config.UtilsConfig;
import com.coreeng.supportbot.docanalysis.DocAnalysis;
import com.coreeng.supportbot.docanalysis.DocAnalysisReportService;
import com.coreeng.supportbot.docanalysis.DocAnalysisRepository;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunService;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunService.StartResult;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.Progress;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.StopReason;
import com.coreeng.supportbot.docanalysis.DocClassification;
import com.coreeng.supportbot.docanalysis.DocClassifier;
import com.coreeng.supportbot.docanalysis.SourceStatus;
import com.coreeng.supportbot.docanalysis.StubDocumentationSource;
import com.coreeng.supportbot.docanalysis.WindowTicket;
import com.coreeng.supportbot.security.AllowListService;
import com.coreeng.supportbot.security.AuthCodeStore;
import com.coreeng.supportbot.security.JwtAuthenticationToken;
import com.coreeng.supportbot.security.JwtGroupTeamMerger;
import com.coreeng.supportbot.security.JwtService;
import com.coreeng.supportbot.security.OAuth2AvailabilityChecker;
import com.coreeng.supportbot.security.Role;
import com.coreeng.supportbot.security.SecurityConfig;
import com.coreeng.supportbot.security.UserPrincipal;
import com.coreeng.supportbot.summarydata.ThreadSanitiser;
import com.coreeng.supportbot.teams.SupportTeamService;
import com.coreeng.supportbot.teams.Team;
import com.coreeng.supportbot.teams.TeamService;
import com.coreeng.supportbot.teams.TeamType;
import com.coreeng.supportbot.ticket.TicketId;
import com.google.common.collect.ImmutableList;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@WebMvcTest(
        controllers = DocAnalysisController.class,
        properties = {
            "llm.provider=vertex",
            "documentation-analysis.enabled=true",
            "security.jwt.secret=test-jwt-secret-for-unit-tests-minimum-256-bits",
            "security.test-bypass.enabled=false"
        })
@Import({
    SecurityConfig.class,
    DocAnalysisReportService.class,
    DocAnalysisMapper.class,
    DocAnalysisExceptionHandler.class,
    UtilsConfig.class
})
class DocAnalysisControllerTest {

    private static final Instant NOW = Instant.parse("2026-03-26T09:15:00Z");
    private static final LocalDate FROM = LocalDate.of(2026, 3, 10);
    private static final LocalDate TO = LocalDate.of(2026, 3, 23);
    private static final String WINDOW = "/documentation-analysis?from=2026-03-10&to=2026-03-23";
    private static final String CHANNEL = "C123";
    private static final String PROMPT_ID = "prompt-current";
    private static final String KEYS_PAGE = "guides/keys.md";
    private static final String BUILDS_PAGE = "guides/builds.md";
    private static final SourceStatus SOURCE_STATUS =
            new SourceStatus("commit-b", Instant.parse("2026-03-26T06:00:00Z"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StubDocumentationSource source;

    @MockitoBean
    private DocAnalysisRunService runService;

    @MockitoBean
    private DocClassifier classifier;

    @MockitoBean
    private DocAnalysisRepository repository;

    @MockitoBean
    private SlackChannelRegistry channelRegistry;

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

    // Not a @MockitoBean: HandlerMappingIntrospector implements CorsConfigurationSource, so a
    // by-type mock override would replace that MVC bean and break the slice.
    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        CorsConfigurationSource corsConfigurationSource() {
            return new UrlBasedCorsConfigurationSource();
        }

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        StubDocumentationSource documentationSource() {
            return new StubDocumentationSource();
        }

        /** Removes email addresses, as a deployment's pattern may. */
        @Bean
        ThreadSanitiser threadSanitiser() {
            return new ThreadSanitiser(new SummaryAreaProps(
                    new SummaryAreaProps.Sanitisation(List.of("[\\w.+-]+@[\\w-]+\\.[\\w.]+"), List.of()),
                    new SummaryAreaProps.Page(1000, Duration.ofMinutes(15)),
                    new SummaryAreaProps.OfflineExport("classpath:placeholder-analysis-bundle.zip")));
        }
    }

    private final List<WindowTicket> tickets = new ArrayList<>();

    @BeforeEach
    void setUp() {
        source.status(SOURCE_STATUS).mode(StubDocumentationSource.DEFAULT_MODE);
        when(classifier.currentPromptId()).thenReturn(PROMPT_ID);
        when(channelRegistry.monitoredChannelIds()).thenReturn(ImmutableList.of(CHANNEL));
        when(repository.findWindow(any(), any(), any())).thenReturn(tickets);
        givenRun(StartResult.NOTHING_DUE, DocAnalysisRunState.IDLE);
    }

    @Test
    void reportsAWindowWithResultsWhileItsRunIsActive() throws Exception {
        givenTheExampleWindow();
        givenRun(StartResult.STARTED, new DocAnalysisRunState(new Progress(FROM, TO, 2, 3), null));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(content().json(EXAMPLE_RESPONSE, JsonCompareMode.STRICT));

        verify(runService).start(FROM, TO);
        verify(repository).findWindow(FROM, TO, List.of(CHANNEL));
    }

    @Test
    void defaultsToTheLastFourteenDaysEndingYesterday() throws Exception {
        mockMvc.perform(get("/documentation-analysis")
                        .with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-03-12"))
                .andExpect(jsonPath("$.to").value("2026-03-25"));

        verify(runService).start(LocalDate.of(2026, 3, 12), LocalDate.of(2026, 3, 25));
    }

    @Test
    void countsAResultUnderAnEarlierPromptAsNotYetClassifiedAndDoesNotListIt() throws Exception {
        tickets.add(classified(1, "2026-03-11T10:00:00Z", DocClassification.CORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(withRow(2, "2026-03-12T10:00:00Z", resultUnder("older-prompt", 2)));
        tickets.add(withRow(
                3,
                "2026-03-13T10:00:00Z",
                new DocAnalysis.FailedAttempt(new TicketId(3), "older-prompt", NOW, "undetermined", 3, true)));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.SUPPORT_ENGINEER))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.total").value(3))
                .andExpect(jsonPath("$.counts.correct").value(1))
                .andExpect(jsonPath("$.counts.unclassified").value(2))
                .andExpect(jsonPath("$.counts.failed").value(0))
                .andExpect(jsonPath("$.counts.undetermined").value(0))
                .andExpect(jsonPath("$.results.length()").value(1))
                .andExpect(jsonPath("$.results[0].ticketId").value("1"));
    }

    @Test
    void countsTheFailedTicketsLeftUndeterminedAndSaysWhichContextModeChosePages() throws Exception {
        source.mode("routed");
        tickets.add(withRow(
                1,
                "2026-03-11T10:00:00Z",
                new DocAnalysis.FailedAttempt(new TicketId(1), PROMPT_ID, NOW, "undetermined", 1, true)));
        tickets.add(withRow(
                2,
                "2026-03-12T10:00:00Z",
                new DocAnalysis.FailedAttempt(new TicketId(2), PROMPT_ID, NOW, "undetermined", 2, true)));
        tickets.add(withRow(
                3,
                "2026-03-13T10:00:00Z",
                new DocAnalysis.FailedAttempt(new TicketId(3), PROMPT_ID, NOW, "quote_not_found", 1, true)));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.SUPPORT_ENGINEER))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextMode").value("routed"))
                .andExpect(jsonPath("$.counts.unclassified").value(3))
                .andExpect(jsonPath("$.counts.failed").value(3))
                .andExpect(jsonPath("$.counts.undetermined").value(2));
    }

    @Test
    void groupsTicketsCitingTheSamePageOnceWithTheirCount() throws Exception {
        tickets.add(classified(1, "2026-03-11T10:00:00Z", DocClassification.INCORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(classified(2, "2026-03-12T10:00:00Z", DocClassification.INCORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(classified(3, "2026-03-13T10:00:00Z", DocClassification.INCORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(classified(
                4, "2026-03-14T10:00:00Z", DocClassification.CORRECT, List.of("guides/builds.md"), "builds"));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.citedPages.length()").value(2))
                .andExpect(jsonPath("$.citedPages[0].page").value(KEYS_PAGE))
                .andExpect(jsonPath("$.citedPages[0].count").value(3))
                .andExpect(jsonPath("$.citedPages[0].incorrect").value(3))
                .andExpect(jsonPath("$.citedPages[0].ticketIds[0]").value("3"))
                .andExpect(jsonPath("$.citedPages[1].page").value("guides/builds.md"))
                .andExpect(jsonPath("$.citedPages[1].count").value(1));
    }

    @Test
    void groupsTheTicketsThatNeedWorkOnTheSamePageIntoOneGapLargestFirst() throws Exception {
        tickets.add(missing(1, "2026-03-11T10:00:00Z", "access", KEYS_PAGE));
        tickets.add(missing(2, "2026-03-12T10:00:00Z", "builds", KEYS_PAGE));
        tickets.add(classified(3, "2026-03-13T10:00:00Z", DocClassification.INCORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(missing(4, "2026-03-14T10:00:00Z", "access", BUILDS_PAGE));
        tickets.add(classified(5, "2026-03-15T10:00:00Z", DocClassification.CORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(classified(6, "2026-03-16T10:00:00Z", DocClassification.NOT_APPLICABLE, List.of(), null));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gaps.length()").value(3))
                .andExpect(content().json("""
                                {"gaps": [
                                  {"kind": "missing", "page": "guides/keys.md", "count": 2, "ticketIds": ["2", "1"]},
                                  {"kind": "missing", "page": "guides/builds.md", "count": 1, "ticketIds": ["4"]},
                                  {"kind": "incorrect", "page": "guides/keys.md", "count": 1, "ticketIds": ["3"]}
                                ]}
                                """, JsonCompareMode.LENIENT))
                .andExpect(jsonPath("$.gaps[0].area").doesNotExist());
    }

    @Test
    void groupsTheTicketsThatNeedANewPageByTheirAreaAfterTheGapsOfTheSameSizeWithAPage() throws Exception {
        tickets.add(missing(1, "2026-03-11T10:00:00Z", "builds", null));
        tickets.add(missing(2, "2026-03-12T10:00:00Z", "builds", null));
        tickets.add(missing(3, "2026-03-13T10:00:00Z", "access", null));
        tickets.add(missing(4, "2026-03-14T10:00:00Z", null, null));
        tickets.add(missing(5, "2026-03-15T10:00:00Z", "access", KEYS_PAGE));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gaps.length()").value(4))
                .andExpect(content().json("""
                                {"gaps": [
                                  {"kind": "missing", "area": "builds", "count": 2, "ticketIds": ["2", "1"]},
                                  {"kind": "missing", "page": "guides/keys.md", "count": 1, "ticketIds": ["5"]},
                                  {"kind": "missing", "count": 1, "ticketIds": ["4"]},
                                  {"kind": "missing", "area": "access", "count": 1, "ticketIds": ["3"]}
                                ]}
                                """, JsonCompareMode.LENIENT))
                .andExpect(jsonPath("$.gaps[0].page").doesNotExist())
                .andExpect(jsonPath("$.gaps[2].area").doesNotExist());
    }

    @Test
    void aWindowWithNothingMissingOrConflictingHasNoGaps() throws Exception {
        tickets.add(classified(1, "2026-03-11T10:00:00Z", DocClassification.CORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(withRow(2, "2026-03-12T10:00:00Z", null));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gaps").isEmpty());
    }

    @Test
    void reportsTheProgressOfARunAlreadyActiveForTheWindow() throws Exception {
        givenRun(StartResult.ALREADY_ACTIVE, new DocAnalysisRunState(new Progress(FROM, TO, 10, 40), null));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                                {"run": {"state": "running",
                                         "progress": {"from": "2026-03-10", "to": "2026-03-23", "done": 10, "total": 40}}}
                                """, JsonCompareMode.LENIENT))
                .andExpect(jsonPath("$.run.reason").doesNotExist());
    }

    @Test
    void reportsARunForAnotherWindowAsBusyWithThatRunsWindow() throws Exception {
        LocalDate otherFrom = LocalDate.of(2026, 1, 1);
        LocalDate otherTo = LocalDate.of(2026, 1, 14);
        givenRun(StartResult.ALREADY_ACTIVE, new DocAnalysisRunState(new Progress(otherFrom, otherTo, 5, 20), null));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("busy"))
                .andExpect(jsonPath("$.run.progress.from").value("2026-01-01"))
                .andExpect(jsonPath("$.run.progress.to").value("2026-01-14"))
                .andExpect(jsonPath("$.run.progress.done").value(5));
    }

    @Test
    void reportsARunThisInstanceDoesNotHoldAsBusyWithoutProgress() throws Exception {
        givenRun(StartResult.ALREADY_ACTIVE, DocAnalysisRunState.IDLE);

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"run\":{\"state\":\"busy\"}}", JsonCompareMode.LENIENT))
                .andExpect(jsonPath("$.run.progress").doesNotExist());
    }

    @Test
    void reportsIdleWhenNothingIsDueEvenIfAnEarlierRunStoppedAtTheDailyLimit() throws Exception {
        givenRun(StartResult.NOTHING_DUE, new DocAnalysisRunState(null, new StopReason.DailyLimitReached()));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"run\":{\"state\":\"idle\"}}", JsonCompareMode.LENIENT))
                .andExpect(jsonPath("$.run.progress").doesNotExist());
    }

    @Test
    void reportsTheDailyLimitWhileTheWindowStillHasTicketsToClassify() throws Exception {
        tickets.add(withRow(1, "2026-03-11T10:00:00Z", null));
        givenRun(StartResult.DAILY_LIMIT_REACHED, new DocAnalysisRunState(null, new StopReason.DailyLimitReached()));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("daily_limit_reached"));
    }

    @Test
    void reportsTheSourceUnavailableWithItsReasonAndRetryTime() throws Exception {
        tickets.add(withRow(1, "2026-03-11T10:00:00Z", null));
        givenRun(
                StartResult.HELD_OFF,
                new DocAnalysisRunState(
                        null,
                        new StopReason.SourceUnavailable(
                                "The documentation could not be fetched", NOW.plusSeconds(600))));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("source_unavailable"))
                .andExpect(jsonPath("$.run.reason").value("The documentation could not be fetched"))
                .andExpect(jsonPath("$.run.retryAt").value("2026-03-26T09:25:00Z"));
    }

    @Test
    void reportsAProviderOutageWithItsRetryTime() throws Exception {
        tickets.add(withRow(1, "2026-03-11T10:00:00Z", null));
        givenRun(
                StartResult.HELD_OFF,
                new DocAnalysisRunState(null, new StopReason.ProviderOutage(NOW.plusSeconds(600))));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("provider_outage"))
                .andExpect(jsonPath("$.run.retryAt").value("2026-03-26T09:25:00Z"));
    }

    @Test
    void reportsAProviderThatRejectsEveryRequestWithItsRetryTime() throws Exception {
        tickets.add(withRow(1, "2026-03-11T10:00:00Z", null));
        givenRun(
                StartResult.HELD_OFF,
                new DocAnalysisRunState(null, new StopReason.ProviderRejecting(NOW.plusSeconds(600))));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("provider_rejecting"))
                .andExpect(jsonPath("$.run.retryAt").value("2026-03-26T09:25:00Z"))
                .andExpect(jsonPath("$.run.reason").doesNotExist());
    }

    @Test
    void reportsIdleWhileHeldOffWhenEveryTicketOfTheWindowHasACurrentResult() throws Exception {
        // A held-off start does not look for due tickets, so the window's own rows tell.
        tickets.add(classified(1, "2026-03-11T10:00:00Z", DocClassification.CORRECT, List.of(KEYS_PAGE), "access"));
        givenRun(
                StartResult.HELD_OFF,
                new DocAnalysisRunState(null, new StopReason.ProviderOutage(NOW.plusSeconds(600))));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"run\":{\"state\":\"idle\"}}", JsonCompareMode.LENIENT));
    }

    @Test
    void reportsIdleAtTheDailyLimitWhenEveryTicketOfTheWindowHasACurrentResult() throws Exception {
        tickets.add(classified(1, "2026-03-11T10:00:00Z", DocClassification.MISSING, List.of(), null));
        givenRun(StartResult.DAILY_LIMIT_REACHED, new DocAnalysisRunState(null, new StopReason.DailyLimitReached()));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("idle"));
    }

    @Test
    void marksResultsMadeAgainstAnotherDocumentationVersion() throws Exception {
        givenTheExampleWindow();

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.docsChanged").value(1))
                .andExpect(jsonPath("$.results[0].ticketId").value("1"))
                .andExpect(jsonPath("$.results[0].docsChanged").value(true))
                .andExpect(jsonPath("$.results[1].docsChanged").value(false));
    }

    @Test
    void marksNoResultWhenTheSourceHoldsNothingToCompareWith() throws Exception {
        givenTheExampleWindow();
        source.status(null);

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.docsChanged").value(0))
                .andExpect(jsonPath("$.results[0].docsChanged").value(false));
    }

    @Test
    void sanitisesStoredModelTextAgainWithTheCurrentPatterns() throws Exception {
        // Saved before the email pattern was configured: the stored text still holds the address.
        tickets.add(withRow(
                1,
                "2026-03-11T10:00:00Z",
                new DocAnalysis.Result(
                        new TicketId(1),
                        PROMPT_ID,
                        DocClassification.MISSING,
                        "github",
                        "commit-b",
                        "Why can user@example.com not deploy?",
                        "Support asked user@example.com to retry.",
                        List.of("user@example.com", "deploys"),
                        List.of(),
                        List.of(),
                        null,
                        "Why user@example.com cannot deploy",
                        null,
                        "No page covers what user@example.com asked.",
                        "test-model",
                        Instant.parse("2026-03-25T08:00:00Z"))));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].question").value("Why can not deploy?"))
                .andExpect(jsonPath("$.results[0].answerSummary").value("Support asked to retry."))
                .andExpect(jsonPath("$.results[0].tags.length()").value(1))
                .andExpect(jsonPath("$.results[0].tags[0]").value("deploys"))
                .andExpect(jsonPath("$.results[0].gapTitle").value("Why cannot deploy"))
                .andExpect(jsonPath("$.results[0].rationale").value("No page covers what asked."));
    }

    @Test
    void reportsASlackOutageWithItsRetryTime() throws Exception {
        tickets.add(withRow(1, "2026-03-11T10:00:00Z", null));
        givenRun(StartResult.HELD_OFF, new DocAnalysisRunState(null, new StopReason.SlackOutage(NOW.plusSeconds(600))));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("slack_outage"))
                .andExpect(jsonPath("$.run.retryAt").value("2026-03-26T09:25:00Z"));
    }

    @Test
    void reportsARunThatFailedWithItsRetryTime() throws Exception {
        givenRun(StartResult.STARTED, new DocAnalysisRunState(null, new StopReason.Failed(NOW.plusSeconds(600))));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("failed"))
                .andExpect(jsonPath("$.run.retryAt").value("2026-03-26T09:25:00Z"));
    }

    @Test
    void reportsNoPromptInUseWithEveryTicketNotYetClassified() throws Exception {
        tickets.add(classified(1, "2026-03-11T10:00:00Z", DocClassification.CORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(withRow(2, "2026-03-12T10:00:00Z", null));
        when(runService.start(any(), any()))
                .thenThrow(new AnalysisPromptLoadException(
                        "No documentation classification prompt version is marked as in use"));

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.state").value("no_prompt"))
                .andExpect(jsonPath("$.counts.total").value(2))
                .andExpect(jsonPath("$.counts.unclassified").value(2))
                .andExpect(jsonPath("$.results").isEmpty())
                .andExpect(jsonPath("$.documentation.version").value("commit-b"));
    }

    @Test
    void omitsTheDocumentationWhenTheSourceHoldsNothingYet() throws Exception {
        source.status(null);

        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentation").doesNotExist());
    }

    @Test
    void rejectsAWindowThatEndsBeforeItStarts() throws Exception {
        mockMvc.perform(get("/documentation-analysis?from=2026-03-23&to=2026-03-10")
                        .with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_WINDOW_INVALID"));

        verify(runService, never()).start(any(), any());
    }

    @Test
    void acceptsAWindowOfExactlyTheMaximumWidth() throws Exception {
        mockMvc.perform(get("/documentation-analysis?from=2025-01-01&to=2025-04-02")
                        .with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk());

        verify(runService).start(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 4, 2));
    }

    @Test
    void rejectsAWindowOneDayWiderThanTheMaximumWithoutStartingARun() throws Exception {
        mockMvc.perform(get("/documentation-analysis?from=2025-01-01&to=2025-04-03")
                        .with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_WINDOW_INVALID"))
                .andExpect(jsonPath("$.detail").value("The window must not exceed 92 days (about one quarter)"));

        verify(runService, never()).start(any(), any());
    }

    @Test
    void acceptsAWindowThatEndsToday() throws Exception {
        mockMvc.perform(get("/documentation-analysis?from=2026-03-20&to=2026-03-26")
                        .with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isOk());

        verify(runService).start(LocalDate.of(2026, 3, 20), LocalDate.of(2026, 3, 26));
    }

    @Test
    void rejectsAWindowThatEndsAfterTodayWithoutStartingARun() throws Exception {
        mockMvc.perform(get("/documentation-analysis?from=2026-03-20&to=2026-03-27")
                        .with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_WINDOW_INVALID"))
                .andExpect(jsonPath("$.detail").value("'to' (2026-03-27) must not be after today (2026-03-26)"));

        verify(runService, never()).start(any(), any());
    }

    @Test
    void rejectsFarOffDatesAsAnInvalidWindowRatherThanAServerError() throws Exception {
        // Each is {from, to}; an empty one is left out.
        for (List<String> window : List.of(
                List.of("", "+999999999-12-31"),
                List.of("-999999999-01-01", "-999999999-01-14"),
                List.of("", "-999999999-01-01"),
                List.of("1999-12-31", "2000-01-13"))) {
            MockHttpServletRequestBuilder request =
                    get("/documentation-analysis").with(authentication(authTokenWithRoles(Role.USER, Role.LEADERSHIP)));
            if (!window.get(0).isEmpty()) {
                request.param("from", window.get(0));
            }
            request.param("to", window.get(1));
            mockMvc.perform(request)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("DOCUMENTATION_ANALYSIS_WINDOW_INVALID"));
        }

        verify(runService, never()).start(any(), any());
    }

    @Test
    void forbidsAuthenticatedUsersWithoutLeadershipOrSupportEngineerWithoutStartingARun() throws Exception {
        mockMvc.perform(get(WINDOW).with(authentication(authTokenWithRoles(Role.USER))))
                .andExpect(status().isForbidden());
        mockMvc.perform(head(WINDOW).with(authentication(authTokenWithRoles(Role.USER))))
                .andExpect(status().isForbidden());

        verify(runService, never()).start(any(), any());
    }

    @Test
    void rejectsUnauthenticatedRequests() throws Exception {
        mockMvc.perform(get(WINDOW)).andExpect(status().isUnauthorized());

        verify(runService, never()).start(any(), any());
    }

    private void givenRun(StartResult started, DocAnalysisRunState state) {
        when(runService.start(any(), any())).thenReturn(started);
        when(runService.state()).thenReturn(state);
    }

    private void givenTheExampleWindow() {
        tickets.add(withRow(
                1,
                "2026-03-11T10:00:00Z",
                new DocAnalysis.Result(
                        new TicketId(1),
                        PROMPT_ID,
                        DocClassification.INCORRECT,
                        "github",
                        "commit-a",
                        "How do I rotate a deploy key?",
                        "Support said only the platform team can rotate keys.",
                        List.of("deploy-key"),
                        List.of("access"),
                        List.of(KEYS_PAGE),
                        null,
                        null,
                        "To rotate a key, run the rotate command.",
                        "The page says tenants rotate keys; support said they cannot.",
                        "test-model",
                        Instant.parse("2026-03-24T08:00:00Z"))));
        tickets.add(classified(2, "2026-03-12T10:00:00Z", DocClassification.MISSING, List.of(), null));
        tickets.add(classified(3, "2026-03-13T10:00:00Z", DocClassification.CORRECT, List.of(KEYS_PAGE), "access"));
        tickets.add(missing(
                4, "2026-03-14T10:00:00Z", "builds", List.of(BUILDS_PAGE), BUILDS_PAGE, "Caching build dependencies"));
        tickets.add(classified(5, "2026-03-15T10:00:00Z", DocClassification.NOT_APPLICABLE, List.of(), null));
        tickets.add(withRow(
                6,
                "2026-03-16T10:00:00Z",
                new DocAnalysis.FailedAttempt(new TicketId(6), PROMPT_ID, NOW, "quote_not_found", 1, true)));
        tickets.add(withRow(7, "2026-03-17T10:00:00Z", resultUnder("older-prompt", 7)));
        tickets.add(withRow(8, "2026-03-18T10:00:00Z", null));
    }

    private static WindowTicket missing(long id, String raisedAt, @Nullable String area, @Nullable String gapPage) {
        return missing(id, raisedAt, area, List.of(), gapPage, null);
    }

    private static WindowTicket missing(
            long id,
            String raisedAt,
            @Nullable String area,
            List<String> docPaths,
            @Nullable String gapPage,
            @Nullable String gapTitle) {
        return withRow(
                id,
                raisedAt,
                new DocAnalysis.Result(
                        new TicketId(id),
                        PROMPT_ID,
                        DocClassification.MISSING,
                        "github",
                        "commit-b",
                        "Question " + id + "?",
                        null,
                        List.of(),
                        area == null ? List.of() : List.of(area),
                        docPaths,
                        gapPage,
                        gapTitle,
                        null,
                        "Rationale " + id + ".",
                        "test-model",
                        Instant.parse("2026-03-25T08:00:00Z")));
    }

    private static WindowTicket classified(
            long id, String raisedAt, DocClassification classification, List<String> docPaths, @Nullable String area) {
        boolean cites = classification == DocClassification.CORRECT || classification == DocClassification.INCORRECT;
        return withRow(
                id,
                raisedAt,
                new DocAnalysis.Result(
                        new TicketId(id),
                        PROMPT_ID,
                        classification,
                        "github",
                        "commit-b",
                        "Question " + id + "?",
                        null,
                        List.of(),
                        area == null ? List.of() : List.of(area),
                        docPaths,
                        null,
                        null,
                        cites ? "Quoted passage " + id + "." : null,
                        "Rationale " + id + ".",
                        "test-model",
                        Instant.parse("2026-03-25T08:00:00Z")));
    }

    private static DocAnalysis.Result resultUnder(String promptId, long id) {
        return new DocAnalysis.Result(
                new TicketId(id),
                promptId,
                DocClassification.CORRECT,
                "github",
                "commit-a",
                "Stale question?",
                null,
                List.of(),
                List.of("access"),
                List.of(KEYS_PAGE),
                null,
                null,
                "Stale passage.",
                "Stale rationale.",
                "test-model",
                Instant.parse("2026-03-20T08:00:00Z"));
    }

    private static WindowTicket withRow(long id, String raisedAt, @Nullable DocAnalysis row) {
        return new WindowTicket(new TicketId(id), CHANNEL, "171000000" + id + ".000100", Instant.parse(raisedAt), row);
    }

    private static JwtAuthenticationToken authTokenWithRoles(Role... roles) {
        var principal = new UserPrincipal(
                "user@example.com",
                "Test User",
                ImmutableList.of(new Team("Test Tenant", "test-tenant", ImmutableList.of(TeamType.TENANT))),
                ImmutableList.copyOf(roles));
        return new JwtAuthenticationToken(principal, "test-token");
    }

    private static final String EXAMPLE_RESPONSE = """
            {
              "from": "2026-03-10",
              "to": "2026-03-23",
              "contextMode": "stub",
              "counts": {
                "total": 8,
                "correct": 1,
                "missing": 2,
                "incorrect": 1,
                "notApplicable": 1,
                "unclassified": 3,
                "failed": 1,
                "undetermined": 0,
                "docsChanged": 1
              },
              "areas": [
                {"area": "access", "total": 2, "correct": 1, "missing": 0, "incorrect": 1, "notApplicable": 0},
                {"area": "builds", "total": 1, "correct": 0, "missing": 1, "incorrect": 0, "notApplicable": 0},
                {"total": 2, "correct": 0, "missing": 1, "incorrect": 0, "notApplicable": 1}
              ],
              "citedPages": [
                {"page": "guides/keys.md", "count": 2, "correct": 1, "incorrect": 1, "ticketIds": ["1", "3"]}
              ],
              "missingByArea": [
                {"area": "builds", "count": 1, "ticketIds": ["4"]},
                {"count": 1, "ticketIds": ["2"]}
              ],
              "gaps": [
                {"kind": "missing", "page": "guides/builds.md", "count": 1, "ticketIds": ["4"]},
                {"kind": "incorrect", "page": "guides/keys.md", "count": 1, "ticketIds": ["1"]},
                {"kind": "missing", "count": 1, "ticketIds": ["2"]}
              ],
              "results": [
                {
                  "ticketId": "1",
                  "channelId": "C123",
                  "queryTs": "1710000001.000100",
                  "raisedAt": "2026-03-11T10:00:00Z",
                  "classification": "incorrect",
                  "question": "How do I rotate a deploy key?",
                  "answerSummary": "Support said only the platform team can rotate keys.",
                  "tags": ["deploy-key"],
                  "docPaths": ["guides/keys.md"],
                  "evidenceQuote": "To rotate a key, run the rotate command.",
                  "rationale": "The page says tenants rotate keys; support said they cannot.",
                  "area": "access",
                  "areas": ["access"],
                  "docsVersion": "commit-a",
                  "docsChanged": true,
                  "analysedAt": "2026-03-24T08:00:00Z"
                },
                {
                  "ticketId": "4",
                  "channelId": "C123",
                  "queryTs": "1710000004.000100",
                  "raisedAt": "2026-03-14T10:00:00Z",
                  "classification": "missing",
                  "question": "Question 4?",
                  "tags": [],
                  "docPaths": ["guides/builds.md"],
                  "gapPage": "guides/builds.md",
                  "gapTitle": "Caching build dependencies",
                  "rationale": "Rationale 4.",
                  "area": "builds",
                  "areas": ["builds"],
                  "docsVersion": "commit-b",
                  "docsChanged": false,
                  "analysedAt": "2026-03-25T08:00:00Z"
                },
                {
                  "ticketId": "2",
                  "channelId": "C123",
                  "queryTs": "1710000002.000100",
                  "raisedAt": "2026-03-12T10:00:00Z",
                  "classification": "missing",
                  "question": "Question 2?",
                  "tags": [],
                  "docPaths": [],
                  "rationale": "Rationale 2.",
                  "areas": [],
                  "docsVersion": "commit-b",
                  "docsChanged": false,
                  "analysedAt": "2026-03-25T08:00:00Z"
                },
                {
                  "ticketId": "3",
                  "channelId": "C123",
                  "queryTs": "1710000003.000100",
                  "raisedAt": "2026-03-13T10:00:00Z",
                  "classification": "correct",
                  "question": "Question 3?",
                  "tags": [],
                  "docPaths": ["guides/keys.md"],
                  "evidenceQuote": "Quoted passage 3.",
                  "rationale": "Rationale 3.",
                  "area": "access",
                  "areas": ["access"],
                  "docsVersion": "commit-b",
                  "docsChanged": false,
                  "analysedAt": "2026-03-25T08:00:00Z"
                },
                {
                  "ticketId": "5",
                  "channelId": "C123",
                  "queryTs": "1710000005.000100",
                  "raisedAt": "2026-03-15T10:00:00Z",
                  "classification": "not_applicable",
                  "question": "Question 5?",
                  "tags": [],
                  "docPaths": [],
                  "rationale": "Rationale 5.",
                  "areas": [],
                  "docsVersion": "commit-b",
                  "docsChanged": false,
                  "analysedAt": "2026-03-25T08:00:00Z"
                }
              ],
              "run": {
                "state": "running",
                "progress": {"from": "2026-03-10", "to": "2026-03-23", "done": 2, "total": 3}
              },
              "documentation": {"version": "commit-b", "refreshedAt": "2026-03-26T06:00:00Z"}
            }
            """;
}
