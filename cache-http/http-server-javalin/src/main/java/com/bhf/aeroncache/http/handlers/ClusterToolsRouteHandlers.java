package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.requests.ClusterToolsRequest;
import com.bhf.aeroncache.http.responses.AggregatedPurgeResponse;
import com.bhf.aeroncache.http.responses.ClusterToolsResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.models.counters.AeronCountersFanoutResponse;
import com.bhf.aeroncache.models.counters.AeronCountersResponse;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.snapshot.RecordingPurgeResponse;
import com.bhf.aeroncache.models.snapshot.SnapshotInfoResponse;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.http.Context;
import lombok.extern.log4j.Log4j2;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * Handlers for the cluster tools / snapshotting endpoints. Each handler fans a request out to the
 * clustertools sidecars running alongside every cluster node (shutdown, snapshot, snapshot-and-purge,
 * snapshot-info and Aeron driver counters) and relays or aggregates their responses for the UI.
 *
 * <p>The sidecar port is read lazily through an {@link IntSupplier} because it can be configured after
 * the gateway has started (for example by the monolith launcher once the clustertools interface has
 * bound its port).
 */
@Log4j2
public class ClusterToolsRouteHandlers {

    /** How long to wait for a triggered snapshot to become durable on the leader before purging. */
    private static final long DURABILITY_TIMEOUT_MS = 60_000L;

    /** Poll interval while awaiting snapshot durability. */
    private static final long DURABILITY_POLL_MS = 1_000L;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final List<String> hostArray;
    private final boolean clusteredMode;
    private final IntSupplier clusterToolsPortSupplier;

    /**
     * @param hostArray                the cluster hosts whose clustertools sidecars are contacted.
     * @param clusteredMode            whether the backend is a Raft cluster ({@code true}) or ephemeral.
     * @param clusterToolsPortSupplier supplies the clustertools sidecar port, read lazily per request so a
     *                                 late port configuration is honoured.
     */
    public ClusterToolsRouteHandlers(List<String> hostArray, boolean clusteredMode,
                                     IntSupplier clusterToolsPortSupplier) {
        this.hostArray = hostArray;
        this.clusteredMode = clusteredMode;
        this.clusterToolsPortSupplier = clusterToolsPortSupplier;
    }

    public void handleShutdownCluster(@NotNull Context context) {
        log.info("Got shutdown cluster request");
        makeClusterToolsRequest(context, "shutdown");
    }

    public void handleTakeSnapshot(@NotNull Context context) {
        log.info("Got take snapshot request");
        makeClusterToolsRequest(context, "snapshot");
    }

    public void handleSnapshotAndPurge(@NotNull Context context) {
        log.info("Got snapshot-and-purge request");
        fanOutSnapshotAndPurge(context);
    }

    /**
     * Fan a snapshot-and-purge across every cluster node and aggregate the results for the UI.
     *
     * <p>The snapshot is taken on the first node only: {@code ClusterTool snapshot} signals a
     * cluster-wide, leader-coordinated snapshot, so one node is authoritative and every node ends up
     * snapshotting. Issuing {@code snapshot-and-purge} to every node would instead trigger one
     * cluster-wide snapshot per node. The purge, by contrast, is local to each node's own archive, so
     * it must be sent to every node to reclaim disk cluster-wide - the first node is purged by its
     * {@code snapshot-and-purge} and the rest by a plain {@code purge}.
     *
     * <p>If the snapshot on the first node does not complete and become durable, no node is purged and
     * the overall result is a failure. Each remaining node's purge is independent: one failing node
     * does not stop the others, but it does make the aggregate result unsuccessful. The per-node
     * {@link RecordingPurgeResponse}s are summed into a single {@link AggregatedPurgeResponse}.
     *
     * @param context the Javalin context.
     */
    private void fanOutSnapshotAndPurge(Context context) {
        if (hostArray.isEmpty()) {
            context.status(HTTPStatusUtils.BAD_REQUEST);
            context.json(new RequestErrorResponse("Error making snapshot-and-purge request",
                    "no cluster tools hosts configured", CacheOperationStatus.ERROR));
            return;
        }

        var clusterToolsFolder = System.getenv().getOrDefault("CLUSTER_FOLDER", "node0/cluster");

        // 1. Take the cluster-wide snapshot on the leader. `ClusterTool snapshot` only succeeds on the
        //    leader (exit code 0); a follower returns a non-zero exit code. Iterating the nodes finds the
        //    leader and triggers the single, cluster-wide snapshot - every node then snapshots.
        String leaderHost = null;
        long snapshotsBefore = -1L;
        for (String host : hostArray) {
            final long before = readSnapshotCount(host);
            final ClusterToolsResponse resp = callSnapshotTool(host, clusterToolsFolder);
            if (resp != null && resp.exitCode() == 0) {
                leaderHost = host;
                snapshotsBefore = before;
                break;
            }
        }
        if (leaderHost == null) {
            context.status(HTTPStatusUtils.INTERNAL_SERVER_ERROR);
            context.json(new AggregatedPurgeResponse(false, 0L,
                    "no leader node accepted the snapshot (is the cluster active?)", List.of()));
            return;
        }

        // 2. Wait for the new snapshot to become durable on the leader before purging, so a purge never
        //    runs against a cluster that has not yet persisted the snapshot just taken.
        if (!awaitLeaderSnapshotDurable(leaderHost, snapshotsBefore)) {
            context.status(HTTPStatusUtils.INTERNAL_SERVER_ERROR);
            context.json(new AggregatedPurgeResponse(false, 0L,
                    "snapshot triggered on " + leaderHost + " did not become durable within "
                            + DURABILITY_TIMEOUT_MS + "ms; skipped purging", List.of()));
            return;
        }

        // 3. Purge every node locally; the snapshot is durable cluster-wide, so each node trims its own
        //    archive up to its retention floor.
        var nodeResults = new ArrayList<AggregatedPurgeResponse.NodePurgeResult>();
        for (String host : hostArray) {
            nodeResults.add(callPurgeTool(host, "purge", clusterToolsFolder));
        }

        boolean allSucceeded = nodeResults.stream().allMatch(AggregatedPurgeResponse.NodePurgeResult::success);
        var response = aggregate(nodeResults, allSucceeded, null);
        context.status(allSucceeded ? HTTPStatusUtils.OK : HTTPStatusUtils.INTERNAL_SERVER_ERROR);
        context.json(response);
    }

    /**
     * POST a purge-style cluster tools command ({@code snapshot-and-purge} or {@code purge}) to one
     * node's clustertools sidecar and map its {@link RecordingPurgeResponse} to a per-node result. Any
     * transport error or non-2xx/unsuccessful response is captured as a failed node result rather than
     * aborting the fan-out.
     *
     * @param host               the sidecar host to contact.
     * @param command            the cluster tools command.
     * @param clusterToolsFolder the cluster folder to pass in the request.
     * @return the per-node purge result.
     */
    private AggregatedPurgeResponse.NodePurgeResult callPurgeTool(String host, String command,
                                                                  String clusterToolsFolder) {
        String hostUri = "http://" + host + ":" + clusterToolsPortSupplier.getAsInt() + "/api/v1/clustertools/";
        try {
            var jsonBody = objectMapper.writeValueAsString(new ClusterToolsRequest(command, clusterToolsFolder));
            log.info("Sending {} request to host: {}", command, hostUri);

            var httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(hostUri))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> httpResponse = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            var purge = objectMapper.readValue(httpResponse.body(), RecordingPurgeResponse.class);
            boolean ok = httpResponse.statusCode() / 100 == 2 && purge.success();
            if (!ok) {
                log.error("{} request for host {} returned status {} (success={})",
                        command, host, httpResponse.statusCode(), purge.success());
            }
            return new AggregatedPurgeResponse.NodePurgeResult(host, ok, purge.reclaimedBytes(), purge.message());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (Exception e) {
            log.error("{} request failed for host {}", command, host, e);
            return new AggregatedPurgeResponse.NodePurgeResult(host, false, 0L, "request failed: " + e.getMessage());
        }
    }

    /**
     * Combine the per-node purge results into a single aggregated response.
     *
     * @param nodeResults     the per-node results, in contact order.
     * @param success         the overall success flag.
     * @param overrideMessage a specific summary message, or {@code null} to derive one.
     * @return the aggregated response.
     */
    private static AggregatedPurgeResponse aggregate(List<AggregatedPurgeResponse.NodePurgeResult> nodeResults,
                                                     boolean success, String overrideMessage) {
        long totalReclaimed = nodeResults.stream()
                .mapToLong(AggregatedPurgeResponse.NodePurgeResult::reclaimedBytes)
                .sum();
        String message = overrideMessage != null
                ? overrideMessage
                : success
                    ? "Snapshot taken and " + nodeResults.size() + " node(s) purged; reclaimed " + totalReclaimed + " bytes"
                    : "Snapshot-and-purge completed with errors on one or more nodes; reclaimed " + totalReclaimed + " bytes";
        return new AggregatedPurgeResponse(success, totalReclaimed, message, List.copyOf(nodeResults));
    }

    /**
     * POST a {@code snapshot} command to one node's clustertools sidecar. {@code ClusterTool snapshot}
     * succeeds (exit code 0) only on the leader and triggers a cluster-wide snapshot; a follower
     * returns a non-zero exit code and takes no snapshot.
     *
     * @param host               the sidecar host to contact.
     * @param clusterToolsFolder the cluster folder to pass in the request.
     * @return the sidecar's response, or {@code null} on a transport/parse error or non-2xx status.
     */
    private ClusterToolsResponse callSnapshotTool(String host, String clusterToolsFolder) {
        String hostUri = "http://" + host + ":" + clusterToolsPortSupplier.getAsInt() + "/api/v1/clustertools/";
        try {
            var jsonBody = objectMapper.writeValueAsString(new ClusterToolsRequest("snapshot", clusterToolsFolder));
            log.info("Sending snapshot request to host: {}", hostUri);
            var httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(hostUri))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();
            HttpResponse<String> httpResponse = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (httpResponse.statusCode() / 100 != 2) {
                log.warn("snapshot request to {} returned status {}", host, httpResponse.statusCode());
                return null;
            }
            return objectMapper.readValue(httpResponse.body(), ClusterToolsResponse.class);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (Exception e) {
            log.warn("snapshot request to {} failed: {}", host, e.getMessage());
            return null;
        }
    }

    /**
     * Read the current retained snapshot count from one node's clustertools sidecar.
     *
     * @param host the sidecar host to query.
     * @return the snapshot count, or -1 on a transport/parse error or non-2xx status.
     */
    private long readSnapshotCount(String host) {
        String hostUri = "http://" + host + ":" + clusterToolsPortSupplier.getAsInt() + "/api/v1/clustertools/snapshot-info";
        try {
            var httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(hostUri))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> httpResponse = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (httpResponse.statusCode() / 100 != 2) {
                return -1L;
            }
            return objectMapper.readValue(httpResponse.body(), SnapshotInfoResponse.class).snapshotCount();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (Exception e) {
            log.warn("snapshot-info request to {} failed: {}", host, e.getMessage());
            return -1L;
        }
    }

    /**
     * Poll the leader's snapshot count until it rises above the pre-snapshot baseline, signalling the
     * snapshot just triggered has become durable.
     *
     * @param leaderHost      the leader's sidecar host.
     * @param snapshotsBefore the snapshot count observed before triggering the snapshot.
     * @return true once the count advances within the timeout, false otherwise.
     */
    private boolean awaitLeaderSnapshotDurable(String leaderHost, long snapshotsBefore) {
        final long deadline = System.currentTimeMillis() + DURABILITY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (readSnapshotCount(leaderHost) > snapshotsBefore) {
                return true;
            }
            try {
                Thread.sleep(DURABILITY_POLL_MS);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * Relay the latest snapshot info from a clustertools sidecar to the UI. Queries each cluster host's
     * sidecar and returns the first that reports a present snapshot (all nodes snapshot together, so any
     * is authoritative); otherwise returns the first 200 response, or an empty "no snapshot" result.
     *
     * @param context the Javalin context.
     */
    public void handleGetSnapshotInfo(@NotNull Context context) {
        SnapshotInfoResponse firstResponse = null;

        for (String host : hostArray) {
            try {
                String hostUri = "http://" + host + ":" + clusterToolsPortSupplier.getAsInt() + "/api/v1/clustertools/snapshot-info";
                var httpRequest = HttpRequest.newBuilder()
                        .uri(URI.create(hostUri))
                        .header("Accept", "application/json")
                        .GET()
                        .build();

                HttpResponse<String> httpResponse = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());

                if (httpResponse.statusCode() == HTTPStatusUtils.OK) {
                    var response = objectMapper.readValue(httpResponse.body(), SnapshotInfoResponse.class);
                    if (response.snapshotPresent()) {
                        context.status(HTTPStatusUtils.OK);
                        context.json(response);
                        return;
                    }
                    if (firstResponse == null) {
                        firstResponse = response;
                    }
                } else {
                    log.error("snapshot-info request failed for host {} with status code: {}", host, httpResponse.statusCode());
                }
            } catch (IOException e) {
                log.error("snapshot-info request failed for host {}", host);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }

        context.status(HTTPStatusUtils.OK);
        context.json(firstResponse != null
                ? firstResponse
                : new SnapshotInfoResponse(false, -1, -1, -1, -1, 0, 0, null));
    }

    /**
     * Gather the Aeron media driver counters from every node's clustertools sidecar for the UI's
     * observability dashboard. A node that cannot be reached is reported as unreachable rather than
     * failing the whole request.
     *
     * @param context the Javalin context.
     */
    public void handleGetAeronCounters(@NotNull Context context) {
        final List<AeronCountersFanoutResponse.NodeCounters> nodes = new ArrayList<>();

        for (String host : hostArray) {
            AeronCountersResponse counters = null;
            try {
                String hostUri = "http://" + host + ":" + clusterToolsPortSupplier.getAsInt() + "/api/v1/clustertools/counters";
                var httpRequest = HttpRequest.newBuilder()
                        .uri(URI.create(hostUri))
                        .header("Accept", "application/json")
                        .timeout(Duration.ofSeconds(3))
                        .GET()
                        .build();
                HttpResponse<String> httpResponse = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
                if (httpResponse.statusCode() == HTTPStatusUtils.OK) {
                    counters = objectMapper.readValue(httpResponse.body(), AeronCountersResponse.class);
                } else {
                    log.warn("counters request to {} failed with status code: {}", host, httpResponse.statusCode());
                }
            } catch (IOException e) {
                log.warn("counters request to {} failed: {}", host, e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
            nodes.add(new AeronCountersFanoutResponse.NodeCounters(host, counters != null, counters));
        }

        context.status(HTTPStatusUtils.OK);
        context.json(new AeronCountersFanoutResponse(clusteredMode ? "CLUSTERED" : "EPHEMERAL", hostArray.size(), nodes));
    }

    private void makeClusterToolsRequest(Context context, String command) {
        var clusterToolsFolder = System.getenv().getOrDefault("CLUSTER_FOLDER", "node0/cluster");
        var requestBody = new ClusterToolsRequest(command, clusterToolsFolder);

        try {
            var jsonBody = objectMapper.writeValueAsString(requestBody);

            for (String host : hostArray) {
                try {
                    String hostUri = "http://" + host + ":" + clusterToolsPortSupplier.getAsInt() + "/api/v1/clustertools/";
                    log.info("Sending {} request to host: {}", command, hostUri);

                    var httpRequest = HttpRequest.newBuilder()
                            .uri(URI.create(hostUri))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                            .build();

                    HttpResponse<String> httpResponse = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());

                    if (httpResponse.statusCode() == HTTPStatusUtils.OK) {
                        var response = objectMapper.readValue(httpResponse.body(), ClusterToolsResponse.class);

                        if(response.exitCode()==0) {
                            context.status(HTTPStatusUtils.OK);
                            context.json(response);
                            break;
                        }
                    } else {
                        log.error("Cluster tools request failed for host {} with status code: {}", host, httpResponse.statusCode());
                    }
                } catch (IOException e) {
                    log.error("Cluster tools request failed for host {}", host);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }

            context.status(HTTPStatusUtils.OK);
            ClusterToolsResponse response = new ClusterToolsResponse(command, clusterToolsFolder, -1);
            context.json(response);
        } catch (Exception e) {
            log.error("Error making cluster tools request", e);
            context.status(HTTPStatusUtils.BAD_REQUEST);
            var errorResponse = new RequestErrorResponse("Error making cluster tools request for " + command, e.getMessage(),
                    CacheOperationStatus.ERROR);
            context.json(errorResponse);
        }
    }
}
