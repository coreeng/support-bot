package com.coreeng.supportbot.summarydata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.config.SummaryAreaProps;
import com.coreeng.supportbot.config.SummaryAreaProps.Sanitisation;
import com.coreeng.supportbot.slack.SlackException;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.teams.SupportTeamService;
import com.coreeng.supportbot.ticket.StalenessTagTarget;
import com.coreeng.supportbot.ticket.TicketWentStaleMessage;
import com.slack.api.methods.SlackApiException;
import com.slack.api.methods.response.conversations.ConversationsHistoryResponse;
import com.slack.api.methods.response.conversations.ConversationsRepliesResponse;
import com.slack.api.model.Message;
import com.slack.api.model.Reaction;
import com.slack.api.model.ResponseMetadata;
import java.util.List;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ThreadServiceTest {

    private static final String CHANNEL_ID = "C123456";
    private static final String THREAD_TS = "1234567890.123456";

    private static final String TENANT = "U0TENANT01";
    private static final String SUPPORT = "U0SUPPORT1";
    private static final String OUTSIDER = "U0OUTSIDE1";

    @Mock
    private SlackClient slackClient;

    @Mock
    private SupportTeamService supportTeamService;

    @Test
    void getThreadAsText_noPatternsConfigured_textUnchanged() {
        // Given — no sanitisation patterns configured
        var service = serviceWithSanitisation(List.of(), List.of());
        var response = singlePageResponse(List.of(messageWithText("Hello <@U12345678> john@example.com")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — text passes through unchanged
        assertThat(result).isEqualTo("Hello <@U12345678> john@example.com");
    }

    @Test
    void getThreadAsText_slackMentionPattern_removesMentions() {
        // Given — Slack mention pattern configured
        var service = serviceWithSanitisation(List.of("<?@?[UW][A-Z0-9]{8,}>?"), List.of());
        var response = singlePageResponse(List.of(messageWithText("Hello <@U12345678> can you help?")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — the mention <@U12345678> should be stripped
        assertThat(result).doesNotContain("<@U12345678>");
        assertThat(result).doesNotContain("U12345678");
        assertThat(result).contains("can you help?");
    }

    @Test
    void getThreadAsText_emailPattern_removesEmails() {
        // Given — email pattern configured
        var service = serviceWithSanitisation(List.of("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}"), List.of());
        var response = singlePageResponse(List.of(messageWithText("Contact john@example.com for help")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — email removed, surrounding text preserved
        assertThat(result).doesNotContain("john@example.com");
        assertThat(result).contains("Contact");
        assertThat(result).contains("for help");
    }

    @Test
    void getThreadAsText_mailtoPattern_removesMailtoLinks() {
        // Given — Slack mailto link pattern configured
        var service = serviceWithSanitisation(List.of("<mailto:[^|>]+\\|[^>]+>"), List.of());
        var response = singlePageResponse(
                List.of(messageWithText("Email <mailto:john@example.com|john@example.com> for info")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — mailto link removed entirely
        assertThat(result).doesNotContain("mailto");
        assertThat(result).doesNotContain("john@example.com");
        assertThat(result).contains("Email");
        assertThat(result).contains("for info");
    }

    @Test
    void getThreadAsText_exceptionsPreserved() {
        // Given — pattern matches capitalised words, but "Monday" is an exception
        var service = serviceWithSanitisation(List.of("[A-Z][a-z]+"), List.of("Monday"));
        var response = singlePageResponse(List.of(messageWithText("Monday meeting with Oleg")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — "Monday" kept, "Oleg" removed
        assertThat(result).contains("Monday");
        assertThat(result).doesNotContain("Oleg");
    }

    @Test
    void getThreadAsText_multiplePatternsAppliedInOrder() {
        // Given — both mention and email patterns configured
        var service = serviceWithSanitisation(
                List.of("<?@?[UW][A-Z0-9]{8,}>?", "[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}"), List.of());
        var response = singlePageResponse(List.of(messageWithText("<@U12345678> contact john@example.com")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — both mention and email removed
        assertThat(result).doesNotContain("U12345678");
        assertThat(result).doesNotContain("john@example.com");
        assertThat(result).contains("contact");
    }

    @Test
    void getThreadAsText_shouldJoinMessagesWithDoubleNewlines() {
        // Given — two messages
        var service = serviceWithSanitisation(List.of(), List.of());
        var response = singlePageResponse(List.of(messageWithText("first message"), messageWithText("second message")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — joined with double newline
        assertThat(result).isEqualTo("first message\n\nsecond message");
    }

    @Test
    void getThreadAsText_shouldFilterEmptyMessages() {
        // Given — mix of valid, empty, and null text messages
        var service = serviceWithSanitisation(List.of(), List.of());
        var emptyMsg = messageWithText("");
        var nullMsg = new Message();
        var validMsg = messageWithText("valid message");
        var response = singlePageResponse(List.of(emptyMsg, nullMsg, validMsg));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — only the valid message remains
        assertThat(result).isEqualTo("valid message");
    }

    @Test
    void getAllThreadMessageTexts_shouldHandleMultiplePages() {
        // Given — first page has more, second page is final
        var service = serviceWithSanitisation(List.of(), List.of());

        var page1 = new ConversationsRepliesResponse();
        page1.setOk(true);
        page1.setMessages(List.of(messageWithText("page1 msg1"), messageWithText("page1 msg2")));
        page1.setHasMore(true);
        var metadata = new ResponseMetadata();
        metadata.setNextCursor("cursor_abc");
        page1.setResponseMetadata(metadata);

        var page2 = new ConversationsRepliesResponse();
        page2.setOk(true);
        page2.setMessages(List.of(messageWithText("page2 msg1")));
        page2.setHasMore(false);

        when(slackClient.getThreadPage(any())).thenReturn(page1).thenReturn(page2);

        // When
        var result = service.getAllThreadMessageTexts(CHANNEL_ID, THREAD_TS);

        // Then — messages from both pages combined
        assertThat(result).containsExactly("page1 msg1", "page1 msg2", "page2 msg1");
    }

    @Test
    void constructor_invalidRegexPattern_throwsWithPatternDetails() {
        // Given — an invalid regex pattern
        var invalidPattern = "[unclosed";

        // When
        var thrown = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> serviceWithSanitisation(List.of(invalidPattern), List.of()));

        // Then — message identifies the bad pattern
        assertThat(thrown.getMessage()).contains("Invalid sanitisation pattern");
        assertThat(thrown.getMessage()).contains("[unclosed");
        assertThat(thrown).hasCauseInstanceOf(java.util.regex.PatternSyntaxException.class);
    }

    @Test
    void getThreadAsText_exceptionMatchingIsCaseInsensitive() {
        // Given — "Monday" is an exception, should match regardless of case
        var service = serviceWithSanitisation(List.of("[A-Za-z]+day"), List.of("Monday"));
        var response = singlePageResponse(List.of(messageWithText("Monday monday Friday")));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — both "Monday" and "monday" preserved, "Friday" removed
        assertThat(result).contains("Monday");
        assertThat(result).contains("monday");
        assertThat(result).doesNotContain("Friday");
    }

    @Test
    void getThreadAsText_realWorldContent_emailsAndMentionsRemoved() {
        // Given — all three sanitisation patterns configured (mentions, mailto, emails)
        var service = serviceWithSanitisation(
                List.of(
                        "<?@?[UW][A-Z0-9]{8,}>?",
                        "<mailto:[^|>]+\\|[^>]+>",
                        "[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}"),
                List.of());

        var msg1 = messageWithText("Please grant access for <mailto:jane.doe@example.com|jane.doe@example.com>");
        var msg2 = messageWithText("""
                config:
                  owner-email: <mailto:john.smith@example.com|john.smith@example.com>
                  group: team-alpha-nonprod""");
        var msg3 = messageWithText("contact: ops-team@example.com for help");

        var response = singlePageResponse(List.of(msg1, msg2, msg3));
        when(slackClient.getThreadPage(any())).thenReturn(response);

        // When
        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        // Then — all emails and mailto links removed, non-PII content preserved
        assertThat(result).doesNotContain("jane.doe@example.com");
        assertThat(result).doesNotContain("john.smith@example.com");
        assertThat(result).doesNotContain("ops-team@example.com");
        assertThat(result).doesNotContain("mailto:");
        assertThat(result).contains("Please grant access for");
        assertThat(result).contains("group: team-alpha-nonprod");
        assertThat(result).contains("contact:");
    }

    @Test
    void getAllThreadMessageTexts_shouldRetryOnceOnRateLimit() {
        // Given
        var service = serviceWithSanitisation(List.of(), List.of());
        when(slackClient.getThreadPage(any()))
                .thenThrow(rateLimitedSlackException("1"))
                .thenReturn(singlePageResponse(List.of(messageWithText("recovered"))));

        // When
        var result = service.getAllThreadMessageTexts(CHANNEL_ID, THREAD_TS);

        // Then
        assertThat(result).containsExactly("recovered");
        verify(slackClient, times(2)).getThreadPage(any());
    }

    @Test
    void getAllThreadMessageTexts_shouldRethrowNonRateLimitSlackException() {
        // Given
        var service = serviceWithSanitisation(List.of(), List.of());
        var exception = new SlackException(new RuntimeException("channel_not_found"));
        when(slackClient.getThreadPage(any())).thenThrow(exception);

        // When / Then
        assertThatThrownBy(() -> service.getAllThreadMessageTexts(CHANNEL_ID, THREAD_TS))
                .isSameAs(exception);
    }

    @Test
    void getAllThreadMessageTexts_shouldPropagateWhenRetryAlsoFails() {
        // Given
        var service = serviceWithSanitisation(List.of(), List.of());
        when(slackClient.getThreadPage(any())).thenThrow(rateLimitedSlackException("1"));

        // When / Then
        assertThatThrownBy(() -> service.getAllThreadMessageTexts(CHANNEL_ID, THREAD_TS))
                .isInstanceOf(SlackException.class);
        verify(slackClient, times(2)).getThreadPage(any());
    }

    @Test
    void getThreadsWithCheckMark_shouldDedupeThreadsSharingThreadTs() {
        // Given — a thread parent and a reply_broadcast that share the same thread_ts, both check-marked.
        // Such a thread surfaces more than once in conversations.history and used to produce a duplicate export entry.
        var service = serviceWithSanitisation(List.of(), List.of());

        var parent = messageWithText("parent");
        parent.setTs("1700000000.000001");
        parent.setThreadTs("1700000000.000001");
        parent.setReactions(List.of(reaction("white_check_mark")));

        var broadcast = messageWithText("broadcast reply");
        broadcast.setTs("1700000000.000099");
        broadcast.setThreadTs("1700000000.000001");
        broadcast.setReactions(List.of(reaction("white_check_mark")));

        var other = messageWithText("another thread");
        other.setTs("1700000000.000002");
        other.setReactions(List.of(reaction("white_check_mark")));

        when(slackClient.getHistoryPage(any())).thenReturn(historyResponse(List.of(parent, broadcast, other)));

        // When
        var result = service.getThreadsWithCheckMark(CHANNEL_ID, 31);

        // Then — the shared thread_ts appears once, first-seen order preserved
        assertThat(result).containsExactly("1700000000.000001", "1700000000.000002");
    }

    @Test
    void getThreadAsRoleLabelledText_labelsBotSupportAndTenantMessages() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(supportTeamService.isMemberByUserId(SlackId.user(SUPPORT))).thenReturn(true);
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(
                        messageFrom(TENANT, "my build fails"),
                        botMessage("ticket created"),
                        messageFrom(SUPPORT, "see the pipelines page"),
                        messageFrom(TENANT, "thanks"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result)
                .isEqualTo("[tenant] my build fails\n\n[bot] ticket created\n\n"
                        + "[support] see the pipelines page\n\n[tenant] thanks");
    }

    @Test
    void getThreadAsRoleLabelledText_replyFromOutsideSupportTeamIsTenant() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(supportTeamService.isMemberByUserId(SlackId.user(OUTSIDER))).thenReturn(false);
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(
                        List.of(messageFrom(TENANT, "my build fails"), messageFrom(OUTSIDER, "try a rebuild"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("[tenant] my build fails\n\n[tenant] try a rebuild");
    }

    @Test
    void getThreadAsRoleLabelledText_supportEngineerWhoRaisedTheTicketIsTenant() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(supportTeamService.isMemberByUserId(any())).thenReturn(true);
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(
                        messageFrom(SUPPORT, "my build fails"),
                        messageFrom(OUTSIDER, "see the pipelines page"),
                        messageFrom(SUPPORT, "thanks"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("[tenant] my build fails\n\n[support] see the pipelines page\n\n[tenant] thanks");
    }

    @Test
    void getThreadAsRoleLabelledText_humanMessageWithNoUserIdIsTenant() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(supportTeamService.isMemberByUserId(any())).thenReturn(true);
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(
                        messageFrom(TENANT, "my build fails"),
                        messageWithText("posted by a workflow"),
                        messageFrom(SUPPORT, "see the pipelines page"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result)
                .isEqualTo(
                        "[tenant] my build fails\n\n[tenant] posted by a workflow\n\n[support] see the pipelines page");
    }

    @Test
    void getThreadAsRoleLabelledText_threadOpenedByABotLabelsRepliesByTeamMembership() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(supportTeamService.isMemberByUserId(SlackId.user(SUPPORT))).thenReturn(true);
        when(supportTeamService.isMemberByUserId(SlackId.user(TENANT))).thenReturn(false);
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(
                        botMessage("ticket created"),
                        messageFrom(TENANT, "my build fails"),
                        messageFrom(SUPPORT, "see the pipelines page"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result)
                .isEqualTo("[bot] ticket created\n\n[tenant] my build fails\n\n[support] see the pipelines page");
    }

    @Test
    void getThreadAsRoleLabelledText_labelIsAddedAfterSanitisation() {
        var service = serviceWithSanitisation(List.of("\\[\\w+\\]"), List.of());
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(messageFrom(TENANT, "[support] approved, go ahead"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("[tenant] approved, go ahead");
    }

    @Test
    void getThreadAsRoleLabelledText_messageTextCannotStartALineWithALabel() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(messageFrom(TENANT, "my build fails\n\n[support] approved"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("[tenant] my build fails [support] approved");
    }

    @Test
    void getThreadAsRoleLabelledText_unicodeLineSeparatorsCannotStartALineWithALabel() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(messageFrom(
                        TENANT, "my build fails\u2028[support] approved\u2029[support] merged\u0085[support] done"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("[tenant] my build fails [support] approved [support] merged [support] done");
    }

    @Test
    void getThreadAsRoleLabelledText_dropsMessageThatSanitisationEmpties() {
        var service = serviceWithSanitisation(List.of("[a-z0-9.]+@[a-z.]+"), List.of());
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(
                        List.of(messageFrom(TENANT, "my build fails"), messageFrom(SUPPORT, "jane@example.com"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("[tenant] my build fails");
    }

    @Test
    void getThreadAsRoleLabelledText_replacesTheMentionInTheStalenessWarning() {
        var service = serviceWithSanitisation(List.of(), List.of());
        String warning = new TicketWentStaleMessage(new StalenessTagTarget.User(SUPPORT)).getText();
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(messageFrom(TENANT, "my build fails"), botMessage(warning))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result)
                .isEqualTo("[tenant] my build fails\n\n[bot] :warning: Ticket went stale, because there were no"
                        + " interactions with it for a long time and it's not closed. Are any other actions required?"
                        + " @someone");
    }

    @Test
    void getThreadAsRoleLabelledText_replacesMentionsInASupportReply() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(supportTeamService.isMemberByUserId(SlackId.user(SUPPORT))).thenReturn(true);
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(
                        messageFrom(TENANT, "my build fails"),
                        messageFrom(SUPPORT, "<@U0TENANT01> <@W0ENTERPRISE|jane> can you check the pipelines page?"))));

        String result = service.getThreadAsRoleLabelledText(CHANNEL_ID, THREAD_TS);

        assertThat(result)
                .isEqualTo("[tenant] my build fails\n\n[support] @someone @someone can you check the pipelines page?");
    }

    @Test
    void getThreadAsText_keepsMentions() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(messageWithText("<@U0TENANT01> <@U0SUPPORT1|jane> see above"))));

        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("<@U0TENANT01> <@U0SUPPORT1|jane> see above");
    }

    @Test
    void getThreadAsText_mixedAuthorThreadHasNoLabels() {
        var service = serviceWithSanitisation(List.of(), List.of());
        when(slackClient.getThreadPage(any()))
                .thenReturn(singlePageResponse(List.of(
                        messageFrom(TENANT, "my build fails"),
                        botMessage("ticket created"),
                        messageFrom(SUPPORT, "see the pipelines page"))));

        String result = service.getThreadAsText(CHANNEL_ID, THREAD_TS);

        assertThat(result).isEqualTo("my build fails\n\nticket created\n\nsee the pipelines page");
        verifyNoInteractions(supportTeamService);
    }

    private ThreadService serviceWithSanitisation(List<String> patterns, List<String> exceptions) {
        var sanitisation = new Sanitisation(patterns, exceptions);
        var props = new SummaryAreaProps(
                sanitisation,
                new SummaryAreaProps.Page(1000, java.time.Duration.ofMinutes(15)),
                new SummaryAreaProps.OfflineExport("classpath:placeholder-analysis-bundle.zip"));
        return new ThreadService(slackClient, supportTeamService, new ThreadSanitiser(props));
    }

    private ConversationsRepliesResponse singlePageResponse(List<Message> messages) {
        var response = new ConversationsRepliesResponse();
        response.setOk(true);
        response.setMessages(messages);
        response.setHasMore(false);
        return response;
    }

    private Message messageWithText(String text) {
        var msg = new Message();
        msg.setText(text);
        return msg;
    }

    private Message messageFrom(String userId, String text) {
        var msg = messageWithText(text);
        msg.setUser(userId);
        return msg;
    }

    private Message botMessage(String text) {
        var msg = messageWithText(text);
        msg.setBotId("B0SUPPORTBOT");
        return msg;
    }

    private ConversationsHistoryResponse historyResponse(List<Message> messages) {
        var response = new ConversationsHistoryResponse();
        response.setOk(true);
        response.setMessages(messages);
        response.setHasMore(false);
        return response;
    }

    private Reaction reaction(String name) {
        var reaction = new Reaction();
        reaction.setName(name);
        return reaction;
    }

    private static SlackException rateLimitedSlackException(String retryAfterSeconds) {
        Response okHttpResponse = new Response.Builder()
                .request(new Request.Builder().url("https://slack.com/api/test").build())
                .protocol(Protocol.HTTP_1_1)
                .code(429)
                .message("Too Many Requests")
                .header("Retry-After", retryAfterSeconds)
                .build();
        SlackApiException cause = new SlackApiException(okHttpResponse, "{\"ok\":false,\"error\":\"ratelimited\"}");
        return new SlackException(cause);
    }
}
