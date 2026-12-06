package com.bhf.aeroncache.gateway.services.sessions;

import com.bhf.aeroncache.gateway.model.GatewayStreamUpdate;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptions;

import java.util.function.Consumer;

/**
 * The response callbacks for one gateway subscribe, bound to a single writing thread.
 * <p>
 * Response frames are encoded through a {@link com.bhf.aeroncache.gateway.codec.GatewayResponseWriter} whose
 * encode buffer is owned by one thread, so {@link GatewaySubscriptions} takes one sink per thread that may call
 * back, and each sink must only write through its own thread's writer:
 * <ul>
 *     <li>the <b>ingress</b> sink is invoked on the gateway ingress agent thread while the subscribe is being
 *     handled: near-cache replays and the immediate ack when nothing is sent to the cluster;</li>
 *     <li>the <b>egress</b> sink is invoked on the cluster egress thread: live updates, cluster snapshots, the
 *     ack on cluster confirmation, failures, and replays deferred behind an in-flight near-cache prime.</li>
 * </ul>
 *
 * @param updates consumer of streaming updates; the {@link GatewayStreamUpdate} flyweight is only valid for the
 *                duration of the call.
 * @param ack     acknowledges the subscribe (invoked at most once across both sinks).
 * @param failure reports that the subscribe failed.
 */
public record GatewaySessionSink(Consumer<GatewayStreamUpdate> updates, Runnable ack, Consumer<Void> failure) {
}
