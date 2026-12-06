package com.bhf.aeroncache.services.cache;

/**
 * Runs a {@link CacheClientCommand} on the cache client agent thread. Implemented by {@link CacheClientExecutor}.
 * <p>
 * Used to re-submit bounded continuations (e.g. the next chunk of a near cache hydration replay) so a single
 * large unit of work cannot monopolise the agent thread and head-of-line-block live dispatch or response
 * decoding. A {@code null} runner means "run inline" - the work is already bounded or not on the agent thread.
 */
@FunctionalInterface
public interface AgentTaskRunner {

    /**
     * Submit a task to run on the agent thread.
     *
     * @param task the task to run.
     */
    void submit(CacheClientCommand task);
}
