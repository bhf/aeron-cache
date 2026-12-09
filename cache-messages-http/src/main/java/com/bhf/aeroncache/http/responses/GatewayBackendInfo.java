package com.bhf.aeroncache.http.responses;

import java.util.List;

/**
 * How this gateway connects to its backend cache. The {@code mode} selects which block of fields is
 * populated: the clustered fields ({@link #nodeId}, {@link #egressIp}, {@link #members}) for a RAFT
 * cluster connection, or the ephemeral fields ({@link #requestEndpoint}, {@link #responseControlEndpoint},
 * {@link #requestStreamId}, {@link #responseStreamId}) for a single-node response-channel connection.
 * The fields for the other mode are {@code null}.
 *
 * @param mode                    the backend mode, {@code CLUSTERED} or {@code EPHEMERAL}.
 * @param mediaDriver             the Aeron media driver, {@code EMBEDDED} or {@code EXTERNAL}.
 * @param nodeId                  (clustered) this instance's cluster node id ({@code CLUSTER_NODE}), or {@code null}.
 * @param egressIp                (clustered) the egress host this gateway advertises to the cluster, or {@code null}.
 * @param members                 (clustered) the cluster member ingress endpoints, or {@code null}.
 * @param requestEndpoint         (ephemeral) the cache request endpoint, or {@code null}.
 * @param responseControlEndpoint (ephemeral) the cache response control endpoint, or {@code null}.
 * @param requestStreamId         (ephemeral) the request stream id, or {@code null}.
 * @param responseStreamId        (ephemeral) the response stream id, or {@code null}.
 */
public record GatewayBackendInfo(String mode,
                                 String mediaDriver,
                                 Integer nodeId,
                                 String egressIp,
                                 List<String> members,
                                 String requestEndpoint,
                                 String responseControlEndpoint,
                                 Integer requestStreamId,
                                 Integer responseStreamId) {

    public static final String CLUSTERED = "CLUSTERED";
    public static final String EPHEMERAL = "EPHEMERAL";

    /**
     * Build the descriptor for a clustered (RAFT) backend connection.
     *
     * @param mediaDriver the media driver, {@code EMBEDDED} or {@code EXTERNAL}.
     * @param nodeId      this instance's cluster node id, or {@code null} when unset.
     * @param egressIp    the egress host advertised to the cluster.
     * @param members     the cluster member ingress endpoints.
     * @return the clustered backend descriptor.
     */
    public static GatewayBackendInfo clustered(String mediaDriver, Integer nodeId, String egressIp, List<String> members) {
        return new GatewayBackendInfo(CLUSTERED, mediaDriver, nodeId, egressIp, members, null, null, null, null);
    }

    /**
     * Build the descriptor for an ephemeral (single-node response-channel) backend connection.
     *
     * @param mediaDriver             the media driver, {@code EMBEDDED} or {@code EXTERNAL}.
     * @param requestEndpoint         the cache request endpoint.
     * @param responseControlEndpoint the cache response control endpoint.
     * @param requestStreamId         the request stream id.
     * @param responseStreamId        the response stream id.
     * @return the ephemeral backend descriptor.
     */
    public static GatewayBackendInfo ephemeral(String mediaDriver, String requestEndpoint, String responseControlEndpoint,
                                               int requestStreamId, int responseStreamId) {
        return new GatewayBackendInfo(EPHEMERAL, mediaDriver, null, null, null,
                requestEndpoint, responseControlEndpoint, requestStreamId, responseStreamId);
    }
}
