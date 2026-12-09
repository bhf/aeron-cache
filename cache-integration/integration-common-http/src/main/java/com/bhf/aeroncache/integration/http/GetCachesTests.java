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
abstract class GetCachesTests {

    private static final String CACHES_ENDPOINT = "/api/v1/caches";
    private static final String COUNTERS_CACHES_ENDPOINT = "/api/v1/counters-caches";
    private static final String CACHE_ID = "getCachesListedCache";
    private static final String COUNTER_CACHE_ID = "getCachesListedCounterCache";
    private static TestEndpointsProvider cacheEndpoints;
    private static final CounterTestEndpoints counterEndpoints = new CounterTestEndpoints();

    GetCachesTests(TestEndpointsProvider endpoints) {
        cacheEndpoints = endpoints;
    }

    @BeforeAll
    void setup(BackendTestResource backend) {
        // Arrange - one cache and one counter cache so each appears in its respective listing.
        CacheTestUtils.createCache(CACHE_ID, backend, cacheEndpoints);
        CacheTestUtils.createCache(COUNTER_CACHE_ID, backend, counterEndpoints);
    }

    @Test
    @DisplayName("Should list a created cache with its item count")
    @HappyPath
    void shouldListCache(BackendTestResource backend) {
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .accept(ContentType.JSON)

                // Act
                .when().get(CACHES_ENDPOINT)

                // Assert - the created cache is listed and carries a (non-negative) item count.
                .then().assertThat()
                .statusCode(200)
                .body("cacheId", Matchers.hasItem(CACHE_ID))
                .body("find { it.cacheId == '" + CACHE_ID + "' }.itemCount", Matchers.greaterThanOrEqualTo(0));
    }

    @Test
    @DisplayName("Should list a created counter cache with its item count")
    @HappyPath
    void shouldListCounterCache(BackendTestResource backend) {
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .accept(ContentType.JSON)

                // Act
                .when().get(COUNTERS_CACHES_ENDPOINT)

                // Assert - the created counter cache is listed and carries a (non-negative) item count.
                .then().assertThat()
                .statusCode(200)
                .body("cacheId", Matchers.hasItem(COUNTER_CACHE_ID))
                .body("find { it.cacheId == '" + COUNTER_CACHE_ID + "' }.itemCount", Matchers.greaterThanOrEqualTo(0));
    }
}
