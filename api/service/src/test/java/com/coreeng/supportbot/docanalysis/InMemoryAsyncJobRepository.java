package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.asyncjob.AsyncJobRepository;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/** Holds each id at most once, as the table's primary key does. */
final class InMemoryAsyncJobRepository implements AsyncJobRepository {

    private final Map<String, AsyncJob> jobs = new ConcurrentHashMap<>();
    private final AtomicInteger deletesToFail = new AtomicInteger();

    void failNextDeletes(int count) {
        deletesToFail.set(count);
    }

    @Override
    public boolean tryStartJob(String asyncId, String data) {
        return jobs.putIfAbsent(asyncId, new AsyncJob(asyncId, data, Instant.EPOCH)) == null;
    }

    @Override
    public void deleteJob(String asyncId) {
        if (deletesToFail.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
            throw new IllegalStateException("the database is unavailable");
        }
        jobs.remove(asyncId);
    }

    @Override
    public @Nullable AsyncJob findJob(String asyncId) {
        return jobs.get(asyncId);
    }
}
