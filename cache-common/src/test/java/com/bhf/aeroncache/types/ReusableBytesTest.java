package com.bhf.aeroncache.types;

import org.agrona.MutableDirectBuffer;
import org.agrona.collections.Object2ObjectHashMap;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReusableBytesTest {

    @Test
    void copyFromStringRoundTrips() {
        // Arrange
        var bytes = new ReusableBytes();

        // Act
        bytes.copyFrom("hello-world");

        // Assert
        assertEquals("hello-world", bytes.asString());
        assertEquals("hello-world", bytes.toString());
        assertEquals("hello-world".getBytes(StandardCharsets.UTF_8).length, bytes.length());
        assertFalse(bytes.isEmpty());
    }

    @Test
    void multiByteUtf8RoundTrips() {
        // Arrange
        var bytes = new ReusableBytes();
        var original = "caf\u00e9-\u00fcber-\u00e6\u00f8\u00e5-\uD83D\uDE00"; // accents + emoji (supplementary)

        // Act
        bytes.copyFrom(original);

        // Assert
        assertEquals(original, bytes.asString());
        assertEquals(original.getBytes(StandardCharsets.UTF_8).length, bytes.length());
    }

    @Test
    void emptyStringIsEmptyAndRoundTrips() {
        // Arrange
        var bytes = new ReusableBytes();

        // Act
        bytes.copyFrom("");

        // Assert
        assertTrue(bytes.isEmpty());
        assertEquals(0, bytes.length());
        assertEquals("", bytes.asString());
    }

    @Test
    void clearResetsToEmptyOwningState() {
        // Arrange
        var bytes = new ReusableBytes();
        bytes.copyFrom("something");

        // Act
        bytes.clear();

        // Assert
        assertTrue(bytes.isEmpty());
        assertEquals(0, bytes.length());
        assertEquals("", bytes.asString());
    }

    @Test
    void reuseOverwritesPreviousContentFully() {
        // Arrange
        var bytes = new ReusableBytes();
        bytes.copyFrom("a-longer-initial-value");

        // Act
        bytes.copyFrom("short");

        // Assert - no stale trailing bytes leak through the shorter length
        assertEquals("short", bytes.asString());
        assertEquals(5, bytes.length());
    }

    @Test
    void equalOwningInstancesAreEqualWithSameHash() {
        // Arrange
        var a = ReusableBytes.build("key-42");
        var b = ReusableBytes.build("key-42");

        // Act / Assert
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    @Test
    void differentContentIsNotEqual() {
        // Arrange
        var a = ReusableBytes.build("key-1");
        var b = ReusableBytes.build("key-2");

        // Act / Assert
        assertNotEquals(a, b);
    }

    @Test
    void differentLengthPrefixIsNotEqual() {
        // Arrange - "key" is a prefix of "keys"; length guard must reject
        var a = ReusableBytes.build("key");
        var b = ReusableBytes.build("keys");

        // Act / Assert
        assertNotEquals(a, b);
    }

    @Test
    void wrappedViewEqualsOwningWithSameBytes() {
        // Arrange
        var owning = ReusableBytes.build("probe-me");
        byte[] raw = "probe-me".getBytes(StandardCharsets.UTF_8);
        MutableDirectBuffer backing = new UnsafeBuffer(new byte[raw.length]);
        backing.putBytes(0, raw);
        var view = new ReusableBytes();

        // Act
        view.wrap(backing, 0, raw.length);

        // Assert - both directions of equals, and matching hashCode
        assertEquals(owning, view);
        assertEquals(view, owning);
        assertEquals(owning.hashCode(), view.hashCode());
    }

    @Test
    void wrappedViewMatchesWhenRegionIsOffsetWithinABiggerBuffer() {
        // Arrange - the field sits in the middle of a larger frame
        byte[] frame = "..target..".getBytes(StandardCharsets.UTF_8);
        MutableDirectBuffer backing = new UnsafeBuffer(frame);
        var view = new ReusableBytes();

        // Act
        view.wrap(backing, 2, "target".length());

        // Assert
        assertEquals(ReusableBytes.build("target"), view);
        assertEquals("target", view.asString());
    }

    @Test
    void copyFromViewProducesIndependentOwningCopy() {
        // Arrange - wrap an external buffer, copy into an owning instance, then mutate the source
        byte[] raw = "original".getBytes(StandardCharsets.UTF_8);
        MutableDirectBuffer backing = new UnsafeBuffer(new byte[raw.length]);
        backing.putBytes(0, raw);
        var view = new ReusableBytes();
        view.wrap(backing, 0, raw.length);

        var owning = new ReusableBytes();
        owning.copyFrom(view);

        // Act - corrupt the source buffer the view pointed at
        backing.putBytes(0, "XXXXXXXX".getBytes(StandardCharsets.UTF_8));

        // Assert - the owning copy is unaffected
        assertEquals("original", owning.asString());
    }

    @Test
    void copyFromReusableBytesIsIndependentOfSource() {
        // Arrange
        var source = ReusableBytes.build("source-value");
        var target = new ReusableBytes();
        target.copyFrom(source);

        // Act - reuse the source for other content
        source.copyFrom("now-something-else-entirely");

        // Assert
        assertEquals("source-value", target.asString());
    }

    @Test
    void copyFromSubRegionCopiesOnlyThatRange() {
        // Arrange
        byte[] frame = "leftMIDDLEright".getBytes(StandardCharsets.UTF_8);
        MutableDirectBuffer backing = new UnsafeBuffer(frame);
        var bytes = new ReusableBytes();

        // Act
        bytes.copyFrom(backing, 4, "MIDDLE".length());

        // Assert
        assertEquals("MIDDLE", bytes.asString());
    }

    @Test
    void valueReturnsLengthBoundedView() {
        // Arrange
        var bytes = ReusableBytes.build("bounded");

        // Act
        var view = bytes.value();

        // Assert - capacity is the logical length, not the owned buffer's allocation
        assertEquals("bounded".getBytes(StandardCharsets.UTF_8).length, view.capacity());
        assertEquals("bounded", view.getStringWithoutLengthUtf8(0, view.capacity()));
    }

    @Test
    void copyFromValueOfAnotherInstanceRoundTrips() {
        // Arrange - the generic fallback path: copyFrom(DirectBuffer) over another instance's value()
        var source = ReusableBytes.build("via-value");
        var target = new ReusableBytes();

        // Act
        target.copyFrom(source.value());

        // Assert
        assertEquals("via-value", target.asString());
    }

    @Test
    void worksAsAMapKeyProbedByAWrappedView() {
        // Arrange - the core use case: store owning keys, probe with a zero-copy view
        Object2ObjectHashMap<ReusableBytes, ReusableBytes> map = new Object2ObjectHashMap<>();
        map.put(ReusableBytes.build("alpha"), ReusableBytes.build("1"));
        map.put(ReusableBytes.build("beta"), ReusableBytes.build("2"));

        byte[] raw = "beta".getBytes(StandardCharsets.UTF_8);
        MutableDirectBuffer backing = new UnsafeBuffer(new byte[raw.length]);
        backing.putBytes(0, raw);
        var probe = new ReusableBytes();
        probe.wrap(backing, 0, raw.length);

        // Act / Assert
        assertTrue(map.containsKey(probe));
        assertEquals("2", map.get(probe).asString());

        probe.copyFrom("missing");
        assertFalse(map.containsKey(probe));
    }

    @Test
    void reusedProbeFindsSuccessiveKeys() {
        // Arrange - a single reused probe instance must locate different keys across lookups
        Object2ObjectHashMap<ReusableBytes, ReusableBytes> map = new Object2ObjectHashMap<>();
        map.put(ReusableBytes.build("one"), ReusableBytes.build("v1"));
        map.put(ReusableBytes.build("two"), ReusableBytes.build("v2"));
        var probe = new ReusableBytes();

        // Act / Assert
        probe.copyFrom("one");
        assertEquals("v1", map.get(probe).asString());
        probe.copyFrom("two");
        assertEquals("v2", map.get(probe).asString());
    }

    @Test
    void emptyInstancesAreEqual() {
        // Arrange
        var a = new ReusableBytes();
        var b = ReusableBytes.build("");

        // Act / Assert
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    @Test
    void compareToOrdersLexicographicallyByBytes() {
        // Arrange
        var a = ReusableBytes.build("alpha");
        var b = ReusableBytes.build("beta");

        // Act / Assert - sign only; magnitude is unspecified
        assertTrue(a.compareTo(b) < 0);
        assertTrue(b.compareTo(a) > 0);
        assertEquals(0, a.compareTo(ReusableBytes.build("alpha")));
    }

    @Test
    void compareToTreatsAPrefixAsSmaller() {
        // Arrange - a shorter key that is a prefix of a longer one sorts first
        var shorter = ReusableBytes.build("key");
        var longer = ReusableBytes.build("keys");

        // Act / Assert
        assertTrue(shorter.compareTo(longer) < 0);
        assertTrue(longer.compareTo(shorter) > 0);
    }

    @Test
    void compareToIsUnsignedSoHighBytesSortAfterAscii() {
        // Arrange - a multi-byte UTF-8 char starts with a byte >= 0x80; as a signed byte that would be
        // negative and sort before ASCII, so unsigned comparison is required for correct ordering.
        var ascii = ReusableBytes.build("z");            // 0x7A
        var multiByte = ReusableBytes.build("\u00e9");   // 0xC3 0xA9

        // Act / Assert
        assertTrue(ascii.compareTo(multiByte) < 0);
    }

    @Test
    void compareToMatchesSortingAWholeSetOfKeys() {
        // Arrange
        var keys = new java.util.ArrayList<>(java.util.List.of(
                ReusableBytes.build("banana"),
                ReusableBytes.build("apple"),
                ReusableBytes.build("app"),
                ReusableBytes.build("cherry"),
                ReusableBytes.build("apple")));

        // Act
        keys.sort(java.util.Comparator.naturalOrder());

        // Assert
        var ordered = keys.stream().map(ReusableBytes::asString).toList();
        assertEquals(java.util.List.of("app", "apple", "apple", "banana", "cherry"), ordered);
    }

    @Test
    void compareToWorksForAWrappedViewAtAnOffset() {
        // Arrange - the sort must order wrapped views (offset within a bigger frame) as well as owners
        byte[] frame = "..mango..".getBytes(StandardCharsets.UTF_8);
        MutableDirectBuffer backing = new UnsafeBuffer(frame);
        var view = new ReusableBytes();
        view.wrap(backing, 2, "mango".length());

        // Act / Assert - ordering agrees with an equivalent owning instance
        assertEquals(0, view.compareTo(ReusableBytes.build("mango")));
        assertTrue(ReusableBytes.build("apple").compareTo(view) < 0);
        assertTrue(ReusableBytes.build("zebra").compareTo(view) > 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "plain-ascii-key",
            "{\"a\":1,\"b\":\"text\"}",
            "accents: \u00e9\u00e8\u00ea \u00fc",   // 2-byte sequences
            "euro \u20ac and cjk \u4e2d\u6587",      // 3-byte sequences
            "emoji \uD83D\uDE00\uD83D\uDCA9 tail",   // 4-byte surrogate pairs
            "lone-high \uD83D end",                   // unpaired high surrogate -> '?'
            "lone-low \uDE00 end"                     // unpaired low surrogate -> '?'
    })
    void copyFromUtf8MatchesStringGetBytes(String source) {
        // Arrange
        var bytes = new ReusableBytes();

        // Act
        bytes.copyFromUtf8(source);

        // Assert
        var expected = source.getBytes(StandardCharsets.UTF_8);
        var actual = new byte[bytes.length()];
        bytes.value().getBytes(0, actual);
        assertArrayEquals(expected, actual);
    }

    @Test
    void textOrderIsStringOrder() {
        // One of each UTF-8 length, either side of the surrogates, where byte order and String order part
        var characters = new String[]{"", "a", "z", "\u00e9", "\u07ff", "\u0800", "\ud7ff", "\ue000", "\uffff",
                "\ud800\udc00", "\ud83d\ude00", "\udbff\udfff"};
        var texts = new ArrayList<String>();
        for (var first : characters) {
            for (var second : characters) {
                texts.add(first + second);
            }
        }

        for (var left : texts) {
            for (var right : texts) {
                assertEquals(Integer.signum(left.compareTo(right)),
                        Integer.signum(ReusableBytes.TEXT_ORDER.compare(ReusableBytes.build(left), ReusableBytes.build(right))),
                        () -> left + " and " + right);
            }
        }
    }

    @Test
    void growsToFitAndShrinksItsLengthWhenReused() {
        var sut = new ReusableBytes();
        assertEquals("", sut.asString());
        assertEquals(0, sut.value().capacity());

        for (var text : new String[]{"a", "clé-\ud83d\ude00".repeat(60), "", "key", "x".repeat(5_000)}) {
            sut.copyFromUtf8(text);
            assertEquals(text, sut.asString());
            sut.copyFrom(ReusableBytes.build(text));
            assertEquals(text, sut.asString());
            sut.copyFrom(text);
            assertEquals(ReusableBytes.build(text), sut);
        }
        sut.fromLong(Long.MIN_VALUE);
        assertEquals(Long.toString(Long.MIN_VALUE), sut.asString());
        var fresh = new ReusableBytes();
        fresh.fromLong(-7);
        assertEquals("-7", fresh.asString());
    }
}
