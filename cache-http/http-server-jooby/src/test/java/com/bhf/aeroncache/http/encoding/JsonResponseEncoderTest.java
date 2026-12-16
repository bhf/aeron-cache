package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.http.responses.CancelItemRemovalResponse;
import com.bhf.aeroncache.http.responses.ClearCacheResponse;
import com.bhf.aeroncache.http.responses.CreateCacheResponse;
import com.bhf.aeroncache.http.responses.DecrementCounterResponse;
import com.bhf.aeroncache.http.responses.DeleteCacheResponse;
import com.bhf.aeroncache.http.responses.DeleteItemResponse;
import com.bhf.aeroncache.http.responses.GetCounterResponse;
import com.bhf.aeroncache.http.responses.GetItemResponse;
import com.bhf.aeroncache.http.responses.IncrementCounterResponse;
import com.bhf.aeroncache.http.responses.PatchItemResponse;
import com.bhf.aeroncache.http.responses.PutItemResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.http.responses.SetCounterResponse;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Pins the streaming response encoder to the Jackson databinding it replaces: for each hot response record
 * the hand-written JSON bytes must be identical to {@code ObjectMapper.writeValueAsBytes}, so the wire
 * contract (field names, field order, null fields and the enum-as-name status) is unchanged. A type the
 * encoder does not handle must return null so the gateway falls back to databinding.
 */
class JsonResponseEncoderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private void assertMatchesJackson(Object response) throws Exception {
        // Act
        var streamed = JsonResponseEncoder.toJsonBytes(response);
        var databound = MAPPER.writeValueAsBytes(response);

        // Assert
        assertArrayEquals(databound, streamed,
                "expected " + new String(databound, StandardCharsets.UTF_8)
                        + " but was " + new String(streamed, StandardCharsets.UTF_8));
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
    void errorResponseMatchesJackson() throws Exception {
        assertMatchesJackson(new RequestErrorResponse("bad things", ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR));
    }

    @Test
    void statusEnumIsWrittenAsItsName() throws Exception {
        // Arrange
        var response = new PutItemResponse("c", "k", CacheOperationStatus.UNKNOWN_CACHE);

        // Act
        var json = new String(JsonResponseEncoder.toJsonBytes(response), StandardCharsets.UTF_8);

        // Assert
        assertEquals("{\"cacheId\":\"c\",\"key\":\"k\",\"operationStatus\":\"UNKNOWN_CACHE\"}", json);
    }

    @Test
    void unhandledTypeReturnsNullForDatabindingFallback() throws Exception {
        // Arrange: a type the encoder does not special-case.
        // Act
        var streamed = JsonResponseEncoder.toJsonBytes(new java.util.LinkedHashMap<String, Object>());

        // Assert
        assertNull(streamed);
    }
}
