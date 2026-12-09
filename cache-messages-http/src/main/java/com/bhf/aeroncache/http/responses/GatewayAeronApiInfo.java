package com.bhf.aeroncache.http.responses;

/**
 * The client-facing Aeron transport details of the Aeron gateway. Only populated on a
 * {@link GatewayType#AERON} gateway, whose public surface is Aeron rather than HTTP.
 *
 * @param requestEndpoint          the ingress request endpoint ({@code host:port}; {@code null} for IPC media).
 * @param responseControlEndpoint  the response control endpoint ({@code host:port}; {@code null} for IPC media).
 * @param requestStreamId          the request stream id.
 * @param responseStreamId         the response stream id.
 * @param transportMedia           the Aeron media, {@code UDP} or {@code IPC}.
 */
public record GatewayAeronApiInfo(String requestEndpoint,
                                  String responseControlEndpoint,
                                  int requestStreamId,
                                  int responseStreamId,
                                  String transportMedia) {
}
