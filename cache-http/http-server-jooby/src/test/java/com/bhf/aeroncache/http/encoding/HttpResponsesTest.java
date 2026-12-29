package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.http.responses.CacheItem;
import com.bhf.aeroncache.http.responses.CounterItem;
import com.bhf.aeroncache.http.responses.CreateCacheResponse;
import com.bhf.aeroncache.http.responses.GetCacheHashResponse;
import com.bhf.aeroncache.http.responses.GetCacheResponse;
import com.bhf.aeroncache.http.responses.GetCounterResponse;
import com.bhf.aeroncache.http.responses.GetCountersResponse;
import com.bhf.aeroncache.http.responses.GetItemResponse;
import com.bhf.aeroncache.http.responses.GetTimersResponse;
import com.bhf.aeroncache.http.responses.PutItemResponse;
import com.bhf.aeroncache.http.responses.TimerInfo;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.results.TimerType;
import com.bhf.aeroncache.models.bulk.responses.BulkCacheOpsResponse;
import com.bhf.aeroncache.models.bulk.responses.CacheOperationResponse;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.SupplierUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jooby.output.OutputFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Checks that both kinds of response have the JSON of the records that clients read them into. */
class HttpResponsesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TEXT = "caf\u00e9 \u20ac \"{\\\"a\\\":1}\"\n\u0001/";
    private static final CacheOperationStatus SUCCESS = CacheOperationStatus.SUCCESS;

    static Stream<HttpResponses> implementations() {
        return Stream.of(new DslJsonHttpResponses(), new JacksonHttpResponses());
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void writesSingleResults(HttpResponses responses) throws Exception {
        assertJson(new CreateCacheResponse(TEXT, SUCCESS), responses.cache(bytes(TEXT), SUCCESS));
        assertJson(new PutItemResponse(TEXT, TEXT, SUCCESS), responses.item(bytes(TEXT), TEXT, SUCCESS));
        assertJson(new GetItemResponse(TEXT, TEXT, TEXT, SUCCESS), responses.item(TEXT, bytes(TEXT), bytes(TEXT), SUCCESS));
        assertJson(new GetItemResponse("c", "", "", CacheOperationStatus.UNKNOWN_KEY),
                responses.item(bytes("c"), bytes(""), bytes(""), CacheOperationStatus.UNKNOWN_KEY));
        assertJson(new GetCacheHashResponse("c", SUCCESS, -5L), responses.hash(bytes("c"), SUCCESS, -5L));
        assertJson(new GetItemResponse("c", "k", null, null), responses.item("c", "k", null, null));
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void writesCountersAsNumbers(HttpResponses responses) throws Exception {
        assertJson(new GetCounterResponse("c", "k", -3L, SUCCESS), responses.item(bytes("c"), bytes("k"), -3L, SUCCESS));
        assertJson(new GetCounterResponse("c", "k", 7L, SUCCESS), responses.item(bytes("c"), bytes("k"), counter(7), SUCCESS));
        assertJson(new GetCounterResponse("c", "k", null, CacheOperationStatus.UNKNOWN_KEY),
                responses.item("c", "k", new ReusableLong(), CacheOperationStatus.UNKNOWN_KEY));
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void writesNearCacheEntries(HttpResponses responses) throws Exception {
        assertJson(new GetCacheResponse("c", SUCCESS, List.of(new CacheItem("a", TEXT), new CacheItem("b", "}")), 9L),
                responses.entries("c", SUCCESS, visitor -> {
                    visitor.accept(bytes("a"), bytes(TEXT));
                    visitor.accept(bytes("b"), bytes("}"));
                }, 9L));
        assertJson(new GetCountersResponse("c", SUCCESS, List.of(new CounterItem("a", 4L)), 9L),
                responses.entries("c", SUCCESS, visitor -> visitor.accept(bytes("a"), 4L), 9L));
        assertJson(new GetCacheResponse("c", CacheOperationStatus.UNKNOWN_CACHE, List.of(), 0L),
                responses.entries(bytes("c"), CacheOperationStatus.UNKNOWN_CACHE, visitor -> { }, 0L));
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void joinsBatchesOfEntries(HttpResponses responses) throws Exception {
        for (var sizes : List.of(List.of(0), List.of(3), List.of(2, 1), List.of(2, 0), List.of(0, 2), List.of(1, 0, 2, 0), List.of(0, 0),
                List.of(1, 2, 3))) {
            var expected = new ArrayList<CacheItem>();
            var batches = responses.entries();
            var result = new GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableBytes>(bytes(""));
            HttpResponse response = null;
            for (int batch = 0; batch < sizes.size(); batch++) {
                assertNull(response, "Complete before the last batch of " + sizes);
                var values = new LinkedHashMap<ReusableBytes, ReusableBytes>();
                for (int i = 0; i < sizes.get(batch); i++) {
                    expected.add(new CacheItem(batch + "-" + i, TEXT));
                    values.put(bytes(batch + "-" + i), bytes(TEXT));
                }
                result.clear();
                result.getCacheId().copyFrom("c");
                result.setValues(values);
                result.setStatus(SUCCESS);
                result.setHash(batch);
                result.setEndOfBatch(batch == sizes.size() - 1);
                response = batches.add(result);
                // As the decoder does before it reads the next result
                values.keySet().forEach(key -> key.copyFrom("reused"));
                // Another request's response, which comes between the batches of this one
                responses.cache("other", SUCCESS);
            }
            assertJson(new GetCacheResponse("c", SUCCESS, expected, sizes.size() - 1L), response);
        }
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void joinsBatchesOfCounters(HttpResponses responses) throws Exception {
        var result = new GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableLong>(bytes(""));
        result.getCacheId().copyFrom("c");
        result.setValues(Map.of(bytes("n"), counter(-4)));
        result.setStatus(SUCCESS);
        result.setHash(1);

        assertJson(new GetCountersResponse("c", SUCCESS, List.of(new CounterItem("n", -4L)), 1L), responses.entries().add(result));
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void joinsBatchesOfTimers(HttpResponses responses) throws Exception {
        var batches = responses.timers();
        var type = TimerType.values()[0];

        assertNull(batches.add(timers(type, false, "a", "b")));
        assertJson(new GetTimersResponse(SUCCESS, List.of(new TimerInfo(type.name(), "c", "a", 0L),
                        new TimerInfo(type.name(), "c", "b", 1L), new TimerInfo(type.name(), "c", TEXT, 0L))),
                batches.add(timers(type, true, TEXT)));
        assertJson(new GetTimersResponse(SUCCESS, List.of()), responses.timers().add(timers(type, true)));
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void joinsBatchesOfBulkResults(HttpResponses responses) throws Exception {
        var batches = responses.bulk(TEXT);

        assertNull(batches.add(bulk(false, "a")));
        var response = batches.add(bulk(true, "b", TEXT));

        assertEquals(SUCCESS, response.operationStatus());
        assertJson(new BulkCacheOpsResponse(TEXT, Stream.of("a", "b", TEXT)
                .map(text -> new CacheOperationResponse("r-" + text, SUCCESS, "c", text, "")).toList()), response);
        assertJson(new BulkCacheOpsResponse(null, List.of()), responses.bulk(null).add(bulk(true)));
    }

    @Test
    void writesResponsesLargerThanItsReusedWriter() throws Exception {
        var responses = new DslJsonHttpResponses();
        var large = "x".repeat(3 * 1024 * 1024);

        assertJson(new GetItemResponse("c", "k", large, SUCCESS), responses.item("c", "k", bytes(large), SUCCESS));
        assertJson(new GetItemResponse("c", "k", "v", SUCCESS), responses.item("c", "k", bytes("v"), SUCCESS));
    }

    private static AllTimersResult<ReusableBytes, ReusableBytes> timers(TimerType type, boolean last, String... keys) {
        var result = new AllTimersResult<ReusableBytes, ReusableBytes>();
        result.setOperationStatus(SUCCESS);
        result.setEndOfBatch(last);
        for (int i = 0; i < keys.length; i++) {
            var timer = new TimerDetails<>(bytes("c"), bytes(keys[i]));
            timer.timerType = type;
            timer.deadline = i;
            result.getTimers().add(timer);
        }
        return result;
    }

    private static BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableBytes> bulk(boolean last, String... keys) {
        var result = new BulkCacheOpsResult<>(SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier);
        result.setEndOfBatch(last);
        for (var key : keys) {
            var details = new CacheOperationResultDetails<>(bytes("c"), bytes(key), bytes(""));
            details.setRequestId("r-" + key);
            details.setOperationStatus(SUCCESS);
            result.getOperations().add(details);
        }
        return result;
    }

    private static ReusableBytes bytes(String text) {
        return ReusableBytes.build(text);
    }

    private static ReusableLong counter(long value) {
        var counter = new ReusableLong();
        counter.copyFrom(value);
        return counter;
    }

    private static void assertJson(Object expected, HttpResponse response) throws Exception {
        assertNotNull(response);
        var buffer = JsonResponseEncoder.encode(OutputFactory.create(), response, MAPPER).asByteBuffer();
        assertEquals(MAPPER.writeValueAsString(expected), StandardCharsets.UTF_8.decode(buffer).toString());
    }
}
