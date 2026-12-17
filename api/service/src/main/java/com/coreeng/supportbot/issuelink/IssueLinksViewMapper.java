package com.coreeng.supportbot.issuelink;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.slack.api.model.block.Blocks.input;
import static com.slack.api.model.block.Blocks.section;
import static com.slack.api.model.block.composition.BlockCompositions.markdownText;
import static com.slack.api.model.block.composition.BlockCompositions.plainText;
import static com.slack.api.model.block.element.BlockElements.checkboxes;
import static com.slack.api.model.block.element.BlockElements.plainTextInput;
import static com.slack.api.model.view.Views.viewClose;
import static com.slack.api.model.view.Views.viewSubmit;
import static com.slack.api.model.view.Views.viewTitle;

import com.coreeng.supportbot.ticket.TicketId;
import com.google.common.base.CharMatcher;
import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableList;
import com.slack.api.model.block.composition.OptionObject;
import com.slack.api.model.view.View;
import com.slack.api.model.view.ViewState;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** The Link Issues modal: one box of issue URLs, one per line, and an opt-in to announce new links. */
@Component
public class IssueLinksViewMapper {
    public static final String URLS_BLOCK_ID = "ticket-link-issues-urls";
    public static final String NOTIFY_BLOCK_ID = "ticket-link-issues-notify";
    private static final String NOTIFY_VALUE = "notify";
    /** Slack's limit for a text input, so also for the saved links shown in it, one per line. */
    public static final int MAX_INPUT_LENGTH = 3000;

    private static final Splitter WORDS = Splitter.on(CharMatcher.whitespace()).omitEmptyStrings();
    /**
     * A comma that starts another link, as in {@code URL1,URL2}: one followed by a scheme, or by a host and a path. A
     * comma inside a link, such as in its query, is kept.
     */
    private static final Splitter JOINED_LINKS = Splitter.on(
                    Pattern.compile(",(?=https?://|" + IssueLink.BARE_HOST.pattern() + "/)", Pattern.CASE_INSENSITIVE))
            .omitEmptyStrings();

    public View.ViewBuilder render(TicketId ticketId, ImmutableList<String> currentUrls, View.ViewBuilder view) {
        return view.title(viewTitle(t -> t.type("plain_text").text("Link Issues " + ticketId.render())))
                .close(viewClose(c -> c.type("plain_text").text("Cancel")))
                .submit(viewSubmit(s -> s.type("plain_text").text("Save")))
                .privateMetadata(String.valueOf(ticketId.id()))
                .blocks(List.of(
                        section(s -> s.text(markdownText(
                                "Link this ticket to the issues tracking the work, in any tracker. The links show on"
                                        + " the ticket card in the thread."))),
                        input(i -> i.optional(true)
                                .blockId(URLS_BLOCK_ID)
                                .label(plainText("Issue URLs"))
                                .hint(plainText("One URL per line. Delete a line to unlink."))
                                .element(plainTextInput(p -> p.actionId(URLS_BLOCK_ID)
                                        .multiline(true)
                                        .maxLength(MAX_INPUT_LENGTH)
                                        .initialValue(currentUrls.isEmpty() ? null : String.join("\n", currentUrls))))),
                        input(i -> i.optional(true)
                                .blockId(NOTIFY_BLOCK_ID)
                                .label(plainText("Notify"))
                                .element(checkboxes(c -> c.actionId(NOTIFY_BLOCK_ID)
                                        .options(List.of(OptionObject.builder()
                                                .text(plainText(
                                                        "Post the newly added links in the thread, so the requester"
                                                                + " sees them"))
                                                .value(NOTIFY_VALUE)
                                                .build())))))));
    }

    public Submission extractSubmittedValues(View view) {
        checkNotNull(view);
        TicketId ticketId = new TicketId(Long.parseLong(view.getPrivateMetadata()));
        Map<String, Map<String, ViewState.Value>> values = view.getState().getValues();

        ViewState.@Nullable Value urlsValue = valueOf(values, URLS_BLOCK_ID);
        String text = urlsValue != null && urlsValue.getValue() != null ? urlsValue.getValue() : "";
        // Several links can share a line, between spaces or commas; a host without a path only counts as one when
        // it's alone on its line.
        ImmutableList<String> urls = text.lines()
                .flatMap(line -> {
                    List<String> words = WORDS.splitToList(line).stream()
                            .flatMap(word -> JOINED_LINKS.splitToList(word).stream())
                            .toList();
                    return words.stream().map(word -> IssueLink.normalize(word, words.size() == 1));
                })
                .filter(line -> !line.isEmpty())
                .distinct()
                .collect(ImmutableList.toImmutableList());

        ViewState.@Nullable Value notifyValue = valueOf(values, NOTIFY_BLOCK_ID);
        boolean notifyThread = notifyValue != null
                && notifyValue.getSelectedOptions() != null
                && notifyValue.getSelectedOptions().stream().anyMatch(o -> NOTIFY_VALUE.equals(o.getValue()));

        return new Submission(ticketId, urls, notifyThread);
    }

    private static ViewState.@Nullable Value valueOf(Map<String, Map<String, ViewState.Value>> values, String id) {
        Map<String, ViewState.Value> block = values.get(id);
        return block == null ? null : block.get(id);
    }

    /** The submitted links, one per word, trimmed and de-duplicated, with bare hosts given {@code https://}; not yet validated. */
    public record Submission(TicketId ticketId, ImmutableList<String> urls, boolean notifyThread) {}
}
