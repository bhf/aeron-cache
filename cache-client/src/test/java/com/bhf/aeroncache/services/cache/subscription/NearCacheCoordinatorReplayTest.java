package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheClientCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class NearCacheCoordinatorReplayTest {

    @Mock
    NearCacheManager<Object> nearCacheManager;
    @Mock
    NearCache<String, Object> nearCache;
    @Mock
    NearCacheCoordinator.InternalSubscriptions subscriptions;

    private NearCacheCoordinator newCoordinator() {
        return new NearCacheCoordinator(nearCacheManager, "near-session", subscriptions, new SubscriptionMetrics(), true);
    }

    private void holding(int entries) {
        doAnswer(invocation -> {
            BiConsumer<Object, Object> visitor = invocation.getArgument(0);
            for (int i = 0; i < entries; i++) {
                visitor.accept("k" + i, "v" + i);
            }
            return null;
        }).when(nearCache).forEachHeld(any());
    }

    @Test
    @DisplayName("With no task runner, replay emits the whole snapshot inline")
    void replaysWholeSnapshotInlineWithoutRunner() {
        // Arrange
        var entries = NearCacheCoordinator.REPLAY_CHUNK * 2 + 3;
        lenient().when(nearCacheManager.get("cacheA")).thenReturn(nearCache);
        holding(entries);
        var coordinator = newCoordinator();
        var received = new ArrayList<StreamingUpdate>();

        // Act
        coordinator.replay("cacheA", null, "req-1", received::add);

        // Assert
        assertEquals(entries, received.size());
    }

    @Test
    @DisplayName("With a task runner, replay is split into bounded chunks re-submitted to the agent thread")
    void replaysInChunksWithRunner() {
        // Arrange
        var entries = NearCacheCoordinator.REPLAY_CHUNK * 2 + 3;
        lenient().when(nearCacheManager.get("cacheA")).thenReturn(nearCache);
        holding(entries);
        var coordinator = newCoordinator();
        Deque<CacheClientCommand> queue = new ArrayDeque<>();
        coordinator.setTaskRunner(queue::add);
        var received = new ArrayList<StreamingUpdate>();

        // Act - the first chunk runs inline and yields; the remainder is drained the way the agent would
        coordinator.replay("cacheA", null, "req-1", received::add);
        var afterFirstChunk = received.size();
        var continuations = 0;
        while (!queue.isEmpty()) {
            continuations++;
            queue.poll().execute();
        }

        // Assert - the first chunk was bounded, and every entry was replayed across more than one chunk
        assertEquals(NearCacheCoordinator.REPLAY_CHUNK, afterFirstChunk);
        assertEquals(entries, received.size());
        assertTrue(continuations >= 2, "expected the replay to span multiple chunks, got " + continuations);
    }
}
