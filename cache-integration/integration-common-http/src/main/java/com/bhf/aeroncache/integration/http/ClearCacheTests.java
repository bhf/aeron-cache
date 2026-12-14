package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.TestEndpointsProvider;
import com.bhf.aeroncache.integration.utils.CacheTestUtils;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Functional coverage for clearing a cache over HTTP: {@code PATCH <prefix>/<cacheId>} empties a populated
 * cache while leaving the cache itself in place. Parameterised by {@code V} and the {@link TestEndpointsProvider}
 * so the same contract runs against both the cache domain ({@code String} values) and the counters domain
 * ({@code Long} values), in both ephemeral and clustered backends via the concrete subclasses.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
abstract class ClearCacheTests<V> {

    private static final String KNOWN_CACHE_ID = "ClearCacheTestId";
    private static final String UNKNOWN_CACHE_ID = "ClearCacheUnknownId";
    private static final String KEY_1 = "Key1";
    private static final String KEY_2 = "Key2";

    private final String clearCacheEndpoint;
    private final String getCacheEndpoint;
    private final TestEndpointsProvider clearCacheEndpointsProvider;

    ClearCacheTests(TestEndpointsProvider clearEndpoint) {
        clearCacheEndpoint = clearEndpoint.getClearEndpointCache();
        getCacheEndpoint = clearEndpoint.getItemEndpoint();
        clearCacheEndpointsProvider = clearEndpoint;
    }

    abstract V getKnownValue();

    @Test
    @DisplayName("Should clear the contents of an existing cache while leaving the cache in place")
    @HappyPath
    void shouldClearExistingCache(BackendTestResource backend) {
        // Arrange - a known cache holding two items.
        CacheTestUtils.createCache(KNOWN_CACHE_ID, backend, clearCacheEndpointsProvider);
        CacheTestUtils.addItem(KNOWN_CACHE_ID, KEY_1, getKnownValue(), backend, clearCacheEndpointsProvider);
        CacheTestUtils.addItem(KNOWN_CACHE_ID, KEY_2, getKnownValue(), backend, clearCacheEndpointsProvider);

        // Act - clear the cache.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .when().patch(clearCacheEndpoint + KNOWN_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("cacheId", Matchers.comparesEqualTo(KNOWN_CACHE_ID))
                .body("operationStatus", Matchers.comparesEqualTo("SUCCESS"));

        // Assert - the cache still exists but now holds no items.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .when().get(getCacheEndpoint + KNOWN_CACHE_ID)
                .then().assertThat()
                .statusCode(200)
                .body("operationStatus", Matchers.comparesEqualTo("SUCCESS"))
                .body("items", Matchers.hasSize(0));
    }

    @Test
    @DisplayName("Should get 404 when clearing an unknown cache")
    void shouldGet404OnUnknownCache(BackendTestResource backend) {
        // Arrange - make sure the cache does not exist.
        CacheTestUtils.deleteCache(UNKNOWN_CACHE_ID, backend, clearCacheEndpointsProvider);

        // Act - clear the unknown cache.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .contentType(ContentType.JSON)
                .accept(ContentType.JSON)
                .when().patch(clearCacheEndpoint + UNKNOWN_CACHE_ID)

                // Assert
                .then().assertThat()
                .statusCode(404)
                .body("operationStatus", Matchers.comparesEqualTo("UNKNOWN_CACHE"));
    }

}
