package com.coreeng.supportbot.escalation;

import static com.coreeng.supportbot.dbschema.Tables.AGGREGATED_ESCALATION_DATA;
import static com.coreeng.supportbot.dbschema.Tables.ESCALATION;
import static com.google.common.collect.ImmutableList.toImmutableList;

import com.coreeng.supportbot.slack.MessageTs;
import com.google.common.collect.ImmutableList;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional
public class JdbcEscalationAckRepository implements EscalationAckRepository {
    private final DSLContext dsl;

    @Override
    @Transactional(readOnly = true)
    public ImmutableList<AckCandidate> findAckableInThread(String channelId, MessageTs threadTs) {
        return find(ackable(channelId).and(ESCALATION.THREAD_TS.eq(threadTs.ts())));
    }

    @Override
    @Transactional(readOnly = true)
    public ImmutableList<AckCandidate> findAckableByMessage(String channelId, MessageTs messageTs) {
        return find(ackable(channelId)
                .and(ESCALATION.THREAD_TS.eq(messageTs.ts()).or(ESCALATION.CREATED_MESSAGE_TS.eq(messageTs.ts()))));
    }

    @Override
    public boolean markAcknowledged(EscalationId id, Instant at) {
        return dsl.update(ESCALATION)
                        .set(ESCALATION.ACKNOWLEDGED_AT, at)
                        .where(ESCALATION.ID.eq(id.id()))
                        .and(ESCALATION.ACKNOWLEDGED_AT.isNull().or(ESCALATION.ACKNOWLEDGED_AT.gt(at)))
                        .execute()
                > 0;
    }

    private static Condition ackable(String channelId) {
        return ESCALATION
                .SOURCE
                .eq(EscalationSource.manual.name())
                .and(ESCALATION.ACK_TRACKED.isTrue())
                .and(ESCALATION.ACKNOWLEDGED_AT.isNull())
                .and(ESCALATION.TEAM.isNotNull())
                .and(ESCALATION.THREAD_TS.isNotNull())
                .and(ESCALATION.CHANNEL_ID.eq(channelId))
                .and(ESCALATION.STATUS.eq(com.coreeng.supportbot.dbschema.enums.EscalationStatus.opened));
    }

    private ImmutableList<AckCandidate> find(Condition condition) {
        return dsl
                .select(
                        ESCALATION.ID,
                        ESCALATION.TEAM,
                        ESCALATION.CHANNEL_ID,
                        ESCALATION.THREAD_TS,
                        ESCALATION.CREATED_MESSAGE_TS,
                        AGGREGATED_ESCALATION_DATA.OPEN_TS)
                .from(ESCALATION)
                .join(AGGREGATED_ESCALATION_DATA)
                .on(AGGREGATED_ESCALATION_DATA.ESCALATION_ID.eq(ESCALATION.ID))
                .where(condition)
                .and(AGGREGATED_ESCALATION_DATA.OPEN_TS.isNotNull())
                .orderBy(ESCALATION.ID)
                .fetch()
                .stream()
                .map(JdbcEscalationAckRepository::toCandidate)
                .collect(toImmutableList());
    }

    private static AckCandidate toCandidate(Record r) {
        return new AckCandidate(
                new EscalationId(r.get(ESCALATION.ID)),
                r.get(ESCALATION.TEAM),
                r.get(ESCALATION.CHANNEL_ID),
                MessageTs.of(r.get(ESCALATION.THREAD_TS)),
                MessageTs.ofOrNull(r.get(ESCALATION.CREATED_MESSAGE_TS)),
                r.get(AGGREGATED_ESCALATION_DATA.OPEN_TS));
    }
}
