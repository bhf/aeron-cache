package com.bhf.aeroncache.models;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ReusableLongTest {

    @Test
    @DisplayName("Should be null until written, and tell that apart from zero")
    void shouldBeNullUntilWritten() {
        var unset = new ReusableLong();
        var zero = new ReusableLong();
        zero.clear();

        assertNull(unset.value());
        assertEquals(0L, zero.value());
        assertNotEquals(unset, zero);

        zero.copyFrom((Reusable<Long>) unset);
        assertNull(zero.value());
    }

    @Test
    @DisplayName("Should count up and down, and equal the same number")
    void shouldCount() {
        var sut = new ReusableLong();
        sut.copyFrom(1000L);

        assertEquals(1005L, sut.increment(5));
        assertEquals(-995L, sut.decrement(2000));

        assertEquals("-995", sut.toString());
        assertEquals(-995L, sut.longValue());
        var copy = new ReusableLong();
        copy.copyFrom((Reusable<Long>) sut);
        assertEquals(sut, copy);
        assertEquals(sut.hashCode(), copy.hashCode());
    }
}
