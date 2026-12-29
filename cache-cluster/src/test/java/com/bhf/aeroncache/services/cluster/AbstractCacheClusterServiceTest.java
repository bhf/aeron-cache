package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.codecs.request.CacheRequestDecoder;
import com.bhf.aeroncache.codecs.response.CacheResponseEncoder;
import com.bhf.aeroncache.codecs.response.CountersCacheResponseEncoder;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.requests.*;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.CacheTimerService;
import com.bhf.aeroncache.services.cachemanager.CacheManager;
import com.bhf.aeroncache.services.cachemanager.CacheManagerFactory;
import com.bhf.aeroncache.services.cachemanager.CacheSchemaDetailsProvider;
import com.bhf.aeroncache.services.cachemanager.CountersCacheManager;
import com.bhf.aeroncache.services.subscription.CacheSubscriptionService;
import com.bhf.aeroncache.services.tracing.CacheTracingService;
import com.bhf.aeroncache.types.ReusableString;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.cluster.service.ClientSession;
import io.aeron.cluster.service.Cluster;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AbstractCacheClusterServiceTest {

    private TestCacheClusterService sut;

    @Mock
    private CacheManagerFactory<ReusableString, ReusableString, ReusableString> cacheManagerFactory;

    @Mock
    private CountersCacheManager<ReusableString, ReusableString, ReusableLong> countersCacheManager;

    @Mock
    private CacheManager<ReusableString, ReusableString, ReusableString> cacheManager;

    @Mock
    private CacheTracingService tracingService;

    @Mock
    private CacheTimerService<ReusableString, ReusableString> cacheTimerService;

    @Mock
    private CacheTimerService<ReusableString, ReusableString> cacheCountersTimerService;

    @Mock
    private ExclusivePublication snapshotPublication;

    @Mock
    private Image snapshotImage;

    @Mock
    private Cluster cluster;

    @Mock
    private CacheSchemaDetailsProvider schemaDetailsProvider;

    @BeforeEach
    void setUp() throws Exception {
        Supplier<ReusableString> stringSupplier = ReusableString::new;
        when(cacheManagerFactory.getIndexSupplier()).thenReturn(stringSupplier);
        when(cacheManagerFactory.getKeySupplier()).thenReturn(stringSupplier);
        when(cacheManagerFactory.getValueSupplier()).thenReturn(ReusableString::new);
        when(cacheManagerFactory.getCacheManager()).thenReturn(cacheManager);
        when(cacheManagerFactory.getSchemaDetailsProvider()).thenReturn(schemaDetailsProvider);
        when(cacheManagerFactory.getCountersCacheManager()).thenReturn(countersCacheManager);

        sut = new TestCacheClusterService("test-node", tracingService, cacheManagerFactory);

        setTimerServiceWithReflection();
        setCountersTimerServiceWithReflection();
        setClusterWithReflection();
    }

    private void setClusterWithReflection() throws NoSuchFieldException, IllegalAccessException {
        Field clusterField = AbstractCacheClusterService.class.getDeclaredField("cluster");
        clusterField.setAccessible(true);
        clusterField.set(sut, cluster);
    }

    /**
     * Use a reflection based approach to set the {@link CacheTimerService} rather than onStart()
     * based orchestration.
     *
     * @throws NoSuchFieldException
     * @throws IllegalAccessException
     */
    private void setTimerServiceWithReflection() throws NoSuchFieldException, IllegalAccessException {
        Field timerField = AbstractCacheClusterService.class.getDeclaredField("cacheTimerService");
        timerField.setAccessible(true);
        timerField.set(sut, cacheTimerService);
    }

    private void setCountersTimerServiceWithReflection() throws NoSuchFieldException, IllegalAccessException {
        Field timerField = AbstractCacheClusterService.class.getDeclaredField("cacheCountersTimerService");
        timerField.setAccessible(true);
        timerField.set(sut, cacheCountersTimerService);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate to internal services when taking snapshot")
    void shouldTakeSnapshot() {
        // Arrange
        when(cacheTimerService.onTakeSnapshot(eq(snapshotPublication), any(MutableDirectBuffer.class))).thenReturn(100);

        // Act
        sut.onTakeSnapshot(snapshotPublication);

        // Assert
        verify(cacheTimerService).onTakeSnapshot(eq(snapshotPublication), any(MutableDirectBuffer.class));
        verify(snapshotPublication).offer(any(MutableDirectBuffer.class), eq(0), eq(100));
        verify(cacheManager).takeSnapshot(snapshotPublication, cluster);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate to internal services when loading snapshot")
    void shouldLoadSnapshot() {
        // Act
        sut.loadSnapshot(cluster, snapshotImage);

        // Assert
        verify(cacheTimerService).loadSnapshot(cluster, snapshotImage);
        verify(cacheManager).loadSnapshot(snapshotImage);
    }

    private void invokeBulkOps() {
        sut.handleBulkOpsRequest(null, null, 0, cacheManager, countersCacheManager, null, null,
                null, null, ReusableLong::new, cacheTimerService, cacheCountersTimerService);
    }

    private static int bulkOpsPublishBatchSize() throws Exception {
        Field field = AbstractCacheClusterService.class.getDeclaredField("BULK_OPS_PUBLISH_BATCH_SIZE");
        field.setAccessible(true);
        return field.getInt(null);
    }

    @Test
    @DisplayName("Should publish a bulk ops response in chunks, end-of-batch only on the final chunk")
    void shouldPublishBulkOpsResponseInChunks() throws Exception {
        // Arrange - a bulk request with more operations than the configured publish batch size, sized so the
        // response spans three chunks with a partial final chunk regardless of how the batch size is tuned.
        int batchSize = bulkOpsPublishBatchSize();
        int opCount = batchSize * 2 + 1;

        var createCacheResult = new CreateCacheResult<>(new ReusableString());
        createCacheResult.setStatus(CacheOperationStatus.SUCCESS);
        when(cacheManager.createCache(any())).thenReturn(createCacheResult);

        var request = new BulkCacheOpsRequestDetails<>((Supplier<ReusableString>) ReusableString::new,
                (Supplier<ReusableString>) ReusableString::new, (Supplier<ReusableString>) ReusableString::new);
        request.setRequestId("bulk-chunked");
        for (int i = 0; i < opCount; i++) {
            request.addOperation(BulkOperationType.CREATE_CACHE, 0, 0, "op-" + i, ReusableString.build("cache-" + i), ReusableString.build(""), ReusableString.build(""));
        }
        sut.bulkRequestToReturn = request;

        // Act
        invokeBulkOps();

        // Assert - every full chunk is bounded by the batch size, nothing is dropped, and only the final
        // chunk carries the end-of-batch marker.
        var chunkSizes = sut.bulkPublishChunkSizes;
        int chunks = chunkSizes.size();
        assertTrue(chunks > 1, "response should be published across multiple chunks");
        assertEquals(opCount, chunkSizes.stream().mapToInt(Integer::intValue).sum(), "every operation result must be published exactly once");
        for (int i = 0; i < chunks - 1; i++) {
            assertEquals(batchSize, chunkSizes.get(i), "intermediate chunk " + i + " should be a full batch");
            assertFalse(sut.bulkPublishEobFlags.get(i), "intermediate chunk " + i + " must not be end-of-batch");
        }
        assertTrue(chunkSizes.get(chunks - 1) <= batchSize, "final chunk must not exceed the batch size");
        assertTrue(sut.bulkPublishEobFlags.get(chunks - 1), "final chunk must be end-of-batch");
    }

    @Test
    @DisplayName("Should publish a single end-of-batch chunk for an empty bulk ops request")
    void shouldPublishSingleChunkForEmptyBulkOps() {
        // Arrange - a bulk request with no operations.
        var request = new BulkCacheOpsRequestDetails<>((Supplier<ReusableString>) ReusableString::new,
                (Supplier<ReusableString>) ReusableString::new, (Supplier<ReusableString>) ReusableString::new);
        request.setRequestId("bulk-empty");
        sut.bulkRequestToReturn = request;

        // Act
        invokeBulkOps();

        // Assert - exactly one (empty) chunk, flagged end-of-batch, so the client still gets a terminating frame.
        assertEquals(List.of(0), sut.bulkPublishChunkSizes);
        assertEquals(List.of(true), sut.bulkPublishEobFlags);
    }

    @ParameterizedTest
    @EnumSource(BulkOperationType.class)
    @DisplayName("Should dispatch each bulk operation type to its handler and record exactly one result")
    void shouldDispatchEachBulkOperationType(BulkOperationType type) {
        // Arrange - a bulk request carrying a single operation of the type under test, with the per-type
        // collaborator stubs in place. arrangeBulkOp returns the status the operation is expected to
        // record, or null for the NONE type, which records nothing.
        CacheOperationStatus expected = arrangeBulkOp(type);
        var request = new BulkCacheOpsRequestDetails<>((Supplier<ReusableString>) ReusableString::new,
                (Supplier<ReusableString>) ReusableString::new, (Supplier<ReusableString>) ReusableString::new);
        request.setRequestId("bulk-" + type);
        request.addOperation(type, 0, 0, "op-0", ReusableString.build("cache-0"),
                ReusableString.build("key-0"), ReusableString.build("val-0"));
        sut.bulkRequestToReturn = request;

        // Act
        invokeBulkOps();

        // Assert - the single operation is published in one end-of-batch chunk. Every type but NONE
        // records exactly one result carrying the expected status; NONE is ignored and records nothing.
        assertEquals(List.of(true), sut.bulkPublishEobFlags, "a single end-of-batch chunk is published");
        if (expected == null) {
            assertEquals(List.of(0), sut.bulkPublishChunkSizes, "NONE records no operation result");
            assertTrue(sut.bulkPublishStatuses.isEmpty(), "NONE records no operation status");
        } else {
            assertEquals(List.of(1), sut.bulkPublishChunkSizes, "exactly one operation result is recorded");
            assertEquals(List.of(expected), sut.bulkPublishStatuses, "the recorded status matches the handler outcome");
        }
    }

    /**
     * Stubs the collaborators a single bulk operation of {@code type} touches and returns the status it
     * is expected to record. Types whose happy path would call an un-stubbed post-handler (patch) or a
     * missing cache (add) are driven down their failure branch, which still exercises the dispatch arm
     * and the per-operation handler. Returns {@code null} for {@link BulkOperationType#NONE}.
     */
    private CacheOperationStatus arrangeBulkOp(BulkOperationType type) {
        return switch (type) {
            case CREATE_CACHE -> {
                when(cacheManager.createCache(any())).thenReturn(createResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case CLEAR_CACHE -> {
                when(cacheManager.clearCache(any())).thenReturn(clearResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case DELETE_CACHE -> {
                when(cacheManager.deleteCache(any())).thenReturn(deleteResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case REMOVE_ITEM -> {
                when(cacheManager.removeCacheEntry(any(), any())).thenReturn(removeResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case GET_ITEM -> {
                when(cacheManager.getCacheEntry(any(), any())).thenReturn(getResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case PATCH_ITEM -> {
                // Driven down the non-success branch so the (un-overridden, encoder-dependent) post-patch
                // handler is not invoked with the null encoder the bulk path passes.
                when(cacheManager.patchValue(any(), any(), any())).thenReturn(patchResult(CacheOperationStatus.UNKNOWN_CACHE));
                yield CacheOperationStatus.UNKNOWN_CACHE;
            }
            case CREATE_COUNTER_CACHE -> {
                when(countersCacheManager.createCache(any())).thenReturn(createResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case CLEAR_COUNTER_CACHE -> {
                when(countersCacheManager.clearCache(any())).thenReturn(clearResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case DELETE_COUNTER_CACHE -> {
                when(countersCacheManager.deleteCache(any())).thenReturn(deleteResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case REMOVE_COUNTER -> {
                when(countersCacheManager.removeCacheEntry(any(), any())).thenReturn(removeResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case GET_COUNTER -> {
                when(countersCacheManager.getCacheEntry(any(), any())).thenReturn(getCounterResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case INCREMENT_COUNTER -> {
                when(countersCacheManager.incrementCounter(any(), any(), anyLong())).thenReturn(counterResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case DECREMENT_COUNTER -> {
                when(countersCacheManager.decrementCounter(any(), any(), anyLong())).thenReturn(counterResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            case SET_COUNTER -> {
                when(countersCacheManager.setCounter(any(), any(), anyLong())).thenReturn(counterResult(CacheOperationStatus.SUCCESS));
                yield CacheOperationStatus.SUCCESS;
            }
            // No stubbing: getCache returns null and dynamic creation is off, so the add fails as an
            // unknown cache without reaching the cache's add path.
            case ADD_ITEM, ADD_COUNTER -> CacheOperationStatus.UNKNOWN_CACHE;
            // No stubbing: the timer service reports nothing cancelled, so the cancel is an unknown key.
            case CANCEL_ITEM, CANCEL_COUNTER -> CacheOperationStatus.UNKNOWN_KEY;
            case NONE -> null;
        };
    }

    private static CreateCacheResult<ReusableString> createResult(CacheOperationStatus status) {
        var result = new CreateCacheResult<>(new ReusableString());
        result.setStatus(status);
        return result;
    }

    private static ClearCacheResult<ReusableString> clearResult(CacheOperationStatus status) {
        var result = new ClearCacheResult<>(new ReusableString());
        result.setStatus(status);
        return result;
    }

    private static DeleteCacheResult<ReusableString> deleteResult(CacheOperationStatus status) {
        var result = new DeleteCacheResult<>(new ReusableString());
        result.setStatus(status);
        return result;
    }

    private static RemoveCacheEntryResult<ReusableString, ReusableString> removeResult(CacheOperationStatus status) {
        var result = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(status);
        return result;
    }

    private static GetCacheEntryResult<ReusableString, ReusableString, ReusableString> getResult(CacheOperationStatus status) {
        var result = new GetCacheEntryResult<>(new ReusableString(), ReusableString.build("key-0"), ReusableString.build("val-0"));
        result.setStatus(status);
        return result;
    }

    private static GetCacheEntryResult<ReusableString, ReusableString, ReusableLong> getCounterResult(CacheOperationStatus status) {
        var result = new GetCacheEntryResult<>(new ReusableString(), ReusableString.build("key-0"), new ReusableLong());
        result.setStatus(status);
        return result;
    }

    private static PatchValueResult<ReusableString, ReusableString, ReusableString> patchResult(CacheOperationStatus status) {
        var result = new PatchValueResult<>(new ReusableString(), ReusableString.build("key-0"), ReusableString.build("val-0"));
        result.setStatus(status);
        return result;
    }

    private static CounterOperationResult<ReusableString, ReusableString> counterResult(CacheOperationStatus status) {
        var result = new CounterOperationResult<>(new ReusableString(), new ReusableString());
        result.setStatus(status);
        return result;
    }

    /**
     * Concrete implementation for this test.
     */
    static class TestCacheClusterService extends AbstractCacheClusterService<ReusableString, ReusableString, ReusableString> {
        protected TestCacheClusterService(String nodeId, CacheTracingService tracingService, CacheManagerFactory<ReusableString, ReusableString, ReusableString> cacheManagerFactory) {
            super(nodeId, tracingService, cacheManagerFactory);
        }

        @Override
        protected <VT extends Reusable> GetAllCacheEntriesRequestDetails<ReusableString> getAllCacheEntriesRequestDetails(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, GetAllCacheEntriesRequestDetails<ReusableString> getAllCacheEntriesRequestDetails) {return null;}

        @Override
        protected <VT extends Reusable> ClearCacheRequestDetails<ReusableString> getClearCacheRequestDetails(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, ClearCacheRequestDetails<ReusableString> clearCacheRequestDetails) {
            return null;
        }

        @Override
        protected <VT extends Reusable> RemoveCacheEntryRequestDetails<ReusableString, ReusableString> getRemoveCacheEntryRequestDetails(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, RemoveCacheEntryRequestDetails<ReusableString, ReusableString> removeCacheEntryRequestDetails) {
            return null;
        }

        @Override
        protected <VT extends Reusable> GetCacheEntryRequestDetails<ReusableString, ReusableString> getCacheEntryRequestDetails(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, GetCacheEntryRequestDetails<ReusableString, ReusableString> getCacheEntryRequestDetails) {
            return null;
        }

        @Override
        protected <VT extends Reusable> GetCacheEntryRequestDetails<ReusableString, ReusableString> getCacheEntryRequestDetails(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, GetCacheEntryRequestDetails<ReusableString, ReusableString> getCacheEntryRequestDetails, DirectBuffer requestIdView) {
            return null;
        }


        @Override
        protected <VT extends Reusable> DeleteCacheRequestDetails<ReusableString> getDeleteCacheRequestDetails(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, DeleteCacheRequestDetails<ReusableString> deleteCacheRequestDetails) {
            return null;
        }

        @Override
        protected <VT extends Reusable> GetCacheStatsRequestDetails getCacheStatsRequestDetails(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, GetCacheStatsRequestDetails getCacheStatsRequestDetails) {
            return null;
        }

        @Override
        protected <VT extends Reusable> CacheSubscriptionRequestDetails<ReusableString, ReusableString> getCacheSubscriptionRequest(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, CacheSubscriptionRequestDetails<ReusableString, ReusableString> cacheSubscribeRequestDetails) {
            return null;
        }

        @Override
        protected <VT extends Reusable> CacheUnsubscribeRequestDetails<ReusableString> getCacheUnsubscribeRequest(ClientSession session, DirectBuffer buffer, int offset, CacheRequestDecoder<ReusableString, ReusableString, VT> decoder, CacheUnsubscribeRequestDetails<ReusableString> cacheUnsubscribeRequestDetails) {
            return null;
        }


        @Override protected <VT extends Reusable> AddCacheEntryRequestDetails<ReusableString, ReusableString, VT> getAddCacheEntryRequestDetails(ClientSession s, DirectBuffer b, int o, CacheRequestDecoder<ReusableString,ReusableString,VT> decoder, AddCacheEntryRequestDetails<ReusableString, ReusableString, VT> addCacheEntryRequestDetails) { return null; }
        @Override protected <VT extends Reusable> AddCacheEntryRequestDetails<ReusableString, ReusableString, VT> getAddCacheEntryRequestDetails(ClientSession s, DirectBuffer b, int o, CacheRequestDecoder<ReusableString,ReusableString,VT> decoder, AddCacheEntryRequestDetails<ReusableString, ReusableString, VT> addCacheEntryRequestDetails, DirectBuffer requestIdView) { return null; }
        /** Request details to hand back from {@link #getBulkOpsRequest}, set by bulk ops tests. */
        BulkCacheOpsRequestDetails<ReusableString, ReusableString, ReusableString> bulkRequestToReturn;
        /** End-of-batch flag captured from each bulk ops chunk published, in publish order. */
        final List<Boolean> bulkPublishEobFlags = new ArrayList<>();
        /** Operation count captured from each bulk ops chunk published, in publish order. */
        final List<Integer> bulkPublishChunkSizes = new ArrayList<>();
        /** Status of every operation result published, flattened across chunks in publish order. */
        final List<CacheOperationStatus> bulkPublishStatuses = new ArrayList<>();

        @Override
        @SuppressWarnings("unchecked")
        protected <VT extends Reusable> BulkCacheOpsRequestDetails<ReusableString, ReusableString, VT> getBulkOpsRequest(ClientSession s, DirectBuffer b, int o, BulkCacheOpsRequestDetails<ReusableString, ReusableString, VT> bulkCacheOpsRequestDetails_) {
            return (BulkCacheOpsRequestDetails<ReusableString, ReusableString, VT>) (Object) bulkRequestToReturn;
        }
        @Override protected <VT extends Reusable> void handlePostCreateCache(ReusableString cacheId, CreateCacheResult<ReusableString> cacheCreationResult, ClientSession session, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder) {}
        @Override protected <VT extends Reusable> void handlePostAddCacheEntry(ReusableString cacheId, ReusableString key, VT value, AddCacheEntryResult<ReusableString, ReusableString> addCacheEntryResult, ClientSession session, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder, CacheSubscriptionService<ReusableString, ReusableString, VT> subscriptionService, CacheSubscriptionService<ReusableString, ReusableString, VT> patchSubscriptionService, PatchValueResult<ReusableString, ReusableString, VT> mergePatchResult) {}
        @Override protected <VT extends Reusable> void handlePostAddCacheEntry(ReusableString cacheId, ReusableString key, VT value, AddCacheEntryResult<ReusableString, ReusableString> addCacheEntryResult, ClientSession session, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder, CacheSubscriptionService<ReusableString, ReusableString, VT> subscriptionService, CacheSubscriptionService<ReusableString, ReusableString, VT> patchSubscriptionService, PatchValueResult<ReusableString, ReusableString, VT> mergePatchResult, DirectBuffer requestIdView) {}
        @Override protected <VT extends Reusable> void handlePostGetCacheEntry(ReusableString cacheId, ReusableString key, GetCacheEntryResult<ReusableString, ReusableString, VT> getCacheEntryResult, ClientSession session, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder) {}
        @Override protected <VT extends Reusable> void handlePostGetCacheEntry(ReusableString cacheId, ReusableString key, GetCacheEntryResult<ReusableString, ReusableString, VT> getCacheEntryResult, ClientSession session, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder, DirectBuffer requestIdView) {}
        @Override protected <VT extends Reusable> void handlePostGetAllCacheEntries(ReusableString cacheId, GetAllCacheEntriesResult<ReusableString, ReusableString, VT> getCacheEntryResult, ClientSession session, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder) {}
        @Override protected <VT extends Reusable> void handlePostRemoveCacheEntry(ReusableString c, ReusableString k, RemoveCacheEntryResult<ReusableString, ReusableString> r, ClientSession s, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder, CacheSubscriptionService<ReusableString, ReusableString, VT> subscriptionService) {}
        @Override protected <VT extends Reusable> void handlePostRemoveTimerCacheEntry(ReusableString c, ReusableString k, RemoveCacheEntryResult<ReusableString, ReusableString> r, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder, CacheSubscriptionService<ReusableString, ReusableString, VT> subscriptionService) {}
        @Override protected <VT extends Reusable> void handlePostClearCache(ReusableString c, ClearCacheResult<ReusableString> r, ClientSession s, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder, CacheSubscriptionService<ReusableString, ReusableString, VT> subscriptionService) {}
        @Override protected <VT extends Reusable> void handlePostDeleteCache(ReusableString c, DeleteCacheResult<ReusableString> r, ClientSession s, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder, CacheSubscriptionService<ReusableString, ReusableString, VT> subscriptionService) {}
        @Override protected void handlePostIncrementCounter(ReusableString c, IncrementCounterResult<ReusableString, ReusableString> r, ClientSession s, CountersCacheResponseEncoder<ReusableString, ReusableString, ReusableLong> encoder, CacheSubscriptionService<ReusableString, ReusableString, ReusableLong> subscriptionService) {}
        @Override protected void handlePostDecrementCounter(ReusableString c, DecrementCounterResult<ReusableString, ReusableString> r, ClientSession s, CountersCacheResponseEncoder<ReusableString, ReusableString, ReusableLong> encoder, CacheSubscriptionService<ReusableString, ReusableString, ReusableLong> subscriptionService) {}
        @Override protected void handlePostSetCounter(ReusableString c, SetCounterResult<ReusableString, ReusableString> r, ClientSession s, CountersCacheResponseEncoder<ReusableString, ReusableString, ReusableLong> encoder, CacheSubscriptionService<ReusableString, ReusableString, ReusableLong> subscriptionService) {}
        @Override protected <VT extends Reusable> void handlePostGetCacheStats(CacheStatsResult<ReusableString> r, ClientSession s, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder) {}
        @Override protected <VT extends Reusable> void handlePostCacheSubscriptionRequest(CacheSubscriptionResult<ReusableString, ReusableString, VT> subscriptionRequestResult, ClientSession session, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder) {}
        @Override protected <VT extends Reusable> void handlePostCacheUnsubscribeRequest(CacheUnsubscribeResult<ReusableString> r, ClientSession s, CacheResponseEncoder<ReusableString, ReusableString, VT> encoder) {}
        @Override protected void handlePostBulkOpsRequest(BulkCacheOpsResult<ReusableString, ReusableString, ReusableString> r, ClientSession s, CacheResponseEncoder<ReusableString, ReusableString, ReusableString> encoder) {
            // Capture the state of each published chunk synchronously: the shared result flyweight is
            // recycled immediately after this call returns.
            bulkPublishEobFlags.add(r.isEndOfBatch());
            bulkPublishChunkSizes.add(r.getOperations().size());
            r.getOperations().forEach(op -> bulkPublishStatuses.add(op.getOperationStatus()));
        }
    }
}