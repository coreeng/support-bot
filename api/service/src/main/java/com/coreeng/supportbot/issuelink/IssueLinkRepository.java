package com.coreeng.supportbot.issuelink;

import com.coreeng.supportbot.ticket.TicketId;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Set;
import org.jspecify.annotations.Nullable;

public interface IssueLinkRepository {
    /** The ticket's linked URLs, in the order they were linked. */
    ImmutableList<String> findByTicketId(TicketId ticketId);

    /** Linked URLs for each ticket that has any; tickets without links are absent from the map. */
    ImmutableMap<TicketId, ImmutableList<String>> findByTicketIds(Collection<TicketId> ticketIds);

    /**
     * Makes the ticket's links exactly {@code urls}: removes the others and adds the missing ones, in the order given.
     *
     * @return the URLs that were added
     */
    ImmutableSet<String> replace(TicketId ticketId, Set<String> urls);

    /**
     * Every issue linked within the dates (UTC days, both inclusive, either open-ended when null), with the tickets
     * linked to it in that time, the most recently linked first.
     */
    ImmutableList<LinkedIssue> listIssues(@Nullable LocalDate dateFrom, @Nullable LocalDate dateTo);
}
