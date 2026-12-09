package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.CounterTestEndpoints;
import com.bhf.aeroncache.integration.config.TestEndpointsProvider;
import com.bhf.aeroncache.integration.utils.CacheTestUtils;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
abstract class GetStatsTests {

    private static final String STATS_ENDPOINT = "/api/v1/stats";
    private static final String COUNTERS_STATS_ENDPOINT = "/api/v1/counters-stats";
    private static final String CACHE_ID = "getStatsCache";
    private static final String COUNTER_CACHE_ID = "getStatsCounterCache";
    private static final String KEY = "getStatsKey";
    private static TestEndpointsProvider cacheEndpoints;
    private static final CounterTestEndpoints counterEndpoints = new CounterTestEndpoints();

    GetStatsTests(TestEndpointsProvider endpoints) {
        cacheEndpoints = endpoints;
    }

    @BeforeAll
    void setup(BackendTestResource backend) {
        // Arrange - a cache with one item and a counter cache with one counter so the aggregate stats are non-empty.
        CacheTestUtils.createCache(CACHE_ID, backend, cacheEndpoints);
        CacheTestUtils.addItem(CACHE_ID, KEY, "statsValue", backend, cacheEndpoints);

        CacheTestUtils.createCache(COUNTER_CACHE_ID, backend, counterEndpoints);
        CacheTestUtils.addItem(COUNTER_CACHE_ID, KEY, 7L, backend, counterEndpoints);
    }

    @Test
    @DisplayName("Should report aggregate cache stats")
    @HappyPath
    void shouldReportCacheStats(BackendTestResource backend) {
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .accept(ContentType.JSON)

                // Act
                .when().get(STATS_ENDPOINT)

                // Assert - our cache and its item are counted in the aggregate, and the error count field is present.
                .then().assertThat()
                .statusCode(200)
                .body("totalCachesCount", Matchers.greaterThanOrEqualTo(1))
                .body("totalItemsCount", Matchers.greaterThanOrEqualTo(1))
                .body("errorCount", Matchers.notNullValue());
    }

    @Test
    @DisplayName("Should report aggregate counter cache stats")
    @HappyPath
    void shouldReportCounterCacheStats(BackendTestResource backend) {
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .accept(ContentType.JSON)

                // Act
                .when().get(COUNTERS_STATS_ENDPOINT)

                // Assert - our counter cache and its counter are counted in the aggregate.
                .then().assertThat()
                .statusCode(200)
                .body("totalCachesCount", Matchers.greaterThanOrEqualTo(1))
                .body("totalItemsCount", Matchers.greaterThanOrEqualTo(1))
                .body("errorCount", Matchers.notNullValue());
    }
}
