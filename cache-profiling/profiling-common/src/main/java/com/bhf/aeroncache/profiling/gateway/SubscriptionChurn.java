package com.bhf.aeroncache.profiling.gateway;

import com.bhf.aeroncache.profiling.ProfileScenario;
import com.bhf.aeroncache.profiling.Workload;
import com.bhf.aeroncache.profiling.load.InFlightWindow;
import com.bhf.aeroncache.profiling.load.KeyOpSchedule;
import com.bhf.aeroncache.profiling.load.PacedLoop;
import com.bhf.aeroncache.profiling.load.ResponseTally;
import com.bhf.aeroncache.profiling.stream.StreamSubscriber;
import com.bhf.aeroncache.profiling.stream.StreamSubscriberFactory;
import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;

/**
 * Drives {@link Workload#SUB_SNAPSHOT} / {@link Workload#SUB_CHURN} on a subscribe-only streaming gateway, where a
 * subscription is a connection: a subscribe opens a FULL whole-cache subscription (on the hydrating route for a
 * snapshot) and an unsubscribe closes it. The {@link KeyOpSchedule} alternates waves that subscribe every cache and
 * unsubscribe them; each cache holds at most one live subscription.
 *
 * <p>A subscribe is answered by the gateway's {@code subscribed} ack (or by the connection failing), which feeds the
 * {@link #tally()} and an {@link InFlightWindow}. An unsubscribe first waits for its subscription's answer, so a
 * connection is never closed before the gateway has finished subscribing it. For a snapshot preset the keys are
 * seeded through the mutation gateway first.</p>
 */
public final class SubscriptionChurn {

    private static final Logger log = LogManager.getLogger(SubscriptionChurn.class);

    private static final long ANSWER_TIMEOUT_MILLIS = 30_000;

    private final StreamSubscriberFactory subscribers;
    private final MutationGateway mutation;
    private final IntFunction<String> cacheIds;
    private final ResponseTally tally = new ResponseTally();
    private final AtomicLong answers = new AtomicLong();
    private final InFlightWindow window;
    private final StreamSubscriber[] live;
    private long seq;

    public SubscriptionChurn(StreamSubscriberFactory subscribers, MutationGateway mutation, ProfileScenario scenario,
                             IntFunction<String> cacheIds) {
        this.subscribers = subscribers;
        this.mutation = mutation;
        this.cacheIds = cacheIds;
        this.window = new InFlightWindow(scenario.workload() + " subscriptions", answers::get);
        this.live = new StreamSubscriber[scenario.cacheCount()];
    }

    /** Drive one window of subscription churn (seeding first, on the first call); returns the operations issued. */
    public long drive(long seconds, ProfileScenario scenario) {
        var schedule = new KeyOpSchedule(scenario);
        if (seq < schedule.seedOps()) {
            PacedLoop.runRange(seq, schedule.seedOps(), scenario.seedRatePerSecond(),
                    s -> mutation.issue(schedule, s, cacheIds.apply(schedule.cacheIndex(s)), scenario.valueSizeBytes()));
            log.info("Seeded {} keys through the mutation gateway before churning", schedule.seedOps() - seq);
            seq = schedule.seedOps();
        }
        var seqBase = seq;
        var issued = PacedLoop.run(seconds, scenario.ratePerSecond(), n -> issue(schedule, seqBase + n));
        seq += issued;
        window.logThrottling();
        log.info("Issued {} {} operations in {}s ({}/s target); {} subscriptions answered", issued,
                scenario.workload(), seconds, scenario.ratePerSecond(), answers.get());
        return issued;
    }

    private void issue(KeyOpSchedule schedule, long s) {
        var op = schedule.op(s);
        var cache = schedule.cacheIndex(s);
        if (op == KeyOpSchedule.Op.UNSUBSCRIBE) {
            close(cache);
            return;
        }
        // A wave of subscribes always follows a wave of unsubscribes, but be safe if a window starts mid-wave.
        close(cache);
        window.acquire();
        live[cache] = subscribers.subscribeFull(cacheIds.apply(cache), op == KeyOpSchedule.Op.SUBSCRIBE_SNAPSHOT,
                status -> {
                    answers.incrementAndGet();
                    tally.record(status);
                });
    }

    private void close(int cache) {
        var subscriber = live[cache];
        if (subscriber != null) {
            if (!subscriber.awaitAnswer(ANSWER_TIMEOUT_MILLIS)) {
                log.warn("Subscription to {} not answered within {} ms; closing it anyway", cacheIds.apply(cache),
                        ANSWER_TIMEOUT_MILLIS);
            }
            CloseHelper.quietClose(subscriber);
            live[cache] = null;
        }
    }

    /** Per-status count of subscription answers, for the run's health check. */
    public ResponseTally tally() {
        return tally;
    }

    /** Wait for every subscription to be answered, then close any still open, so the gateway is idle at teardown. */
    public void drain() {
        window.drain();
        for (int i = 0; i < live.length; i++) {
            close(i);
        }
    }
}
