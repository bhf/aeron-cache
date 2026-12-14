package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import io.restassured.RestAssured;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Edge-contract coverage for the behaviours the HTTP server gets from its web framework rather than from the
 * cache route handlers: CORS, the Prometheus scrape content type, and how unmapped routes and verbs are
 * rejected. These are mode-independent (the same {@code HttpApplication} server config is used clustered and
 * ephemeral), but are run in both via the concrete subclasses so either deployment wiring is guarded.
 *
 * <p>The point of this suite is to pin the current framework-provided behaviour so a later swap of the
 * underlying framework (e.g. Javalin to Jooby) that silently changes CORS, the scrape content type, or
 * routing rejection is caught. It does not cover the request-size limit: the put path streams the request
 * body, which bypasses the framework's {@code maxRequestSize} enforcement, so there is no stable over-limit
 * contract to assert here.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
abstract class HttpEdgeContractTests {

    private static final String ALLOWED_ORIGIN = "http://localhost:3000";
    private static final String DISALLOWED_ORIGIN = "http://not-an-allowed-origin.example";
    private static final String KNOWN_GET_ROUTE = "/api/v1/caches";

    @Test
    @DisplayName("CORS preflight from an allowed origin should be echoed in Access-Control-Allow-Origin")
    void shouldAllowPreflightFromAllowedOrigin(BackendTestResource backend) {
        // Arrange - a CORS preflight for a real GET route from one of the configured allowed origins.
        // Act + Assert - the server echoes the origin back, permitting the cross-origin call.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .header("Origin", ALLOWED_ORIGIN)
                .header("Access-Control-Request-Method", "GET")
                .when().options(KNOWN_GET_ROUTE)
                .then().assertThat()
                .header("Access-Control-Allow-Origin", Matchers.equalTo(ALLOWED_ORIGIN));
    }

    @Test
    @DisplayName("CORS preflight from a disallowed origin should not be granted an Access-Control-Allow-Origin")
    void shouldNotAllowPreflightFromDisallowedOrigin(BackendTestResource backend) {
        // Arrange + Act - a preflight from an origin that is not in the allow-list.
        String allowOrigin = RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .header("Origin", DISALLOWED_ORIGIN)
                .header("Access-Control-Request-Method", "GET")
                .when().options(KNOWN_GET_ROUTE)
                .then().extract().header("Access-Control-Allow-Origin");

        // Assert - the disallowed origin is not echoed back as permitted.
        MatcherAssert.assertThat(allowOrigin, Matchers.not(Matchers.equalTo(DISALLOWED_ORIGIN)));
    }

    @Test
    @DisplayName("The /prometheus scrape should be served as Prometheus text exposition")
    void shouldServePrometheusTextContentType(BackendTestResource backend) {
        // Arrange + Act - scrape the metrics endpoint.
        // Assert - the content type is the Prometheus text exposition format (name/value and version).
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .when().get("/prometheus")
                .then().assertThat()
                .statusCode(200)
                .header("Content-Type", Matchers.allOf(
                        Matchers.containsString("text/plain"),
                        Matchers.containsString("version=0.0.4")));
    }

    @Test
    @DisplayName("An unmapped route should return 404")
    void shouldReturn404ForUnmappedRoute(BackendTestResource backend) {
        // Arrange + Act - request a path the server does not map.
        // Assert - a not-found, not a handler being run.
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .when().get("/api/v1/this-route-does-not-exist")
                .then().assertThat()
                .statusCode(404);
    }

    @Test
    @DisplayName("A request with the wrong method for a mapped route should be rejected, not routed")
    void shouldRejectWrongMethodOnMappedRoute(BackendTestResource backend) {
        // Arrange + Act - POST to a route that only serves GET.
        // Assert - the server rejects it as not-found / method-not-allowed rather than executing a handler.
        // The exact code is framework-defined (Javalin defaults to 404 for a method mismatch); accepting
        // either 404 or 405 keeps the contract at "no handler runs for the wrong verb".
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .when().post(KNOWN_GET_ROUTE)
                .then().assertThat()
                .statusCode(Matchers.anyOf(Matchers.is(404), Matchers.is(405)));
    }

}
