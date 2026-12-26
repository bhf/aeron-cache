package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.codecs.request.CacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.RegularStringCacheRequestEncoder;
import com.bhf.aeroncache.codecs.response.CacheResponseDecoder;
import com.bhf.aeroncache.codecs.response.ReusableStringCacheResponseDecoder;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.requests.BulkCacheOpsRequestDetails;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.TestUtils;
import com.bhf.aeroncache.services.subscription.CacheSubscriptionService;
import com.bhf.aeroncache.services.tracing.CacheTracingService;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import io.aeron.cluster.service.ClientSession;
import io.aeron.logbuffer.Header;
import org.agrona.AbstractMutableDirectBuffer;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.bhf.aeroncache.services.TestUtils.assertRequestIdCacheIdMatch;
import static com.bhf.aeroncache.services.TestUtils.getCacheOperation;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * Test bulk ops with operations on unknown caches.
 */
class BulkOpsUnknownCacheTest {

    public static final String UNKNOWN_CACHE_ID = "bulk-unknown";
    private final Header header = new Header(0, 0);
    private final CacheResponseDecoder cacheResponseDecoder = new ReusableStringCacheResponseDecoder();
    private final CacheRequestEncoder cacheRequestEncoder = new RegularStringCacheRequestEncoder();
    private MutableDirectBuffer requestBuffer;
    private MutableDirectBuffer responseBuffer;
    private BulkCacheOpsResult<ReusableString,ReusableString,ReusableString> result;
    private SBEDecodingCacheClusterService sut;
    private CacheTracingService tracingService;

    @BeforeEach
    void setup() {
        tracingService = Mockito.mock(CacheTracingService.class);
        sut = new SBEDecodingCacheClusterService("node0", tracingService, TestUtils.getCacheManagerFactory());
        sut.onStart(TestUtils.getMockedCluster(), null);
        sut.subscriptionService = Mockito.mock(CacheSubscriptionService.class);
        sut.countersSubscriptionService = Mockito.mock(CacheSubscriptionService.class);
        responseBuffer = new ExpandableArrayBuffer();
        requestBuffer = new ExpandableArrayBuffer();
        result = new BulkCacheOpsResult<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
    }

    @Test
    @DisplayName("Should handle multiple bulk add and get item operations in order")
    @HappyPath
    void shouldHandleMultiAddBulkOperationInOrder() {
        // Arrange
        List<DirectBuffer> responseFrames = new ArrayList<>();
        ClientSession session = TestUtils.getFrameCapturingSession(responseFrames);

        var requestId = UUID.randomUUID().toString();
        List<CacheOperationRequest> ops = List.of(
                getCacheOperation(BulkOperationType.ADD_ITEM, UNKNOWN_CACHE_ID, "key", "value", 0),
                getCacheOperation(BulkOperationType.GET_ITEM, UNKNOWN_CACHE_ID, "key", "", 0),
                getCacheOperation(BulkOperationType.REMOVE_ITEM, UNKNOWN_CACHE_ID, "key", "", 0),
                getCacheOperation(BulkOperationType.CLEAR_CACHE, UNKNOWN_CACHE_ID, "", "", 0),
                getCacheOperation(BulkOperationType.DELETE_CACHE, UNKNOWN_CACHE_ID, "", "", 0),
                getCacheOperation(BulkOperationType.PATCH_ITEM, UNKNOWN_CACHE_ID, "key", "{\"b\":3}", 0)
        );

        BulkCacheOpsRequest bulkRequest = new BulkCacheOpsRequest(requestId, ops);
        int length = cacheRequestEncoder.encodeBulkOperations(requestId, bulkRequest, requestBuffer);

        // Act
        sut.onSessionMessage(session, System.currentTimeMillis(), requestBuffer, 0, length, header);
        // The response may be published across several batches; accumulate every frame's results in order.
        var opResults = TestUtils.decodeBulkOpsFrames(responseFrames, cacheResponseDecoder, result);

        // Assert
        assertEquals(requestId, result.getRequestId());
        assertEquals(6, opResults.size());

        // Add item assertions
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, opResults.get(0).getOperationStatus());
        assertRequestIdCacheIdMatch(ops, opResults, 0);

        // Get item assertions
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, opResults.get(1).getOperationStatus());
        assertRequestIdCacheIdMatch(ops, opResults, 1);
        verifyNoInteractions(sut.subscriptionService);

        // Remove item assertions
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, opResults.get(2).getOperationStatus());
        assertRequestIdCacheIdMatch(ops, opResults, 2);

        // Clear cache assertions
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, opResults.get(3).getOperationStatus());
        assertRequestIdCacheIdMatch(ops, opResults, 3);
        verifyNoInteractions(sut.subscriptionService);

        // Delete cache assertions
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, opResults.get(4).getOperationStatus());
        assertRequestIdCacheIdMatch(ops, opResults, 4);
        verifyNoInteractions(sut.subscriptionService);

        // Patch item assertions
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, opResults.get(5).getOperationStatus());
        assertRequestIdCacheIdMatch(ops, opResults, 5);
        verifyNoInteractions(sut.subscriptionService);




        // Calling the tracing service is part of the public API of the SUT
        verify(tracingService, times(1)).startBulkOpsRequest(any(BulkCacheOpsRequestDetails.class));
        verify(tracingService, times(1)).endBulkOpsRequest(any(BulkCacheOpsRequestDetails.class));
    }

}
