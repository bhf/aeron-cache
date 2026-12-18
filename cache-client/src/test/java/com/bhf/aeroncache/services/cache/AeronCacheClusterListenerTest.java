package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.codecs.response.CacheResponseDecoder;
import com.bhf.aeroncache.codecs.response.CountersCacheResponseDecoder;
import com.bhf.aeroncache.services.cacheclient.CacheClientSchemDetailsProvider;
import com.bhf.aeroncache.types.ReusableString;
import io.aeron.cluster.codecs.EventCode;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.ByteOrder;

import static org.mockito.Mockito.*;

/**
 * {@link AeronCacheClusterListener} reads a message's SBE template id and dispatches to the matching decode +
 * callback. These tests drive each template id through {@link #onMessageWithTemplateId} and verify the right
 * handler on the cache or counters callbacks fires. Decoders are mocked (their decode is a no-op writing into
 * the listener's pre-allocated flyweight results), so the assertion is on the dispatch routing.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class AeronCacheClusterListenerTest {

    @Mock
    CacheResponseDecoder cacheDecoder;

    @Mock
    CountersCacheResponseDecoder counterDecoder;

    @Mock
    CacheResponseHandler cacheCallbacks;

    @Mock
    CacheResponseHandler counterCallbacks;

    AeronCacheClusterListener<ReusableString, ReusableString, ReusableString> sut;

    final TestSchemaDetails schema = new TestSchemaDetails();

    @BeforeEach
    void setup() {
        sut = new AeronCacheClusterListener<>(cacheDecoder, schema,
                ReusableString::new, ReusableString::new, ReusableString::new);
        sut.setCacheResultsCallbacks(cacheCallbacks);
        sut.setCountersResultsCallbacks(counterCallbacks);
        sut.setCountersCacheResponseDecoder(counterDecoder);
    }

    @Test
    @HappyPath
    @DisplayName("Should dispatch each cache-domain template id to the matching cache callback")
    void shouldDispatchCacheDomainMessages() {
        onMessageWithTemplateId(schema.getCacheCreatedId());
        verify(cacheCallbacks).handleCacheCreated(any());

        onMessageWithTemplateId(schema.getCacheEntryCreatedId());
        verify(cacheCallbacks).handleCacheEntryCreated(any());

        onMessageWithTemplateId(schema.getCacheEntryResultId());
        verify(cacheCallbacks).handleCacheEntryResult(any());

        onMessageWithTemplateId(schema.getCacheClearedId());
        verify(cacheCallbacks).handleCacheCleared(any());

        onMessageWithTemplateId(schema.getCacheDeletedId());
        verify(cacheCallbacks).handleCacheDeleted(any());

        onMessageWithTemplateId(schema.getCacheEntryRemovedId());
        verify(cacheCallbacks).handleCacheEntryRemoved(any());

        onMessageWithTemplateId(schema.getCacheItemRemovalCancelledId());
        verify(cacheCallbacks).handleItemRemovalCancelled(any());

        onMessageWithTemplateId(schema.getCacheEntryPatchedId());
        verify(cacheCallbacks).handleCacheEntryPatched(any());

        onMessageWithTemplateId(schema.getAllCacheEntriesResultId());
        verify(cacheCallbacks).handleAllCacheEntries(any());

        onMessageWithTemplateId(schema.getAllCacheStatsResultId());
        verify(cacheCallbacks).handleAllCacheStats(any());

        onMessageWithTemplateId(schema.getAllTimersResultId());
        verify(cacheCallbacks).handleAllTimers(any());

        onMessageWithTemplateId(schema.getCacheSubscriptionResponseId());
        verify(cacheCallbacks).handleCacheSubscribeResponse(any());

        onMessageWithTemplateId(schema.getCacheUnsubscribeResponseId());
        verify(cacheCallbacks).handleCacheUnsubscribeResponse(any());

        onMessageWithTemplateId(schema.getCacheEntryUpdateId());
        verify(cacheCallbacks).handleCacheEntryUpdated(any());

        onMessageWithTemplateId(schema.bulkOperationsResponseId());
        verify(cacheCallbacks).handleBulkOperationsResult(any());

        onMessageWithTemplateId(schema.getCacheHashResultId());
        verify(cacheCallbacks).handleCacheHash(any());
    }

    @Test
    @HappyPath
    @DisplayName("Should dispatch each counter-domain template id to the matching counters callback")
    void shouldDispatchCounterDomainMessages() {
        onMessageWithTemplateId(schema.getCounterCacheCreatedId());
        verify(counterCallbacks).handleCacheCreated(any());

        onMessageWithTemplateId(schema.getCounterCacheEntryCreatedId());
        verify(counterCallbacks).handleCacheEntryCreated(any());

        onMessageWithTemplateId(schema.getCounterCacheClearedId());
        verify(counterCallbacks).handleCacheCleared(any());

        onMessageWithTemplateId(schema.getCounterCacheDeletedId());
        verify(counterCallbacks).handleCacheDeleted(any());

        onMessageWithTemplateId(schema.getCounterCacheEntryRemovedId());
        verify(counterCallbacks).handleCacheEntryRemoved(any());

        onMessageWithTemplateId(schema.getCounterItemRemovalCancelledId());
        verify(counterCallbacks).handleItemRemovalCancelled(any());

        onMessageWithTemplateId(schema.getCounterCacheUnsubscribeResponseId());
        verify(counterCallbacks).handleCacheUnsubscribeResponse(any());

        onMessageWithTemplateId(schema.getCounterCacheEntryResultId());
        verify(counterCallbacks).handleCacheEntryResult(any());

        onMessageWithTemplateId(schema.getAllCounterCacheEntriesResultId());
        verify(counterCallbacks).handleAllCacheEntries(any());

        onMessageWithTemplateId(schema.getCounterCacheSubscriptionResponseId());
        verify(counterCallbacks).handleCacheSubscribeResponse(any());

        onMessageWithTemplateId(schema.getIncrementCounterResponseId());
        verify(counterCallbacks).handleCounterIncremented(any());

        onMessageWithTemplateId(schema.getDecrementCounterResponseId());
        verify(counterCallbacks).handleCounterDecremented(any());

        onMessageWithTemplateId(schema.getSetCounterResponseId());
        verify(counterCallbacks).handleCounterSet(any());

        onMessageWithTemplateId(schema.getCounterCacheEntryUpdateId());
        verify(counterCallbacks).handleCacheEntryUpdated(any());

        onMessageWithTemplateId(schema.getAllCounterCacheStatsResultId());
        verify(counterCallbacks).handleAllCacheStats(any());

        onMessageWithTemplateId(schema.getCounterCacheHashResultId());
        verify(counterCallbacks).handleCacheHash(any());
    }

    @Test
    @DisplayName("Should ignore an unknown template id without notifying either callback")
    void shouldIgnoreUnknownTemplateId() {
        // Act - a template id no schema getter returns
        onMessageWithTemplateId(9_999);

        // Assert
        verifyNoInteractions(cacheCallbacks);
        verifyNoInteractions(counterCallbacks);
    }

    @Test
    @DisplayName("Should route session and new-leader events through without error")
    void shouldHandleSessionEvents() {
        // Act / Assert - the no-op session handler must accept both event callbacks
        sut.onSessionEvent(1L, 2L, 3L, 4, EventCode.OK, "detail");
        sut.onNewLeader(2L, 3L, 4, "endpoints");
    }

    private void onMessageWithTemplateId(int templateId) {
        var buffer = new UnsafeBuffer(new byte[64]);
        buffer.putShort(2, (short) templateId, ByteOrder.LITTLE_ENDIAN);
        sut.onMessage(1L, 0L, buffer, 0, buffer.capacity(), null);
    }

    /**
     * A schema provider handing out a distinct template id per response kind, so each {@code onMessage}
     * dispatch resolves to exactly one branch.
     */
    private static final class TestSchemaDetails implements CacheClientSchemDetailsProvider {
        public int getCacheCreatedId() { return 1; }
        public int getCacheEntryCreatedId() { return 2; }
        public int getCacheEntryResultId() { return 3; }
        public int getCacheClearedId() { return 4; }
        public int getCacheDeletedId() { return 5; }
        public int getCacheEntryRemovedId() { return 6; }
        public int getCacheItemRemovalCancelledId() { return 7; }
        public int getCacheEntryPatchedId() { return 8; }
        public int getAllCacheEntriesResultId() { return 9; }
        public int getAllCacheStatsResultId() { return 10; }
        public int getAllTimersResultId() { return 11; }
        public int getCacheSubscriptionResponseId() { return 12; }
        public int getCacheUnsubscribeResponseId() { return 13; }
        public int getCacheEntryUpdateId() { return 14; }
        public int bulkOperationsResponseId() { return 15; }
        public int getCacheHashResultId() { return 31; }
        public int getCounterCacheHashResultId() { return 32; }
        public int getCounterCacheCreatedId() { return 16; }
        public int getCounterCacheEntryCreatedId() { return 17; }
        public int getCounterCacheEntryResultId() { return 18; }
        public int getCounterCacheClearedId() { return 19; }
        public int getCounterCacheDeletedId() { return 20; }
        public int getCounterCacheEntryRemovedId() { return 21; }
        public int getCounterItemRemovalCancelledId() { return 22; }
        public int getAllCounterCacheEntriesResultId() { return 23; }
        public int getCounterCacheSubscriptionResponseId() { return 24; }
        public int getCounterCacheUnsubscribeResponseId() { return 25; }
        public int getIncrementCounterResponseId() { return 26; }
        public int getDecrementCounterResponseId() { return 27; }
        public int getSetCounterResponseId() { return 28; }
        public int getCounterCacheEntryUpdateId() { return 29; }
        public int getAllCounterCacheStatsResultId() { return 30; }
    }
}
