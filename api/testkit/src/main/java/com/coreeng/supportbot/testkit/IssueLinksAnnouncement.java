package com.coreeng.supportbot.testkit;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.google.common.collect.ImmutableList;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;

/** The thread reply listing newly linked issues, posted when the Link Issues form asks to notify the thread. */
public record IssueLinksAnnouncement() {
    @RequiredArgsConstructor
    public static class Receiver implements StubWithResult.Receiver<IssueLinksAnnouncement> {
        private final ImmutableList<SupportBotClient.IssueLink> addedLinks;

        @Override
        public MappingBuilder configureStub(MappingBuilder stubBuilder) {
            String links = addedLinks.stream()
                    .map(link -> "<" + link.url() + "|" + link.label() + ">")
                    .collect(Collectors.joining(", "));
            return stubBuilder.withFormParam(
                    "text",
                    equalTo(":link: This request is now tracked in " + links + ". Follow it there for progress."));
        }

        @Override
        public IssueLinksAnnouncement assertAndExtractResult(ServeEvent servedStub) {
            return new IssueLinksAnnouncement();
        }
    }
}
