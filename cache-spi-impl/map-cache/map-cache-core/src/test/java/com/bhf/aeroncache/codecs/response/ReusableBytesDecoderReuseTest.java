package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.models.results.TimerType;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Entries are reused from frame to frame, so each frame must still decode to exactly its own entries. */
class ReusableBytesDecoderReuseTest {

    private static final ReusableBytes CACHE = ReusableBytes.build("cache");

    private final MutableDirectBuffer buffer = new ExpandableArrayBuffer();

    @Test
    @DisplayName("Should decode every entry of successive key-value results")
    void shouldDecodeKeyValues() {
        var encoder = new ReusableBytesCacheResponseEncoder();
        var decoder = new ReusableBytesCacheResponseDecoder();
        roundTrip(encoder, decoder, i -> ReusableBytes.build("v".repeat(i % 50) + i));
    }

    @Test
    @DisplayName("Should decode every entry of successive counter results")
    void shouldDecodeCounters() {
        var encoder = new ReusableBytesCountersCacheResponseEncoder();
        var decoder = new ReusableBytesCountersCacheResponseDecoder();
        roundTrip(encoder, decoder, i -> {
            var counter = new ReusableLong();
            counter.set(-i);
            return counter;
        });
    }

    @Test
    @DisplayName("Should decode every timer of successive results, whichever decoder reads them")
    void shouldDecodeTimers() {
        timersRoundTrip(new ReusableBytesCacheResponseEncoder(), new ReusableBytesCacheResponseDecoder());
        timersRoundTrip(new ReusableBytesCountersCacheResponseEncoder(), new ReusableBytesCountersCacheResponseDecoder());
    }

    private void timersRoundTrip(CacheResponseEncoder<ReusableBytes, ReusableBytes, ?> encoder,
                                 CacheResponseDecoder<ReusableBytes, ReusableBytes, ?> decoder) {
        var decoded = new AllTimersResult<ReusableBytes, ReusableBytes>();
        for (int size : new int[]{250, 3, 0, 120}) {
            var result = new AllTimersResult<ReusableBytes, ReusableBytes>();
            for (int i = 0; i < size; i++) {
                var timer = new TimerDetails<>(ReusableBytes.build("cache" + i % 3), ReusableBytes.build("k".repeat(1 + (i + size) % 40) + i));
                timer.timerType = i % 2 == 0 ? TimerType.CACHE : TimerType.COUNTER;
                timer.deadline = size * 1000L + i;
                result.getTimers().add(timer);
            }

            var actual = new ArrayList<String>();
            encoder.encodeAllTimersResult(result, buffer, frames(frame -> {
                decoder.decodeAllTimersResult(frame, 0, decoded);
                actual.addAll(timerText(decoded));
            }));

            assertEquals(timerText(result), actual);
        }
    }

    private static List<String> timerText(AllTimersResult<ReusableBytes, ReusableBytes> result) {
        return result.getTimers().stream()
                .map(timer -> timer.timerType + " " + timer.getCacheId() + " " + timer.getKey() + " " + timer.deadline).toList();
    }

    private <V extends Reusable> void roundTrip(CacheResponseEncoder<ReusableBytes, ReusableBytes, V> encoder,
                                                CacheResponseDecoder<ReusableBytes, ReusableBytes, V> decoder,
                                                Function<Integer, V> valueOf) {
        var decodedAll = new GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, V>(new ReusableBytes());
        var decodedSubscription = new CacheSubscriptionResult<ReusableBytes, ReusableBytes, V>(new ReusableBytes());

        // Several frames, then fewer and shorter entries, then more again
        for (int size : new int[]{250, 3, 120}) {
            var entries = new HashMap<ReusableBytes, V>();
            for (int i = 0; i < size; i++) {
                entries.put(ReusableBytes.build("key".repeat(1 + (i + size) % 4) + i), valueOf.apply(i));
            }
            var expected = text(entries);

            var all = new GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, V>(new ReusableBytes());
            all.setValues(entries);
            all.setStatus(CacheOperationStatus.SUCCESS);
            var actualAll = new HashMap<String, String>();
            encoder.encodeAllCacheEntriesResult(CACHE, all, buffer, frames(frame -> {
                decoder.decodeAllCacheEntriesResult(frame, 0, decodedAll);
                actualAll.putAll(text(decodedAll.getValues()));
            }));

            var subscription = new CacheSubscriptionResult<ReusableBytes, ReusableBytes, V>(ReusableBytes.build("cache"));
            subscription.setEntries(entries);
            subscription.setStatus(CacheOperationStatus.SUCCESS);
            subscription.setEob(true);
            var actualSubscription = new HashMap<String, String>();
            var lastAll = text(decodedAll.getValues());
            encoder.encodeCacheSubscriptionResult(subscription, buffer, Comparator.naturalOrder(), frames(frame -> {
                decoder.decodeCacheSubscribeResult(frame, 0, decodedSubscription);
                actualSubscription.putAll(text(decodedSubscription.getEntries()));
            }));

            assertEquals(expected, actualAll);
            assertEquals(expected, actualSubscription);
            assertEquals(lastAll, text(decodedAll.getValues()), "a subscription result must leave the entries result alone");
        }
    }

    private static Map<String, String> text(Map<ReusableBytes, ?> entries) {
        var text = new HashMap<String, String>();
        entries.forEach((key, value) -> text.put(key.toString(), value.toString()));
        return text;
    }

    private static HydratingPublicationConsumer frames(Consumer<MutableDirectBuffer> onFrame) {
        return new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                onFrame.accept(frame);
            }
        };
    }

    @Test
    @DisplayName("Should decode every stat of successive results, whichever decoder reads them")
    void shouldDecodeStats() {
        statsRoundTrip(new ReusableBytesCacheResponseEncoder(), new ReusableBytesCacheResponseDecoder());
        statsRoundTrip(new ReusableBytesCountersCacheResponseEncoder(), new ReusableBytesCountersCacheResponseDecoder());
    }

    private void statsRoundTrip(CacheResponseEncoder<ReusableBytes, ReusableBytes, ?> encoder,
                                CacheResponseDecoder<ReusableBytes, ReusableBytes, ?> decoder) {
        var decoded = new CacheStatsResult<ReusableBytes>();
        for (int size : new int[]{20, 3, 0, 12}) {
            var result = new CacheStatsResult<ReusableBytes>();
            result.setRequestId("request" + size);
            for (int i = 0; i < size; i++) {
                var stats = new CacheStats<>(ReusableBytes.build("c".repeat(1 + (i + size) % 9) + i));
                stats.addedCount = size + i;
                stats.removedCount = i;
                stats.clearedCount = 2L * i;
                stats.size = size;
                result.getStats().add(stats);
            }

            encoder.encodeCacheStatsResult(result, buffer);
            decoder.decodeAllCacheStatsResult(buffer, 0, decoded);

            assertEquals(statsText(result), statsText(decoded));
            assertEquals("request" + size, decoded.getRequestId());
        }
    }

    private static List<String> statsText(CacheStatsResult<ReusableBytes> result) {
        return result.getStats().stream().map(stats -> stats.getCacheId() + " " + stats.addedCount + " "
                + stats.removedCount + " " + stats.clearedCount + " " + stats.size).toList();
    }

    @Test
    @DisplayName("Decoded entries should behave as a map of only the current entries")
    void decodedEntriesShouldBehaveAsAMap() {
        var entries = new DecodedEntries<>(ReusableBytes::new);
        for (int size : new int[]{3, 1}) {
            entries.clear();
            var expected = new HashMap<ReusableBytes, ReusableBytes>();
            for (int i = 0; i < size; i++) {
                var entry = entries.next();
                entry.getKey().copyFromUtf8("k" + i);
                entry.getValue().copyFromUtf8("v" + i + size);
                expected.put(ReusableBytes.build("k" + i), ReusableBytes.build("v" + i + size));
            }

            assertEquals(size, entries.size());
            assertEquals(expected, entries);
            assertEquals(expected.get(ReusableBytes.build("k0")), entries.get(ReusableBytes.build("k0")));
            assertEquals(size == 3, entries.containsKey(ReusableBytes.build("k2")));
            var visited = new HashMap<ReusableBytes, ReusableBytes>();
            entries.forEach(visited::put);
            assertEquals(expected, visited);
        }
    }
}
