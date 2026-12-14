package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.TestEndpointsProvider;
import com.bhf.aeroncache.integration.metrics.PrometheusMetrics;
import com.bhf.aeroncache.integration.utils.CacheTestUtils;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
abstract class PutItemTests<V> {

    final String PUT_ITEM_ENDPOINT;
    static final String KNOWN_CACHE_ID = "1";
    static final String UNKNOWN_CACHE_ID = "123";
    static final String KNOWN_KEY = "SomeKey";
    private final TestEndpointsProvider putItemsEndpointProvider;

    PutItemTests(TestEndpointsProvider putEndpoint) {
        PUT_ITEM_ENDPOINT = putEndpoint.getPutItemEndpointCache();
        putItemsEndpointProvider = putEndpoint;
    }

    abstract V getKnownValue();

    @BeforeAll
    void setup(BackendTestResource backend) {
        CacheTestUtils.createCache(KNOWN_CACHE_ID, backend, putItemsEndpointProvider);
    }

    public static Stream<Arguments> provideBadParamsToPutItem() {
        return Stream.of(
                Arguments.of("wrongFieldName", 1));
    }

    @ParameterizedTest
    @DisplayName("Should return status 400 for badly formed requests to put an item")
    @MethodSource("provideBadParamsToPutItem")
    void shouldReturn400ForBadlyFormedRequest(String field, Object value, BackendTestResource backend) {
        var requestBody = new JSONObject().put(field, value);

        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .body(requestBody.toString())

                // Act
                .when().post(PUT_ITEM_ENDPOINT + KNOWN_CACHE_ID)

                // Assert
                .then().assertThat()
                .statusCode(400)
                .body("errorMsg", Matchers.notNullValue())
                .body("helpMsg", Matchers.notNullValue())
                .body("operationStatus", Matchers.notNullValue());
    }

    @Test
    @DisplayName("Should add an item to a known cache")
    @HappyPath
    void shouldAddAnItemToCache(BackendTestResource backend) {
        // Arrange
        JSONObject requestBody = new JSONObject()
                .put("key", KNOWN_KEY)
                .put("value", getKnownValue());

        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .body(requestBody.toString())

                // Act
                .when().post(PUT_ITEM_ENDPOINT + KNOWN_CACHE_ID)

                // Assert
                .then().assertThat()
                .statusCode(200);
    }

    @Test
    @DisplayName("Putting an item should increment the aeroncache_operations_total put counter on /prometheus")
    @HappyPath
    void shouldCountPutItemOnOperationsTotalMetric(BackendTestResource backend) {
        // Arrange: record the current put operation count from the HTTP gateway's /prometheus endpoint, so we
        // can assert on the delta rather than an absolute value other tests in this class may have moved. The
        // operation tag is domain-specific - the cache put route is counted as putItem, the counters put route
        // as putCounter - so derive it from the endpoint this suite instance drives.
        var operation = PUT_ITEM_ENDPOINT.contains("counters") ? "putCounter" : "putItem";
        var operationLabels = Map.of("operation", operation);
        double putsBefore = PrometheusMetrics.sampleValue(
                backend.getBaseHttpUri(), backend.getHttpPort(), "aeroncache_operations_total", operationLabels);
        JSONObject requestBody = new JSONObject()
                .put("key", KNOWN_KEY)
                .put("value", getKnownValue());

        // Act: put one item to the known cache, which runs through the counted(operation, ...) route wrapper.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .body(requestBody.toString())
                .when().post(PUT_ITEM_ENDPOINT + KNOWN_CACHE_ID)
                .then().assertThat().statusCode(200);

        // Assert: the put counter advanced by at least one. The wrapper records synchronously before the
        // handler returns, so by the time the 200 is received the increment is already visible to a scrape; a
        // >= assertion keeps us robust to any concurrent put counted elsewhere on the same gateway.
        double putsAfter = PrometheusMetrics.sampleValue(
                backend.getBaseHttpUri(), backend.getHttpPort(), "aeroncache_operations_total", operationLabels);
        MatcherAssert.assertThat(putsAfter, Matchers.greaterThanOrEqualTo(putsBefore + 1.0));
    }

    @Test
    @DisplayName("Should add a timed item to a known cache and read it back before it expires")
    @HappyPath
    void shouldAddTimedItemToCache(BackendTestResource backend) {
        // Arrange: a timed put through the POST .../timed/<cacheId> route, with a TTL long enough that the
        // scheduled removal cannot fire before the read-back. This exercises the ttl-binding put path
        // (putTimedItem / putTimedCounter) distinctly from the plain put above.
        var timedKey = "TimedKey";
        JSONObject requestBody = new JSONObject()
                .put("key", timedKey)
                .put("value", getKnownValue())
                .put("ttl", 60_000L);

        // Act: put the timed item.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .body(requestBody.toString())
                .when().post(PUT_ITEM_ENDPOINT + "timed/" + KNOWN_CACHE_ID)
                .then().assertThat().statusCode(200);

        // Assert: the item is stored and retrievable with its value while the TTL is still live.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .accept(ContentType.JSON)
                .when().get(PUT_ITEM_ENDPOINT + KNOWN_CACHE_ID + "/" + timedKey)
                .then().assertThat()
                .statusCode(200)
                .body("value", Matchers.equalTo(getKnownValue()));
    }

    @Test
    @DisplayName("Should get 404 on unknown cache")
    void shouldGet404OnUnknownCache(BackendTestResource backend) {
        // Arrange
        CacheTestUtils.deleteCache(UNKNOWN_CACHE_ID, backend, putItemsEndpointProvider);
        JSONObject requestBody = new JSONObject()
                .put("key", KNOWN_KEY)
                .put("value", getKnownValue());

        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .body(requestBody.toString())

                // Act
                .when().post(PUT_ITEM_ENDPOINT + UNKNOWN_CACHE_ID)

                // Assert
                .then().assertThat()
                .statusCode(404);
    }

}
