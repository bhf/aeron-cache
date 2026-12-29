package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.codecs.CacheTimersCodec;
import com.bhf.aeroncache.services.cache.Cache;
import com.bhf.aeroncache.services.cachemanager.CacheManagerFactory;
import com.bhf.aeroncache.types.ReusableString;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.cluster.service.Cluster;
import io.aeron.logbuffer.FragmentHandler;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.anyInt;

@ExtendWith(MockitoExtension.class)
class CacheClusterTimerServiceTest {

    private CacheClusterTimerService<ReusableString, ReusableString, ReusableString> sut;

    @Mock
    private CacheManagerFactory<ReusableString, ReusableString, ReusableString> cacheManagerFactory;

    @Mock
    private Cluster cluster;

    @Mock
    private TimerDetailsFlyweight<ReusableString, ReusableString> timerDetailsFlyweight;

    @Mock
    private Consumer<TimerDetailsFlyweight<ReusableString, ReusableString>> removeConsumer;

    @Mock
    private CacheTimersCodec<ReusableString, ReusableString> cacheTimersCodec;

    @Mock
    private Cache<ReusableString, ReusableString, ReusableString> cache;

    @BeforeEach
    void setUp() {
        Supplier<ReusableString> stringSupplier = ReusableString::new;
        when(cacheManagerFactory.getIndexSupplier()).thenReturn(stringSupplier);
        when(cacheManagerFactory.getKeySupplier()).thenReturn(stringSupplier);
        when(cacheManagerFactory.getCacheTimersCodec()).thenReturn(cacheTimersCodec);

        sut = new CacheClusterTimerService<>(cacheManagerFactory.getIndexSupplier(), cacheManagerFactory.getKeySupplier(),
                cacheManagerFactory.getCacheTimersCodec(), new TimerCorrelationIdProvider(), cluster, timerDetailsFlyweight, removeConsumer);
    }

    @Test
    @HappyPath
    @DisplayName("Should schedule item removal")
    void shouldScheduleItemRemoval() {
        // Arrange
        ReusableString cacheId = new ReusableString();
        cacheId.copyFrom("cache1");
        ReusableString key = new ReusableString();
        key.copyFrom("key1");
        long deadline = 1000L;

        when(cluster.scheduleTimer(anyLong(), eq(deadline))).thenReturn(true);

        // Act
        sut.scheduleItemRemoval(cacheId, key, cache, deadline);

        // Assert
        verify(cluster).scheduleTimer(1L, deadline);
    }

    @Test
    @HappyPath
    @DisplayName("Should cancel existing timer on same key")
    void shouldCancelExistingTimerIfRescheduled() {
        // Arrange
        ReusableString cacheId = new ReusableString();
        cacheId.copyFrom("cache1");
        ReusableString key = new ReusableString();
        key.copyFrom("key1");
        long deadline1 = 1000L;
        long deadline2 = 2000L;

        when(cluster.scheduleTimer(anyLong(), anyLong())).thenReturn(true);

        // Act
        sut.scheduleItemRemoval(cacheId, key, cache, deadline1);
        sut.scheduleItemRemoval(cacheId, key, cache, deadline2);

        // Assert
        verify(cluster).scheduleTimer(1L, deadline1);
        verify(cluster).cancelTimer(1L);
        verify(cluster).scheduleTimer(2L, deadline2);
    }

    @Test
    @HappyPath
    @DisplayName("Should cancel item removal and stop reporting the timer")
    void shouldCancelItemRemoval() {
        // Arrange
        ReusableString cacheId = new ReusableString();
        cacheId.copyFrom("cache1");
        ReusableString key = new ReusableString();
        key.copyFrom("key1");
        long deadline = 1000L;

        when(cluster.scheduleTimer(anyLong(), eq(deadline))).thenReturn(true);
        when(cluster.cancelTimer(anyLong())).thenReturn(true);
        sut.scheduleItemRemoval(cacheId, key, cache, deadline);

        // Act
        boolean cancelled = sut.cancelItemRemoval(cacheId, key);

        // Assert
        assertTrue(cancelled);
        verify(cluster).cancelTimer(1L);

        @SuppressWarnings("unchecked")
        Consumer<com.bhf.aeroncache.models.PendingRemove<ReusableString, ReusableString>> timerConsumer = mock(Consumer.class);
        sut.forEachTimer(timerConsumer);
        verify(timerConsumer, never()).accept(any());
    }

    @Test
    @HappyPath
    @DisplayName("Should not cancel item removal for an unknown key")
    void shouldNotCancelUnknownItemRemoval() {
        // Arrange
        ReusableString cacheId = new ReusableString();
        cacheId.copyFrom("cache1");
        ReusableString key = new ReusableString();
        key.copyFrom("key1");

        // Act
        boolean cancelled = sut.cancelItemRemoval(cacheId, key);

        // Assert
        assertFalse(cancelled);
        verify(cluster, never()).cancelTimer(anyLong());
    }

    @Test
    @HappyPath
    @DisplayName("Should process timer event and call the remove consumer")
    void shouldProcessTimerEvent() {
        // Arrange
        ReusableString cacheId = new ReusableString();
        cacheId.copyFrom("cache1");
        ReusableString key = new ReusableString();
        key.copyFrom("key1");
        long deadline = 1000L;
        
        when(cluster.scheduleTimer(anyLong(), eq(deadline))).thenReturn(true);
        sut.scheduleItemRemoval(cacheId, key, cache, deadline);

        // Act
        sut.onTimerEvent(1L, deadline);

        // Assert
        verify(timerDetailsFlyweight).setCache(any(ReusableString.class));
        verify(timerDetailsFlyweight).setKey(any(ReusableString.class));
        verify(timerDetailsFlyweight).setCorrelationId(1L);
        verify(removeConsumer).accept(timerDetailsFlyweight);
    }
    
    @Test
    @HappyPath
    @DisplayName("Should snapshot scheduled timers")
    void shouldTakeSnapshot() {
        // Arrange
        ReusableString cacheId = new ReusableString();
        cacheId.copyFrom("cache1");
        ReusableString key = new ReusableString();
        key.copyFrom("key1");
        long deadline = 1000L;
        
        when(cluster.scheduleTimer(anyLong(), eq(deadline))).thenReturn(true);
        sut.scheduleItemRemoval(cacheId, key, cache, deadline);

        when(cacheTimersCodec.encodeCacheTimer(any(), anyInt(), anyLong(), any(), any(), anyLong())).thenReturn(10);
        
        ExclusivePublication snapshotPublication = mock(ExclusivePublication.class);
        MutableDirectBuffer buffer = new UnsafeBuffer(new byte[128]);
        
        // Act
        int length = sut.onTakeSnapshot(snapshotPublication, buffer);
        
        // Assert
        assertEquals(1, buffer.getInt(0));
        assertEquals(14, length);
        verify(cacheTimersCodec).encodeCacheTimer
                (eq(buffer), eq(4), eq(1L), any(ReusableString.class), any(ReusableString.class), eq(deadline));
    }
    
    @Test
    @HappyPath
    @DisplayName("Should load snapshot of scheduled timer")
    void shouldLoadSnapshot() {
        // Arrange
        Image snapshotImage = mock(Image.class);
        
        doAnswer(invocation -> {
            FragmentHandler handler = invocation.getArgument(0);
            var timersSize = 1;
            MutableDirectBuffer buffer = new UnsafeBuffer(new byte[128]);
            buffer.putInt(0, timersSize);
            
            handler.onFragment(buffer, 0, 128, null);
            return 1;
        }).when(snapshotImage).poll(any(FragmentHandler.class), anyInt());
        
        // Act
        sut.loadSnapshot(cluster, snapshotImage);
        
        // Assert
        verify(cacheTimersCodec).decodeCacheTimers(eq(1), any(), any(), eq(4), eq(cluster));
    }

    @Test
    @HappyPath
    @DisplayName("Should keep each timer's own cache, key and deadline while timers are cancelled, replaced and fired")
    void shouldKeepTimersApartWhenRecycled() {
        // Arrange
        when(cluster.scheduleTimer(anyLong(), anyLong())).thenReturn(true);
        when(cluster.cancelTimer(anyLong())).thenReturn(true);
        var expected = new TreeMap<Long, String>();
        var idByKey = new HashMap<String, Long>();
        var random = new Random(7);
        long nextId = 1;

        // Act
        for (int i = 0; i < 5_000; i++) {
            var name = "key" + random.nextInt(40);
            var cacheId = ReusableString.build("cache" + name.length());
            var key = ReusableString.build(name);
            Long current = idByKey.get(name);
            switch (random.nextInt(4)) {
                case 0 -> {
                    assertEquals(current != null, sut.cancelItemRemoval(cacheId, key));
                    idByKey.remove(name);
                }
                case 1 -> {
                    if (current != null) {
                        sut.onTimerEvent(current, i);
                        idByKey.remove(name);
                    }
                }
                default -> {
                    sut.scheduleItemRemoval(cacheId, key, cache, i);
                    idByKey.put(name, nextId);
                    expected.put(nextId++, cacheId + "/" + name + "@" + i);
                }
            }
            // The caller reuses its flyweights
            cacheId.copyFrom("reused");
            key.copyFrom("reused");
        }

        // Assert
        expected.keySet().retainAll(idByKey.values());
        var actual = new TreeMap<Long, String>();
        sut.forEachTimer(timer -> actual.put(timer.getTimerCorrelationId(),
                timer.getCacheToRemoveOn() + "/" + timer.getKeyToRemove() + "@" + timer.getDeadline()));
        assertEquals(expected, actual);
        idByKey.forEach((name, id) -> assertTrue(sut.cancelItemRemoval(
                ReusableString.build("cache" + name.length()), ReusableString.build(name))));
    }

    @Test
    @HappyPath
    @DisplayName("Should hand the fired timer's cache and key to the consumer, which may schedule again")
    void shouldAllowSchedulingWhileFiring() {
        // Arrange
        when(cluster.scheduleTimer(anyLong(), anyLong())).thenReturn(true);
        var details = new TimerDetailsFlyweight<ReusableString, ReusableString>();
        var fired = new ArrayList<String>();
        var service = new AtomicReference<CacheClusterTimerService<ReusableString, ReusableString, ReusableString>>();
        service.set(new CacheClusterTimerService<>(ReusableString::new, ReusableString::new, cacheTimersCodec,
                new TimerCorrelationIdProvider(), cluster, details, timer -> {
            service.get().scheduleItemRemoval(ReusableString.build("other"), ReusableString.build("next"), cache, 2L);
            fired.add(timer.getCache() + "/" + timer.getKey());
        }));
        service.get().scheduleItemRemoval(ReusableString.build("cache1"), ReusableString.build("key1"), cache, 1L);

        // Act
        service.get().onTimerEvent(1L, 1L);
        service.get().onTimerEvent(2L, 2L);

        // Assert
        assertEquals(List.of("cache1/key1", "other/next"), fired);
    }
}
