package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.messages.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies the provider maps every request message to the SBE template id its matching encoder emits,
 * so the cluster dispatches each inbound request to the right handler.
 */
@DisplayName("MapCacheSchemaDetailsProvider")
class MapCacheSchemaDetailsProviderTest {

    private final MapCacheSchemaDetailsProvider provider = new MapCacheSchemaDetailsProvider();

    @Test
    @DisplayName("maps the regular cache requests to their encoder template ids")
    void mapsRegularRequests() {
        assertEquals(CreateCacheEncoder.TEMPLATE_ID, provider.getCreateCacheId());
        assertEquals(AddCacheEntryEncoder.TEMPLATE_ID, provider.getAddCacheEntryId());
        assertEquals(GetCacheEntryEncoder.TEMPLATE_ID, provider.getGetCacheEntryId());
        assertEquals(RemoveCacheEntryEncoder.TEMPLATE_ID, provider.getRemoveCacheEntryId());
        assertEquals(CancelCacheItemRemovalEncoder.TEMPLATE_ID, provider.getCancelCacheItemRemovalId());
        assertEquals(PatchCacheEntryEncoder.TEMPLATE_ID, provider.getPatchCacheEntryId());
        assertEquals(ClearCacheEncoder.TEMPLATE_ID, provider.getClearCacheId());
        assertEquals(DeleteCacheEncoder.TEMPLATE_ID, provider.getDeleteCacheId());
        assertEquals(GetAllCacheEntriesEncoder.TEMPLATE_ID, provider.getGetAllCacheEntriesId());
        assertEquals(GetCacheStatsEncoder.TEMPLATE_ID, provider.getGetCacheStatsId());
        assertEquals(GetAllTimersEncoder.TEMPLATE_ID, provider.getGetAllTimersId());
        assertEquals(CacheSubscriptionRequestEncoder.TEMPLATE_ID, provider.getCacheSubscriptionRequestId());
        assertEquals(CacheUnsubscribeRequestEncoder.TEMPLATE_ID, provider.getCacheUnsubscribeRequestId());
        assertEquals(BulkOperationRequestEncoder.TEMPLATE_ID, provider.getBulkCacheOpsRequestId());
    }

    @Test
    @DisplayName("maps the counter cache requests to their encoder template ids")
    void mapsCounterRequests() {
        assertEquals(CreateCounterCacheEncoder.TEMPLATE_ID, provider.getCreateCounterCacheId());
        assertEquals(AddCounterRequestEncoder.TEMPLATE_ID, provider.getAddCounterCacheEntryId());
        assertEquals(GetCounterCacheEntryEncoder.TEMPLATE_ID, provider.getGetCounterCacheEntryId());
        assertEquals(RemoveCounterRequestEncoder.TEMPLATE_ID, provider.getRemoveCounterCacheEntryId());
        assertEquals(CancelCounterItemRemovalEncoder.TEMPLATE_ID, provider.getCancelCounterItemRemovalId());
        assertEquals(ClearCounterCacheRequestEncoder.TEMPLATE_ID, provider.getClearCounterCacheId());
        assertEquals(DeleteCounterCacheEncoder.TEMPLATE_ID, provider.getDeleteCounterCacheId());
        assertEquals(GetAllCounterCacheEntriesEncoder.TEMPLATE_ID, provider.getGetAllCounterCacheEntriesId());
        assertEquals(CounterCacheSubscriptionRequestEncoder.TEMPLATE_ID, provider.getCounterCacheSubscriptionRequestId());
        assertEquals(CounterCacheUnsubscribeRequestEncoder.TEMPLATE_ID, provider.getCounterCacheUnsubscribeRequestId());
        assertEquals(IncrementCounterRequestEncoder.TEMPLATE_ID, provider.getCounterIncrementRequestId());
        assertEquals(DecrementCounterRequestEncoder.TEMPLATE_ID, provider.getCounterDecrementRequestId());
        assertEquals(SetCounterRequestEncoder.TEMPLATE_ID, provider.getSetCounterRequestId());
        assertEquals(GetCounterStatsEncoder.TEMPLATE_ID, provider.getGetCounterStatsId());
    }
}
