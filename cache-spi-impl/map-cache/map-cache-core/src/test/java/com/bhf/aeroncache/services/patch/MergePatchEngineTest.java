package com.bhf.aeroncache.services.patch;

import com.bhf.aeroncache.services.patch.MergePatchResult.Kind;
import com.bhf.aeroncache.types.ReusableBytes;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("MergePatchEngine")
class MergePatchEngineTest {

    private static final int RANDOM_CASES = 50_000;

    private static final ObjectMapper JACKSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .nodeFactory(JsonNodeFactory.withExactBigDecimals(true))
            .build();

    private final MergePatchEngine engine = new MergePatchEngine();

    @ParameterizedTest(name = "{0} patched with {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            // The examples from RFC 7386, appendix A.
            "{\"a\":\"b\"} | {\"a\":\"c\"} | {\"a\":\"c\"}",
            "{\"a\":\"b\"} | {\"b\":\"c\"} | {\"a\":\"b\",\"b\":\"c\"}",
            "{\"a\":\"b\"} | {\"a\":null} | {}",
            "{\"a\":\"b\",\"b\":\"c\"} | {\"a\":null} | {\"b\":\"c\"}",
            "{\"a\":[\"b\"]} | {\"a\":\"c\"} | {\"a\":\"c\"}",
            "{\"a\":\"c\"} | {\"a\":[\"b\"]} | {\"a\":[\"b\"]}",
            "{\"a\":{\"b\":\"c\"}} | {\"a\":{\"b\":\"d\",\"c\":null}} | {\"a\":{\"b\":\"d\"}}",
            "{\"a\":[{\"b\":\"c\"}]} | {\"a\":[1]} | {\"a\":[1]}",
            "[\"a\",\"b\"] | [\"c\",\"d\"] | [\"c\",\"d\"]",
            "{\"a\":\"b\"} | [\"c\"] | [\"c\"]",
            "{\"a\":\"foo\"} | null | null",
            "{\"a\":\"foo\"} | \"bar\" | \"bar\"",
            "{\"e\":null} | {\"a\":1} | {\"e\":null,\"a\":1}",
            "[1,2] | {\"a\":\"b\",\"c\":null} | {\"a\":\"b\"}",
            "{} | {\"a\":{\"bb\":{\"ccc\":null}}} | {\"a\":{\"bb\":{}}}",
            // Values keep the text they were written with.
            "{\"a\":1e2,\"b\":0.1000,\"c\":1.23456789012345678901} | {\"d\":\"\\u00e9\\/\"} | {\"a\":1e2,\"b\":0.1000,\"c\":1.23456789012345678901,\"d\":\"\\u00e9\\/\"}",
            // Keys match on what they say, and the last of a repeated key counts.
            "{\"\\u0061\":1} | {\"a\":2} | {\"\\u0061\":2}",
            "{\"a\":1,\"a\":2,\"b\":3} | {\"b\":4} | {\"a\":2,\"b\":4}",
            "{\"a\":1} | {\"a\":null,\"a\":2} | {\"a\":2}",
    })
    void appliesPatch(String existing, String patch, String expected) {
        engine.load(existing, patch);
        assertTrue(engine.apply());
        assertEquals(expected, engine.resultAsString());
    }

    @ParameterizedTest(name = "{0} to {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "{\"a\":1,\"b\":2} | {\"b\":2} | DELTA | {\"a\":null}",
            "{\"a\":{\"x\":1,\"y\":2}} | {\"a\":{\"x\":1}} | DELTA | {\"a\":{\"y\":null}}",
            "{\"a\":[1,2]} | {\"a\":[2]} | DELTA | {\"a\":[2]}",
            "{\"a\":5} | {\"a\":{}} | DELTA | {\"a\":{}}",
            "5 | {} | DELTA | {}",
            "{} | [1] | DELTA | [1]",
            "{\"a\":1.0} | {\"a\":1.00} | DELTA | {\"a\":1.00}",
            "{\"a\":[{\"b\":1}]} | {\"a\":[{\"b\":null}]} | DELTA | {\"a\":[{\"b\":null}]}",
            "{\"a\":{\"x\":1,\"y\":2}} | { \"a\" : { \"y\" : 2 , \"x\" : 1 } } | UNCHANGED | ``",
            "{\"a\":\"\\u00e9\\ud83d\\ude00\"} | {\"a\":\"é😀\"} | UNCHANGED | ``",
            "{\"a\":null} | {\"a\":null} | UNCHANGED | ``",
            // Identical values are never parsed, so they need not be valid.
            "nope | nope | UNCHANGED | ``",
            // A patch would remove these fields rather than set them to null.
            "{\"a\":1} | {\"a\":null} | FAILED | ``",
            "{} | {\"a\":{\"b\":null}} | FAILED | ``",
            "5 | {\"a\":null} | FAILED | ``",
            "{\"a\":1} | nope | FAILED | ``",
    })
    void computesPatch(String before, String after, Kind kind, String expected) {
        engine.load(before, after);
        assertEquals(kind, engine.diff());
        if (kind == Kind.DELTA) {
            assertEquals(expected, engine.resultAsString());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "{", "}", "{\"a\"}", "{\"a\":}", "{\"a\":1,}", "{,}", "{a:1}", "[1,]", "[1 2]", "01",
            "-", "1.", ".5", "+1", "1e", "1e+", "tru", "truex", "nul", "\"a", "\"\\x\"", "\"\\u12g4\"", "\"\\u12\"", "\"\\",
            "\"\n\"", "{} {}", "{\"a\":1} trailing", "NaN", "'a'", "{\"a\":1]"})
    void rejectsInvalidJson(String invalid) {
        engine.load(invalid, "{}");
        assertFalse(engine.apply(), "as the existing value");
        engine.load("{}", invalid);
        assertFalse(engine.apply(), "as the patch");
    }

    @Test
    @DisplayName("rejects nesting deep enough to threaten the stack")
    void limitsDepth() {
        final int limit = JsonIndex.MAX_DEPTH;
        engine.load("[".repeat(limit) + "]".repeat(limit), "{\"a\":1}");
        assertTrue(engine.apply());
        final int tooDeep = 1_000_000;
        engine.load("[".repeat(tooDeep) + "]".repeat(tooDeep), "{\"a\":1}");
        assertFalse(engine.apply());
    }

    @Test
    @DisplayName("handles a large document, then a small one")
    void handlesLargeDocuments() throws JsonProcessingException {
        final ObjectNode before = JACKSON.createObjectNode();
        final ObjectNode after = JACKSON.createObjectNode();
        for (int i = 0; i < 100_000; i++) {
            before.put("field" + i, i);
            after.put("field" + (99_999 - i), 99_999 - i);
        }
        after.put("field500", "changed").remove("field600");
        engine.load(before.toString(), after.toString());
        assertEquals(Kind.DELTA, engine.diff());
        assertEquals("{\"field600\":null,\"field500\":\"changed\"}", engine.resultAsString());

        engine.load("{\"a\":1}", "{\"b\":2}");
        assertTrue(engine.apply());
        assertEquals("{\"a\":1,\"b\":2}", engine.resultAsString());
    }

    @Test
    @DisplayName("applies random patches as a plain reading of the RFC does")
    void matchesReferenceApply() throws JsonProcessingException {
        final Random random = new Random(7386);
        for (int i = 0; i < RANDOM_CASES; i++) {
            final String existing = randomValue(random, 3);
            final String patch = randomValue(random, 3);
            engine.load(existing, patch);
            final String description = existing + " patched with " + patch;
            assertTrue(engine.apply(), description);
            assertEquals(referenceApply(read(existing), read(patch)), read(engine.resultAsString()), description);
        }
    }

    @Test
    @DisplayName("computes patches that always turn the old value into the new one")
    void computedPatchesRoundTrip() throws JsonProcessingException {
        final Random random = new Random(1);
        final int[] outcomes = new int[Kind.values().length];
        for (int i = 0; i < RANDOM_CASES; i++) {
            final String before = randomValue(random, 3);
            final String after = randomValue(random, 3);
            engine.load(before, after);
            final Kind kind = engine.diff();
            outcomes[kind.ordinal()]++;
            final String description = before + " to " + after;
            switch (kind) {
                case DELTA -> {
                    final String delta = engine.resultAsString();
                    assertEquals(read(after), referenceApply(read(before), read(delta)), description);
                    engine.load(before, delta);
                    assertTrue(engine.apply(), description);
                    assertEquals(read(after), read(engine.resultAsString()), description);
                }
                case UNCHANGED -> assertEquals(read(before), read(after), description);
                case FAILED -> assertTrue(after.contains("null"), description);
            }
        }
        for (int outcome : outcomes) {
            assertTrue(outcome > 50, "every outcome should be covered");
        }
    }

    @Test
    @DisplayName("accepts and rejects damaged JSON as Jackson does")
    void matchesJacksonValidation() {
        final Random random = new Random(2);
        final String alphabet = "{}[]\",:\\u0019-+.eEtrfalsn x\n";
        int valid = 0;
        for (int i = 0; i < RANDOM_CASES; i++) {
            final StringBuilder json = new StringBuilder(randomValue(random, 2));
            for (int edits = 1 + random.nextInt(2); edits > 0; edits--) {
                final int at = random.nextInt(json.length());
                final char c = alphabet.charAt(random.nextInt(alphabet.length()));
                switch (random.nextInt(3)) {
                    case 0 -> json.setCharAt(at, c);
                    case 1 -> json.insert(at, c);
                    default -> {
                        if (json.length() > 1) {
                            json.deleteCharAt(at);
                        }
                    }
                }
            }
            engine.load(json.toString(), "{}");
            final boolean accepted = engine.apply();
            assertEquals(isValidToJackson(json.toString()), accepted, () -> "for " + json);
            valid += accepted ? 1 : 0;
        }
        assertTrue(valid > 1000 && valid < RANDOM_CASES - 1000);
    }

    @Test
    @DisplayName("reads and patches byte values without allocating")
    void doesNotAllocate() {
        final JSONPatchProvider<ReusableBytes, ReusableBytes, ReusableBytes> provider = new JSONPatchProvider<>();
        final ReusableBytes patch = ReusableBytes.build("{\"n\":12,\"nested\":{\"\\u0061\":[1,2]},\"gone\":null}");
        final String original = "{\"text\":\"" + "x".repeat(500) + "\",\"n\":1,\"nested\":{\"a\":1},\"gone\":1}";
        final byte[] originalBytes = original.getBytes(StandardCharsets.UTF_8);
        // Starting part way into a buffer, as a decoded message does.
        final UnsafeBuffer message = new UnsafeBuffer(new byte[originalBytes.length + 5]);
        message.putBytes(5, originalBytes);
        final ReusableBytes view = new ReusableBytes();
        view.wrap(message, 5, originalBytes.length);
        final ReusableBytes value = new ReusableBytes();
        final MergePatchEngine diffing = new MergePatchEngine();

        final var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        final int operations = 10_000;
        long allocated = 0;
        for (int round = 0; round < 2; round++) {
            final long start = threads.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < operations; i++) {
                value.copyFrom(view);
                provider.applyPatch(patch, value);
                diffing.load(view, value);
                diffing.diff();
            }
            allocated = threads.getCurrentThreadAllocatedBytes() - start;
        }

        assertEquals("{\"text\":\"" + "x".repeat(500) + "\",\"n\":12,\"nested\":{\"a\":[1,2]}}", value.asString());
        assertEquals("{\"gone\":null,\"n\":12,\"nested\":{\"a\":[1,2]}}", diffing.resultAsString());
        assertTrue(allocated < operations, "allocated " + allocated + " bytes over " + operations + " operations");
    }

    /** The pseudocode from RFC 7386, section 2. */
    private static JsonNode referenceApply(JsonNode target, JsonNode patch) {
        if (!patch.isObject()) {
            return patch;
        }
        final ObjectNode result = target.isObject() ? target.deepCopy() : JACKSON.createObjectNode();
        patch.fields().forEachRemaining(field -> {
            if (field.getValue().isNull()) {
                result.remove(field.getKey());
            } else {
                final JsonNode existing = result.path(field.getKey());
                result.set(field.getKey(), referenceApply(existing, field.getValue()));
            }
        });
        return result;
    }

    private static JsonNode read(String json) throws JsonProcessingException {
        return JACKSON.readTree(json);
    }

    private static boolean isValidToJackson(String json) {
        try {
            return !JACKSON.readTree(json).isMissingNode();
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    /** Few distinct keys and values, so that two documents often share some of them. */
    private static String randomValue(Random random, int depth) {
        final int kind = random.nextInt(depth == 3 ? 12 : 8);
        if (depth > 0 && (kind == 0 || kind > 7)) {
            final var members = new ArrayList<String>();
            for (int i = random.nextInt(5); i > 0; i--) {
                final String key = pick(random, "\"a\"", "\"\\u0061\"", "\"b\"", "\"c\"", "\"é\"", "\"\\u00E9\"", "\"\"");
                members.add(space(random) + key + space(random) + ":" + space(random)
                        + randomValue(random, depth - 1) + space(random));
            }
            Collections.shuffle(members, random);
            return "{" + String.join(",", members) + "}";
        }
        if (depth > 0 && kind == 1) {
            final var elements = new ArrayList<String>();
            for (int i = random.nextInt(4); i > 0; i--) {
                elements.add(space(random) + randomValue(random, depth - 1) + space(random));
            }
            return "[" + String.join(",", elements) + "]";
        }
        return pick(random, "1", "2", "-0.5e+3", "1.0", "true", "false", "null", "\"\"", "\"x\"", "\"\\u0078\"",
                "\"\\\"\\\\\\n\"", "\"😀\"", "\"\\ud83d\\ude00\"");
    }

    private static String space(Random random) {
        return random.nextInt(5) == 0 ? pick(random, " ", "\n\t", "\r ") : "";
    }

    private static String pick(Random random, String... options) {
        return options[random.nextInt(options.length)];
    }
}
