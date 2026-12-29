package com.bhf.aeroncache.models;

import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.charset.StandardCharsets;

/**
 * The request/response correlation id. It carries the id either String-backed ({@link #setRequestId(String)}) or
 * byte-backed from the inbound var-data ({@link #wrapRequestId}); in byte-backed mode the String is materialised
 * lazily (and cached) only if {@link #getRequestId()} is called. Not thread-safe; single-threaded reuse only.
 */
public class RequestId implements Reusable<RequestId> {

    private final MutableDirectBuffer ownedBuffer = new ExpandableArrayBuffer(0);
    private int length;
    private boolean byteBacked;
    private String requestId = "";
    private boolean stringValid = true;
    private UnsafeBuffer bytesView;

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

    /** Copy the var-data bytes into the owned buffer; the source may be reused afterwards. */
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

    public boolean isByteBacked() {
        return byteBacked;
    }

    /** The decoded id bytes (at offset {@link #byteOffset()}, {@link #length()} long); valid only when byte-backed. */
    public DirectBuffer buffer() {
        return ownedBuffer;
    }

    public int byteOffset() {
        return 0;
    }

    public int length() {
        return length;
    }

    /**
     * The id as UTF-8 bytes, with the buffer's capacity as its length. If the id was set as a String it is encoded
     * on the first call only.
     * The buffer is reused, so it is only valid until this id next changes.
     */
    public DirectBuffer asBytes() {
        if (!byteBacked) {
            final byte[] utf8 = requestId.getBytes(StandardCharsets.UTF_8);
            if (utf8.length > 0) {
                ownedBuffer.putBytes(0, utf8);
            }
            length = utf8.length;
            byteBacked = true;
        }
        if (bytesView == null) {
            bytesView = new UnsafeBuffer(0, 0);
        }
        bytesView.wrap(ownedBuffer, 0, length);
        return bytesView;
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
