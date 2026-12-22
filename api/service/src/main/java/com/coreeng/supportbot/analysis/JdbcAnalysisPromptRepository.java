package com.coreeng.supportbot.analysis;

import static com.coreeng.supportbot.dbschema.Tables.ANALYSIS_PROMPT;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class JdbcAnalysisPromptRepository implements AnalysisPromptRepository {

    private final DSLContext dsl;

    @Override
    @Transactional(readOnly = true)
    public @Nullable AnalysisPrompt findInUse(AnalysisPromptType type) {
        return dsl.selectFrom(ANALYSIS_PROMPT)
                .where(ANALYSIS_PROMPT.IS_IN_USE.isTrue())
                .and(ANALYSIS_PROMPT.TYPE.eq(type.dbValue()))
                .fetchOne(r -> new AnalysisPrompt(r.get(ANALYSIS_PROMPT.VERSION), r.get(ANALYSIS_PROMPT.CONTENT)));
    }

    @Override
    @Transactional
    public AnalysisPrompt replaceInUse(
            AnalysisPromptType type, @Nullable Integer expectedVersion, String content, AnalysisPromptSaveLimit limit) {
        // Two saves at once would both read the same version in use. A lock on the type, held until
        // the transaction ends, makes the second wait, and the reads below then see what the first
        // committed. Locking the type's rows would not do: a type can have none.
        dsl.fetch("select pg_advisory_xact_lock(hashtext(?))", "analysis_prompt:" + type.dbValue());
        AnalysisPrompt inUse = findInUse(type);
        Integer inUseVersion = inUse == null ? null : inUse.version();
        if (!Objects.equals(inUseVersion, expectedVersion)) {
            throw new AnalysisPromptConflictException("The " + type.dbValue() + " prompt in use is version "
                    + inUseVersion + ", not version " + expectedVersion);
        }
        if (inUse != null && inUse.content().equals(content)) {
            return inUse;
        }
        List<Instant> recent = dsl.select(ANALYSIS_PROMPT.CREATED_AT)
                .from(ANALYSIS_PROMPT)
                .where(ANALYSIS_PROMPT.TYPE.eq(type.dbValue()))
                .and(ANALYSIS_PROMPT.CREATED_AT.gt(limit.since()))
                .orderBy(ANALYSIS_PROMPT.CREATED_AT.asc())
                .fetch(ANALYSIS_PROMPT.CREATED_AT);
        if (recent.size() >= limit.max()) {
            throw new AnalysisPromptSaveLimitException(type, recent.get(recent.size() - limit.max()));
        }
        int version = dsl.select(DSL.coalesce(DSL.max(ANALYSIS_PROMPT.VERSION), 0))
                        .from(ANALYSIS_PROMPT)
                        .where(ANALYSIS_PROMPT.TYPE.eq(type.dbValue()))
                        .fetchSingle()
                        .value1()
                + 1;
        // Unflag first: the index allows one version in use per type.
        dsl.update(ANALYSIS_PROMPT)
                .set(ANALYSIS_PROMPT.IS_IN_USE, false)
                .where(ANALYSIS_PROMPT.TYPE.eq(type.dbValue()))
                .and(ANALYSIS_PROMPT.IS_IN_USE.isTrue())
                .execute();
        dsl.insertInto(ANALYSIS_PROMPT)
                .set(ANALYSIS_PROMPT.TYPE, type.dbValue())
                .set(ANALYSIS_PROMPT.VERSION, version)
                .set(ANALYSIS_PROMPT.CONTENT, content)
                .set(ANALYSIS_PROMPT.IS_IN_USE, true)
                .execute();
        return new AnalysisPrompt(version, content);
    }
}
