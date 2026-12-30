package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.CounterTestEndpoints;
import com.bhf.aeroncache.integration.utils.CacheTestUtils;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.awaitility.Awaitility;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.concurrent.TimeUnit;

/**
 * Integration tests for the near counter cache management endpoints: listing the warm counter caches
 * ({@code GET /api/v1/near/counters-caches}), priming a counter cache up front
 * ({@code POST /api/v1/near/counters/<cacheId>}) and stopping near caching for a counter cache
 * ({@code DELETE /api/v1/near/counters/<cacheId>}).
 */
@BackendTestConfig(httpEnabled = true, httpNearCacheEnabled = true, wsEnabled = false, sseEnabled = false, useClusteredMode = true, useTestContainersEnvironment = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
class ClusteredNearCountersManagementTests {

    private static final String NEAR_COUNTERS_PREFIX = "/api/v1/near/counters/";
    private static final String NEAR_COUNTERS_CACHES_ENDPOINT = "/api/v1/near/counters-caches";
    private static final String WARM_CACHE_ID = "NearMgmtWarmCounterCacheId";
    private static final String PRIMED_CACHE_ID = "NearMgmtPrimedCounterCacheId";
    private static final String RECREATED_CACHE_ID = "NearMgmtRecreatedCounterCacheId";
    private static final String NEVER_WARMED_CACHE_ID = "NearMgmtNeverWarmedCounterCacheId";
    private static final String GET_ITEM_CACHE_ID = "NearMgmtGetItemCounterCacheId";
    private static final String GET_ITEM_KEY = "GetItemCounter";
    private static final int GET_ITEM_VALUE = 42;

    private final CounterTestEndpoints endpoints = new CounterTestEndpoints();

    @BeforeAll
    void setup(BackendTestResource backend) {
        CacheTestUtils.createCache(WARM_CACHE_ID, backend, endpoints);
        CacheTestUtils.addItem(WARM_CACHE_ID, "Key1", 10L, backend, endpoints);
        CacheTestUtils.addItem(WARM_CACHE_ID, "Key2", 20L, backend, endpoints);

        CacheTestUtils.createCache(PRIMED_CACHE_ID, backend, endpoints);
        CacheTestUtils.addItem(PRIMED_CACHE_ID, "Key1", 10L, backend, endpoints);
        CacheTestUtils.addItem(PRIMED_CACHE_ID, "Key2", 20L, backend, endpoints);

        CacheTestUtils.createCache(GET_ITEM_CACHE_ID, backend, endpoints);
        CacheTestUtils.addItem(GET_ITEM_CACHE_ID, GET_ITEM_KEY, GET_ITEM_VALUE, backend, endpoints);
    }

    @Test
    @DisplayName("Should serve a counter value from the near cache once it is warm")
    @HappyPath
    void shouldGetCounterItemOnceNearCacheIsWarm(BackendTestResource backend) {
        var uri = backend.getBaseHttpNearUri();
        var port = backend.getHttpNearPort();
        var itemUri = endpoints.getItemEndpoint() + GET_ITEM_CACHE_ID + "/" + GET_ITEM_KEY;

        // Act + Assert - with near caching on the counter read does not read through to the cluster: the first
        // read of a not-yet-warm key is a miss that kicks off priming (subscribe + snapshot), and the value is
        // served locally only once the warming subscription has populated the near copy. Each miss inside the
        // poll re-triggers priming, so we assert only that the counter is ultimately served from the near cache.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() ->
                RestAssured.given().port(port).baseUri(uri)
                        .accept(ContentType.JSON)
                        .when().get(itemUri)
                        .then().assertThat()
                        .statusCode(200)
                        .body("key", Matchers.equalTo(GET_ITEM_KEY))
                        .body("value", Matchers.equalTo(GET_ITEM_VALUE)));
    }

    @Test
    @DisplayName("Should list a counter cache as warm after reading it, then drop it on stop")
    @HappyPath
    void shouldWarmListAndStopNearCounters(BackendTestResource backend) {
        var uri = backend.getBaseHttpNearUri();
        var port = backend.getHttpNearPort();

        // Reading the cold counter cache on the regular read URI does not read through to the cluster with
        // near caching on - it is a miss that kicks off priming (subscribe + snapshot), populating the local
        // copy asynchronously.
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().get(endpoints.getItemEndpoint() + WARM_CACHE_ID)
                .then().assertThat()
                .statusCode(404)
                .body("operationStatus", Matchers.comparesEqualTo("UNKNOWN_CACHE"));

        // The counter cache should eventually show up in the warm list once the snapshot has populated it.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() ->
                RestAssured.given().port(port).baseUri(uri)
                        .accept(ContentType.JSON)
                        .when().get(NEAR_COUNTERS_CACHES_ENDPOINT)
                        .then().assertThat()
                        .statusCode(200)
                        .body("cacheId", Matchers.hasItem(WARM_CACHE_ID))
                        .body("find { it.cacheId == '" + WARM_CACHE_ID + "' }.itemCount", Matchers.equalTo(2)));

        // Stop near caching the counter cache: subscription dropped and local copy removed.
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().delete(NEAR_COUNTERS_PREFIX + WARM_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("cacheId", Matchers.comparesEqualTo(WARM_CACHE_ID))
                .body("wasCached", Matchers.equalTo(true))
                .body("operationStatus", Matchers.comparesEqualTo("SUCCESS"));

        // It should no longer be listed as warm.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() ->
                RestAssured.given().port(port).baseUri(uri)
                        .accept(ContentType.JSON)
                        .when().get(NEAR_COUNTERS_CACHES_ENDPOINT)
                        .then().assertThat()
                        .statusCode(200)
                        .body("cacheId", Matchers.not(Matchers.hasItem(WARM_CACHE_ID))));
    }

    @Test
    @DisplayName("Should prime a counter cache up front (without reading it) so it is listed warm, then drop it on stop")
    @HappyPath
    void shouldPrimeWarmAndStopNearCounters(BackendTestResource backend) {
        var uri = backend.getBaseHttpNearUri();
        var port = backend.getHttpNearPort();

        // Prime the near counter cache up front, without any read or subscription: not already warm.
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().post(NEAR_COUNTERS_PREFIX + PRIMED_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("cacheId", Matchers.comparesEqualTo(PRIMED_CACHE_ID))
                .body("wasAlreadyWarm", Matchers.equalTo(false))
                .body("operationStatus", Matchers.comparesEqualTo("SUCCESS"));

        // The snapshot populates the local copy asynchronously; it is then listed warm with both items.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() ->
                RestAssured.given().port(port).baseUri(uri)
                        .accept(ContentType.JSON)
                        .when().get(NEAR_COUNTERS_CACHES_ENDPOINT)
                        .then().assertThat()
                        .statusCode(200)
                        .body("cacheId", Matchers.hasItem(PRIMED_CACHE_ID))
                        .body("find { it.cacheId == '" + PRIMED_CACHE_ID + "' }.itemCount", Matchers.equalTo(2)));

        // Priming an already-warm counter cache is an idempotent no-op that reports it was already warm.
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().post(NEAR_COUNTERS_PREFIX + PRIMED_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("wasAlreadyWarm", Matchers.equalTo(true))
                .body("operationStatus", Matchers.comparesEqualTo("SUCCESS"));

        // Stop near caching the counter cache: subscription dropped and local copy removed.
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().delete(NEAR_COUNTERS_PREFIX + PRIMED_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("wasCached", Matchers.equalTo(true))
                .body("operationStatus", Matchers.comparesEqualTo("SUCCESS"));
    }

    @Test
    @DisplayName("Should warm a cache that was deleted and re-created, and keep it warm after a missed read")
    void shouldPrimeRecreatedCache(BackendTestResource backend) {
        // Arrange: prime a cache, then delete and re-create it with more items than fit in one snapshot batch.
        var uri = backend.getBaseHttpNearUri();
        var port = backend.getHttpNearPort();
        CacheTestUtils.createCache(RECREATED_CACHE_ID, backend, endpoints);
        CacheTestUtils.addItem(RECREATED_CACHE_ID, "Old", 0L, backend, endpoints);
        primeRecreatedCache(uri, port, false);
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() -> assertRecreatedItemCount(uri, port, 1));
        CacheTestUtils.deleteCache(RECREATED_CACHE_ID, backend, endpoints);
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() ->
                RestAssured.given().port(port).baseUri(uri)
                        .accept(ContentType.JSON)
                        .when().get(NEAR_COUNTERS_CACHES_ENDPOINT)
                        .then().assertThat()
                        .statusCode(200)
                        .body("cacheId", Matchers.not(Matchers.hasItem(RECREATED_CACHE_ID))));
        CacheTestUtils.createCache(RECREATED_CACHE_ID, backend, endpoints);
        for (int i = 0; i < 150; i++) {
            CacheTestUtils.addItem(RECREATED_CACHE_ID, "Key" + i, (long) i, backend, endpoints);
        }

        // Act: prime it again.
        primeRecreatedCache(uri, port, false);

        // Assert: it stays warm with every item.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).during(1, TimeUnit.SECONDS)
                .untilAsserted(() -> assertRecreatedItemCount(uri, port, 150));
        primeRecreatedCache(uri, port, true);

        // Act: read a key it doesn't have.
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().get(endpoints.getItemEndpoint() + RECREATED_CACHE_ID + "/Old")
                .then().assertThat()
                .statusCode(404);

        // Assert: the other items can still be read.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).during(1, TimeUnit.SECONDS)
                .untilAsserted(() -> assertRecreatedItemCount(uri, port, 150));
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().get(endpoints.getItemEndpoint() + RECREATED_CACHE_ID + "/Key149")
                .then().assertThat()
                .statusCode(200);
    }

    private static void primeRecreatedCache(String uri, int port, boolean wasAlreadyWarm) {
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().post(NEAR_COUNTERS_PREFIX + RECREATED_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("wasAlreadyWarm", Matchers.equalTo(wasAlreadyWarm));
    }

    private static void assertRecreatedItemCount(String uri, int port, int itemCount) {
        RestAssured.given().port(port).baseUri(uri)
                .accept(ContentType.JSON)
                .when().get(NEAR_COUNTERS_CACHES_ENDPOINT)
                .then().assertThat()
                .statusCode(200)
                .body("find { it.cacheId == '" + RECREATED_CACHE_ID + "' }.itemCount", Matchers.equalTo(itemCount));
    }

    @Test
    @DisplayName("Should succeed with wasCached=false when stopping a counter cache that was never warm")
    void shouldReportNotCachedWhenStoppingUnwarmedCounterCache(BackendTestResource backend) {
        RestAssured.given().port(backend.getHttpNearPort()).baseUri(backend.getBaseHttpNearUri())
                .accept(ContentType.JSON)
                .when().delete(NEAR_COUNTERS_PREFIX + NEVER_WARMED_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("cacheId", Matchers.comparesEqualTo(NEVER_WARMED_CACHE_ID))
                .body("wasCached", Matchers.equalTo(false))
                .body("operationStatus", Matchers.comparesEqualTo("SUCCESS"));
    }
}
