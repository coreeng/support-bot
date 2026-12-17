package com.coreeng.supportbot.testkit;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import lombok.RequiredArgsConstructor;

/** The Link Issues modal opened from a ticket card. */
public class LinkIssuesForm {
    @RequiredArgsConstructor
    public static class Receiver implements StubWithResult.Receiver<LinkIssuesForm> {
        private final long ticketId;

        @Override
        public MappingBuilder configureStub(MappingBuilder stubBuilder) {
            return stubBuilder;
        }

        @Override
        public LinkIssuesForm assertAndExtractResult(ServeEvent servedStub) {
            String rawView =
                    servedStub.getRequest().formParameter("view").getValues().getFirst();
            assertThat((String) JsonPath.read(rawView, "$.type")).isEqualTo("modal");
            assertThat((String) JsonPath.read(rawView, "$.callback_id"))
                    .isEqualTo(LinkIssuesFormSubmission.CALLBACK_ID);
            assertThat((String) JsonPath.read(rawView, "$.private_metadata")).isEqualTo(String.valueOf(ticketId));
            List<String> inputBlockIds = JsonPath.read(rawView, "$.blocks[?(@.type == 'input')].block_id");
            assertThat(inputBlockIds)
                    .containsExactly(LinkIssuesFormSubmission.URLS_BLOCK_ID, LinkIssuesFormSubmission.NOTIFY_BLOCK_ID);
            return new LinkIssuesForm();
        }
    }
}
