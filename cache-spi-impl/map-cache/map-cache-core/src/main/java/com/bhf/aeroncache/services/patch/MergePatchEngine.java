package com.bhf.aeroncache.services.patch;

import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * RFC 7386 JSON merge patch over UTF-8 bytes. The result is built from slices of the inputs, so numbers and strings
 * keep the text they were written with. All working memory is reused.
 *
 * <p>Load two documents, call {@link #diff} or {@link #apply}, then read the result before using the engine again.</p>
 */
final class MergePatchEngine {

    /** One per thread rather than per cache, as there can be a great many caches. */
    private static final ThreadLocal<MergePatchEngine> ENGINES = ThreadLocal.withInitial(MergePatchEngine::new);

    private static final int INITIAL_BYTES = 1024;

    private final JsonIndex first = new JsonIndex();
    private final JsonIndex second = new JsonIndex();

    private byte[] output = new byte[INITIAL_BYTES];
    private int outputLength;
    private final UnsafeBuffer outputView = new UnsafeBuffer(0, 0);

    static MergePatchEngine forThisThread() {
        return ENGINES.get();
    }

    /** Load the previous and new values for {@link #diff}, or the existing value and the patch for {@link #apply}. */
    void load(ReusableBytes firstValue, ReusableBytes secondValue) {
        copy(firstValue, first);
        copy(secondValue, second);
    }

    /** As {@link #load(ReusableBytes, ReusableBytes)}, for text. Allocates the encoded bytes. */
    void load(String firstValue, String secondValue) {
        copy(firstValue, first);
        copy(secondValue, second);
    }

    private static void copy(ReusableBytes value, JsonIndex index) {
        value.buffer().getBytes(value.byteOffset(), index.reset(value.length()), 0, value.length());
    }

    private static void copy(String value, JsonIndex index) {
        final byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(utf8, 0, index.reset(utf8.length), 0, utf8.length);
    }

    /**
     * Work out the patch that turns the first document into the second.
     *
     * @return {@code DELTA} if the result holds a patch, {@code UNCHANGED} if the documents mean the same thing, or
     *         {@code FAILED} if either is not valid JSON or a patch cannot describe the change. A patch uses null to
     *         mean "remove", so it cannot set a field to null.
     */
    MergePatchResult.Kind diff() {
        resetOutput();
        if (Arrays.equals(first.bytes(), 0, first.length(), second.bytes(), 0, second.length())) {
            return MergePatchResult.Kind.UNCHANGED;
        }
        if (!first.parse() || !second.parse()) {
            return MergePatchResult.Kind.FAILED;
        }
        if (first.type(0) == JsonIndex.OBJECT && second.type(0) == JsonIndex.OBJECT) {
            if (!writeChanges(0, 0)) {
                return MergePatchResult.Kind.FAILED;
            }
            return outputLength > 2 ? MergePatchResult.Kind.DELTA : MergePatchResult.Kind.UNCHANGED;
        }
        if (JsonIndex.sameValue(first, 0, second, 0)) {
            return MergePatchResult.Kind.UNCHANGED;
        }
        if (setsFieldToNull(0)) {
            return MergePatchResult.Kind.FAILED;
        }
        writeValue(second, 0);
        return MergePatchResult.Kind.DELTA;
    }

    /**
     * Apply the second document to the first as a merge patch.
     *
     * @return whether the result holds the patched value. False if either document is not valid JSON.
     */
    boolean apply() {
        resetOutput();
        if (!first.parse() || !second.parse()) {
            return false;
        }
        writeMerged(0, 0);
        return true;
    }

    /** The result, valid until the engine is next used. */
    DirectBuffer result() {
        outputView.wrap(output, 0, outputLength);
        return outputView;
    }

    String resultAsString() {
        return new String(output, 0, outputLength, StandardCharsets.UTF_8);
    }

    /** Write an object holding the changes between two objects. Returns false if a patch cannot describe them. */
    private boolean writeChanges(int before, int after) {
        final int open = openObject();
        for (int member = before + 1, end = first.next(before); member < end; member = first.next(member)) {
            if (!first.isSuperseded(member) && second.find(after, first, member) == JsonIndex.NOT_FOUND) {
                writeKey(open, first, member);
                append((byte) 'n');
                append((byte) 'u');
                append((byte) 'l');
                append((byte) 'l');
            }
        }
        for (int member = after + 1, end = second.next(after); member < end; member = second.next(member)) {
            if (!second.isSuperseded(member) && !writeChange(open, first.find(before, second, member), member)) {
                return false;
            }
        }
        append((byte) '}');
        return true;
    }

    private boolean writeChange(int open, int before, int after) {
        if (before != JsonIndex.NOT_FOUND) {
            if (first.type(before) == JsonIndex.OBJECT && second.type(after) == JsonIndex.OBJECT) {
                final int mark = outputLength;
                writeKey(open, second, after);
                final int nested = outputLength;
                if (!writeChanges(before, after)) {
                    return false;
                }
                if (outputLength == nested + 2) {
                    outputLength = mark; // nothing inside it changed
                }
                return true;
            }
            if (JsonIndex.sameValue(first, before, second, after)) {
                return true;
            }
        }
        if (second.type(after) == JsonIndex.NULL || setsFieldToNull(after)) {
            return false;
        }
        writeKey(open, second, after);
        writeValue(second, after);
        return true;
    }

    /** Whether applying this value of the second document as a patch would lose a null. Arrays are kept as they are. */
    private boolean setsFieldToNull(int node) {
        if (second.type(node) != JsonIndex.OBJECT) {
            return false;
        }
        for (int member = node + 1, end = second.next(node); member < end; member = second.next(member)) {
            if (!second.isSuperseded(member)
                    && (second.type(member) == JsonIndex.NULL || setsFieldToNull(member))) {
                return true;
            }
        }
        return false;
    }

    /** Write the value of {@code existing} once patched. It may be NOT_FOUND, for a field only the patch has. */
    private void writeMerged(int existing, int patch) {
        if (second.type(patch) != JsonIndex.OBJECT) {
            writeValue(second, patch);
            return;
        }
        final boolean merging = existing != JsonIndex.NOT_FOUND && first.type(existing) == JsonIndex.OBJECT;
        final int open = openObject();
        if (merging) {
            for (int member = existing + 1, end = first.next(existing); member < end; member = first.next(member)) {
                if (first.isSuperseded(member)) {
                    continue;
                }
                final int change = second.find(patch, first, member);
                if (change == JsonIndex.NOT_FOUND) {
                    separate(open);
                    append(first.bytes(), first.memberStart(member), first.end(member));
                } else if (second.type(change) != JsonIndex.NULL) {
                    writeKey(open, first, member);
                    writeMerged(member, change);
                }
            }
        }
        for (int member = patch + 1, end = second.next(patch); member < end; member = second.next(member)) {
            if (second.type(member) != JsonIndex.NULL && !second.isSuperseded(member)
                    && !(merging && first.find(existing, second, member) != JsonIndex.NOT_FOUND)) {
                writeKey(open, second, member);
                writeMerged(JsonIndex.NOT_FOUND, member);
            }
        }
        append((byte) '}');
    }

    // Output

    private void resetOutput() {
        if (output.length > JsonIndex.RETAINED_BYTES
                && first.length() + second.length() <= JsonIndex.RETAINED_BYTES) {
            output = new byte[INITIAL_BYTES];
        }
        outputLength = 0;
    }

    /** Returns the position after the brace, for {@link #separate} to tell whether a member is the first. */
    private int openObject() {
        append((byte) '{');
        return outputLength;
    }

    private void separate(int open) {
        if (outputLength > open) {
            append((byte) ',');
        }
    }

    private void writeKey(int open, JsonIndex source, int member) {
        separate(open);
        append(source.bytes(), source.memberStart(member), source.keyTextEnd(member));
        append((byte) ':');
    }

    private void writeValue(JsonIndex source, int node) {
        append(source.bytes(), source.start(node), source.end(node));
    }

    private void append(byte value) {
        ensureRoom(1);
        output[outputLength++] = value;
    }

    private void append(byte[] source, int from, int to) {
        ensureRoom(to - from);
        System.arraycopy(source, from, output, outputLength, to - from);
        outputLength += to - from;
    }

    private void ensureRoom(int extra) {
        if (output.length - outputLength < extra) {
            output = Arrays.copyOf(output, Math.max(outputLength + extra, output.length * 2));
        }
    }
}
