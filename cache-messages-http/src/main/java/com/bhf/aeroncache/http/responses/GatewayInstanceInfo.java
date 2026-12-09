package com.bhf.aeroncache.http.responses;

/**
 * Identity of a single running gateway instance, used to tell instances apart behind a load
 * balancer or in a fanout. All fields are resolved once at startup and are {@code null} when the
 * corresponding environment variable is unset.
 *
 * @param podAddress         the deployment/pod address ({@code POD_ADDRESS}).
 * @param podName            the pod name ({@code POD_NAME}).
 * @param host               the resolved hostname of this instance.
 * @param tracingServiceName the OpenTelemetry service name ({@code OTEL_SERVICE_NAME}).
 */
public record GatewayInstanceInfo(String podAddress,
                                  String podName,
                                  String host,
                                  String tracingServiceName) {
}
