package com.coreeng.supportbot.issuelink;

import static com.coreeng.supportbot.dbschema.Tables.ISSUE;
import static com.coreeng.supportbot.dbschema.Tables.TICKET_ISSUE_LINK;

import java.util.Collection;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Removes issues created by functional tests. Only in the test profiles. */
@Service
@Profile({"functionaltests", "nft"})
@RequiredArgsConstructor
public class IssueLinkTestService {
    private final DSLContext dsl;

    /** Deletes the issues with these URLs and every ticket's links to them; other issues are left alone. */
    @Transactional
    public void deleteIssues(Collection<String> urls) {
        if (urls.isEmpty()) {
            return;
        }
        dsl.deleteFrom(TICKET_ISSUE_LINK)
                .where(TICKET_ISSUE_LINK.ISSUE_ID.in(
                        dsl.select(ISSUE.ID).from(ISSUE).where(ISSUE.URL.in(urls))))
                .execute();
        dsl.deleteFrom(ISSUE).where(ISSUE.URL.in(urls)).execute();
    }
}
