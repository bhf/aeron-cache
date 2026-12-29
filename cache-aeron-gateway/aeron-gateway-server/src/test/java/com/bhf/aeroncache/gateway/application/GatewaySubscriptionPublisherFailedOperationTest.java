package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent.EventType;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.types.ReusableBytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/** Which subscribers get a remove, clear or delete, by whether it succeeded. */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class GatewaySubscriptionPublisherFailedOperationTest {

    private static final String CACHE = "cache-1";
    private static final String KEY = "key-1";

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    NearCacheManager<Object> nearCacheManager;

    @Mock
    AeronCache cluster;

    private final List<EventType> clientEvents = new ArrayList<>();
    private GatewaySubscriptionPublisher sut;

    @BeforeEach
    void setup() {
        // A hydrating subscriber warms the cache, which registers the near cache's own session.
        sut = new GatewaySubscriptionPublisher(rbPublisher, nearCacheManager, "near-session", false);
        var sink = new GatewaySessionSink(update -> clientEvents.add(update.eventType()), () -> { }, failure -> { });
        sut.subscribeToCache(cluster, sink, sink, List.of(CACHE), null, SubscriptionMode.FULL, "client-1", "req-1", true);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Should always update the near cache, but only stream successful operations to clients")
    void shouldStreamOnlySuccessfulOperationsToClients(boolean succeeded) {
        // Arrange
        var remove = new RemoveCacheEntryResult<>(bytes(CACHE), bytes(KEY));
        remove.setStatus(succeeded ? CacheOperationStatus.SUCCESS : CacheOperationStatus.UNKNOWN_KEY);
        var clear = new ClearCacheResult<>(bytes(CACHE));
        clear.setStatus(succeeded ? CacheOperationStatus.SUCCESS : CacheOperationStatus.UNKNOWN_CACHE);
        var delete = new DeleteCacheResult<>(bytes(CACHE));
        delete.setStatus(succeeded ? CacheOperationStatus.SUCCESS : CacheOperationStatus.UNKNOWN_CACHE);
        remove.setRequestId("r1");
        clear.setRequestId("r2");
        delete.setRequestId("r3");

        // Act
        sut.handleCacheEntryRemoved(remove);
        sut.handleCacheCleared(clear);
        sut.handleCacheDeleted(delete);

        // Assert
        assertEquals(succeeded ? List.of(EventType.REMOVE_ITEM, EventType.CLEAR_CACHE, EventType.DELETE_CACHE) : List.of(),
                clientEvents);
        verify(nearCacheManager, atLeastOnce()).handleCacheUpdate(CACHE, EventType.REMOVE_ITEM, KEY, null);
        verify(nearCacheManager, atLeastOnce()).handleCacheUpdate(CACHE, EventType.CLEAR_CACHE, null, null);
        verify(nearCacheManager, atLeastOnce()).handleCacheUpdate(CACHE, EventType.DELETE_CACHE, null, null);
    }

    private static ReusableBytes bytes(String value) {
        var bytes = new ReusableBytes();
        bytes.copyFromUtf8(value);
        return bytes;
    }
}
