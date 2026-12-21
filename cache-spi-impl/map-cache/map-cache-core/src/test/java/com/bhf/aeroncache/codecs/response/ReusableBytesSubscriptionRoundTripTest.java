package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The near cache warms from the subscription snapshot the backend streams it. This round-trips that
 * snapshot through the bytes encoder and the standard (String) client decoder to prove the entries
 * arrive intact.
 */
@DisplayName("ReusableBytes subscription snapshot round-trips to a String client")
class ReusableBytesSubscriptionRoundTripTest {

    @Test
    @DisplayName("subscription snapshot entries round-trip")
    void subscriptionEntriesRoundTrip() {
        // Arrange - a subscription result carrying two entries, as cache.getAllEntries() would supply
        var result = new CacheSubscriptionResult<ReusableBytes, ReusableBytes, ReusableBytes>(ReusableBytes.build("cache-1"));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId("req-1");
        result.setEob(true);
        Map<ReusableBytes, ReusableBytes> entries = new HashMap<>();
        entries.put(ReusableBytes.build("k1"), ReusableBytes.build("{\"a\":1}"));
        entries.put(ReusableBytes.build("k2"), ReusableBytes.build("{\"b\":2}"));
        result.entries = entries;

        var encoder = new ReusableBytesCacheResponseEncoder();
        var egress = new ExpandableArrayBuffer();
        var decoder = new ReusableStringCacheResponseDecoder();
        Map<String, String> decoded = new HashMap<>();

        var consumer = new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer buffer) {
                // Copy the frame out (the egress buffer is reused across frames) and decode it.
                int len = getLength();
                var frame = new ExpandableArrayBuffer(len);
                frame.putBytes(0, buffer, 0, len);
                var out = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableString>(new ReusableString());
                decoder.decodeCacheSubscribeResult(frame, 0, out);
                out.getEntries().forEach((k, v) -> decoded.put(k.value(), v.value()));
            }
        };

        // Act
        encoder.encodeCacheSubscriptionResult(result, egress, Comparator.comparing(ReusableBytes::toString), consumer);

        // Assert
        assertEquals(2, decoded.size());
        assertEquals("{\"a\":1}", decoded.get("k1"));
        assertEquals("{\"b\":2}", decoded.get("k2"));
    }
}
