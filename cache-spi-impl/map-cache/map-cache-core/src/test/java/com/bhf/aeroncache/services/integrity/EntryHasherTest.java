package com.bhf.aeroncache.services.integrity;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** However an entry is held, its hash must be that of its text, so that it can be compared across processes. */
class EntryHasherTest {

    @Test
    @DisplayName("Should hash bytes and strings alike")
    void shouldHashBytesLikeStrings() {
        assertEquals(expected("clé-😀", "{\"v\":\"é\"}"),
                hash(ReusableBytes.build("clé-😀"), ReusableBytes.build("{\"v\":\"é\"}")));
        assertEquals(expected("clé-😀", "{\"v\":\"é\"}"),
                hash(ReusableString.build("clé-😀"), ReusableString.build("{\"v\":\"é\"}")));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 7, -42, Long.MAX_VALUE, Long.MIN_VALUE})
    @DisplayName("Should hash a counter as its decimal text")
    void shouldHashCounterAsText(long number) {
        var counter = new ReusableLong();
        counter.set(number);

        assertEquals(expected("k", Long.toString(number)), hash(ReusableBytes.build("k"), counter));
    }

    private static long expected(String key, String value) {
        return new TestFnvStreamingHasher().addToHash(key).addToHash(value).getHash();
    }

    private static long hash(Object key, Object value) {
        var sut = new EntryHasher(new TestFnvStreamingHasher());
        sut.addEntry(key, value);
        return sut.getHash();
    }
}
