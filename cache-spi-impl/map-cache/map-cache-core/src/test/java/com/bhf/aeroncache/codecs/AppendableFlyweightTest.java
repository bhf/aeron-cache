package com.bhf.aeroncache.codecs;

import com.bhf.aeroncache.types.ReusableString;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

@DisplayName("AppendableFlyweight")
class AppendableFlyweightTest {

    private AppendableFlyweight flyweight;
    private ReusableString backing;

    @BeforeEach
    void setUp() {
        flyweight = new AppendableFlyweight();
        backing = new ReusableString();
        flyweight.setReusable(backing);
    }

    @Test
    @DisplayName("exposes its backing reusable string")
    void exposesBacking() {
        assertSame(backing, flyweight.getReusable());
    }

    @Test
    @DisplayName("appending a char sequence copies it into the backing reusable string")
    void appendCharSequenceCopies() throws Exception {
        var result = flyweight.append("hello");

        assertSame(flyweight, result);
        assertEquals("hello", backing.value());
    }

    @Test
    @DisplayName("appending a single char appends to the backing reusable string")
    void appendCharAppends() throws Exception {
        backing.copyFrom("ab");

        var result = flyweight.append('c');

        assertSame(flyweight, result);
        assertEquals("abc", backing.value());
    }

    @Test
    @DisplayName("the ranged append overload is a no-op returning this")
    void rangedAppendIsNoOp() throws Exception {
        backing.copyFrom("unchanged");

        var result = flyweight.append("ignored", 0, 3);

        assertSame(flyweight, result);
        assertEquals("unchanged", backing.value());
    }
}
