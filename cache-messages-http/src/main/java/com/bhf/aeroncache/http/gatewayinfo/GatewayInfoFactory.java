package com.bhf.aeroncache.http.gatewayinfo;

import com.bhf.aeroncache.http.responses.GatewayApiInfo;
import com.bhf.aeroncache.http.responses.GatewayBackendInfo;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayInstanceInfo;
import com.bhf.aeroncache.http.responses.GatewayObservabilityInfo;
import com.bhf.aeroncache.http.responses.GatewayType;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.DNSUtils;

import java.util.List;

/**
 * Assembles the {@link GatewayInfo} payload shared by every gateway's {@code /gatewayInfo} endpoint.
 * <p>
 * Each gateway supplies the facts it alone knows - its {@link GatewayType}, whether it is clustered,
 * whether the near cache is enabled, and its own client-facing {@link GatewayApiInfo} - and this
 * factory fills in the parts derived from shared configuration (environment variables) and the shared
 * cluster/ephemeral connection helpers, so all four gateways report the same schema from one place.
 * <p>
 * Only static configuration is read; nothing here touches a live connection, so the result is stable
 * for the life of the process and callers may build it once and cache it.
 */
public final class GatewayInfoFactory {

    /** Environment variable carrying the operator-supplied gateway description. */
    public static final String DESCRIPTION_ENV = "GATEWAY_DESCRIPTION";

    private GatewayInfoFactory() {
    }

    /**
     * Build the gateway info payload.
     *
     * @param type             the gateway interface type.
     * @param clustered        whether this gateway connects to a RAFT cluster ({@code true}) or an ephemeral cache.
     * @param nearCacheEnabled whether near caching is enabled on this gateway.
     * @param api              this gateway's own client/public-facing API details.
     * @return the assembled gateway info.
     */
    public static GatewayInfo build(GatewayType type, boolean clustered, boolean nearCacheEnabled, GatewayApiInfo api) {
        return new GatewayInfo(
                type.name(),
                trimToNull(System.getenv(DESCRIPTION_ENV)),
                instanceInfo(),
                clustered ? GatewayBackendInfo.CLUSTERED : GatewayBackendInfo.EPHEMERAL,
                nearCacheEnabled,
                Boolean.parseBoolean(System.getenv().getOrDefault("DYNAMIC_CACHE_CREATION", "false")),
                api,
                backendInfo(clustered),
                GatewayObservabilityInfo.standard());
    }

    private static GatewayInstanceInfo instanceInfo() {
        return new GatewayInstanceInfo(
                trimToNull(System.getenv("POD_ADDRESS")),
                trimToNull(System.getenv("POD_NAME")),
                DNSUtils.getThisHostName(),
                trimToNull(System.getenv("OTEL_SERVICE_NAME")));
    }

    private static GatewayBackendInfo backendInfo(boolean clustered) {
        if (clustered) {
            var allHosts = System.getenv("CLUSTER_ADDRESSES");
            var hostArray = allHosts != null ? List.of(allHosts.split(",")) : List.of("localhost");
            var members = List.of(ClusterUtils.ingressEndpoints(hostArray).split(","));
            return GatewayBackendInfo.clustered(mediaDriverMode(), nodeId(), DNSUtils.getThisHostName(), members);
        }
        return GatewayBackendInfo.ephemeral(mediaDriverMode(),
                ResponseChannelCacheConnector.requestEndpoint(),
                ResponseChannelCacheConnector.responseControlEndpoint(),
                ResponseChannelCacheConnector.requestStreamId(),
                ResponseChannelCacheConnector.responseStreamId());
    }

    /**
     * Mirror the gateways' own media-driver choice: an embedded driver unless {@code LAUNCH_EMBEDDED}
     * is explicitly {@code false}, in which case an external driver ({@code AERON_DIR}) is used.
     */
    private static String mediaDriverMode() {
        var launchEmbedded = System.getenv("LAUNCH_EMBEDDED");
        return (launchEmbedded == null || Boolean.parseBoolean(launchEmbedded)) ? "EMBEDDED" : "EXTERNAL";
    }

    private static Integer nodeId() {
        var value = trimToNull(System.getenv("CLUSTER_NODE"));
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        var trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
