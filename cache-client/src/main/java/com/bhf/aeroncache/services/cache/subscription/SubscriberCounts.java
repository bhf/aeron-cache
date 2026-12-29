package com.bhf.aeroncache.services.cache.subscription;

import java.util.HashMap;
import java.util.Map;

/**
 * Running counts of the client subscribers behind the subscription gauges. They are adjusted as each subscriber is
 * added or removed, so a membership change costs the same however many sessions are subscribed.
 *
 * <p>Changes may come from several threads and are serialized here. The counts are volatile, so a metrics thread can
 * read them at any time.
 */
public final class SubscriberCounts {

    private final Map<String, SessionCounts> sessions = new HashMap<>();

    private volatile long wholeSubscriptions;
    private volatile long keyedSubscriptions;
    private volatile long sessionCount;
    private volatile long wholeSessions;
    private volatile long keyedSessions;
    private volatile long patchSessions;

    /** Count a subscriber that has been added to a cache. */
    public void add(String sessionId, boolean keyed, boolean generatesPatch) {
        adjust(sessionId, keyed, generatesPatch, 1);
    }

    /** Discount a subscriber that has been removed from a cache, described as it was when added. */
    public void remove(String sessionId, boolean keyed, boolean generatesPatch) {
        adjust(sessionId, keyed, generatesPatch, -1);
    }

    private synchronized void adjust(String sessionId, boolean keyed, boolean generatesPatch, int change) {
        var session = sessions.computeIfAbsent(sessionId, id -> new SessionCounts());
        if (keyed) {
            session.keyed += change;
            keyedSubscriptions += change;
            keyedSessions += crossedZero(session.keyed, change);
        } else {
            session.whole += change;
            wholeSubscriptions += change;
            wholeSessions += crossedZero(session.whole, change);
        }
        if (generatesPatch) {
            session.patch += change;
            patchSessions += crossedZero(session.patch, change);
        }
        if (session.keyed == 0 && session.whole == 0) {
            sessions.remove(sessionId);
        }
        sessionCount = sessions.size();
    }

    /** How a session's count reaching {@code count} changes the number of sessions with a non-zero one. */
    private static int crossedZero(int count, int change) {
        if (change > 0) {
            return count == 1 ? 1 : 0;
        }
        return count == 0 ? -1 : 0;
    }

    /** Whole-cache subscriptions, one per session and cache. */
    public long wholeSubscriptions() {
        return wholeSubscriptions;
    }

    /** Key-filtered subscriptions, one per session and cache. */
    public long keyedSubscriptions() {
        return keyedSubscriptions;
    }

    /** Sessions with any subscription. */
    public long sessions() {
        return sessionCount;
    }

    /** Sessions with a whole-cache subscription. */
    public long wholeSessions() {
        return wholeSessions;
    }

    /** Sessions with a key-filtered subscription. */
    public long keyedSessions() {
        return keyedSessions;
    }

    /** Sessions sent locally generated patches. */
    public long patchSessions() {
        return patchSessions;
    }

    private static final class SessionCounts {
        private int whole;
        private int keyed;
        private int patch;
    }
}
