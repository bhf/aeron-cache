package com.bhf.aeroncache.services.cache;

import org.agrona.concurrent.ManyToOneConcurrentArrayQueue;

/**
 * A multi-producer, single-consumer hand-off for {@link CacheClientCommand}s between caller threads (web
 * gateway workers) and the single cache client agent thread.
 * <p>
 * Callers {@link #submit(CacheClientCommand)} commands from any thread; the agent {@link #drain(int)}s and
 * executes them on its own thread. This is the inbound half of the queued cache client: pairing it with a
 * response ring buffer lets the agent own the observers and near cache single threaded.
 */
public class CacheClientExecutor implements AgentTaskRunner {

    private final ManyToOneConcurrentArrayQueue<CacheClientCommand> commands;

    /**
     * @param capacity the backing queue capacity; sized for the expected in-flight request burst.
     */
    public CacheClientExecutor(int capacity) {
        this.commands = new ManyToOneConcurrentArrayQueue<>(capacity);
    }

    /**
     * Submit a command for execution on the agent thread, back-pressuring the calling thread by spinning
     * while the queue is full rather than dropping the request.
     *
     * @param command the command to hand off to the agent thread.
     */
    @Override
    public void submit(CacheClientCommand command) {
        while (!commands.offer(command)) {
            // Multiple producer threads may be here at once, so spin locally rather than share a stateful
            // idle strategy. The agent drains every cycle, so a full queue clears quickly.
            Thread.onSpinWait();
        }
    }

    /**
     * Execute up to {@code limit} pending commands on the calling (agent) thread.
     *
     * @param limit the maximum number of commands to execute this call, bounding per-cycle work.
     * @return the number of commands executed.
     */
    public int drain(int limit) {
        return commands.drain(CacheClientCommand::execute, limit);
    }

    /**
     * @return the number of commands currently queued.
     */
    public int size() {
        return commands.size();
    }
}
