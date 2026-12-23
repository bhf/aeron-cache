package com.bhf.aeroncache.models;

import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;

/**
 * The request/response correlation id. It carries the id in one of two modes:
 *
 * <ul>
 *   <li><b>String-backed</b> - set from an immutable {@link String} via {@link #setRequestId(String)}. This is the
 *       path every client and the backend use; {@link #getRequestId()} returns the stored reference with no copy.</li>
 *   <li><b>Byte-backed</b> - decoded straight from the inbound var-data bytes via {@link #wrapRequestId}, without
 *       materialising a String. The String is produced lazily (and cached) only if {@link #getRequestId()} is ever
 *       called. This is what lets the single-agent Aeron gateway correlate a response by probing its observer maps
 *       with a zero-copy byte view instead of decoding the id to a String on every response.</li>
 * </ul>
 *
 * <p>It was previously backed by a {@link StringBuilder}, which copied the chars in on {@code set} and allocated a
 * fresh String again on every {@link #getRequestId()} - pure churn, since the id is set from an immutable String and
 * read back as one.</p>
 *
 * <p>Not thread-safe; like every {@link Reusable} it is designed for single-threaded reuse on an agent thread.</p>
 */
public class RequestId implements Reusable<RequestId> {

    private final MutableDirectBuffer ownedBuffer = new ExpandableArrayBuffer();
    private int length;
    private boolean byteBacked;
    private String requestId = "";
    private boolean stringValid = true;

    @Override
    public void clear() {
        requestId = "";
        length = 0;
        byteBacked = false;
        stringValid = true;
    }

    @Override
    public void copyFrom(RequestId source) {
        this.byteBacked = source.byteBacked;
        if (source.byteBacked) {
            if (source.length > 0) {
                ownedBuffer.putBytes(0, source.ownedBuffer, 0, source.length);
            }
            this.length = source.length;
            this.requestId = source.requestId;
            this.stringValid = source.stringValid;
        } else {
            this.requestId = source.requestId;
            this.length = 0;
            this.stringValid = true;
        }
    }

    @Override
    public void copyFrom(Reusable<RequestId> source) {
        this.copyFrom(source.value());
    }

    @Override
    public RequestId value() {
        return this;
    }

    /**
     * Zero-copy decode: copy {@code srcLength} var-data bytes into the owned buffer (owning mode). The source buffer
     * may safely be reused afterwards. The String form is materialised lazily by {@link #getRequestId()}.
     */
    public void wrapRequestId(DirectBuffer src, int offset, int srcLength) {
        if (srcLength > 0) {
            ownedBuffer.putBytes(0, src, offset, srcLength);
        }
        this.length = srcLength;
        this.byteBacked = true;
        this.stringValid = false;
        this.requestId = null;
    }

    public void wrapRequestId(DirectBuffer src) {
        wrapRequestId(src, 0, src.capacity());
    }

    /** {@code true} when the id currently holds decoded bytes (see {@link #buffer()}), rather than only a String. */
    public boolean isByteBacked() {
        return byteBacked;
    }

    /** The buffer holding the decoded id bytes; valid only when {@link #isByteBacked()}. Pair with {@link #length()}. */
    public DirectBuffer buffer() {
        return ownedBuffer;
    }

    /** The offset of the id bytes within {@link #buffer()} (always 0 for this owned buffer). */
    public int byteOffset() {
        return 0;
    }

    /** The number of id bytes; valid only when {@link #isByteBacked()}. */
    public int length() {
        return length;
    }

    public String getRequestId() {
        if (!stringValid) {
            requestId = length == 0 ? "" : ownedBuffer.getStringWithoutLengthUtf8(0, length);
            stringValid = true;
        }
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId == null ? "" : requestId;
        this.byteBacked = false;
        this.length = 0;
        this.stringValid = true;
    }

    @Override
    public String toString() {
        return getRequestId();
    }
}
