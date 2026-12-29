package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BytesCacheOperation;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/**
 * A bulk request read from JSON without its ids, keys and values becoming Strings. Its operations are views over the
 * JSON's own array, so it can be handed to another thread as long as nothing else writes to that array.
 *
 * <p>Only plainly written requests are read: ones with no unknown fields, with strings or nulls for text and with whole
 * numbers. The parse methods return {@code null} for any others, valid or not, leaving them to a general parser to
 * accept or reject.
 */
public final class JsonBulkRequest implements BulkOpsRequest {

    private static final byte[] REQUEST_ID = ascii("requestId");
    private static final byte[] CORRELATION_ID = ascii("correlationId");
    private static final byte[] TYPE = ascii("type");
    private static final byte[] OPERATIONS = ascii("operations");
    private static final byte[] OPERATION_TYPE = ascii("operationType");
    private static final byte[] CACHE_ID = ascii("cacheId");
    private static final byte[] KEY = ascii("key");
    private static final byte[] VALUE = ascii("value");
    private static final byte[] TTL = ascii("ttl");
    private static final byte[] COUNTER_VALUE = ascii("counterValue");

    /** The {@link #textAt} of a field that is null or missing. No text starts at the first byte of the JSON. */
    private static final long ABSENT = 0;
    private static final long ESCAPED = 1L << 31;
    /** A whole number with no more digits than this always fits in a long. */
    private static final int MAX_DIGITS = 18;

    private static final BulkOperationType[] OPERATION_TYPES = BulkOperationType.values();
    private static final byte[][] OPERATION_TYPE_NAMES = Arrays.stream(OPERATION_TYPES)
            .map(type -> ascii(type.name())).toArray(byte[][]::new);

    private final byte[] json;
    private final List<Operation> operations = new ArrayList<>();
    private long requestId = ABSENT;

    // Shared by all of the operations, which are read one at a time
    private final UnsafeBuffer requestIdView = new UnsafeBuffer(0, 0);
    private final UnsafeBuffer cacheIdView = new UnsafeBuffer(0, 0);
    private final UnsafeBuffer keyView = new UnsafeBuffer(0, 0);
    private final UnsafeBuffer valueView = new UnsafeBuffer(0, 0);

    private JsonBulkRequest(byte[] json) {
        this.json = json;
    }

    /**
     * Read the body of an HTTP bulk request.
     *
     * @param json the request, which is overwritten and must not be used again unless this returns {@code null}.
     * @return the request, or {@code null} if it needs a general parser.
     */
    public static JsonBulkRequest parseBody(byte[] json) {
        return parse(json, REQUEST_ID, null);
    }

    /**
     * Read a bulk frame of the bidirectional WebSocket protocol, whose request id is its correlation id.
     *
     * @param json the frame, which is overwritten and must not be used again unless this returns {@code null}.
     * @return the request, or {@code null} if it needs a general parser.
     */
    public static JsonBulkRequest parseFrame(byte[] json) {
        return parse(json, CORRELATION_ID, TYPE);
    }

    private static JsonBulkRequest parse(byte[] json, byte[] idField, byte[] ignoredField) {
        final JsonBulkRequest request = new JsonBulkRequest(json);
        if (!request.new Parser().parseRequest(idField, ignoredField)) {
            return null;
        }
        request.unescape();
        return request;
    }

    @Override
    public String requestId() {
        return asString(requestId);
    }

    /** The operations, in order. The byte views of one are only valid until those of another are read. */
    @Override
    public List<? extends BytesCacheOperation> operations() {
        return operations;
    }

    /** Left until the whole request has been read, as a general parser would need the original. */
    private void unescape() {
        requestId = unescape(requestId);
        for (Operation operation : operations) {
            operation.requestId = unescape(operation.requestId);
            operation.cacheId = unescape(operation.cacheId);
            operation.key = unescape(operation.key);
            operation.value = unescape(operation.value);
        }
    }

    /** Where some text is in the JSON, packed so that an operation needs no object for each of its fields. */
    private static long textAt(int start, int length, boolean escaped) {
        return (long) start << 32 | (escaped ? ESCAPED : 0) | length;
    }

    private static int start(long text) {
        return (int) (text >>> 32);
    }

    private static int length(long text) {
        return (int) text & Integer.MAX_VALUE;
    }

    private DirectBuffer view(UnsafeBuffer view, long text) {
        view.wrap(json, start(text), length(text));
        return view;
    }

    private String asString(long text) {
        return text == ABSENT ? null : new String(json, start(text), length(text), StandardCharsets.UTF_8);
    }

    /** Decode text over itself, as it is never longer than when it is escaped. */
    private long unescape(long text) {
        if ((text & ESCAPED) == 0) {
            return text;
        }
        final int start = start(text);
        final int end = start + length(text);
        int to = start;
        int from = start;
        while (from < end) {
            final byte b = json[from++];
            if (b != '\\') {
                json[to++] = b;
                continue;
            }
            final byte escape = json[from++];
            if (escape != 'u') {
                json[to++] = unescaped(escape);
                continue;
            }
            int codePoint = hex4(from);
            from += 4;
            if (Character.isHighSurrogate((char) codePoint)) {
                codePoint = Character.toCodePoint((char) codePoint, (char) hex4(from + 2));
                from += 6;
            }
            to = putUtf8(codePoint, to);
        }
        return textAt(start, to - start, false);
    }

    private static byte unescaped(byte escape) {
        return switch (escape) {
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            default -> escape;
        };
    }

    private int putUtf8(int codePoint, int to) {
        if (codePoint < 0x80) {
            json[to++] = (byte) codePoint;
        } else if (codePoint < 0x800) {
            json[to++] = (byte) (0xC0 | codePoint >> 6);
            json[to++] = (byte) (0x80 | codePoint & 0x3F);
        } else if (codePoint < 0x10000) {
            json[to++] = (byte) (0xE0 | codePoint >> 12);
            json[to++] = (byte) (0x80 | codePoint >> 6 & 0x3F);
            json[to++] = (byte) (0x80 | codePoint & 0x3F);
        } else {
            json[to++] = (byte) (0xF0 | codePoint >> 18);
            json[to++] = (byte) (0x80 | codePoint >> 12 & 0x3F);
            json[to++] = (byte) (0x80 | codePoint >> 6 & 0x3F);
            json[to++] = (byte) (0x80 | codePoint & 0x3F);
        }
        return to;
    }

    /** The value of the four hex digits at a position, or negative if there aren't four. */
    private int hex4(int pos) {
        if (json.length - pos < 4) {
            return -1;
        }
        int value = 0;
        for (int i = pos; i < pos + 4; i++) {
            if (!HexFormat.isHexDigit(json[i])) {
                return -1;
            }
            value = value << 4 | HexFormat.fromHexDigit(json[i]);
        }
        return value;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private final class Operation implements BytesCacheOperation {

        private BulkOperationType operationType;
        private long ttl;
        private long counterValue;
        private long requestId = ABSENT;
        private long cacheId = ABSENT;
        private long key = ABSENT;
        private long value = ABSENT;

        @Override
        public BulkOperationType operationType() {
            return operationType;
        }

        @Override
        public long ttl() {
            return ttl;
        }

        @Override
        public long counterValue() {
            return counterValue;
        }

        @Override
        public DirectBuffer requestIdBytes() {
            return view(requestIdView, requestId);
        }

        @Override
        public DirectBuffer cacheIdBytes() {
            return view(cacheIdView, cacheId);
        }

        @Override
        public DirectBuffer keyBytes() {
            return view(keyView, key);
        }

        @Override
        public DirectBuffer valueBytes() {
            return view(valueView, value);
        }

        @Override
        public String requestId() {
            return asString(requestId);
        }

        @Override
        public String cacheId() {
            return asString(cacheId);
        }

        @Override
        public String key() {
            return asString(key);
        }

        @Override
        public String value() {
            return asString(value);
        }
    }

    /** Fills in the request. Its methods return whether what they read was plainly written. */
    private final class Parser {

        private int pos;
        /** What was last read, by {@link #readText} and {@link #readNumber}. */
        private long text;
        private long number;

        private boolean parseRequest(byte[] idField, byte[] ignoredField) {
            if (!skip('{')) {
                return false;
            }
            if (skip('}')) {
                return true;
            }
            do {
                if (!readName()) {
                    return false;
                }
                if (textIs(OPERATIONS)) {
                    if (!readOperations()) {
                        return false;
                    }
                } else if (textIs(idField)) {
                    if (!readText()) {
                        return false;
                    }
                    requestId = text;
                } else if (ignoredField == null || !textIs(ignoredField) || !readText()) {
                    return false;
                }
            } while (skip(','));
            return skip('}');
        }

        private boolean readOperations() {
            operations.clear();
            if (!skip('[')) {
                return false;
            }
            if (skip(']')) {
                return true;
            }
            do {
                final Operation operation = new Operation();
                if (!readOperation(operation)) {
                    return false;
                }
                operations.add(operation);
            } while (skip(','));
            return skip(']');
        }

        private boolean readOperation(Operation operation) {
            if (!skip('{')) {
                return false;
            }
            do {
                if (!readName()) {
                    return false;
                }
                if (textIs(TTL)) {
                    if (!readNumber()) {
                        return false;
                    }
                    operation.ttl = number;
                } else if (textIs(COUNTER_VALUE)) {
                    if (!readNumber()) {
                        return false;
                    }
                    operation.counterValue = number;
                } else if (!readTextField(operation)) {
                    return false;
                }
            } while (skip(','));
            // Parsers differ on what an operation with no type means
            return operation.operationType != null && skip('}');
        }

        private boolean readTextField(Operation operation) {
            final long name = text;
            if (!readText()) {
                return false;
            }
            if (is(name, KEY)) {
                operation.key = text;
            } else if (is(name, VALUE)) {
                operation.value = text;
            } else if (is(name, CACHE_ID)) {
                operation.cacheId = text;
            } else if (is(name, REQUEST_ID)) {
                operation.requestId = text;
            } else if (is(name, OPERATION_TYPE)) {
                operation.operationType = operationType();
            } else {
                return false;
            }
            return true;
        }

        private BulkOperationType operationType() {
            for (int i = 0; i < OPERATION_TYPES.length; i++) {
                if (textIs(OPERATION_TYPE_NAMES[i])) {
                    return OPERATION_TYPES[i];
                }
            }
            return null;
        }

        /** Read a field's name and the colon after it. */
        private boolean readName() {
            return readText() && skip(':');
        }

        /** Whether the last text read was {@code expected}, written without escapes. */
        private boolean textIs(byte[] expected) {
            return is(text, expected);
        }

        private boolean is(long text, byte[] expected) {
            return (text & ESCAPED) == 0 && length(text) == expected.length
                    && Arrays.equals(json, start(text), start(text) + expected.length, expected, 0, expected.length);
        }

        /** Read a string or null. */
        private boolean readText() {
            skipWhitespace();
            if (json.length - pos >= 4 && json[pos] == 'n' && json[pos + 1] == 'u' && json[pos + 2] == 'l'
                    && json[pos + 3] == 'l') {
                pos += 4;
                text = ABSENT;
                return true;
            }
            if (!skip('"')) {
                return false;
            }
            final int start = pos;
            boolean escaped = false;
            boolean ascii = true;
            while (pos < json.length) {
                final byte b = json[pos++];
                if (b == '"') {
                    final int end = pos - 1;
                    text = textAt(start, end - start, escaped);
                    return ascii || JsonText.isValidUtf8(json, start, end);
                }
                if (b == '\\') {
                    escaped = true;
                    if (!skipEscape()) {
                        return false;
                    }
                } else if (b < 0) {
                    ascii = false;
                } else if (b < ' ') {
                    return false;
                }
            }
            return false;
        }

        /** Skip what follows a backslash. */
        private boolean skipEscape() {
            if (pos == json.length) {
                return false;
            }
            return switch (json[pos++]) {
                case '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> true;
                case 'u' -> skipUnicodeEscape();
                default -> false;
            };
        }

        private boolean skipUnicodeEscape() {
            final int unit = hex4(pos);
            if (unit < 0 || Character.isLowSurrogate((char) unit)) {
                return false;
            }
            pos += 4;
            if (!Character.isHighSurrogate((char) unit)) {
                return true;
            }
            if (json.length - pos < 6 || json[pos] != '\\' || json[pos + 1] != 'u') {
                return false;
            }
            final int low = hex4(pos + 2);
            pos += 6;
            return low >= 0 && Character.isLowSurrogate((char) low);
        }

        private boolean readNumber() {
            skipWhitespace();
            final boolean negative = pos < json.length && json[pos] == '-';
            if (negative) {
                pos++;
            }
            final int start = pos;
            long value = 0;
            while (pos < json.length && json[pos] >= '0' && json[pos] <= '9') {
                if (pos - start == MAX_DIGITS) {
                    return false;
                }
                value = value * 10 + json[pos++] - '0';
            }
            number = negative ? -value : value;
            final int digits = pos - start;
            // Anything else that can be in a number, such as a fraction, isn't expected after it so will be rejected
            return digits == 1 || digits > 1 && json[start] != '0';
        }

        /** Skip a character and any whitespace before it, if it is what comes next. */
        private boolean skip(char expected) {
            skipWhitespace();
            if (pos < json.length && json[pos] == expected) {
                pos++;
                return true;
            }
            return false;
        }

        private void skipWhitespace() {
            while (pos < json.length && (json[pos] == ' ' || json[pos] == '\n' || json[pos] == '\r' || json[pos] == '\t')) {
                pos++;
            }
        }
    }
}
