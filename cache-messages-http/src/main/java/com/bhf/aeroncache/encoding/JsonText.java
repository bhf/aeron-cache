package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.types.ReusableBytes;
import com.dslplatform.json.JsonWriter;
import com.dslplatform.json.NumberConverter;
import com.dslplatform.json.StringConverter;
import org.agrona.DirectBuffer;

import java.nio.charset.StandardCharsets;

/**
 * Writes cache ids, keys, values and request ids as JSON, whether they are held as text or as UTF-8 bytes. Bytes are
 * written straight to the output, and give the same JSON as the text they hold.
 */
public final class JsonText {

    private static final byte[] HEX = "0123456789ABCDEF".getBytes(StandardCharsets.US_ASCII);
    private static final byte[][] ESCAPES = escapes();

    private JsonText() {
    }

    /** Write a JSON string, or null. A counter is written as a string of its digits. */
    public static void writeText(JsonWriter writer, Object text) {
        switch (text) {
            case null -> writer.writeNull();
            case String string -> StringConverter.serialize(string, writer);
            case ReusableBytes bytes -> writeUtf8(writer, bytes.buffer(), bytes.byteOffset(), bytes.length());
            case RequestId id when id.isByteBacked() -> writeUtf8(writer, id.buffer(), id.byteOffset(), id.length());
            case RequestId id -> StringConverter.serialize(id.getRequestId(), writer);
            case Long number -> writeDigits(writer, number);
            case ReusableLong counter when counter.value() != null -> writeDigits(writer, counter.longValue());
            default -> StringConverter.serialize(textOf(text), writer);
        }
    }

    /** Write a value with its own JSON type: a string for text, a number for a counter, or null. */
    public static void writeValue(JsonWriter writer, Object value) {
        switch (value) {
            case Long number -> NumberConverter.serialize(number.longValue(), writer);
            case Integer number -> NumberConverter.serialize(number.intValue(), writer);
            case ReusableLong counter when counter.value() == null -> writer.writeNull();
            case ReusableLong counter -> NumberConverter.serialize(counter.longValue(), writer);
            case null, default -> writeText(writer, value);
        }
    }

    /** The text of a field, for a codec that only writes Strings. */
    public static String textOf(Object text) {
        return switch (text) {
            case null -> null;
            case ReusableBytes bytes -> bytes.asString();
            case RequestId id -> id.getRequestId();
            case Reusable<?> reusable -> String.valueOf(reusable.value());
            default -> String.valueOf(text);
        };
    }

    private static void writeDigits(JsonWriter writer, long number) {
        writer.writeByte(JsonWriter.QUOTE);
        NumberConverter.serialize(number, writer);
        writer.writeByte(JsonWriter.QUOTE);
    }

    private static void writeUtf8(JsonWriter writer, DirectBuffer buffer, int offset, int length) {
        final byte[] array = buffer.byteArray();
        if (array != null) {
            writeUtf8(writer, array, buffer.wrapAdjustment() + offset, length);
        } else {
            final byte[] copy = new byte[length];
            buffer.getBytes(offset, copy);
            writeUtf8(writer, copy, 0, length);
        }
    }

    private static void writeUtf8(JsonWriter writer, byte[] utf8, int offset, int length) {
        final int end = offset + length;
        if (!isValidUtf8(utf8, offset, end)) {
            // Clients reject a frame that isn't UTF-8, so let the String replace what it can't decode
            StringConverter.serialize(new String(utf8, offset, length, StandardCharsets.UTF_8), writer);
            return;
        }
        writer.writeByte(JsonWriter.QUOTE);
        int runStart = offset;
        for (int i = offset; i < end; i++) {
            final byte b = utf8[i];
            final byte[] escape = b >= 0 ? ESCAPES[b] : null;
            if (escape != null) {
                writer.writeRaw(utf8, runStart, i - runStart);
                writer.writeAscii(escape);
                runStart = i + 1;
            }
        }
        writer.writeRaw(utf8, runStart, end - runStart);
        writer.writeByte(JsonWriter.QUOTE);
    }

    private static boolean isValidUtf8(byte[] utf8, int offset, int end) {
        int i = offset;
        while (i < end) {
            final int lead = utf8[i++];
            if (lead >= 0) {
                continue;
            }
            final int following = followingBytes(lead & 0xFF);
            if (following == 0 || end - i < following) {
                return false;
            }
            // Only the byte after the lead has a narrower range, which rules out overlong forms and surrogates
            final int second = utf8[i] & 0xFF;
            final boolean secondValid = switch (lead & 0xFF) {
                case 0xE0 -> second >= 0xA0 && second <= 0xBF;
                case 0xED -> second >= 0x80 && second <= 0x9F;
                case 0xF0 -> second >= 0x90 && second <= 0xBF;
                case 0xF4 -> second >= 0x80 && second <= 0x8F;
                default -> second >= 0x80 && second <= 0xBF;
            };
            if (!secondValid) {
                return false;
            }
            for (int j = 1; j < following; j++) {
                if ((utf8[i + j] & 0xC0) != 0x80) {
                    return false;
                }
            }
            i += following;
        }
        return true;
    }

    private static int followingBytes(int lead) {
        if (lead >= 0xC2 && lead <= 0xDF) {
            return 1;
        }
        if (lead >= 0xE0 && lead <= 0xEF) {
            return 2;
        }
        return lead >= 0xF0 && lead <= 0xF4 ? 3 : 0;
    }

    private static byte[][] escapes() {
        final byte[][] escapes = new byte[128][];
        for (int c = 0; c < 0x20; c++) {
            escapes[c] = new byte[]{'\\', 'u', '0', '0', HEX[c >> 4], HEX[c & 0xF]};
        }
        escapes['\b'] = new byte[]{'\\', 'b'};
        escapes['\t'] = new byte[]{'\\', 't'};
        escapes['\n'] = new byte[]{'\\', 'n'};
        escapes['\f'] = new byte[]{'\\', 'f'};
        escapes['\r'] = new byte[]{'\\', 'r'};
        escapes['"'] = new byte[]{'\\', '"'};
        escapes['\\'] = new byte[]{'\\', '\\'};
        return escapes;
    }
}
