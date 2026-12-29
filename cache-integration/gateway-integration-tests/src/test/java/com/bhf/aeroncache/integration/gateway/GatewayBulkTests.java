package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.gateway.client.model.GatewayBulkOp;
import com.bhf.aeroncache.gateway.client.model.GatewayBulkOpResult;
import com.bhf.aeroncache.gateway.messages.BulkOperationType;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Bulk-operation behaviour: applying a mixed batch of cache and counter operations in one request (with
 * per-operation request ids echoed in order), and accumulating a bulk response across batch boundaries.
 * Shared by every gateway backend via {@link AbstractGatewayEndToEndTest}.
 */
interface GatewayBulkTests extends GatewayEndToEndTestSupport {

    @Test
    @DisplayName("Should apply a mixed batch of cache and counter operations in one bulk request")
    default void shouldApplyMixedBulkOperations() {
        // Arrange: a single bulk request that mixes regular-cache and counter operations. Each operation
        // carries its own requestId, echoed on the matching result (results also come back in order).
        var regCache = uniqueCache("bulk-reg");
        var cntCache = uniqueCache("bulk-cnt");
        var bulkCorr = correlationId();

        var operations = List.of(
                new GatewayBulkOp(BulkOperationType.CREATE_CACHE, 0L, 0L, "op-create", regCache, null, null),
                new GatewayBulkOp(BulkOperationType.ADD_ITEM, 0L, 0L, "op-add", regCache, "k1", "v1"),
                new GatewayBulkOp(BulkOperationType.GET_ITEM, 0L, 0L, "op-get", regCache, "k1", null),
                new GatewayBulkOp(BulkOperationType.CREATE_COUNTER_CACHE, 0L, 0L, "op-create-cnt", cntCache, null, null),
                new GatewayBulkOp(BulkOperationType.ADD_COUNTER, 0L, 5L, "op-add-cnt", cntCache, "hits", null),
                new GatewayBulkOp(BulkOperationType.INCREMENT_COUNTER, 0L, 3L, "op-inc-cnt", cntCache, "hits", null),
                new GatewayBulkOp(BulkOperationType.GET_COUNTER, 0L, 0L, "op-get-cnt", cntCache, "hits", null));

        // Act
        client().bulkOperations(bulkCorr, operations);
        await().atMost(30, SECONDS).until(() -> listener().bulkResponses.containsKey(bulkCorr));

        // Assert: one result per operation, in request order, all successful.
        List<GatewayBulkOpResult> results = listener().bulkResponses.get(bulkCorr);
        assertEquals(operations.size(), results.size(), "expected one result per bulk operation");
        for (GatewayBulkOpResult result : results) {
            assertEquals(OperationStatus.SUCCESS, result.status(), "bulk op " + result.requestId() + " did not succeed");
        }
        // Per-operation requestIds are echoed in order.
        assertEquals(List.of("op-create", "op-add", "op-get", "op-create-cnt", "op-add-cnt", "op-inc-cnt", "op-get-cnt"),
                results.stream().map(GatewayBulkOpResult::requestId).toList());
        // The regular GET_ITEM read the value written earlier in the same batch...
        assertEquals("v1", results.get(2).value());
        // ...and the bulk GET_COUNTER reflects the batch's add (5) then increment (+3), the numeric
        // counter value marshalled back as a string-encoded number.
        assertEquals("8", results.get(6).value());

        // The mutations are also durable outside the bulk request.
        assertEquals(Map.of("k1", "v1"), fetchEntries(regCache));
        var getCounterCorr = correlationId();
        client().getCounterEntry(getCounterCorr, cntCache, "hits");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(getCounterCorr));
        assertEquals("8", listener().commandResponses.get(getCounterCorr).value());
    }

    @Test
    @DisplayName("Should stream each bulk counter change exactly once to subscribers")
    default void shouldStreamBulkCounterChangesOnce() {
        // Arrange
        var cacheId = uniqueCache("bulk-cnt-stream");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var subCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr, cacheId, "hits", 0L, TTL_NONE);
        awaitCommandSuccess(addCorr);
        client().subscribe(subCorr, List.of(cacheId), false, true);
        awaitSubscribeAck(subCorr);

        // Act: the marker is streamed last, so once it arrives any duplicate has arrived too.
        client().bulkOperations(correlationId(), List.of(
                new GatewayBulkOp(BulkOperationType.INCREMENT_COUNTER, 0L, 5L, "op-inc", cacheId, "hits", null),
                new GatewayBulkOp(BulkOperationType.DECREMENT_COUNTER, 0L, 2L, "op-dec", cacheId, "hits", null),
                new GatewayBulkOp(BulkOperationType.SET_COUNTER, 0L, 42L, "op-set", cacheId, "hits", null),
                new GatewayBulkOp(BulkOperationType.ADD_COUNTER, 0L, 1L, "op-marker", cacheId, "marker", null)));
        await().atMost(30, SECONDS).until(() -> streamed(UpdateEventType.ADD_ITEM, cacheId, "marker"));

        // Assert
        assertEquals(List.of("5", "3", "42"), streamedValues(cacheId, "hits"));
    }

    @Test
    @DisplayName("Should return all bulk operation results accumulated across multiple batches when more than one batch is needed")
    default void shouldReturnAllBulkResultsAcrossMultipleBatches() {
        // Arrange - a bulk request whose response spans more than a single 100-entry batch. This relies on
        // the 128m term length configured for the harness so the ~15k request fits in one Aeron message.
        var cacheId = uniqueCache("bulk-batched");
        var bulkCorr = correlationId();
        int itemCount = 250;

        var operations = new ArrayList<GatewayBulkOp>();
        operations.add(new GatewayBulkOp(BulkOperationType.CREATE_CACHE, 0L, 0L, "op-create", cacheId, null, null));
        for (int i = 0; i < itemCount; i++) {
            operations.add(new GatewayBulkOp(BulkOperationType.ADD_ITEM, 0L, 0L, "op-add-" + i, cacheId, "k" + i, "v" + i));
        }

        // Act
        client().bulkOperations(bulkCorr, operations);
        await().atMost(30, SECONDS).until(() -> listener().bulkResponses.containsKey(bulkCorr));

        // Assert - one result per operation, all successful, nothing dropped across batch boundaries.
        List<GatewayBulkOpResult> results = listener().bulkResponses.get(bulkCorr);
        assertEquals(operations.size(), results.size(), "expected one result per bulk operation across batches");
        for (GatewayBulkOpResult result : results) {
            assertEquals(OperationStatus.SUCCESS, result.status(), "bulk op " + result.requestId() + " did not succeed");
        }
        Set<String> requestIds = results.stream().map(GatewayBulkOpResult::requestId).collect(Collectors.toSet());
        assertEquals(operations.size(), requestIds.size(), "expected every per-operation requestId to be present and distinct");
    }
}
