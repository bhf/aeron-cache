package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.gateway.application.GatewayApplication;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The static {@code /gatewayInfo} endpoint exposed over the gateway's HTTP health server. Shared by every
 * gateway backend via {@link AbstractGatewayEndToEndTest}; the expected backend mode is supplied by the
 * concrete test via {@link #expectedBackendMode()}.
 */
interface GatewayInfoTests extends GatewayEndToEndTestSupport {

    /** The backend mode the concrete deployment reports (e.g. {@code CLUSTERED}, {@code EPHEMERAL}). */
    String expectedBackendMode();

    @Test
    @DisplayName("Should expose static gateway info over the HTTP health server, describing the Aeron transport")
    default void shouldExposeGatewayInfo() {
        // Act - the Aeron gateway serves /gatewayInfo on its HTTP health server (its client-facing transport
        // is Aeron, carried in the api.aeron block).
        RestAssured.given().port(GatewayApplication.BOUND_PORT)
                .accept(ContentType.JSON)
                .when().get("/gatewayInfo")

                // Assert - identifies itself as the Aeron gateway and reports the ingress stream ids and media.
                .then().assertThat()
                .statusCode(200)
                .body("gatewayType", Matchers.equalTo("AERON"))
                .body("mode", Matchers.equalTo(expectedBackendMode()))
                .body("api.protocol", Matchers.equalTo("AERON"))
                .body("api.boundPort", Matchers.greaterThan(0))
                .body("api.aeron.requestStreamId", Matchers.equalTo(GatewayClientHarness.REQUEST_STREAM_ID))
                .body("api.aeron.responseStreamId", Matchers.equalTo(GatewayClientHarness.RESPONSE_STREAM_ID))
                .body("api.aeron.transportMedia", Matchers.equalTo("UDP"))
                .body("backend.mode", Matchers.equalTo(expectedBackendMode()))
                .body("observability.prometheus", Matchers.equalTo("/prometheus"));
    }
}
