package com.bhf.aeroncache.services.cacheclient;

import com.bhf.aeroncache.messages.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies the provider maps every response message to the SBE template id its matching decoder expects,
 * so the client dispatches each inbound frame to the right handler.
 */
@DisplayName("MapCacheClientSchemDetailsProvider")
class MapCacheClientSchemDetailsProviderTest {

    private final MapCacheClientSchemDetailsProvider provider = new MapCacheClientSchemDetailsProvider();

    @Test
    @DisplayName("maps the regular cache responses to their decoder template ids")
    void mapsRegularResponses() {
        assertEquals(CacheCreatedDecoder.TEMPLATE_ID, provider.getCacheCreatedId());
        assertEquals(CacheEntryCreatedDecoder.TEMPLATE_ID, provider.getCacheEntryCreatedId());
        assertEquals(CacheEntryResultDecoder.TEMPLATE_ID, provider.getCacheEntryResultId());
        assertEquals(CacheClearedDecoder.TEMPLATE_ID, provider.getCacheClearedId());
        assertEquals(CacheDeletedDecoder.TEMPLATE_ID, provider.getCacheDeletedId());
        assertEquals(CacheEntryRemovedDecoder.TEMPLATE_ID, provider.getCacheEntryRemovedId());
        assertEquals(CacheItemRemovalCancelledDecoder.TEMPLATE_ID, provider.getCacheItemRemovalCancelledId());
        assertEquals(CacheEntryPatchedDecoder.TEMPLATE_ID, provider.getCacheEntryPatchedId());
        assertEquals(AllCacheEntriesResultDecoder.TEMPLATE_ID, provider.getAllCacheEntriesResultId());
        assertEquals(AllCacheStatsResultDecoder.TEMPLATE_ID, provider.getAllCacheStatsResultId());
        assertEquals(AllTimersResultDecoder.TEMPLATE_ID, provider.getAllTimersResultId());
        assertEquals(CacheSubscriptionResponseDecoder.TEMPLATE_ID, provider.getCacheSubscriptionResponseId());
        assertEquals(CacheUnsubscribeResponseDecoder.TEMPLATE_ID, provider.getCacheUnsubscribeResponseId());
        assertEquals(CacheEntryUpdateDecoder.TEMPLATE_ID, provider.getCacheEntryUpdateId());
        assertEquals(BulkOperationResponseDecoder.TEMPLATE_ID, provider.bulkOperationsResponseId());
    }

    @Test
    @DisplayName("maps the counter cache responses to their decoder template ids")
    void mapsCounterResponses() {
        assertEquals(CreateCounterCacheResponseDecoder.TEMPLATE_ID, provider.getCounterCacheCreatedId());
        assertEquals(AddCounterResponseDecoder.TEMPLATE_ID, provider.getCounterCacheEntryCreatedId());
        assertEquals(CounterCacheEntryResultDecoder.TEMPLATE_ID, provider.getCounterCacheEntryResultId());
        assertEquals(ClearCounterCacheResponseDecoder.TEMPLATE_ID, provider.getCounterCacheClearedId());
        assertEquals(DeleteCounterCacheResponseDecoder.TEMPLATE_ID, provider.getCounterCacheDeletedId());
        assertEquals(RemoveCounterResponseDecoder.TEMPLATE_ID, provider.getCounterCacheEntryRemovedId());
        assertEquals(CounterItemRemovalCancelledDecoder.TEMPLATE_ID, provider.getCounterItemRemovalCancelledId());
        assertEquals(AllCounterCacheEntriesResultDecoder.TEMPLATE_ID, provider.getAllCounterCacheEntriesResultId());
        assertEquals(CounterCacheSubscriptionResponseDecoder.TEMPLATE_ID, provider.getCounterCacheSubscriptionResponseId());
        assertEquals(CounterCacheUnsubscribeResponseDecoder.TEMPLATE_ID, provider.getCounterCacheUnsubscribeResponseId());
        assertEquals(IncrementCounterResponseDecoder.TEMPLATE_ID, provider.getIncrementCounterResponseId());
        assertEquals(DecrementCounterResponseDecoder.TEMPLATE_ID, provider.getDecrementCounterResponseId());
        assertEquals(SetCounterResponseDecoder.TEMPLATE_ID, provider.getSetCounterResponseId());
        assertEquals(CounterCacheEntryUpdateDecoder.TEMPLATE_ID, provider.getCounterCacheEntryUpdateId());
        assertEquals(AllCounterCacheStatsResultDecoder.TEMPLATE_ID, provider.getAllCounterCacheStatsResultId());
    }
}
