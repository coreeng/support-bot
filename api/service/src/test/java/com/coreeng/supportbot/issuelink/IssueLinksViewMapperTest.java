package com.coreeng.supportbot.issuelink;

import static org.assertj.core.api.Assertions.assertThat;

import com.coreeng.supportbot.ticket.TicketId;
import com.google.common.collect.ImmutableList;
import com.slack.api.model.block.InputBlock;
import com.slack.api.model.block.element.PlainTextInputElement;
import com.slack.api.model.view.View;
import com.slack.api.model.view.ViewState;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IssueLinksViewMapperTest {
    private final IssueLinksViewMapper mapper = new IssueLinksViewMapper();

    @Test
    void prefillsTheCurrentLinksOnePerLine() {
        View view = mapper.render(
                        new TicketId(7),
                        ImmutableList.of("https://github.com/org/repo/issues/1", "https://example.com/browse/KEY-2"),
                        View.builder())
                .build();

        assertThat(view.getPrivateMetadata()).isEqualTo("7");
        assertThat(urlsInput(view).getInitialValue())
                .isEqualTo("https://github.com/org/repo/issues/1\nhttps://example.com/browse/KEY-2");
    }

    @Test
    void leavesTheBoxEmptyWithoutLinks() {
        View view = mapper.render(new TicketId(7), ImmutableList.of(), View.builder())
                .build();

        assertThat(urlsInput(view).getInitialValue()).isNull();
    }

    @Test
    void extractsTrimmedDistinctLinesAndTheNotifyChoice() {
        ViewState.Value urls = new ViewState.Value();
        urls.setValue(" https://a.example.com/1, b.example.com/2 \r\n\nhttps://a.example.com/1\norg/repo#12\n");
        ViewState state = new ViewState();
        state.setValues(Map.of(IssueLinksViewMapper.URLS_BLOCK_ID, Map.of(IssueLinksViewMapper.URLS_BLOCK_ID, urls)));

        IssueLinksViewMapper.Submission submission = mapper.extractSubmittedValues(
                View.builder().privateMetadata("7").state(state).build());

        assertThat(submission.ticketId()).isEqualTo(new TicketId(7));
        assertThat(submission.urls())
                .containsExactly("https://a.example.com/1", "https://b.example.com/2", "org/repo#12");
        assertThat(submission.notifyThread()).isFalse();
    }

    @Test
    void splitsLinksJoinedByACommaButKeepsACommaInsideALink() {
        ViewState.Value urls = new ViewState.Value();
        urls.setValue("""
                https://example.com/browse/KEY-1,https://example.com/browse/KEY-2,b.example.com/3
                https://example.com/search?jql=key%20in%20(KEY-1,KEY-2)
                """);
        ViewState state = new ViewState();
        state.setValues(Map.of(IssueLinksViewMapper.URLS_BLOCK_ID, Map.of(IssueLinksViewMapper.URLS_BLOCK_ID, urls)));

        IssueLinksViewMapper.Submission submission = mapper.extractSubmittedValues(
                View.builder().privateMetadata("7").state(state).build());

        assertThat(submission.urls())
                .containsExactly(
                        "https://example.com/browse/KEY-1",
                        "https://example.com/browse/KEY-2",
                        "https://b.example.com/3",
                        "https://example.com/search?jql=key%20in%20(KEY-1,KEY-2)");
    }

    @Test
    void aDottedWordInASentenceIsNotTakenForALink() {
        ViewState.Value urls = new ViewState.Value();
        urls.setValue("see README.md first\nexample.org\nexample.com/x and i.e.\n");
        ViewState state = new ViewState();
        state.setValues(Map.of(IssueLinksViewMapper.URLS_BLOCK_ID, Map.of(IssueLinksViewMapper.URLS_BLOCK_ID, urls)));

        IssueLinksViewMapper.Submission submission = mapper.extractSubmittedValues(
                View.builder().privateMetadata("7").state(state).build());

        assertThat(submission.urls())
                .containsExactly(
                        "see", "README.md", "first", "https://example.org", "https://example.com/x", "and", "i.e");
    }

    @Test
    void anEmptyBoxUnlinksEverything() {
        ViewState state = new ViewState();
        state.setValues(Map.of());

        IssueLinksViewMapper.Submission submission = mapper.extractSubmittedValues(
                View.builder().privateMetadata("7").state(state).build());

        assertThat(submission.urls()).isEmpty();
    }

    private static PlainTextInputElement urlsInput(View view) {
        return view.getBlocks().stream()
                .filter(b -> b instanceof InputBlock i && IssueLinksViewMapper.URLS_BLOCK_ID.equals(i.getBlockId()))
                .map(b -> (PlainTextInputElement) ((InputBlock) b).getElement())
                .findFirst()
                .orElseThrow();
    }
}
