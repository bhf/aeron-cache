package com.bhf.aeroncache.types;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;

/**
 * A reusable, buffer-backed alternative to {@link ReusableString} for cache keys and values.
 *
 * <p>Where {@link ReusableString} holds a {@link String} reference (and allocates a fresh String on
 * every decode), {@code ReusableBytes} holds a region of UTF-8 bytes in an Agrona buffer. It supports
 * two modes:</p>
 *
 * <ul>
 *   <li><b>Owning</b> - bytes are copied into an internal {@link ExpandableArrayBuffer} that the
 *       instance owns. Used for keys and values stored in the cache, which must outlive the inbound
 *       network buffer they were decoded from. Entered by any {@code copyFrom}.</li>
 *   <li><b>View</b> - the instance points at an external buffer region without copying. Used for
 *       transient lookup keys and zero-copy decode. Entered by {@link #wrap}. A view must not be
 *       stored in the cache, because the underlying buffer is reused by the next message.</li>
 * </ul>
 *
 * <p>{@link #equals(Object)} and {@link #hashCode()} compare over the active byte range regardless of
 * mode, so a wrapped probe key matches an equal owning key held in a map. This is what lets callers
 * look an entry up without allocating.</p>
 *
 * <p>Not thread-safe; like every {@link Reusable} it is designed for single-threaded reuse on an
 * agent thread.</p>
 */
public class ReusableBytes implements Reusable<DirectBuffer>, TextValue, Comparable<ReusableBytes> {

    /**
     * The order of the content as Strings, compared without decoding it. Cache hashes depend on this order. It differs
     * from {@link #compareTo} only in that characters outside the basic plane sort before U+E000 to U+FFFF.
     */
    public static final Comparator<ReusableBytes> TEXT_ORDER = ReusableBytes::compareAsText;

    // Starts empty and grows to fit, as there are a great many of these and most hold a short key or id.
    private final MutableDirectBuffer ownedBuffer = new ExpandableArrayBuffer(0);
    private UnsafeBuffer valueView;

    /** The buffer the active bytes live in: {@link #ownedBuffer} when owning, else an external buffer. */
    private DirectBuffer activeBuffer = ownedBuffer;
    private int activeOffset;
    private int length;

    @Override
    public void clear() {
        activeBuffer = ownedBuffer;
        activeOffset = 0;
        length = 0;
    }

    /**
     * Copy {@code srcLength} bytes from {@code src} into this instance's owned buffer, entering owning
     * mode. The source may safely be reused afterwards.
     */
    public void copyFrom(DirectBuffer src, int srcOffset, int srcLength) {
        if (srcLength > 0) {
            ownedBuffer.putBytes(0, src, srcOffset, srcLength);
        }
        activeBuffer = ownedBuffer;
        activeOffset = 0;
        length = srcLength;
    }

    /**
     * Copy the whole of {@code source} (its {@link DirectBuffer#capacity()}) into the owned buffer.
     * Intended for exact-length views such as a wrapped SBE var-data field or another instance's
     * {@link #value()}; for an arbitrary buffer prefer {@link #copyFrom(DirectBuffer, int, int)}.
     */
    @Override
    public void copyFrom(DirectBuffer source) {
        copyFrom(source, 0, source.capacity());
    }

    @Override
    public void copyFrom(Reusable<DirectBuffer> source) {
        if (source instanceof ReusableBytes other) {
            copyFrom(other.activeBuffer, other.activeOffset, other.length);
        } else {
            copyFrom(source.value());
        }
    }

    /** Copy from another instance, entering owning mode. */
    public void copyFrom(ReusableBytes source) {
        copyFrom(source.activeBuffer, source.activeOffset, source.length);
    }

    /** UTF-8 encode {@code source} into the owned buffer. Allocates (the String-bridge path). */
    public void copyFrom(String source) {
        byte[] utf8 = source.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > 0) {
            ownedBuffer.putBytes(0, utf8);
        }
        activeBuffer = ownedBuffer;
        activeOffset = 0;
        length = utf8.length;
    }

    /** Non-allocating UTF-8 encode into the owned buffer (Agrona's putStringWithoutLengthUtf8 allocates a byte[] despite its name). */
    public void copyFromUtf8(String source) {
        ownedBuffer.checkLimit(source.length()); // grows it at once if the text is ASCII
        length = encodeUtf8(ownedBuffer, 0, source);
        activeBuffer = ownedBuffer;
        activeOffset = 0;
    }

    /** Non-allocating UTF-8 encode mirroring String.getBytes(UTF_8), including '?' for an unpaired surrogate. Returns bytes written. */
    private static int encodeUtf8(MutableDirectBuffer buffer, int index, String source) {
        int pos = index;
        final int len = source.length();
        for (int i = 0; i < len; i++) {
            final char c = source.charAt(i);
            if (c < 0x80) {
                buffer.putByte(pos++, (byte) c);
            } else if (c < 0x800) {
                buffer.putByte(pos++, (byte) (0xC0 | (c >> 6)));
                buffer.putByte(pos++, (byte) (0x80 | (c & 0x3F)));
            } else if (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE) {
                // Valid pair -> 4-byte code point; any unpaired surrogate -> '?'.
                if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(source.charAt(i + 1))) {
                    final int cp = Character.toCodePoint(c, source.charAt(++i));
                    buffer.putByte(pos++, (byte) (0xF0 | (cp >> 18)));
                    buffer.putByte(pos++, (byte) (0x80 | ((cp >> 12) & 0x3F)));
                    buffer.putByte(pos++, (byte) (0x80 | ((cp >> 6) & 0x3F)));
                    buffer.putByte(pos++, (byte) (0x80 | (cp & 0x3F)));
                } else {
                    buffer.putByte(pos++, (byte) '?');
                }
            } else {
                buffer.putByte(pos++, (byte) (0xE0 | (c >> 12)));
                buffer.putByte(pos++, (byte) (0x80 | ((c >> 6) & 0x3F)));
                buffer.putByte(pos++, (byte) (0x80 | (c & 0x3F)));
            }
        }
        return pos - index;
    }

    public void copyFrom(CharSequence source) {
        copyFrom(source.toString());
    }

    public void copyFrom(StringBuilder source) {
        copyFrom(source.toString());
    }

    /**
     * Point this instance at a region of an external buffer without copying (view mode). The instance
     * is only valid while that buffer is unchanged, so a view must never be stored in the cache.
     */
    public void wrap(DirectBuffer buffer, int offset, int length) {
        this.activeBuffer = buffer;
        this.activeOffset = offset;
        this.length = length;
    }

    public void wrap(DirectBuffer buffer) {
        wrap(buffer, 0, buffer.capacity());
    }

    /** The buffer holding the active bytes. Pair with {@link #byteOffset()} and {@link #length()}. */
    public DirectBuffer buffer() {
        return activeBuffer;
    }

    /** The offset of the active bytes within {@link #buffer()}. */
    public int byteOffset() {
        return activeOffset;
    }

    /** The number of active bytes. */
    public int length() {
        return length;
    }

    public boolean isEmpty() {
        return length == 0;
    }

    /**
     * A length-bounded {@link DirectBuffer} view over the active bytes (capacity == {@link #length()}).
     * The returned view is itself reused; do not retain it across further calls on this instance.
     */
    @Override
    public DirectBuffer value() {
        if (valueView == null) {
            valueView = new UnsafeBuffer();
        }
        valueView.wrap(activeBuffer, activeOffset, length);
        return valueView;
    }

    /** Decode the active bytes to a {@link String} (the String-bridge path, e.g. JSON patch). Allocates. */
    public String asString() {
        if (length == 0) {
            return "";
        }
        return activeBuffer.getStringWithoutLengthUtf8(activeOffset, length);
    }

    @Override
    public String asText() {
        return asString();
    }

    @Override
    public void fromText(String text) {
        copyFrom(text);
    }

    private static int compareAsText(ReusableBytes a, ReusableBytes b) {
        final int common = Math.min(a.length, b.length);
        for (int i = 0; i < common; i++) {
            final int left = a.activeBuffer.getByte(a.activeOffset + i) & 0xFF;
            final int right = b.activeBuffer.getByte(b.activeOffset + i) & 0xFF;
            if (left != right) {
                return textRank(left) - textRank(right);
            }
        }
        return a.length - b.length;
    }

    /** UTF-8 lead bytes EE and EF (U+E000 to U+FFFF) rank above F0 to F4, whose surrogates a String sorts lower. */
    private static int textRank(int utf8Byte) {
        return utf8Byte == 0xEE || utf8Byte == 0xEF ? utf8Byte + 0x10 : utf8Byte;
    }

    @Override
    public void fromLong(long number) {
        length = ownedBuffer.putLongAscii(0, number);
        activeBuffer = ownedBuffer;
        activeOffset = 0;
    }

    @Override
    public String toString() {
        return asString();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ReusableBytes other)) {
            return false;
        }
        if (length != other.length) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            if (activeBuffer.getByte(activeOffset + i) != other.activeBuffer.getByte(other.activeOffset + i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Lexicographic, unsigned byte-by-byte ordering over the active byte range, with no allocation.
     */
    @Override
    public int compareTo(ReusableBytes other) {
        final int minLength = Math.min(length, other.length);
        for (int i = 0; i < minLength; i++) {
            final int cmp = Byte.compareUnsigned(
                    activeBuffer.getByte(activeOffset + i),
                    other.activeBuffer.getByte(other.activeOffset + i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(length, other.length);
    }

    @Override
    public int hashCode() {
        int hash = 1;
        for (int i = 0; i < length; i++) {
            hash = 31 * hash + activeBuffer.getByte(activeOffset + i);
        }
        return hash;
    }

    public static ReusableBytes build(String value) {
        ReusableBytes val = new ReusableBytes();
        val.copyFrom(value);
        return val;
    }
}
