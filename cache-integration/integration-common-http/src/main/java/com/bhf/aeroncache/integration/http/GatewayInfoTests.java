package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Shared coverage for the {@code GET /gatewayInfo} endpoint on the HTTP, WS and SSE gateways. Each
 * concrete subclass pins the backend mode (clustered or ephemeral) and so exercises the matching
 * branch of {@code GatewayInfoFactory}: the clustered member endpoints or the ephemeral
 * request/response endpoints. The endpoint reports static configuration only, so no cache state needs
 * to be arranged first.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
abstract class GatewayInfoTests {

    private static final String GATEWAY_INFO_ENDPOINT = "/gatewayInfo";

    private final String expectedMode;

    GatewayInfoTests(boolean clustered) {
        this.expectedMode = clustered ? "CLUSTERED" : "EPHEMERAL";
    }

    @Test
    @DisplayName("HTTP gateway should report its static gateway info")
    @HappyPath
    void shouldReportHttpGatewayInfo(BackendTestResource backend) {
        RestAssured.given().port(backend.getHttpPort()).baseUri(backend.getBaseHttpUri())
                .accept(ContentType.JSON)

                // Act
                .when().get(GATEWAY_INFO_ENDPOINT)

                // Assert - identifies itself as the HTTP REST gateway, in the expected mode, with a bound
                // port, a matching backend descriptor and the observability pointers.
                .then().assertThat()
                .statusCode(200)
                .body("gatewayType", Matchers.equalTo("HTTP"))
                .body("mode", Matchers.equalTo(expectedMode))
                .body("api.protocol", Matchers.equalTo("REST"))
                .body("api.boundPort", Matchers.greaterThan(0))
                .body("api.capabilities", Matchers.hasItem("bulkOps"))
                .body("backend.mode", Matchers.equalTo(expectedMode))
                .body("observability.prometheus", Matchers.equalTo("/prometheus"));
    }

    @Test
    @DisplayName("WS gateway should report its static gateway info")
    @HappyPath
    void shouldReportWsGatewayInfo(BackendTestResource backend) {
        // The WS gateway serves /gatewayInfo over plain HTTP on its WS port, so dial its own host with an
        // http:// scheme (the ws:// base URI is not a URL RestAssured can open), matching ContainerRestartUtils.
        RestAssured.given().port(backend.getWsPort()).baseUri(backend.getBaseWsUri().replace("ws://", "http://"))
                .accept(ContentType.JSON)

                // Act
                .when().get(GATEWAY_INFO_ENDPOINT)

                // Assert - identifies itself as the websocket gateway and advertises the bidi capability.
                .then().assertThat()
                .statusCode(200)
                .body("gatewayType", Matchers.equalTo("WS"))
                .body("mode", Matchers.equalTo(expectedMode))
                .body("api.protocol", Matchers.equalTo("WEBSOCKET"))
                .body("api.capabilities", Matchers.hasItem("bidi"));
    }

    @Test
    @DisplayName("SSE gateway should report its static gateway info")
    @HappyPath
    void shouldReportSseGatewayInfo(BackendTestResource backend) {
        RestAssured.given().port(backend.getSsePort()).baseUri(backend.getBaseSSEUri())
                .accept(ContentType.JSON)

                // Act
                .when().get(GATEWAY_INFO_ENDPOINT)

                // Assert - identifies itself as the SSE gateway in the expected mode.
                .then().assertThat()
                .statusCode(200)
                .body("gatewayType", Matchers.equalTo("SSE"))
                .body("mode", Matchers.equalTo(expectedMode))
                .body("api.protocol", Matchers.equalTo("SSE"));
    }
}
