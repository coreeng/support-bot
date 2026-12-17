package com.coreeng.supportbot.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.coreeng.supportbot.issuelink.IssueLink;
import com.google.common.collect.ImmutableList;
import com.slack.api.model.block.ActionsBlock;
import com.slack.api.model.block.ContextBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.element.ButtonElement;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TicketCreatedMessageMapperTest {
    private static final TicketId TICKET_ID = new TicketId(42);
    private static final Instant NOW = Instant.parse("2026-01-02T10:00:00Z");

    private final TicketCreatedMessageMapper mapper =
            new TicketCreatedMessageMapper(mock(TicketSummaryViewMapper.class), mock(EscalateViewMapper.class));

    @Test
    void showsTheLinkedIssuesOnTheCard() {
        List<LayoutBlock> blocks = blocksOf(new TicketCreatedMessage(
                TICKET_ID,
                TicketStatus.opened,
                NOW,
                ImmutableList.of(
                        IssueLink.of("https://github.com/org/repo/issues/1"),
                        IssueLink.of("https://example.com/browse/KEY-2"))));

        assertThat(markdownOfContextBlocks(blocks))
                .contains(":link: Tracked in <https://github.com/org/repo/issues/1|org/repo#1>"
                        + " · <https://example.com/browse/KEY-2|KEY-2>");
    }

    @Test
    void endsTheLinkLineWithACountBeforeSlacksTextLimit() {
        ImmutableList<IssueLink> links = java.util.stream.IntStream.range(0, 40)
                .mapToObj(i -> IssueLink.of("https://example.com/" + "x".repeat(100) + "/" + i))
                .collect(ImmutableList.toImmutableList());

        List<String> lines =
                markdownOfContextBlocks(blocksOf(new TicketCreatedMessage(TICKET_ID, TicketStatus.opened, NOW, links)));

        String linkLine = lines.stream()
                .filter(text -> text.startsWith(":link: Tracked in "))
                .findFirst()
                .orElseThrow();
        assertThat(linkLine).hasSizeLessThanOrEqualTo(3000).matches(".* · \\d+ more$");
    }

    @Test
    void showsNoLinkLineWithoutLinks() {
        List<LayoutBlock> blocks = blocksOf(new TicketCreatedMessage(TICKET_ID, TicketStatus.opened, NOW));

        assertThat(markdownOfContextBlocks(blocks)).noneMatch(text -> text.contains("Tracked in"));
    }

    @Test
    void offersLinkIssuesEvenOnClosedTickets() {
        List<LayoutBlock> blocks = blocksOf(new TicketCreatedMessage(TICKET_ID, TicketStatus.closed, NOW));

        List<String> actionIds = blocks.stream()
                .filter(ActionsBlock.class::isInstance)
                .flatMap(b -> ((ActionsBlock) b).getElements().stream())
                .map(e -> ((ButtonElement) e).getActionId())
                .toList();
        assertThat(actionIds)
                .contains(TicketOperation.linkIssues.actionId())
                .doesNotContain(TicketOperation.escalate.actionId());
        ButtonElement linkIssues = blocks.stream()
                .filter(ActionsBlock.class::isInstance)
                .flatMap(b -> ((ActionsBlock) b).getElements().stream())
                .map(ButtonElement.class::cast)
                .filter(b -> TicketOperation.linkIssues.actionId().equals(b.getActionId()))
                .findFirst()
                .orElseThrow();
        assertThat(linkIssues.getValue()).isEqualTo("42");
    }

    private List<LayoutBlock> blocksOf(TicketCreatedMessage message) {
        return mapper.renderMessage(message).renderAttachments().getFirst().getBlocks();
    }

    private static List<String> markdownOfContextBlocks(List<LayoutBlock> blocks) {
        return blocks.stream()
                .filter(ContextBlock.class::isInstance)
                .flatMap(b -> ((ContextBlock) b).getElements().stream())
                .filter(MarkdownTextObject.class::isInstance)
                .map(e -> ((MarkdownTextObject) e).getText())
                .toList();
    }
}
