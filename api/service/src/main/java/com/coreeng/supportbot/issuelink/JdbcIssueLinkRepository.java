package com.coreeng.supportbot.issuelink;

import static com.coreeng.supportbot.dbschema.Tables.ESCALATION;
import static com.coreeng.supportbot.dbschema.Tables.ISSUE;
import static com.coreeng.supportbot.dbschema.Tables.TICKET;
import static com.coreeng.supportbot.dbschema.Tables.TICKET_ISSUE_LINK;
import static com.google.common.collect.ImmutableList.toImmutableList;
import static com.google.common.collect.ImmutableSet.toImmutableSet;

import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketStatus;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional
public class JdbcIssueLinkRepository implements IssueLinkRepository {
    /**
     * The time of each insert, not of the transaction as {@code now()} is, so links saved together keep the order
     * they were given in.
     */
    private static final Field<Instant> LINKED_NOW =
            DSL.field("clock_timestamp()", TICKET_ISSUE_LINK.CREATED_AT.getDataType());

    private final DSLContext dsl;

    @Override
    @Transactional(readOnly = true)
    public ImmutableList<String> findByTicketId(TicketId ticketId) {
        return dsl
                .select(ISSUE.URL)
                .from(TICKET_ISSUE_LINK)
                .join(ISSUE)
                .on(ISSUE.ID.eq(TICKET_ISSUE_LINK.ISSUE_ID))
                .where(TICKET_ISSUE_LINK.TICKET_ID.eq(ticketId.id()))
                .orderBy(TICKET_ISSUE_LINK.CREATED_AT, ISSUE.URL)
                .fetch(ISSUE.URL)
                .stream()
                .collect(toImmutableList());
    }

    @Override
    @Transactional(readOnly = true)
    public ImmutableMap<TicketId, ImmutableList<String>> findByTicketIds(Collection<TicketId> ticketIds) {
        if (ticketIds.isEmpty()) {
            return ImmutableMap.of();
        }
        Map<TicketId, List<String>> byTicket = new LinkedHashMap<>();
        dsl.select(TICKET_ISSUE_LINK.TICKET_ID, ISSUE.URL)
                .from(TICKET_ISSUE_LINK)
                .join(ISSUE)
                .on(ISSUE.ID.eq(TICKET_ISSUE_LINK.ISSUE_ID))
                .where(TICKET_ISSUE_LINK.TICKET_ID.in(
                        ticketIds.stream().map(TicketId::id).toList()))
                .orderBy(TICKET_ISSUE_LINK.TICKET_ID, TICKET_ISSUE_LINK.CREATED_AT, ISSUE.URL)
                .fetch()
                .forEach(r -> byTicket.computeIfAbsent(
                                new TicketId(r.get(TICKET_ISSUE_LINK.TICKET_ID)), k -> new ArrayList<>())
                        .add(r.get(ISSUE.URL)));
        return byTicket.entrySet().stream()
                .collect(ImmutableMap.toImmutableMap(Map.Entry::getKey, e -> ImmutableList.copyOf(e.getValue())));
    }

    @Override
    public ImmutableSet<String> replace(TicketId ticketId, Set<String> urls) {
        ImmutableList<String> existing = findByTicketId(ticketId);
        ImmutableSet<String> removed =
                existing.stream().filter(url -> !urls.contains(url)).collect(toImmutableSet());
        if (!removed.isEmpty()) {
            dsl.deleteFrom(TICKET_ISSUE_LINK)
                    .where(TICKET_ISSUE_LINK.TICKET_ID.eq(ticketId.id()))
                    .and(TICKET_ISSUE_LINK.ISSUE_ID.in(
                            dsl.select(ISSUE.ID).from(ISSUE).where(ISSUE.URL.in(removed))))
                    .execute();
        }
        ImmutableSet.Builder<String> added = ImmutableSet.builder();
        for (String url : urls) {
            if (existing.contains(url)) {
                continue;
            }
            dsl.insertInto(ISSUE).set(ISSUE.URL, url).onConflictDoNothing().execute();
            int inserted = dsl.insertInto(TICKET_ISSUE_LINK)
                    .set(TICKET_ISSUE_LINK.TICKET_ID, ticketId.id())
                    .set(
                            TICKET_ISSUE_LINK.ISSUE_ID,
                            dsl.select(ISSUE.ID).from(ISSUE).where(ISSUE.URL.eq(url)))
                    .set(TICKET_ISSUE_LINK.CREATED_AT, LINKED_NOW)
                    .onConflictDoNothing()
                    .execute();
            if (inserted > 0) {
                added.add(url);
            }
        }
        return added.build();
    }

    @Override
    @Transactional(readOnly = true)
    public ImmutableList<LinkedIssue> listIssues(@Nullable LocalDate dateFrom, @Nullable LocalDate dateTo) {
        Condition condition = DSL.noCondition();
        if (dateFrom != null) {
            condition = condition.and(
                    TICKET_ISSUE_LINK.CREATED_AT.ge(dateFrom.atStartOfDay().toInstant(ZoneOffset.UTC)));
        }
        if (dateTo != null) {
            condition = condition.and(TICKET_ISSUE_LINK.CREATED_AT.lt(
                    dateTo.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
        }
        Map<String, List<Record>> rowsByUrl = new LinkedHashMap<>();
        dsl.select(ISSUE.URL, TICKET_ISSUE_LINK.CREATED_AT, TICKET.ID, TICKET.STATUS, TICKET.TEAM)
                .from(TICKET_ISSUE_LINK)
                .join(ISSUE)
                .on(ISSUE.ID.eq(TICKET_ISSUE_LINK.ISSUE_ID))
                .join(TICKET)
                .on(TICKET.ID.eq(TICKET_ISSUE_LINK.TICKET_ID))
                .where(condition)
                .orderBy(ISSUE.URL, TICKET.ID)
                .fetch()
                .forEach(r -> rowsByUrl
                        .computeIfAbsent(r.get(ISSUE.URL), k -> new ArrayList<>())
                        .add(r));
        ImmutableListMultimap<Long, String> escalatedTo = escalatedTeamsOfLinkedTickets(condition);
        return rowsByUrl.entrySet().stream()
                .map(e -> toLinkedIssue(e.getKey(), e.getValue(), escalatedTo))
                .sorted(Comparator.comparing(LinkedIssue::lastLinkedAt).reversed())
                .collect(toImmutableList());
    }

    /**
     * The distinct teams each ticket linked within the condition was escalated to, whether the escalation is still open
     * or not. The tickets are selected in the query, so the lookup doesn't grow with a list of ids.
     */
    private ImmutableListMultimap<Long, String> escalatedTeamsOfLinkedTickets(Condition linkCondition) {
        ImmutableListMultimap.Builder<Long, String> teams = ImmutableListMultimap.builder();
        dsl.selectDistinct(ESCALATION.TICKET_ID, ESCALATION.TEAM)
                .from(ESCALATION)
                .where(ESCALATION
                        .TICKET_ID
                        .in(dsl.select(TICKET_ISSUE_LINK.TICKET_ID)
                                .from(TICKET_ISSUE_LINK)
                                .where(linkCondition))
                        .and(ESCALATION.TEAM.isNotNull()))
                .orderBy(ESCALATION.TICKET_ID, ESCALATION.TEAM)
                .fetch()
                .forEach(r -> teams.put(r.get(ESCALATION.TICKET_ID), r.get(ESCALATION.TEAM)));
        return teams.build();
    }

    private static LinkedIssue toLinkedIssue(
            String url, List<Record> rows, ImmutableListMultimap<Long, String> escalatedTo) {
        Instant lastLinkedAt = rows.stream()
                .map(r -> r.get(TICKET_ISSUE_LINK.CREATED_AT))
                .max(Comparator.naturalOrder())
                .orElseThrow();
        ImmutableList<LinkedIssue.LinkedTicket> tickets = rows.stream()
                .map(r -> new LinkedIssue.LinkedTicket(
                        new TicketId(r.get(TICKET.ID)),
                        TicketStatus.valueOf(r.get(TICKET.STATUS).getLiteral()),
                        r.get(TICKET.TEAM),
                        r.get(TICKET_ISSUE_LINK.CREATED_AT),
                        escalatedTo.get(r.get(TICKET.ID))))
                .collect(toImmutableList());
        return new LinkedIssue(IssueLink.of(url), lastLinkedAt, tickets);
    }
}
