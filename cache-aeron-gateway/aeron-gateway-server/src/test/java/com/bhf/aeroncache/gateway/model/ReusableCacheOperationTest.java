package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.codecs.request.RegularStringCacheRequestEncoder;
import com.bhf.aeroncache.gateway.messages.GatewayBulkRequestDecoder;
import com.bhf.aeroncache.gateway.messages.GatewayBulkRequestEncoder;
import com.bhf.aeroncache.gateway.messages.MessageHeaderDecoder;
import com.bhf.aeroncache.gateway.messages.MessageHeaderEncoder;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A bulk request read off a gateway frame as bytes must reach the cluster exactly as one built from Strings does.
 */
class ReusableCacheOperationTest {

    private final FlyweightList<ReusableCacheOperation> operations = new FlyweightList<>(ReusableCacheOperation::new);
    private final GatewayBulkOpsRequest request = new GatewayBulkOpsRequest();
    private final RegularStringCacheRequestEncoder encoder = new RegularStringCacheRequestEncoder();

    @Test
    @DisplayName("Should forward successive bulk requests to the cluster unchanged")
    void shouldForwardBulkRequests() {
        // Later requests are smaller, then empty, so a reused operation can't leak what it held before
        assertForwarded(new BulkCacheOpsRequest("bulk-é", List.of(
                operation(BulkOperationType.ADD_ITEM, 500, 0, "op-1", "cache", "ключ", "{\"v\":\"★\"}"),
                operation(BulkOperationType.INCREMENT_COUNTER, 0, -7, "op-2", "counters", "hits", ""),
                operation(BulkOperationType.CLEAR_CACHE, 0, 0, "", "cache", "", ""))));
        assertForwarded(new BulkCacheOpsRequest("b", List.of(
                operation(BulkOperationType.GET_ITEM, 0, 0, "x", "c", "k", ""))));
        assertForwarded(new BulkCacheOpsRequest("empty", List.of()));
    }

    private void assertForwarded(BulkCacheOpsRequest expected) {
        var frame = new ExpandableArrayBuffer();
        var bulk = new GatewayBulkRequestEncoder().wrapAndApplyHeader(frame, 0, new MessageHeaderEncoder());
        var group = bulk.operationsCount(expected.operations().size());
        for (var op : expected.operations()) {
            group.next()
                    .operationType(com.bhf.aeroncache.gateway.messages.BulkOperationType.valueOf(op.operationType().name()))
                    .ttl(op.ttl())
                    .counterValue(op.counterValue())
                    .requestId(op.requestId())
                    .cacheId(op.cacheId())
                    .key(op.key())
                    .value(op.value());
        }
        bulk.correlationId(expected.requestId());

        var decoder = new GatewayBulkRequestDecoder().wrapAndApplyHeader(frame, 0, new MessageHeaderDecoder());
        operations.reset();
        for (var op : decoder.operations()) {
            operations.next().wrap(BulkOperationType.valueOf(op.operationType().name()), op);
        }
        var requestId = new UnsafeBuffer(0, 0);
        decoder.wrapCorrelationId(requestId);
        request.set(requestId, operations.view());

        var fromText = new ExpandableArrayBuffer();
        var fromBytes = new ExpandableArrayBuffer();
        int textLength = encoder.encodeBulkOperations(expected.requestId(), expected, fromText);
        int bytesLength = encoder.encodeBulkOperations(requestId, request, fromBytes);
        assertArrayEquals(bytes(fromText, textLength), bytes(fromBytes, bytesLength));

        // The String accessors agree, for anything that reads an operation through its interface
        assertEquals(expected.requestId(), request.requestId());
        for (int i = 0; i < expected.operations().size(); i++) {
            var op = request.operations().get(i);
            assertEquals(expected.operations().get(i), operation(op.operationType(), op.ttl(), op.counterValue(),
                    op.requestId(), op.cacheId(), op.key(), op.value()));
        }
    }

    private static CacheOperationRequest operation(BulkOperationType type, long ttl, long counterValue,
                                                   String requestId, String cacheId, String key, String value) {
        return new CacheOperationRequest(type, ttl, counterValue, requestId, cacheId, key, value);
    }

    private static byte[] bytes(ExpandableArrayBuffer buffer, int length) {
        var bytes = new byte[length];
        buffer.getBytes(0, bytes);
        return bytes;
    }
}
