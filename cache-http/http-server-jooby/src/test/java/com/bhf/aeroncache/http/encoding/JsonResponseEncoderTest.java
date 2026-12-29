package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.http.responses.CacheItem;
import com.bhf.aeroncache.http.responses.CancelItemRemovalResponse;
import com.bhf.aeroncache.http.responses.ClearCacheResponse;
import com.bhf.aeroncache.http.responses.CounterItem;
import com.bhf.aeroncache.http.responses.CreateCacheResponse;
import com.bhf.aeroncache.http.responses.DecrementCounterResponse;
import com.bhf.aeroncache.http.responses.DeleteCacheResponse;
import com.bhf.aeroncache.http.responses.DeleteItemResponse;
import com.bhf.aeroncache.http.responses.GetCacheHashResponse;
import com.bhf.aeroncache.http.responses.GetCacheResponse;
import com.bhf.aeroncache.http.responses.GetCounterResponse;
import com.bhf.aeroncache.http.responses.GetCountersResponse;
import com.bhf.aeroncache.http.responses.GetItemResponse;
import com.bhf.aeroncache.http.responses.IncrementCounterResponse;
import com.bhf.aeroncache.http.responses.PatchItemResponse;
import com.bhf.aeroncache.http.responses.PutItemResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.http.responses.SetCounterResponse;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jooby.output.Output;
import io.jooby.output.OutputFactory;
import io.jooby.output.OutputOptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins the streaming response encoder to the Jackson databinding it replaces: for each hot response record the
 * bytes written into the output buffer must be identical to {@code ObjectMapper.writeValueAsBytes}, so the wire
 * contract (field names, field order, null fields and the enum-as-name status) is unchanged. Every case runs
 * through <b>both</b> arms of the {@code HTTP_JSON_IMPL} A/B - the hand-written Jackson writer and the dsl-json
 * writer - since the two must be byte-for-byte interchangeable in production. The encoder is exercised through
 * its real {@link OutputFactory} buffer path over both heap and direct buffers, since the server uses direct
 * buffers at its heap size. A type no writer special-cases must take the databinding fallback.
 */
class JsonResponseEncoderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final OutputFactory HEAP = OutputFactory.create(new OutputOptions().setDirectBuffers(false).setSize(256));
    private static final OutputFactory DIRECT = OutputFactory.create(new OutputOptions().setDirectBuffers(true).setSize(256));

    private static final HttpResponseWriter[] WRITERS = {
            new JacksonHttpResponseWriter(),
            new DslJsonHttpResponseWriter(),
    };

    private static byte[] bytesOf(Output output) {
        ByteBuffer buffer = output.asByteBuffer();
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    private static byte[] encode(OutputFactory outputs, HttpResponseWriter writer, Object response) throws Exception {
        return bytesOf(JsonResponseEncoder.encode(outputs, response, writer, MAPPER));
    }

    private void assertMatchesJackson(Object response) throws Exception {
        // Arrange
        var databound = MAPPER.writeValueAsBytes(response);

        // Act + Assert - every arm, over both buffer kinds, must match databinding exactly.
        for (HttpResponseWriter writer : WRITERS) {
            var arm = writer.getClass().getSimpleName();
            var heap = encode(HEAP, writer, response);
            var direct = encode(DIRECT, writer, response);
            assertArrayEquals(databound, heap,
                    arm + " heap: expected " + new String(databound, StandardCharsets.UTF_8)
                            + " but was " + new String(heap, StandardCharsets.UTF_8));
            assertArrayEquals(databound, direct,
                    arm + " direct: expected " + new String(databound, StandardCharsets.UTF_8)
                            + " but was " + new String(direct, StandardCharsets.UTF_8));
        }
    }

    @Test
    void getItemResponseMatchesJacksonIncludingOpaqueJsonStringValue() throws Exception {
        // Arrange: the value is a JSON document carried as a string and must be re-escaped identically.
        assertMatchesJackson(new GetItemResponse("c", "k", "{\"a\":1,\"b\":\"x\"}", CacheOperationStatus.SUCCESS));
    }

    @Test
    void getItemResponseWithNullValueMatchesJackson() throws Exception {
        // Arrange: a miss carries a null value, which databinding emits as "value":null.
        assertMatchesJackson(new GetItemResponse("c", "k", null, CacheOperationStatus.UNKNOWN_KEY));
    }

    @Test
    void largeValueMatchesJacksonAndGrowsTheBuffer() throws Exception {
        // Arrange: a value far larger than the 256-byte initial buffer, so the output buffer must grow.
        assertMatchesJackson(new GetItemResponse("c", "k", "x".repeat(8192), CacheOperationStatus.SUCCESS));
    }

    @Test
    void itemWriteResponsesMatchJackson() throws Exception {
        assertMatchesJackson(new PutItemResponse("c", "k", CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new PatchItemResponse("c", "k", CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new DeleteItemResponse("c", "k", CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new CancelItemRemovalResponse("c", "k", CacheOperationStatus.SUCCESS));
    }

    @Test
    void cacheLevelResponsesMatchJackson() throws Exception {
        assertMatchesJackson(new CreateCacheResponse("c", CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new DeleteCacheResponse("c", CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new ClearCacheResponse("c", CacheOperationStatus.SUCCESS));
    }

    @Test
    void counterResponsesMatchJacksonIncludingNullValue() throws Exception {
        assertMatchesJackson(new GetCounterResponse("c", "k", 42L, CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new GetCounterResponse("c", "k", null, CacheOperationStatus.UNKNOWN_KEY));
        assertMatchesJackson(new IncrementCounterResponse("c", "k", 7L, CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new DecrementCounterResponse("c", "k", -3L, CacheOperationStatus.SUCCESS));
        assertMatchesJackson(new SetCounterResponse("c", "k", 0L, CacheOperationStatus.SUCCESS));
    }

    @Test
    void cacheHashResponseMatchesJackson() throws Exception {
        assertMatchesJackson(new GetCacheHashResponse("c", CacheOperationStatus.SUCCESS, 0xDEADBEEFL));
        assertMatchesJackson(new GetCacheHashResponse("c", CacheOperationStatus.UNKNOWN_CACHE, 0L));
    }

    @Test
    void errorResponseMatchesJackson() throws Exception {
        assertMatchesJackson(new RequestErrorResponse("bad things", ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR));
    }

    @Test
    void statusEnumIsWrittenAsItsName() throws Exception {
        // Arrange
        var response = new PutItemResponse("c", "k", CacheOperationStatus.UNKNOWN_CACHE);

        // Act + Assert - both arms produce the exact expected JSON.
        for (HttpResponseWriter writer : WRITERS) {
            var json = new String(encode(HEAP, writer, response), StandardCharsets.UTF_8);
            assertEquals("{\"cacheId\":\"c\",\"key\":\"k\",\"operationStatus\":\"UNKNOWN_CACHE\"}", json,
                    writer.getClass().getSimpleName());
        }
    }

    @Test
    void unhandledTypeFallsBackToDatabinding() throws Exception {
        // Arrange: a type no writer special-cases must be databound, byte-identical to Jackson.
        var value = new java.util.LinkedHashMap<String, Object>();
        value.put("a", 1);
        value.put("b", "x");

        // Act + Assert - the fallback is independent of the arm.
        for (HttpResponseWriter writer : WRITERS) {
            var streamed = encode(HEAP, writer, value);
            assertArrayEquals(MAPPER.writeValueAsBytes(value), streamed, writer.getClass().getSimpleName());
        }
    }

    @Test
    void databoundResponsesMatchJacksonWhateverCameBefore() throws Exception {
        // Large enough to drop the reused buffer, then small, then one that fails to encode part way through
        var large = new ArrayList<CacheItem>();
        for (int i = 0; i < 40_000; i++) {
            large.add(new CacheItem("cl\u00e9" + i, "{\"n\":" + i + "}"));
        }
        assertMatchesJackson(new GetCacheResponse("c", CacheOperationStatus.SUCCESS, large, 5L));
        assertMatchesJackson(new GetCacheResponse("c", CacheOperationStatus.SUCCESS, large.subList(0, 3), 5L));

        var broken = new GetCacheResponse("c", CacheOperationStatus.SUCCESS,
                new AbstractList<>() {
                    @Override
                    public CacheItem get(int index) {
                        if (index > 0) {
                            throw new IllegalStateException("broken");
                        }
                        return new CacheItem("k", "v");
                    }

                    @Override
                    public int size() {
                        return 2;
                    }
                }, 5L);
        assertThrows(IOException.class, () -> encode(HEAP, WRITERS[1], broken));

        assertMatchesJackson(new GetCountersResponse("c", CacheOperationStatus.SUCCESS, List.of(new CounterItem("n", -4L)), 1L));
        assertMatchesJackson(new GetCacheResponse("c", CacheOperationStatus.UNKNOWN_CACHE, List.of(), 0L));
    }
}
