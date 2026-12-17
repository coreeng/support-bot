package com.coreeng.supportbot.testkit;

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.JSON;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.http.FormParameter;
import com.github.tomakehurst.wiremock.matching.AnythingPattern;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.google.common.collect.ImmutableList;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.Builder;
import lombok.Getter;
import org.apache.commons.text.StringSubstitutor;

@Builder
@Getter
public class TicketMessage {
    public static final String FULL_SUMMARY_BUTTON_ACTION_ID = "ticket-summary-view";
    public static final String ESCALATE_BUTTON_ACTION_ID = "ticket-escalate";
    public static final String LINK_ISSUES_BUTTON_ACTION_ID = "ticket-link-issues";

    private final long ticketId;
    private final String channelId;
    private final MessageTs ts;
    private final MessageTs queryTs;
    private final Ticket.Status status;
    private final Instant statusChangedAt;

    public void assertMatches(SupportBotClient.TicketResponse response) {
        assertThat(ticketId).isEqualTo(response.id());
        assertThat(channelId).isEqualTo(response.channelId());
        assertThat(ts).isEqualTo(response.formMessage().ts());
        assertThat(queryTs).isEqualTo(response.query().ts());
        assertThat(status.code()).isEqualTo(response.status());
        assertThat(statusChangedAt).isEqualTo(response.logs().getLast().date().truncatedTo(ChronoUnit.SECONDS));
    }

    public static class Receiver implements StubWithResult.Receiver<TicketMessage> {
        private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
        private static final Pattern HEADER_REGEX = Pattern.compile("^Ticket Created: ID-(?<id>\\d+)$");
        private static final Pattern STATUS_REGEX = Pattern.compile(
                "^(?<status>Opened|Closed): <!date\\^(?<ts>[^\\^]+)\\^\\{date_short_pretty} at \\{time}\\|(?<tsString>[^>]+)>$");

        private final ImmutableList<SupportBotClient.IssueLink> expectedIssueLinks;

        public Receiver() {
            this(ImmutableList.of());
        }

        /** Expects the card's "Tracked in" line to list exactly these links, in order. */
        public Receiver(ImmutableList<SupportBotClient.IssueLink> expectedIssueLinks) {
            this.expectedIssueLinks = expectedIssueLinks;
        }

        @Override
        public MappingBuilder configureStub(MappingBuilder stubBuilder) {
            return stubBuilder
                    .withFormParam("text", new AnythingPattern())
                    .withFormParam("blocks", new AnythingPattern())
                    .withFormParam("attachments", new AnythingPattern())
                    .withFormParam("link_names", new AnythingPattern())
                    .withFormParam("mrkdwn", new AnythingPattern())
                    .withFormParam("unfurl_links", new AnythingPattern())
                    .withFormParam("unfurl_media", new AnythingPattern())
                    .withFormParam("reply_broadcast", new AnythingPattern());
        }

        @Override
        public TicketMessage assertAndExtractResult(ServeEvent servedStub) throws IOException {
            FormParameter textParam = servedStub.getRequest().formParameter("text");
            long ticketId = extractTicketIdFromText(textParam.firstValue());

            FormParameter blocksParam = servedStub.getRequest().formParameter("blocks");
            FormParameter attachmentsParam = servedStub.getRequest().formParameter("attachments");
            assertBlocks(blocksParam, ticketId);
            AttachmentView attachmentView = assertAttachmentsAndReturnView(attachmentsParam, ticketId);

            JsonNode responseBody =
                    OBJECT_MAPPER.readTree(servedStub.getResponse().getBody());
            String channelId = responseBody.get("channel").asText();
            MessageTs ts = MessageTs.fromTsString(responseBody.get("ts").asText());
            MessageTs threadTs = MessageTs.fromTsString(
                    responseBody.get("message").get("thread_ts").asText());

            return TicketMessage.builder()
                    .ticketId(ticketId)
                    .channelId(channelId)
                    .ts(ts)
                    .queryTs(threadTs)
                    .status(attachmentView.status())
                    .statusChangedAt(attachmentView.statusChangedAt())
                    .build();
        }

        public long extractTicketIdFromText(String text) {
            Matcher headerMatcher = HEADER_REGEX.matcher(text);
            assertThat(headerMatcher).matches();
            String ticketIdStr = headerMatcher.group("id");
            return Long.parseLong(ticketIdStr);
        }

        private AttachmentView assertAttachmentsAndReturnView(FormParameter attachmentsParam, long ticketId)
                throws JsonProcessingException {
            assertThat(attachmentsParam).isNotNull();
            assertThat(attachmentsParam.getValues()).hasSize(1);
            String attachmentsRaw = attachmentsParam.getValues().getFirst();
            JsonNode attachmentsJson = OBJECT_MAPPER.readTree(attachmentsRaw);

            // Check if the ticket is closed or opened based on the color
            String color = JsonPath.read(attachmentsRaw, "$[0].color");
            Ticket.Status expectedStatus = Ticket.Status.fromColor(color);

            // Build button elements dynamically based on ticket status
            String buttonElements = buildButtonElements(ticketId, expectedStatus);
            String issueLinksBlock = buildIssueLinksBlock();

            String expectedJson = StringSubstitutor.replace(
                    """
                 [
                   {
                     "fallback": "#{json-unit.ignore}",
                     "color": "${expectedColor}",
                     "blocks": [
                       {
                         "type": "divider"
                       },
                       {
                         "type": "section",
                         "text": {
                           "type": "mrkdwn",
                           "text": "#{json-unit.ignore}"
                         }
                       },${issueLinksBlock}
                       {
                         "type": "actions",
                         "elements": ${buttonElements}
                       },
                       {
                         "type": "context",
                         "elements": [
                           {
                             "type": "plain_text",
                             "text": ":pushpin: Options above supplied for Support engineers. Please ignore...",
                             "emoji": true
                           }
                         ]
                       }
                     ]
                   }
                ]""",
                    Map.of(
                            "expectedColor",
                            expectedStatus.colorHex(),
                            "buttonElements",
                            buttonElements,
                            "issueLinksBlock",
                            issueLinksBlock));

            assertThatJson(attachmentsJson).isEqualTo(expectedJson);

            String fallback = JsonPath.read(attachmentsRaw, "$[0].fallback");
            String messageHeader = JsonPath.read(attachmentsRaw, "$[0].blocks[1].text.text");

            Matcher statusMatcher = STATUS_REGEX.matcher(messageHeader);
            assertThat(statusMatcher).matches();
            assertThat(fallback).isEqualTo(messageHeader);
            String status = statusMatcher.group("status");
            String statusTs = statusMatcher.group("ts");
            String statusTsString = statusMatcher.group("tsString");

            assertThat(status).isEqualTo(expectedStatus.label());
            Instant statusChangedAt = Instant.ofEpochSecond(Long.parseLong(statusTs));
            assertThat(statusChangedAt.truncatedTo(ChronoUnit.MINUTES).toString())
                    .isEqualTo(statusTsString);
            return new AttachmentView(statusChangedAt, expectedStatus);
        }

        private void assertBlocks(FormParameter blocksParam, long ticketId) {
            assertThat(blocksParam).isNotNull();
            assertThat(blocksParam.getValues())
                    .hasSize(1)
                    .first()
                    .asInstanceOf(JSON)
                    .isEqualTo(String.format("""
                    [{"type":"section","text":{"type":"mrkdwn","text":"*Ticket Created*: `ID-%d`"}}]
                    """, ticketId));
        }

        private String buildButtonElements(long ticketId, Ticket.Status expectedStatus) {
            if (Ticket.Status.opened.equals(expectedStatus)) {
                // Opened ticket: both "Full Summary" and "Escalate" buttons
                return String.format("""
                    [
                      {
                        "type": "button",
                        "text": {
                          "type": "plain_text",
                          "text": "Full Summary"
                        },
                        "action_id": "ticket-summary-view",
                        "value": "{\\"ticketId\\":%d}"
                      },
                      {
                        "type": "button",
                        "text": {
                          "type": "plain_text",
                          "text": "Escalate"
                        },
                        "action_id": "ticket-escalate",
                        "value": "{\\"ticketId\\":%d}"
                      },
                      %s
                    ]""", ticketId, ticketId, linkIssuesButton(ticketId));
            } else {
                // Closed ticket: "Full Summary" and "Link Issues" buttons
                return String.format("""
                    [
                      {
                        "type": "button",
                        "text": {
                          "type": "plain_text",
                          "text": "Full Summary"
                        },
                        "action_id": "ticket-summary-view",
                        "value": "{\\"ticketId\\":%d}"
                      },
                      %s
                    ]""", ticketId, linkIssuesButton(ticketId));
            }
        }

        private static String linkIssuesButton(long ticketId) {
            return String.format("""
                {
                  "type": "button",
                  "text": {
                    "type": "plain_text",
                    "text": "Link Issues"
                  },
                  "action_id": "ticket-link-issues",
                  "value": "%d"
                }""", ticketId);
        }

        /** The optional "Tracked in" context block, with a trailing comma, or nothing when no links are expected. */
        private String buildIssueLinksBlock() throws JsonProcessingException {
            if (expectedIssueLinks.isEmpty()) {
                return "";
            }
            String text = ":link: Tracked in "
                    + expectedIssueLinks.stream()
                            .map(link -> "<" + link.url() + "|" + link.label() + ">")
                            .collect(Collectors.joining(" · "));
            return String.format("""

                       {
                         "type": "context",
                         "elements": [
                           {
                             "type": "mrkdwn",
                             "text": %s
                           }
                         ]
                       },""", OBJECT_MAPPER.writeValueAsString(text));
        }

        public record AttachmentView(Instant statusChangedAt, Ticket.Status status) {}
    }
}
