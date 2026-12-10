package com.bhf.aeroncache.fanout.handlers;

import com.bhf.aeroncache.fanout.client.GatewayFanoutClient;
import com.bhf.aeroncache.fanout.client.GatewayResult;
import com.bhf.aeroncache.http.responses.AggregatedPurgeResponse;
import com.bhf.aeroncache.http.responses.ClusterToolsResponse;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayInfoFanoutResponse;
import com.bhf.aeroncache.models.snapshot.SnapshotInfoResponse;
import com.fasterxml.jackson.core.type.TypeReference;
import io.javalin.http.Context;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies that the {@code /api/v1/multi/...} snapshot handlers serve the raw per-backend list
 * ({@link GatewayResult} per gateway) rather than collapsing it into the single representative
 * result the non-multi handlers return.
 */
class FanoutRouteHandlersTest {

    @Test
    void multiSnapshotInfoServesPerBackendListRatherThanRepresentative() {
        // Arrange - two gateways reporting distinct snapshot state, one with a snapshot present.
        var client = mock(GatewayFanoutClient.class);
        var ctx = mock(Context.class);
        var present = new SnapshotInfoResponse(true, 100L, 0L, 1L, 7L, 2, 2048L, null);
        var absent = new SnapshotInfoResponse(false, -1L, -1L, -1L, -1L, 0, 0L, null);
        List<GatewayResult<SnapshotInfoResponse>> perBackend = List.of(
                GatewayResult.ok("http://cache-a:7070", present),
                GatewayResult.ok("http://cache-b:7070", absent));
        when(client.getAll(eq("/api/v1/snapshot-info"), any(TypeReference.class))).thenReturn((List) perBackend);
        var handlers = new FanoutRouteHandlers(client, mock(GatewayFanoutClient.class));

        // Act
        handlers.handleGetSnapshotInfoMulti(ctx);

        // Assert - the exact per-backend list is served, not a single representative SnapshotInfoResponse.
        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(ctx).json(captor.capture());
        assertInstanceOf(List.class, captor.getValue());
        assertEquals(perBackend, captor.getValue());
    }

    @Test
    void multiSnapshotServesPerBackendClusterToolsResults() {
        // Arrange - one gateway snapshots cleanly, the other reports a non-zero exit code.
        var client = mock(GatewayFanoutClient.class);
        var ctx = mock(Context.class);
        List<GatewayResult<ClusterToolsResponse>> perBackend = List.of(
                GatewayResult.ok("http://cache-a:7070", new ClusterToolsResponse("snapshot", "folder-a", 0)),
                GatewayResult.ok("http://cache-b:7070", new ClusterToolsResponse("snapshot", "folder-b", -1)));
        when(client.postAll(eq("/api/v1/snapshot"), eq(""), any(TypeReference.class))).thenReturn((List) perBackend);
        var handlers = new FanoutRouteHandlers(client, mock(GatewayFanoutClient.class));

        // Act
        handlers.handleSnapshotMulti(ctx);

        // Assert - both backends' results are served individually, so a failed backend stays visible.
        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(ctx).json(captor.capture());
        assertEquals(perBackend, captor.getValue());
    }

    @Test
    void multiSnapshotAndPurgeServesPerBackendPurgeResponsesRatherThanMerged() {
        // Arrange - two gateways each returning their own aggregated purge response.
        var client = mock(GatewayFanoutClient.class);
        var ctx = mock(Context.class);
        var a = new AggregatedPurgeResponse(true, 1024L, "reclaimed on a", List.of());
        var b = new AggregatedPurgeResponse(true, 2048L, "reclaimed on b", List.of());
        List<GatewayResult<AggregatedPurgeResponse>> perBackend = List.of(
                GatewayResult.ok("http://cache-a:7070", a),
                GatewayResult.ok("http://cache-b:7070", b));
        when(client.postAll(eq("/api/v1/snapshot-and-purge"), eq(""), any(TypeReference.class)))
                .thenReturn((List) perBackend);
        var handlers = new FanoutRouteHandlers(client, mock(GatewayFanoutClient.class));

        // Act
        handlers.handleSnapshotAndPurgeMulti(ctx);

        // Assert - each backend's purge response is served separately, not summed into one.
        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(ctx).json(captor.capture());
        assertInstanceOf(List.class, captor.getValue());
        assertEquals(perBackend, captor.getValue());
    }

    @Test
    void gatewayInfoFansOutToInfoClientAndSummarisesReachability() {
        // Arrange - the info client (not the admin client) reports one reachable gateway and one down.
        var adminClient = mock(GatewayFanoutClient.class);
        var infoClient = mock(GatewayFanoutClient.class);
        var ctx = mock(Context.class);
        var httpInfo = new GatewayInfo("HTTP", null, null, "CLUSTERED", false, false, null, null, null);
        List<GatewayResult<GatewayInfo>> perGateway = List.of(
                GatewayResult.ok("http://cache-http-a:7070", httpInfo),
                GatewayResult.failure("http://cache-ws-a:7070", "status 503"));
        when(infoClient.getAll(eq("/gatewayInfo"), any(TypeReference.class))).thenReturn((List) perGateway);
        var handlers = new FanoutRouteHandlers(adminClient, infoClient);

        // Act
        handlers.handleGetGatewayInfo(ctx);

        // Assert - every gateway is listed, reachable is counted, and the unreachable one carries its error.
        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(ctx).json(captor.capture());
        assertInstanceOf(GatewayInfoFanoutResponse.class, captor.getValue());
        var response = (GatewayInfoFanoutResponse) captor.getValue();
        assertEquals(2, response.total());
        assertEquals(1, response.reachable());
        assertEquals(httpInfo, response.gateways().get(0).info());
        assertEquals(false, response.gateways().get(1).ok());
        assertEquals("status 503", response.gateways().get(1).error());
    }
}
