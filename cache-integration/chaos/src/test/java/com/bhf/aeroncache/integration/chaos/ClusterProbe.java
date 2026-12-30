package com.bhf.aeroncache.integration.chaos;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads each member's RAFT state from the Aeron counters its clustertools sidecar exposes, through the
 * Kubernetes API proxy so no port-forward is needed. Pod readiness is not used: it only reflects the
 * sidecar, not whether the member rejoined.
 */
public final class ClusterProbe {

    private static final int CLUSTERTOOLS_PORT = 7080;

    // io.aeron.cluster.ConsensusModule.Configuration counter type ids and the values of interest.
    private static final int CONSENSUS_MODULE_STATE_TYPE_ID = 200;
    private static final int NODE_ROLE_TYPE_ID = 201;
    private static final int ELECTION_STATE_TYPE_ID = 207;
    private static final long STATE_ACTIVE = 1;
    private static final long ROLE_LEADER = 2;
    private static final long ELECTION_CLOSED = 17;

    private final Kubectl kubectl;
    private final String clusterName;
    private final int members;

    public ClusterProbe(Kubectl kubectl, String clusterName, int members) {
        this.kubectl = kubectl;
        this.clusterName = clusterName;
        this.members = members;
    }

    public enum Member { LEADER, FOLLOWER, UNAVAILABLE }

    /** The state of every member at one instant, keyed by pod name. */
    public record Snapshot(Map<String, Member> members) {

        /** Whether every member has joined and they agree on a single leader. */
        public boolean healthy() {
            return !members.containsValue(Member.UNAVAILABLE) && leaderCount() == 1;
        }

        public String leader() {
            return members.entrySet().stream()
                    .filter(e -> e.getValue() == Member.LEADER)
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No leader in " + members));
        }

        private long leaderCount() {
            return members.values().stream().filter(m -> m == Member.LEADER).count();
        }
    }

    public Snapshot snapshot() {
        var states = new LinkedHashMap<String, Member>();
        for (int i = 0; i < members; i++) {
            var pod = clusterName + "-" + i;
            states.put(pod, probe(pod));
        }
        return new Snapshot(states);
    }

    private Member probe(String pod) {
        JsonNode counters;
        try {
            counters = kubectl.json("get", "--request-timeout=2s", "--raw",
                    "/api/v1/namespaces/" + kubectl.namespace() + "/pods/" + pod + ":" + CLUSTERTOOLS_PORT
                            + "/proxy/api/v1/clustertools/counters").path("counters");
        } catch (RuntimeException e) {
            return Member.UNAVAILABLE;
        }
        if (value(counters, CONSENSUS_MODULE_STATE_TYPE_ID) != STATE_ACTIVE
                || value(counters, ELECTION_STATE_TYPE_ID) != ELECTION_CLOSED) {
            return Member.UNAVAILABLE;
        }
        return value(counters, NODE_ROLE_TYPE_ID) == ROLE_LEADER ? Member.LEADER : Member.FOLLOWER;
    }

    private static long value(JsonNode counters, int typeId) {
        for (var counter : counters) {
            if (counter.path("typeId").asInt() == typeId) {
                return counter.path("value").asLong();
            }
        }
        return -1;
    }
}
