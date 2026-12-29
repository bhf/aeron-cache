package com.bhf.aeroncache.services.patch;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Validates a JSON document held as UTF-8 bytes and records where each value starts and ends, without creating an
 * object per value. The arrays are reused between documents, so parsing allocates only while they are growing.
 *
 * <p>Values are nodes numbered in document order. A container's first child is the node after it, and
 * {@link #next} gives the node that follows a value and everything inside it. Not thread safe.</p>
 */
final class JsonIndex {

    static final int OBJECT = 0;
    static final int ARRAY = 1;
    static final int STRING = 2;
    static final int ESCAPED_STRING = 3;
    static final int NUMBER = 4;
    static final int LITERAL = 5;
    static final int NULL = 6;

    static final int NOT_FOUND = -1;

    /** Deep enough for real data, and shallow enough that recursing over a document cannot overflow the stack. */
    static final int MAX_DEPTH = 1000;

    /** Once a document needs no more than this, arrays that an unusually large one left behind are dropped. */
    static final int RETAINED_BYTES = 1 << 20;

    private static final int INVALID = -1;
    private static final int INITIAL_BYTES = 1024;
    private static final int INITIAL_NODES = 32;
    private static final int INITIAL_SLOTS = 64;

    // The ints held for each node.
    private static final int TYPE = 0;
    private static final int START = 1;
    private static final int END = 2;
    private static final int NEXT = 3;
    private static final int PARENT = 4;
    private static final int MEMBER_START = 5;
    private static final int KEY_START = 6;
    private static final int KEY_END = 7;
    private static final int KEY_HASH = 8;
    private static final int KEY_TEXT_END = 9;
    private static final int STRIDE = 10;

    /** Only affects where members land in the lookup table, never the result, so it can differ between nodes. */
    private static final int HASH_SEED = ThreadLocalRandom.current().nextInt();

    /** The document, followed by the decoded text of any strings containing escapes. */
    private byte[] bytes = new byte[INITIAL_BYTES];
    private int length;
    private int decodedEnd;

    private int[] nodes = new int[INITIAL_NODES * STRIDE];
    private int nodeCount;

    /** Open-addressed table of object members, holding node + 1. Only the first {@code slotCount} are in use. */
    private int[] slots = new int[INITIAL_SLOTS];
    private int[] spareSlots = new int[INITIAL_SLOTS];
    private int slotCount;
    private int memberCount;

    private boolean escapeSeen;

    /**
     * Make room for a document, which the caller then writes to the start of the returned array.
     *
     * @param documentLength the number of bytes the document needs.
     */
    byte[] reset(int documentLength) {
        if (documentLength <= RETAINED_BYTES && bytes.length > RETAINED_BYTES) {
            bytes = new byte[INITIAL_BYTES];
            nodes = new int[INITIAL_NODES * STRIDE];
            slots = new int[INITIAL_SLOTS];
            spareSlots = new int[INITIAL_SLOTS];
        }
        if (bytes.length < documentLength) {
            bytes = new byte[Math.max(documentLength, bytes.length * 2)];
        }
        length = documentLength;
        nodeCount = 0;
        return bytes;
    }

    /** @return whether the document is valid JSON. The other methods can only be used if it is. */
    boolean parse() {
        nodeCount = 0;
        memberCount = 0;
        decodedEnd = length;
        slotCount = INITIAL_SLOTS;
        Arrays.fill(slots, 0, slotCount, 0);
        final int end = parseValue(skipWhitespace(0), NOT_FOUND, 0);
        return end != INVALID && skipWhitespace(end) == length;
    }

    /** The array holding the document. Replaced if it has to grow, so do not keep it across other calls. */
    byte[] bytes() {
        return bytes;
    }

    int length() {
        return length;
    }

    int type(int node) {
        return nodes[node * STRIDE + TYPE];
    }

    int start(int node) {
        return nodes[node * STRIDE + START];
    }

    int end(int node) {
        return nodes[node * STRIDE + END];
    }

    /** The node after this one and all of its children: its next sibling, or its parent's {@code next}. */
    int next(int node) {
        return nodes[node * STRIDE + NEXT];
    }

    /** Where the member starts, at the opening quote of its key. It finishes at the {@link #end} of its value. */
    int memberStart(int node) {
        return nodes[node * STRIDE + MEMBER_START];
    }

    /** The position after the closing quote of the member's key, as written in the document. */
    int keyTextEnd(int node) {
        return nodes[node * STRIDE + KEY_TEXT_END];
    }

    /** Whether a later member of the same object has the same key, in which case that one is used instead. */
    boolean isSuperseded(int member) {
        return find(nodes[member * STRIDE + PARENT], this, member) != member;
    }

    /** The value in {@code object} with the same key as {@code member} of {@code other}, or {@link #NOT_FOUND}. */
    int find(int object, JsonIndex other, int member) {
        final int slot = slotOf(object, other, member);
        return slots[slot] - 1;
    }

    /** Whether two values mean the same thing. Whitespace, key order and string escapes are ignored. */
    static boolean sameValue(JsonIndex a, int left, JsonIndex b, int right) {
        if (Arrays.equals(a.bytes, a.start(left), a.end(left), b.bytes, b.start(right), b.end(right))) {
            return true;
        }
        final int leftType = a.type(left);
        final int rightType = b.type(right);
        if (leftType == ESCAPED_STRING || rightType == ESCAPED_STRING) {
            return (leftType == STRING || leftType == ESCAPED_STRING)
                    && (rightType == STRING || rightType == ESCAPED_STRING)
                    && sameText(a, left, b, right);
        }
        if (leftType != rightType) {
            return false;
        }
        return switch (leftType) {
            case OBJECT -> sameMembers(a, left, b, right);
            case ARRAY -> sameElements(a, left, b, right);
            default -> false;
        };
    }

    private static boolean sameMembers(JsonIndex a, int left, JsonIndex b, int right) {
        int leftMembers = 0;
        for (int member = left + 1, end = a.next(left); member < end; member = a.next(member)) {
            if (a.isSuperseded(member)) {
                continue;
            }
            leftMembers++;
            final int match = b.find(right, a, member);
            if (match == NOT_FOUND || !sameValue(a, member, b, match)) {
                return false;
            }
        }
        int rightMembers = 0;
        for (int member = right + 1, end = b.next(right); member < end; member = b.next(member)) {
            if (!b.isSuperseded(member)) {
                rightMembers++;
            }
        }
        return leftMembers == rightMembers;
    }

    private static boolean sameElements(JsonIndex a, int left, JsonIndex b, int right) {
        final int leftEnd = a.next(left);
        final int rightEnd = b.next(right);
        int l = left + 1;
        int r = right + 1;
        while (l < leftEnd && r < rightEnd) {
            if (!sameValue(a, l, b, r)) {
                return false;
            }
            l = a.next(l);
            r = b.next(r);
        }
        return l == leftEnd && r == rightEnd;
    }

    private static boolean sameText(JsonIndex a, int left, JsonIndex b, int right) {
        final int aMark = a.decodedEnd;
        final int bMark = b.decodedEnd;
        a.decode(a.start(left) + 1, a.end(left) - 1);
        b.decode(b.start(right) + 1, b.end(right) - 1);
        final boolean same = Arrays.equals(a.bytes, aMark, a.decodedEnd, b.bytes, bMark, b.decodedEnd);
        a.decodedEnd = aMark;
        b.decodedEnd = bMark;
        return same;
    }

    // Parsing. Each method takes the position to read from and returns the position after what it read, or INVALID.

    private int parseValue(int pos, int parent, int depth) {
        if (pos >= length) {
            return INVALID;
        }
        final int node = addNode(pos, parent);
        final int end;
        final int type;
        switch (bytes[pos]) {
            case '{' -> {
                type = OBJECT;
                end = depth == MAX_DEPTH ? INVALID : parseObject(pos + 1, node, depth + 1);
            }
            case '[' -> {
                type = ARRAY;
                end = depth == MAX_DEPTH ? INVALID : parseArray(pos + 1, node, depth + 1);
            }
            case '"' -> {
                end = parseString(pos);
                type = escapeSeen ? ESCAPED_STRING : STRING;
            }
            case 't' -> {
                type = LITERAL;
                end = parseWord(pos, 'r', 'u', 'e');
            }
            case 'f' -> {
                type = LITERAL;
                end = pos + 1 < length && bytes[pos + 1] == 'a' ? parseWord(pos + 1, 'l', 's', 'e') : INVALID;
            }
            case 'n' -> {
                type = NULL;
                end = parseWord(pos, 'u', 'l', 'l');
            }
            default -> {
                type = NUMBER;
                end = parseNumber(pos);
            }
        }
        final int base = node * STRIDE;
        nodes[base + TYPE] = type;
        nodes[base + END] = end;
        nodes[base + NEXT] = nodeCount;
        return end;
    }

    private int parseObject(int start, int object, int depth) {
        int pos = skipWhitespace(start);
        if (pos < length && bytes[pos] == '}') {
            return pos + 1;
        }
        while (pos < length && bytes[pos] == '"') {
            final int memberStart = pos;
            pos = parseString(pos);
            if (pos == INVALID) {
                return INVALID;
            }
            final int keyTextEnd = pos;
            int keyStart = memberStart + 1;
            int keyEnd = pos - 1;
            if (escapeSeen) {
                final int decodedStart = decodedEnd;
                decode(keyStart, keyEnd);
                keyStart = decodedStart;
                keyEnd = decodedEnd;
            }
            pos = skipWhitespace(pos);
            if (pos >= length || bytes[pos] != ':') {
                return INVALID;
            }
            final int member = nodeCount;
            pos = parseValue(skipWhitespace(pos + 1), object, depth);
            if (pos == INVALID) {
                return INVALID;
            }
            addMember(member, memberStart, keyTextEnd, keyStart, keyEnd);
            pos = skipWhitespace(pos);
            if (pos < length && bytes[pos] == '}') {
                return pos + 1;
            }
            if (pos >= length || bytes[pos] != ',') {
                return INVALID;
            }
            pos = skipWhitespace(pos + 1);
        }
        return INVALID;
    }

    private int parseArray(int start, int array, int depth) {
        int pos = skipWhitespace(start);
        if (pos < length && bytes[pos] == ']') {
            return pos + 1;
        }
        while (true) {
            pos = parseValue(pos, array, depth);
            if (pos == INVALID) {
                return INVALID;
            }
            pos = skipWhitespace(pos);
            if (pos < length && bytes[pos] == ']') {
                return pos + 1;
            }
            if (pos >= length || bytes[pos] != ',') {
                return INVALID;
            }
            pos = skipWhitespace(pos + 1);
        }
    }

    /** Sets {@link #escapeSeen}. */
    private int parseString(int openingQuote) {
        final byte[] source = bytes;
        final int limit = length;
        escapeSeen = false;
        int pos = openingQuote + 1;
        while (pos < limit) {
            final byte b = source[pos++];
            if (b == '"') {
                return pos;
            }
            if (b == '\\') {
                escapeSeen = true;
                if (pos == limit) {
                    return INVALID;
                }
                switch (source[pos++]) {
                    case '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> { }
                    case 'u' -> {
                        if (limit - pos < 4 || hex4(pos) < 0) {
                            return INVALID;
                        }
                        pos += 4;
                    }
                    default -> {
                        return INVALID;
                    }
                }
            } else if (b >= 0 && b < ' ') {
                return INVALID;
            }
        }
        return INVALID;
    }

    private int parseNumber(int start) {
        int pos = start;
        if (bytes[pos] == '-') {
            pos++;
        }
        if (pos < length && bytes[pos] == '0') {
            pos++;
        } else {
            pos = parseDigits(pos);
            if (pos == INVALID) {
                return INVALID;
            }
        }
        if (pos < length && bytes[pos] == '.') {
            pos = parseDigits(pos + 1);
            if (pos == INVALID) {
                return INVALID;
            }
        }
        if (pos < length && (bytes[pos] | 0x20) == 'e') {
            pos++;
            if (pos < length && (bytes[pos] == '+' || bytes[pos] == '-')) {
                pos++;
            }
            pos = parseDigits(pos);
        }
        return pos;
    }

    private int parseDigits(int start) {
        int pos = start;
        while (pos < length && bytes[pos] >= '0' && bytes[pos] <= '9') {
            pos++;
        }
        return pos == start ? INVALID : pos;
    }

    /** Check the three bytes after {@code pos}. */
    private int parseWord(int pos, char first, char second, char third) {
        return length - pos >= 4 && bytes[pos + 1] == first && bytes[pos + 2] == second && bytes[pos + 3] == third
                ? pos + 4 : INVALID;
    }

    private int skipWhitespace(int start) {
        int pos = start;
        while (pos < length && (bytes[pos] == ' ' || bytes[pos] == '\n' || bytes[pos] == '\r' || bytes[pos] == '\t')) {
            pos++;
        }
        return pos;
    }

    private int hex4(int pos) {
        int value = 0;
        for (int i = pos; i < pos + 4; i++) {
            final int digit = bytes[i] < 0 ? -1 : Character.digit(bytes[i], 16);
            if (digit < 0) {
                return -1;
            }
            value = (value << 4) | digit;
        }
        return value;
    }

    // Escapes

    /** Append the text of an already validated string to {@link #bytes}, replacing its escapes. */
    private void decode(int from, int to) {
        // Decoded text is never longer than its escaped form.
        final int needed = decodedEnd + (to - from);
        if (bytes.length < needed) {
            bytes = Arrays.copyOf(bytes, Math.max(needed, bytes.length * 2));
        }
        int pos = from;
        while (pos < to) {
            final byte b = bytes[pos++];
            if (b != '\\') {
                bytes[decodedEnd++] = b;
                continue;
            }
            final byte escape = bytes[pos++];
            switch (escape) {
                case 'b' -> bytes[decodedEnd++] = '\b';
                case 'f' -> bytes[decodedEnd++] = '\f';
                case 'n' -> bytes[decodedEnd++] = '\n';
                case 'r' -> bytes[decodedEnd++] = '\r';
                case 't' -> bytes[decodedEnd++] = '\t';
                case 'u' -> {
                    int codePoint = hex4(pos);
                    pos += 4;
                    if (Character.isHighSurrogate((char) codePoint) && to - pos >= 6
                            && bytes[pos] == '\\' && bytes[pos + 1] == 'u') {
                        final int low = hex4(pos + 2);
                        if (Character.isLowSurrogate((char) low)) {
                            codePoint = Character.toCodePoint((char) codePoint, (char) low);
                            pos += 6;
                        }
                    }
                    appendUtf8(codePoint);
                }
                default -> bytes[decodedEnd++] = escape;
            }
        }
    }

    /** An unpaired surrogate is written as three bytes, which no valid text contains, so it only equals itself. */
    private void appendUtf8(int codePoint) {
        if (codePoint < 0x80) {
            bytes[decodedEnd++] = (byte) codePoint;
        } else if (codePoint < 0x800) {
            bytes[decodedEnd++] = (byte) (0xC0 | (codePoint >> 6));
            bytes[decodedEnd++] = (byte) (0x80 | (codePoint & 0x3F));
        } else if (codePoint < 0x10000) {
            bytes[decodedEnd++] = (byte) (0xE0 | (codePoint >> 12));
            bytes[decodedEnd++] = (byte) (0x80 | ((codePoint >> 6) & 0x3F));
            bytes[decodedEnd++] = (byte) (0x80 | (codePoint & 0x3F));
        } else {
            bytes[decodedEnd++] = (byte) (0xF0 | (codePoint >> 18));
            bytes[decodedEnd++] = (byte) (0x80 | ((codePoint >> 12) & 0x3F));
            bytes[decodedEnd++] = (byte) (0x80 | ((codePoint >> 6) & 0x3F));
            bytes[decodedEnd++] = (byte) (0x80 | (codePoint & 0x3F));
        }
    }

    // Nodes and member lookup

    private int addNode(int start, int parent) {
        final int base = nodeCount * STRIDE;
        if (base + STRIDE > nodes.length) {
            nodes = Arrays.copyOf(nodes, nodes.length * 2);
        }
        nodes[base + START] = start;
        nodes[base + PARENT] = parent;
        return nodeCount++;
    }

    /** Record a member's key. A repeated key replaces the earlier member in the table, so the last one is found. */
    private void addMember(int member, int memberStart, int keyTextEnd, int keyStart, int keyEnd) {
        final int base = member * STRIDE;
        nodes[base + MEMBER_START] = memberStart;
        nodes[base + KEY_TEXT_END] = keyTextEnd;
        nodes[base + KEY_START] = keyStart;
        nodes[base + KEY_END] = keyEnd;
        nodes[base + KEY_HASH] = hash(keyStart, keyEnd);
        if ((memberCount + 1) * 2 > slotCount) {
            growSlots();
        }
        final int slot = slotOf(nodes[base + PARENT], this, member);
        if (slots[slot] == 0) {
            memberCount++;
        }
        slots[slot] = member + 1;
    }

    /** Move the table to one twice the size, keeping the old array to grow into next time. */
    private void growSlots() {
        final int[] old = slots;
        final int oldCount = slotCount;
        slotCount = oldCount * 2;
        if (spareSlots.length < slotCount) {
            slots = new int[slotCount];
        } else {
            slots = spareSlots;
            Arrays.fill(slots, 0, slotCount, 0);
        }
        spareSlots = old;
        for (int i = 0; i < oldCount; i++) {
            if (old[i] != 0) {
                final int member = old[i] - 1;
                slots[slotOf(nodes[member * STRIDE + PARENT], this, member)] = old[i];
            }
        }
    }

    /** The slot of the member of {@code object} with this key, or the empty slot where it would go. */
    private int slotOf(int object, JsonIndex other, int member) {
        final int[] otherNodes = other.nodes;
        final int key = member * STRIDE;
        final int hash = otherNodes[key + KEY_HASH];
        final int mask = slotCount - 1;
        int slot = mix(hash + object * 0x9E3779B9) & mask;
        while (slots[slot] != 0) {
            final int candidate = (slots[slot] - 1) * STRIDE;
            if (nodes[candidate + PARENT] == object && nodes[candidate + KEY_HASH] == hash
                    && Arrays.equals(bytes, nodes[candidate + KEY_START], nodes[candidate + KEY_END],
                    other.bytes, otherNodes[key + KEY_START], otherNodes[key + KEY_END])) {
                return slot;
            }
            slot = (slot + 1) & mask;
        }
        return slot;
    }

    private int hash(int from, int to) {
        int hash = HASH_SEED;
        for (int i = from; i < to; i++) {
            hash = (hash ^ bytes[i]) * 0x01000193;
            hash ^= hash >>> 15;
        }
        return hash;
    }

    private static int mix(int value) {
        int mixed = (value ^ (value >>> 16)) * 0x85EBCA6B;
        mixed = (mixed ^ (mixed >>> 13)) * 0xC2B2AE35;
        return mixed ^ (mixed >>> 16);
    }
}
