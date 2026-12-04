package com.bhf.aeroncache.services.tracing.impl;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.models.requests.AddCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.BulkCacheOpsRequestDetails;
import com.bhf.aeroncache.models.requests.CacheSubscriptionRequestDetails;
import com.bhf.aeroncache.models.requests.CacheUnsubscribeRequestDetails;
import com.bhf.aeroncache.models.requests.CancelItemRemovalRequestDetails;
import com.bhf.aeroncache.models.requests.ClearCacheRequestDetails;
import com.bhf.aeroncache.models.requests.CreateCacheRequestDetails;
import com.bhf.aeroncache.models.requests.DecrementCounterRequestDetails;
import com.bhf.aeroncache.models.requests.DeleteCacheRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllCacheEntriesRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllTimersRequestDetails;
import com.bhf.aeroncache.models.requests.GetCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.GetCacheStatsRequestDetails;
import com.bhf.aeroncache.models.requests.IncrementCounterRequestDetails;
import com.bhf.aeroncache.models.requests.PatchValueRequestDetails;
import com.bhf.aeroncache.models.requests.RemoveCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.SetCounterRequestDetails;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.trace.ReadableSpan;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link OtelTracingService}.
 *
 * <p>The service builds a real OpenTelemetry SDK with an OTLP exporter, but span creation and
 * ending are purely in-process - the batch exporter only touches the network on an asynchronous
 * flush - so these tests drive the real SDK against a dummy endpoint and inspect the resulting
 * spans through {@link ReadableSpan}. The test lives in the same package as the service to read
 * its package-private SDK fields.
 */
class OtelTracingServiceTest {

    private static final String NODE_ID = "node-7";
    private static final AttributeKey<String> NODE_ID_KEY = AttributeKey.stringKey("nodeId");

    // A well-formed W3C trace-parent: 32-hex trace id, 16-hex span id. A started child span inherits
    // the sampled remote parent's trace id, which lets the tests assert the parent was decoded.
    private static final String PARENT_TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String PARENT_SPAN_ID = "b7ad6b7169203331";
    private static final String VALID_REQUEST_ID = PARENT_TRACE_ID + "@" + PARENT_SPAN_ID;

    private OtelTracingService sut;

    @BeforeEach
    void setUp() {
        sut = new OtelTracingService("http://localhost:4317", "test-otel-service", NODE_ID);
    }

    @Test
    @HappyPath
    @DisplayName("Should build the OpenTelemetry SDK, exporter and resource on construction")
    void shouldBuildSdkOnConstruction() {
        // Assert - the constructor wired up every SDK collaborator.
        assertNotNull(sut.jaegerOtlpExporter);
        assertNotNull(sut.serviceNameResource);
        assertNotNull(sut.tracerProvider);
        assertNotNull(sut.openTelemetry);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tracedOperations")
    @DisplayName("Should start a named span, parented on the decoded request id and tagged with the node id")
    void shouldStartSpanForTracedOperation(String operation, String expectedSpanName,
                                           BiConsumer<OtelTracingService, String> start,
                                           Consumer<OtelTracingService> end) {
        // Act - the start call decodes the request id and makes a fresh span current.
        start.accept(sut, VALID_REQUEST_ID);

        // Assert - the current span is the one we started: named for the operation, carrying the
        // node id, and sharing the decoded parent's trace id.
        ReadableSpan started = (ReadableSpan) Span.current();
        assertEquals(expectedSpanName, started.getName());
        assertEquals(NODE_ID, started.getAttribute(NODE_ID_KEY));
        assertEquals(PARENT_TRACE_ID, started.getSpanContext().getTraceId());
        assertTrue(started.getSpanContext().isValid());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tracedOperations")
    @DisplayName("Should end the current span for a traced operation")
    void shouldEndSpanForTracedOperation(String operation, String expectedSpanName,
                                         BiConsumer<OtelTracingService, String> start,
                                         Consumer<OtelTracingService> end) {
        // Arrange - a span is started and current.
        start.accept(sut, VALID_REQUEST_ID);
        ReadableSpan started = (ReadableSpan) Span.current();

        // Act
        end.accept(sut);

        // Assert - the span the operation started has been ended.
        assertTrue(started.hasEnded());
    }

    @Test
    @DisplayName("Should propagate the failure when a traced operation is given a malformed request id")
    void shouldRejectMalformedRequestId() {
        // Arrange - a request id with no "@" separator cannot be split into trace and span ids.
        DeleteCacheRequestDetails<?> request = mock(DeleteCacheRequestDetails.class);
        when(request.getRequestId()).thenReturn("no-separator");

        // Act / Assert - the current (unguarded) decoding lets the failure surface to the caller.
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> sut.startHandleDeleteCache(request));
    }

    @Test
    @HappyPath
    @DisplayName("Should treat bulk ops requests as a no-op that leaves the current span untouched")
    void shouldNoOpForBulkOpsRequest() {
        // Arrange
        BulkCacheOpsRequestDetails<?, ?, ?> request = mock(BulkCacheOpsRequestDetails.class);
        Span before = Span.current();

        // Act
        sut.startBulkOpsRequest(request);
        sut.endBulkOpsRequest(request);

        // Assert - no span was created or ended, so the current span is unchanged.
        assertSame(before, Span.current());
    }

    private static Stream<Arguments> tracedOperations() {
        return Stream.of(
                traced("deleteCache", "deleteCacheRequest",
                        (s, id) -> s.startHandleDeleteCache(requestReturning(DeleteCacheRequestDetails.class, id)),
                        s -> s.endHandleDeleteCache(null)),
                traced("clearCache", "clearCacheRequest",
                        (s, id) -> s.startHandleClearCache(requestReturning(ClearCacheRequestDetails.class, id)),
                        s -> s.endHandleClearCache(null)),
                traced("removeCacheEntry", "removeEntryRequest",
                        (s, id) -> s.startRemoveCacheEntry(requestReturning(RemoveCacheEntryRequestDetails.class, id)),
                        s -> s.endRemoveCacheEntry(null)),
                traced("addCacheEntry", "addEntryRequest",
                        (s, id) -> s.startAddCacheEntry(requestReturning(AddCacheEntryRequestDetails.class, id)),
                        s -> s.endAddCacheEntry(null)),
                traced("getCacheEntry", "getEntryRequest",
                        (s, id) -> s.startGetCacheEntry(requestReturning(GetCacheEntryRequestDetails.class, id)),
                        s -> s.endGetCacheEntry(null)),
                traced("getAllCacheEntries", "getAllEntriesRequest",
                        (s, id) -> s.startGetAllCacheEntries(requestReturning(GetAllCacheEntriesRequestDetails.class, id)),
                        s -> s.endGetAllCacheEntries(null)),
                traced("createCache", "createCacheRequest",
                        (s, id) -> s.startCreateCacheRequest(requestReturning(CreateCacheRequestDetails.class, id)),
                        s -> s.endCreateCacheRequest(null)),
                traced("getAllStats", "getAllStatsRequest",
                        (s, id) -> s.startGetAllStatsRequest(requestReturning(GetCacheStatsRequestDetails.class, id)),
                        s -> s.endGetAllStatsRequest(null)),
                traced("cacheSubscription", "subscribeCacheRequest",
                        (s, id) -> s.startCacheSubscriptionRequest(requestReturning(CacheSubscriptionRequestDetails.class, id)),
                        s -> s.endCacheSubscriptionRequest(null)),
                traced("cacheUnsubscribe", "unsubscribeCacheRequest",
                        (s, id) -> s.startCacheUnsubscribeRequest(requestReturning(CacheUnsubscribeRequestDetails.class, id)),
                        s -> s.endCacheUnsubscribeRequest(null)),
                traced("patchValue", "patchValueRequest",
                        (s, id) -> s.startPatchValue(requestReturning(PatchValueRequestDetails.class, id)),
                        s -> s.endPatchValue(null)),
                traced("cancelItemRemoval", "cancelItemRemovalRequest",
                        (s, id) -> s.startCancelItemRemoval(requestReturning(CancelItemRemovalRequestDetails.class, id)),
                        s -> s.endCancelItemRemoval(null)),
                traced("getAllTimers", "getAllTimersRequest",
                        (s, id) -> s.startGetAllTimersRequest(requestReturning(GetAllTimersRequestDetails.class, id)),
                        s -> s.endGetAllTimersRequest(null)),
                traced("incrementCounter", "incrementCounterRequest",
                        (s, id) -> s.startIncrementCounterRequest(requestReturning(IncrementCounterRequestDetails.class, id)),
                        s -> s.endIncrementCounterRequest(null)),
                traced("decrementCounter", "decrementCounterRequest",
                        (s, id) -> s.startDecrementCounterRequest(requestReturning(DecrementCounterRequestDetails.class, id)),
                        s -> s.endDecrementCounterRequest(null)),
                traced("setCounter", "setCounterRequest",
                        (s, id) -> s.startSetCounterRequest(requestReturning(SetCounterRequestDetails.class, id)),
                        s -> s.endSetCounterRequest(null))
        );
    }

    private static Arguments traced(String operation, String expectedSpanName,
                                    BiConsumer<OtelTracingService, String> start,
                                    Consumer<OtelTracingService> end) {
        return Arguments.of(operation, expectedSpanName, start, end);
    }

    /**
     * Mocks a request-details type whose only interaction in these tests is {@code getRequestId()}.
     * The request types share no common supertype, so a default answer stubs the id by method name,
     * avoiding a per-type cast.
     */
    private static <T> T requestReturning(Class<T> type, String requestId) {
        return mock(type, invocation -> {
            if ("getRequestId".equals(invocation.getMethod().getName())) {
                return requestId;
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
        });
    }
}
