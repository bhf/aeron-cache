package com.bhf.aeroncache.types;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.charset.StandardCharsets;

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
public class ReusableBytes implements Reusable<DirectBuffer>, TextValue {

    private final MutableDirectBuffer ownedBuffer = new ExpandableArrayBuffer();
    private final UnsafeBuffer valueView = new UnsafeBuffer();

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

    // ------------------------------------------------------------------
    // Owning copies
    // ------------------------------------------------------------------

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

    public void copyFrom(CharSequence source) {
        copyFrom(source.toString());
    }

    public void copyFrom(StringBuilder source) {
        copyFrom(source.toString());
    }

    // ------------------------------------------------------------------
    // Zero-copy view
    // ------------------------------------------------------------------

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

    // ------------------------------------------------------------------
    // Accessors
    // ------------------------------------------------------------------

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

    @Override
    public String toString() {
        return asString();
    }

    // ------------------------------------------------------------------
    // Identity over the active byte range
    // ------------------------------------------------------------------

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
