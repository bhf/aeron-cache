package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.metrics.GatewayRequestType;
import com.bhf.aeroncache.gateway.messages.BooleanType;
import com.bhf.aeroncache.gateway.messages.GatewayBulkRequestDecoder;
import com.bhf.aeroncache.gateway.messages.GatewayCommandDecoder;
import com.bhf.aeroncache.gateway.messages.GatewaySubscribeDecoder;
import com.bhf.aeroncache.gateway.messages.GatewayUnsubscribeDecoder;
import com.bhf.aeroncache.gateway.messages.MessageHeaderDecoder;
import com.bhf.aeroncache.gateway.model.BulkOpResultEntry;
import com.bhf.aeroncache.gateway.model.FlyweightList;
import com.bhf.aeroncache.gateway.model.GatewayBulkOpsRequest;
import com.bhf.aeroncache.gateway.model.ReusableCacheOperation;
import com.bhf.aeroncache.gateway.model.StatEntry;
import com.bhf.aeroncache.gateway.model.TimerEntry;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionRegistry;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.integrity.ContentHashes;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.results.AddCacheEntryResult;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.models.results.CancelItemRemovalResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.CreateCacheResult;
import com.bhf.aeroncache.models.results.DecrementCounterResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.GetCacheEntryResult;
import com.bhf.aeroncache.models.results.GetCacheHashResult;
import com.bhf.aeroncache.models.results.IncrementCounterResult;
import com.bhf.aeroncache.models.results.PatchValueResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.models.results.SetCounterResult;
import com.bhf.aeroncache.transport.TransportMedia;
import io.aeron.Aeron;
import io.aeron.ChannelUriStringBuilder;
import io.aeron.FragmentAssembler;
import io.aeron.Image;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.logbuffer.Header;
import lombok.extern.log4j.Log4j2;
import org.agrona.CloseHelper;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.collections.Long2ObjectHashMap;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.ManyToOneConcurrentLinkedQueue;
import org.agrona.concurrent.UnsafeBuffer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static com.bhf.aeroncache.models.CacheRequestMessageTypes.*;

/**
 * The client facing Aeron endpoint for the gateway.
 * <p>
 * Modeled on {@link io.aeron.response.ResponseServer}: a single request subscription
 * receives command and subscription frames from all clients, and Aeron response channels
 * ({@code control-mode=response}) are used to publish responses/updates back to each client
 * without an application level handshake. Session identity is the request {@link Image}
 * {@code correlationId()}. On image unavailability the session's subscriptions are torn down.
 * <p>
 * Runs on its own {@link org.agrona.concurrent.AgentRunner}. Response frames are written by
 * the cluster egress listener thread via callbacks captured here, each targeting the relevant
 * session's response publication (single writer per publication).
 */
@Log4j2
@SuppressWarnings({"unchecked", "rawtypes"})
public class GatewayIngressAgent implements Agent {

    private static final int FRAGMENT_LIMIT = 10;

    private final Aeron aeron;
    private final int requestStreamId;
    private final ChannelUriStringBuilder requestUriBuilder;
    private final GatewaySessionRegistry registry;

    private final AeronCache cluster;
    private final GatewaySubscriptionPublisher cacheSubs;
    private final GatewaySubscriptionPublisher countersSubs;
    private final NearCacheManager<Object> cacheNearCache;
    private final NearCacheManager<Object> countersNearCache;
    private final GatewayResponseWriter egressWriter;
    private final GatewayMetrics metrics;

    // Unbounded so that a mass disconnect can't lose a teardown, which would leak the session. The conductor thread
    // must not wait for space either, as the agent thread can itself be waiting on the conductor.
    private final ManyToOneConcurrentLinkedQueue<Image> unavailableImages = new ManyToOneConcurrentLinkedQueue<>();

    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final GatewayCommandDecoder commandDecoder = new GatewayCommandDecoder();
    private final GatewaySubscribeDecoder subscribeDecoder = new GatewaySubscribeDecoder();
    private final GatewayUnsubscribeDecoder unsubscribeDecoder = new GatewayUnsubscribeDecoder();
    private final GatewayBulkRequestDecoder bulkRequestDecoder = new GatewayBulkRequestDecoder();
    // Holds a reassembly buffer per session that has sent a fragmented request, freed on teardown. Visible for testing.
    final FragmentAssembler fragmentAssembler = new FragmentAssembler(this::onFragment);

    // Zero-copy views over the inbound command's var-data, valid only during the synchronous forward of one command
    // (the cluster publisher copies the bytes out before returning); the async response callback echoes off the result.
    private final UnsafeBuffer cacheIdView = new UnsafeBuffer();
    private final UnsafeBuffer keyView = new UnsafeBuffer();
    private final UnsafeBuffer valueView = new UnsafeBuffer();

    // correlationId view forwarded to the cluster without a String decode; when a command carries none, a generated id
    // is encoded once into the scratch buffer and the view re-wrapped over it, so the hot path always has bytes.
    private final UnsafeBuffer correlationIdView = new UnsafeBuffer();
    private final ExpandableArrayBuffer correlationIdScratch = new ExpandableArrayBuffer();

    // One reusable set of response consumers per client session: the consumers echo off the cluster result (not a
    // captured request field), so one instance serves every request on the session with no per-request lambda.
    private final Long2ObjectHashMap<SessionResponder> responders = new Long2ObjectHashMap<>();

    // Reused intermediate structures. The ingress agent thread decodes requests (bulkRequestOps); the
    // cluster egress listener thread builds responses (the remaining flyweight lists and the entries map).
    // The two thread domains never share an instance, and each request/response is encoded synchronously
    // before the structure is rebuilt, so nothing escapes the thread that owns it.
    private final FlyweightList<ReusableCacheOperation> bulkRequestOps =
            new FlyweightList<>(ReusableCacheOperation::new);
    private final GatewayBulkOpsRequest bulkRequest = new GatewayBulkOpsRequest();
    private final FlyweightList<BulkOpResultEntry> bulkResultEntries =
            new FlyweightList<>(BulkOpResultEntry::new);
    private final FlyweightList<StatEntry> statEntries =
            new FlyweightList<>(StatEntry::new);
    private final FlyweightList<TimerEntry> timerEntries =
            new FlyweightList<>(TimerEntry::new);

    // Near-cache reads are served synchronously on the ingress agent thread (not the egress thread), so they
    // must not touch egressWriter / streamEntryItems, whose single buffer is owned by the egress thread. These
    // two structures are the ingress thread's own: a dedicated response writer (with its own encode buffer)
    // and an entries map, both only ever touched here on the ingress thread. The session response Publication
    // is Aeron's concurrent variant, so the ingress and egress threads can each write to it with their own
    // writer safely.
    private final GatewayResponseWriter ingressWriter = new GatewayResponseWriter();
    private final Map<String, String> ingressStreamEntryItems = new HashMap<>();
    /** NoOp for now; swap for a real streaming hasher matching the cluster's to hash near-cache reads. */
    private final StreamingHasher<String> nearContentHasher = new NoOpStreamingHasher<>();

    private Subscription subscription;

    // Backend cluster connectivity, written by the reconnect callback on the cluster egress thread via
    // onClusterConnectionChanged and read on the ingress thread. volatile for cross-thread visibility; this is
    // the single source of truth the ingress thread uses both to reject operations and to drive session teardown.
    // Starts false so operations are refused until the backend connection is first established.
    private volatile boolean clusterConnected = false;

    // Ingress-thread-only latch mirroring the last connectivity state we acted on, so the falling edge
    // (connected -> not) tears every session down exactly once rather than every duty cycle.
    private boolean backendWasConnected = false;

    public GatewayIngressAgent(Aeron aeron,
                               TransportMedia media,
                               String requestEndpoint,
                               String responseControlEndpoint,
                               int requestStreamId,
                               int responseStreamId,
                               AeronCache cluster,
                               GatewaySubscriptionPublisher cacheSubs,
                               GatewaySubscriptionPublisher countersSubs,
                               NearCacheManager<Object> cacheNearCache,
                               NearCacheManager<Object> countersNearCache,
                               GatewayResponseWriter egressWriter,
                               GatewayMetrics metrics) {
        this.aeron = aeron;
        this.requestStreamId = requestStreamId;
        this.cluster = cluster;
        this.cacheSubs = cacheSubs;
        this.countersSubs = countersSubs;
        this.cacheNearCache = cacheNearCache;
        this.countersNearCache = countersNearCache;
        this.egressWriter = egressWriter;
        this.metrics = metrics;
        this.requestUriBuilder = media.requestSubscription(requestEndpoint, responseControlEndpoint);
        this.registry = new GatewaySessionRegistry(aeron, media, responseControlEndpoint, responseStreamId);
    }

    @Override
    public int doWork() {
        int work = 0;

        if (subscription == null) {
            subscription = aeron.addSubscription(
                    requestUriBuilder.build(),
                    requestStreamId,
                    this::onImageAvailable,
                    this::onImageUnavailable);
            work++;
        }

        // On the falling edge of backend connectivity, disconnect every client session: we can no longer serve
        // reads, writes or subscriptions, and must not return stale near-cache values, so clients are dropped
        // (and then refused per-operation) until the backend is back rather than left on a dead connection.
        final boolean connected = clusterConnected;
        if (backendWasConnected && !connected) {
            work += disconnectAllSessions();
        }
        backendWasConnected = connected;

        Image image;
        while ((image = unavailableImages.poll()) != null) {
            teardownSession(image);
            work++;
        }

        work += subscription.poll(fragmentAssembler, FRAGMENT_LIMIT);
        return work;
    }

    /**
     * Record a change in backend cluster connectivity. Called on the cluster egress (reconnect callback) thread;
     * the ingress thread picks up the change on its next duty cycle. Only a {@code volatile} write happens here,
     * so no work is done on the egress thread.
     *
     * @param connected whether the backend cluster connection is now up.
     */
    public void onClusterConnectionChanged(boolean connected) {
        this.clusterConnected = connected;
    }

    /**
     * Tear down every active client session: drop its cluster-side subscriptions and close its response
     * publication. Runs on the ingress thread (from {@link #doWork()}), so registry access is single-threaded.
     * The clients' request images stay open, so each is counted as disconnected only when its image goes away.
     *
     * @return a work count for the agent duty cycle.
     */
    private int disconnectAllSessions() {
        log.warn("Backend cache connection lost - disconnecting all gateway client sessions");
        registry.forEachSession(correlationId -> {
            final String sessionId = Long.toString(correlationId);
            final String requestId = UUID.randomUUID().toString();
            cacheSubs.handleClosed(cluster, requestId, sessionId);
            countersSubs.handleClosed(cluster, requestId, sessionId);
        });
        registry.close();
        responders.clear();
        return 1;
    }

    @Override
    public void onClose() {
        CloseHelper.quietClose(subscription);
        registry.close();
        responders.clear();
    }

    @Override
    public String roleName() {
        return "AeronCache-Gateway-Ingress";
    }

    private void onImageAvailable(Image image) {
        log.info("Gateway client image available, session {}", image.correlationId());
        metrics.onSessionConnected();
    }

    private void onImageUnavailable(Image image) {
        metrics.onSessionDisconnected();
        unavailableImages.offer(image);
    }

    private void teardownSession(Image image) {
        final long correlationId = image.correlationId();
        final String sessionId = Long.toString(correlationId);
        final String requestId = UUID.randomUUID().toString();
        log.info("Tearing down gateway session {}", sessionId);
        cacheSubs.handleClosed(cluster, requestId, sessionId);
        countersSubs.handleClosed(cluster, requestId, sessionId);
        registry.remove(correlationId);
        responders.remove(correlationId);
        // Keyed by the Aeron session id, unlike the correlation id keyed state above.
        fragmentAssembler.freeSessionBuffer(image.sessionId());
    }

    /** The reusable response-consumer set for a session, created with its response publication on first use. */
    private SessionResponder responderFor(Image image) {
        final long correlationId = image.correlationId();
        SessionResponder responder = responders.get(correlationId);
        if (responder == null) {
            responder = new SessionResponder(registry.getOrCreate(image), correlationId);
            responders.put(correlationId, responder);
        }
        return responder;
    }

    private void onFragment(DirectBuffer buffer, int offset, int length, Header header) {
        final Image image = (Image) header.context();
        final SessionResponder responder = responderFor(image);
        final Publication responsePublication = responder.publication;

        headerDecoder.wrap(buffer, offset);
        final int templateId = headerDecoder.templateId();
        final int blockLength = headerDecoder.blockLength();
        final int version = headerDecoder.version();
        final int bodyOffset = offset + headerDecoder.encodedLength();

        if (templateId == GatewayCommandDecoder.TEMPLATE_ID) {
            commandDecoder.wrap(buffer, bodyOffset, blockLength, version);
            handleCommand(responder);
        } else if (templateId == GatewaySubscribeDecoder.TEMPLATE_ID) {
            subscribeDecoder.wrap(buffer, bodyOffset, blockLength, version);
            metrics.onRequest(GatewayRequestType.SUBSCRIBE);
            handleSubscribe(responsePublication, responder.sessionId);
        } else if (templateId == GatewayUnsubscribeDecoder.TEMPLATE_ID) {
            unsubscribeDecoder.wrap(buffer, bodyOffset, blockLength, version);
            metrics.onRequest(GatewayRequestType.UNSUBSCRIBE);
            handleUnsubscribe(responder.sessionId);
        } else if (templateId == GatewayBulkRequestDecoder.TEMPLATE_ID) {
            bulkRequestDecoder.wrap(buffer, bodyOffset, blockLength, version);
            metrics.onRequest(GatewayRequestType.BULK_OPS);
            handleBulkRequest(responsePublication);
        } else {
            metrics.onRequest(GatewayRequestType.UNKNOWN);
            log.warn("Unknown gateway template id {} on session {}", templateId, responder.sessionId);
        }
    }

    /**
     * Decode a bulk request, forward it to the cluster as a single {@link BulkCacheOpsRequest}, and stream
     * the per-operation results back as a bulk response. A bulk request may mix regular-cache and counter
     * operations; the cluster dispatches each to the right cache manager, so we always route the batch
     * through the regular-cache publisher (the cluster egress delivers the single combined result there).
     */
    private void handleBulkRequest(Publication responsePublication) {
        bulkRequestOps.reset();
        for (GatewayBulkRequestDecoder.OperationsDecoder op : bulkRequestDecoder.operations()) {
            bulkRequestOps.next().set(
                    mapBulkOperationType(op.operationType()),
                    op.ttl(),
                    op.counterValue(),
                    op.requestId(),
                    op.cacheId(),
                    op.key(),
                    op.value());
        }
        final String correlationId = requestId(bulkRequestDecoder.correlationId());

        if (!clusterConnected) {
            log.warn("Rejecting gateway bulk request: backend cache not connected");
            egressWriter.writeError(responsePublication, correlationId, CacheOperationStatus.ERROR, "Backend cache not connected");
            return;
        }

        // The operations are encoded onward to the cluster synchronously inside sendBulkOperationsRequest,
        // and the result consumer captures only the correlation id and response publication, so the reused
        // flyweight operations and request never escape this thread and can be rebuilt on the next bulk request.
        bulkRequest.set(correlationId, bulkRequestOps.view());
        cacheSubs.sendBulkOperationsRequest(correlationId, bulkRequest,
                (Consumer<BulkCacheOpsResult>) o -> respondBulk(responsePublication, correlationId, (BulkCacheOpsResult) o));
    }

    /**
     * Forward a batch of bulk operation results to the client. The cluster streams the results in one or
     * more batches (mirroring {@code BulkCacheOpsResult}); this fires once per batch and forwards the
     * batch's results together with the {@code endOfBatch} flag so the client can detect completion.
     */
    private void respondBulk(Publication publication, String correlationId, BulkCacheOpsResult result) {
        bulkResultEntries.reset();
        for (Object o : result.getOperations()) {
            final CacheOperationResultDetails details = (CacheOperationResultDetails) o;
            final String cacheId = str(details.getCacheId());
            final String key = str(details.getKey());
            final String value = str(details.getValue());
            bulkResultEntries.next().set(details.getOperationStatus(), details.getRequestId(), cacheId, key, value);
        }
        egressWriter.writeBulkResponse(publication, correlationId, bulkResultEntries.view(), result.isEndOfBatch());
    }

    private static BulkOperationType mapBulkOperationType(com.bhf.aeroncache.gateway.messages.BulkOperationType type) {
        if (type == null) {
            return BulkOperationType.NONE;
        }
        try {
            return BulkOperationType.valueOf(type.name());
        } catch (IllegalArgumentException e) {
            log.warn("Unknown bulk operation type {}", type);
            return BulkOperationType.NONE;
        }
    }

    private void handleCommand(SessionResponder responder) {
        final Publication responsePublication = responder.publication;
        final int msgType = commandDecoder.msgType();
        final long ttl = commandDecoder.ttl();
        final long counterValue = commandDecoder.counterValue();
        resolveCorrelationIdView();

        // Writes are handled here (zero-copy forward); the switch below handles the remaining reads.
        if (handleRegularCacheWrite(responder, msgType, ttl)) {
            return;
        }
        if (handleCounterCacheWrite(responder, msgType, ttl, counterValue)) {
            return;
        }

        metrics.onRequest(commandRequestType(msgType));

        // Reject every command - reads (served from the near cache) and writes alike - while the backend is
        // down. Near-cache reads must not return stale values, and writes cannot reach the cluster.
        if (!clusterConnected) {
            log.warn("Rejecting gateway command msgType {}: backend cache not connected", msgType);
            egressWriter.writeError(responsePublication, correlationIdString(), CacheOperationStatus.ERROR, "Backend cache not connected");
            return;
        }

        // Consume cacheId then key from the wire in order (SBE var-data ordering), leaving the decoder positioned for
        // the stats/timers commands that ignore them. Cache and counter near caches toggle together, so one flag covers both.
        final boolean nearOn = cacheNearCache != null;
        commandDecoder.wrapCacheId(cacheIdView);
        commandDecoder.wrapKey(keyView);

        switch (msgType) {
            case GET_CACHE_ENTRY_MSG_ID -> {
                if (nearOn) {
                    nearGetEntry(responsePublication, cacheNearCache, cacheSubs);
                } else {
                    cacheSubs.getCacheEntry(correlationIdView, cacheIdView, keyView, responder.getEntry);
                }
            }
            case GET_CACHE_ENTRIES_MSG_ID -> {
                if (nearOn) {
                    nearGetEntries(responsePublication, correlationIdString(), cacheNearCache, cacheSubs, string(cacheIdView));
                } else {
                    cacheSubs.getCacheEntries(correlationIdView, cacheIdView, responder.getEntries);
                }
            }
            case GET_CACHE_HASH_MSG_ID -> {
                if (nearOn) {
                    nearGetHash(responsePublication, correlationIdString(), cacheNearCache, cacheSubs, string(cacheIdView));
                } else {
                    cacheSubs.getCacheHash(correlationIdView, cacheIdView, responder.getHash);
                }
            }
            case GET_CACHE_STATS_MSG_ID -> {
                final String correlationId = correlationIdString();
                cacheSubs.getAllCacheStats(correlationId,
                        (Consumer<CacheStatsResult>) o -> streamStats(responsePublication, correlationId, (CacheStatsResult) o));
            }
            case GET_TIMERS_MSG_ID -> {
                final String correlationId = correlationIdString();
                cacheSubs.getAllTimers(correlationId,
                        (Consumer<AllTimersResult>) o -> streamTimers(responsePublication, correlationId, (AllTimersResult) o));
            }

            case GET_COUNTER_ENTRY_MSG_ID -> {
                if (nearOn) {
                    nearGetEntry(responsePublication, countersNearCache, countersSubs);
                } else {
                    countersSubs.getCacheEntry(correlationIdView, cacheIdView, keyView, responder.getEntry);
                }
            }
            case GET_COUNTER_ENTRIES_MSG_ID -> {
                if (nearOn) {
                    nearGetEntries(responsePublication, correlationIdString(), countersNearCache, countersSubs, string(cacheIdView));
                } else {
                    countersSubs.getCacheEntries(correlationIdView, cacheIdView, responder.getEntries);
                }
            }
            case GET_COUNTER_HASH_MSG_ID -> {
                if (nearOn) {
                    nearGetHash(responsePublication, correlationIdString(), countersNearCache, countersSubs, string(cacheIdView));
                } else {
                    countersSubs.getCacheHash(correlationIdView, cacheIdView, responder.getHash);
                }
            }
            case GET_COUNTER_STATS_MSG_ID -> {
                final String correlationId = correlationIdString();
                countersSubs.getAllCacheStats(correlationId,
                        (Consumer<CacheStatsResult>) o -> streamStats(responsePublication, correlationId, (CacheStatsResult) o));
            }

            default -> {
                log.warn("Unknown gateway command msgType {}", msgType);
                egressWriter.writeError(responsePublication, correlationIdString(), CacheOperationStatus.ERROR, "Unknown msgType " + msgType);
            }
        }
    }

    /**
     * Wrap {@link #correlationIdView} over the command's correlationId (its first var-data field, so the wrap positions
     * the decoder for cacheId/key/value next), generating one into {@link #correlationIdScratch} when absent.
     */
    private void resolveCorrelationIdView() {
        commandDecoder.wrapCorrelationId(correlationIdView);
        if (correlationIdView.capacity() == 0) {
            final int length = correlationIdScratch.putStringWithoutLengthUtf8(0, UUID.randomUUID().toString());
            correlationIdView.wrap(correlationIdScratch, 0, length);
        }
    }

    /** Decode the resolved correlationId view to a String, for the cold/near/error paths that still need one. Allocates. */
    private String correlationIdString() {
        final int length = correlationIdView.capacity();
        return length == 0 ? "" : correlationIdView.getStringWithoutLengthUtf8(0, length);
    }

    /**
     * Forward a regular-cache write zero-copy, the response echoing cacheId/key off the cluster result. Returns
     * {@code false} (having consumed no var-data) for any other command, so the caller can decode it as Strings.
     */
    private boolean handleRegularCacheWrite(SessionResponder responder, int msgType, long ttl) {
        switch (msgType) {
            case CREATE_CACHE_MSG_ID, ADD_CACHE_ENTRY_MSG_ID, PATCH_CACHE_ENTRY_MSG_ID, CLEAR_CACHE_MSG_ID,
                    DELETE_CACHE_MSG_ID, REMOVE_CACHE_ENTRY_MSG_ID, CANCEL_CACHE_ITEM_REMOVAL_MSG_ID -> { }
            default -> {
                return false;
            }
        }

        // Wrap the var-data in wire order (cacheId, key, value); each wrap advances the decoder limit as its String accessor would.
        commandDecoder.wrapCacheId(cacheIdView);
        commandDecoder.wrapKey(keyView);
        commandDecoder.wrapValue(valueView);

        metrics.onRequest(commandRequestType(msgType));

        if (!clusterConnected) {
            log.warn("Rejecting gateway command msgType {}: backend cache not connected", msgType);
            egressWriter.writeError(responder.publication, correlationIdString(), CacheOperationStatus.ERROR, "Backend cache not connected");
            return true;
        }

        switch (msgType) {
            // Cold control writes: String correlationId (their registration and response stay String-keyed).
            case CREATE_CACHE_MSG_ID -> cacheSubs.sendCreateCache(correlationIdString(), cacheIdView, responder.create);
            case CLEAR_CACHE_MSG_ID -> cacheSubs.clearCache(correlationIdString(), cacheIdView, responder.clear);
            case DELETE_CACHE_MSG_ID -> cacheSubs.deleteCache(correlationIdString(), cacheIdView, responder.delete);
            case CANCEL_CACHE_ITEM_REMOVAL_MSG_ID -> cacheSubs.cancelItemRemoval(correlationIdString(), cacheIdView, keyView, responder.cancel);
            // Hot writes: fully zero-copy correlationId view forward.
            case ADD_CACHE_ENTRY_MSG_ID -> cacheSubs.addCacheEntry(correlationIdView, cacheIdView, keyView, valueView, ttl, responder.add);
            case PATCH_CACHE_ENTRY_MSG_ID -> cacheSubs.patchValue(correlationIdView, cacheIdView, keyView, valueView, responder.patch);
            case REMOVE_CACHE_ENTRY_MSG_ID -> cacheSubs.removeCacheEntry(correlationIdView, cacheIdView, keyView, responder.remove);
        }
        return true;
    }

    /**
     * Counter-cache counterpart of {@link #handleRegularCacheWrite}: the counter value is a fixed field, so only
     * cacheId/key travel zero-copy. Returns {@code false} (consuming no var-data) for any non-counter-write command.
     */
    private boolean handleCounterCacheWrite(SessionResponder responder, int msgType, long ttl, long counterValue) {
        switch (msgType) {
            case CREATE_COUNTER_CACHE_MSG_ID, ADD_COUNTER_ENTRY_MSG_ID, CLEAR_COUNTER_CACHE_MSG_ID,
                    DELETE_COUNTER_CACHE_MSG_ID, REMOVE_COUNTER_ENTRY_MSG_ID, CANCEL_COUNTER_ITEM_REMOVAL_MSG_ID,
                    INCREMENT_COUNTER_ENTRY_MSG_ID, DECREMENT_COUNTER_ENTRY_MSG_ID, SET_COUNTER_ENTRY_MSG_ID -> { }
            default -> {
                return false;
            }
        }

        commandDecoder.wrapCacheId(cacheIdView);
        commandDecoder.wrapKey(keyView);

        metrics.onRequest(commandRequestType(msgType));

        if (!clusterConnected) {
            log.warn("Rejecting gateway command msgType {}: backend cache not connected", msgType);
            egressWriter.writeError(responder.publication, correlationIdString(), CacheOperationStatus.ERROR, "Backend cache not connected");
            return true;
        }

        switch (msgType) {
            // Cold control writes: String correlationId (their registration and response stay String-keyed).
            case CREATE_COUNTER_CACHE_MSG_ID -> countersSubs.sendCreateCache(correlationIdString(), cacheIdView, responder.create);
            case CLEAR_COUNTER_CACHE_MSG_ID -> countersSubs.clearCache(correlationIdString(), cacheIdView, responder.clear);
            case DELETE_COUNTER_CACHE_MSG_ID -> countersSubs.deleteCache(correlationIdString(), cacheIdView, responder.delete);
            case CANCEL_COUNTER_ITEM_REMOVAL_MSG_ID -> countersSubs.cancelItemRemoval(correlationIdString(), cacheIdView, keyView, responder.cancel);
            // Hot writes: fully zero-copy correlationId view forward (the counter value is a fixed field).
            case ADD_COUNTER_ENTRY_MSG_ID -> countersSubs.addCounterEntry(correlationIdView, cacheIdView, keyView, counterValue, ttl, responder.add);
            case REMOVE_COUNTER_ENTRY_MSG_ID -> countersSubs.removeCacheEntry(correlationIdView, cacheIdView, keyView, responder.remove);
            case INCREMENT_COUNTER_ENTRY_MSG_ID -> countersSubs.incrementCounter(correlationIdView, cacheIdView, keyView, counterValue, ttl, responder.increment);
            case DECREMENT_COUNTER_ENTRY_MSG_ID -> countersSubs.decrementCounter(correlationIdView, cacheIdView, keyView, counterValue, ttl, responder.decrement);
            case SET_COUNTER_ENTRY_MSG_ID -> countersSubs.setCounter(correlationIdView, cacheIdView, keyView, counterValue, ttl, responder.set);
        }
        return true;
    }

    /** Render a result field as text via {@link TextValue}, falling back to the boxed value for a non-TextValue (counter long). */
    private static String str(Reusable field) {
        if (field == null) {
            return null;
        }
        return field instanceof TextValue textValue ? textValue.asText() : String.valueOf(field.value());
    }

    private static GatewayRequestType commandRequestType(int msgType) {
        return switch (msgType) {
            case CREATE_CACHE_MSG_ID -> GatewayRequestType.CREATE_CACHE;
            case ADD_CACHE_ENTRY_MSG_ID -> GatewayRequestType.ADD_CACHE_ENTRY;
            case PATCH_CACHE_ENTRY_MSG_ID -> GatewayRequestType.PATCH_CACHE_ENTRY;
            case GET_CACHE_ENTRY_MSG_ID -> GatewayRequestType.GET_CACHE_ENTRY;
            case CLEAR_CACHE_MSG_ID -> GatewayRequestType.CLEAR_CACHE;
            case DELETE_CACHE_MSG_ID -> GatewayRequestType.DELETE_CACHE;
            case REMOVE_CACHE_ENTRY_MSG_ID -> GatewayRequestType.REMOVE_CACHE_ENTRY;
            case CANCEL_CACHE_ITEM_REMOVAL_MSG_ID -> GatewayRequestType.CANCEL_CACHE_ITEM_REMOVAL;
            case GET_CACHE_ENTRIES_MSG_ID -> GatewayRequestType.GET_CACHE_ENTRIES;
            case GET_CACHE_STATS_MSG_ID -> GatewayRequestType.GET_CACHE_STATS;
            case GET_TIMERS_MSG_ID -> GatewayRequestType.GET_TIMERS;
            case CREATE_COUNTER_CACHE_MSG_ID -> GatewayRequestType.CREATE_COUNTER_CACHE;
            case ADD_COUNTER_ENTRY_MSG_ID -> GatewayRequestType.ADD_COUNTER_ENTRY;
            case GET_COUNTER_ENTRY_MSG_ID -> GatewayRequestType.GET_COUNTER_ENTRY;
            case CLEAR_COUNTER_CACHE_MSG_ID -> GatewayRequestType.CLEAR_COUNTER_CACHE;
            case DELETE_COUNTER_CACHE_MSG_ID -> GatewayRequestType.DELETE_COUNTER_CACHE;
            case GET_COUNTER_ENTRIES_MSG_ID -> GatewayRequestType.GET_COUNTER_ENTRIES;
            case GET_COUNTER_STATS_MSG_ID -> GatewayRequestType.GET_COUNTER_STATS;
            case REMOVE_COUNTER_ENTRY_MSG_ID -> GatewayRequestType.REMOVE_COUNTER_ENTRY;
            case CANCEL_COUNTER_ITEM_REMOVAL_MSG_ID -> GatewayRequestType.CANCEL_COUNTER_ITEM_REMOVAL;
            case INCREMENT_COUNTER_ENTRY_MSG_ID -> GatewayRequestType.INCREMENT_COUNTER_ENTRY;
            case DECREMENT_COUNTER_ENTRY_MSG_ID -> GatewayRequestType.DECREMENT_COUNTER_ENTRY;
            case SET_COUNTER_ENTRY_MSG_ID -> GatewayRequestType.SET_COUNTER_ENTRY;
            default -> GatewayRequestType.UNKNOWN;
        };
    }

    private void handleSubscribe(Publication responsePublication, String sessionId) {
        final boolean sendSnapshot = subscribeDecoder.sendSnapshot() == BooleanType.T;
        final boolean counters = subscribeDecoder.counters() == BooleanType.T;

        final List<String> cacheIds = new ArrayList<>();
        final List<String> keys = new ArrayList<>();
        com.bhf.aeroncache.models.requests.SubscriptionMode mode = com.bhf.aeroncache.models.requests.SubscriptionMode.FULL;
        final var group = subscribeDecoder.cacheIds();
        while (group.hasNext()) {
            group.next();
            final var entryMode = group.mode();
            cacheIds.add(group.cacheId());
            final var key = group.key();
            keys.add(key == null || key.isEmpty() ? null : key);
            if (entryMode == com.bhf.aeroncache.gateway.messages.SubscriptionMode.PATCH) {
                mode = com.bhf.aeroncache.models.requests.SubscriptionMode.PATCH;
            }
        }
        final String correlationId = requestId(subscribeDecoder.correlationId());

        if (!clusterConnected) {
            log.warn("Rejecting gateway subscribe session {}: backend cache not connected", sessionId);
            egressWriter.writeError(responsePublication, correlationId, CacheOperationStatus.ERROR, "Backend cache not connected");
            return;
        }

        final GatewaySubscriptionPublisher publisher = counters ? countersSubs : cacheSubs;
        // The publisher calls back on both this ingress thread and the cluster egress thread, and each writer's
        // encode buffer is single-thread-owned, so each thread gets a sink bound to its own writer.
        final GatewaySessionSink ingressSink = sessionSink(ingressWriter, responsePublication, correlationId, cacheIds);
        final GatewaySessionSink egressSink = sessionSink(egressWriter, responsePublication, correlationId, cacheIds);

        // A subscription where no selector named a key is a whole-cache subscription. Pass a null key list
        // (rather than a list of nulls) so the publisher recognises it as whole-cache and can serve it from
        // the near cache, matching the streaming interfaces' whole-cache semantics.
        boolean anyKey = false;
        for (var key : keys) {
            if (key != null) {
                anyKey = true;
                break;
            }
        }
        final List<String> effectiveKeys = anyKey ? keys : null;

        log.info("Gateway subscribe session {}, caches {}, keys {}, mode {}, snapshot {}, counters {}", sessionId, cacheIds, keys, mode, sendSnapshot, counters);
        publisher.subscribeToCache(cluster, ingressSink, egressSink, cacheIds, effectiveKeys, mode, sessionId, correlationId, sendSnapshot);
    }

    /**
     * The response callbacks for one subscribe, encoding through {@code writer}. The sink must only be invoked
     * on the thread that owns {@code writer}.
     */
    private GatewaySessionSink sessionSink(GatewayResponseWriter writer, Publication responsePublication,
                                           String correlationId, List<String> cacheIds) {
        return new GatewaySessionSink(
                update -> {
                    writer.writeStreamUpdate(responsePublication, update.eventType(), update.cacheId(),
                            update.key(), update.value(), update.requestId());
                    metrics.onStreamUpdatePublished();
                },
                () -> writer.writeSubscribeAck(responsePublication, correlationId, CacheOperationStatus.SUCCESS, cacheIds),
                ignored -> writer.writeError(responsePublication, correlationId, CacheOperationStatus.ERROR, "Subscription failed"));
    }

    private void handleUnsubscribe(String sessionId) {
        final boolean counters = unsubscribeDecoder.counters() == BooleanType.T;
        final String correlationId = requestId(unsubscribeDecoder.correlationId());
        final String cacheId = unsubscribeDecoder.cacheId();

        final GatewaySubscriptionPublisher publisher = counters ? countersSubs : cacheSubs;
        log.info("Gateway unsubscribe session {}, cache {}, counters {}", sessionId, cacheId, counters);
        publisher.unsubscribeSession(cluster, correlationId, sessionId, cacheId);
    }

    private void respondStatus(Publication publication, RequestId correlationId, CacheOperationStatus status, Reusable cacheId) {
        egressWriter.writeCommandResponse(publication, correlationId, status, cacheId, (Reusable) null, (Reusable) null);
    }

    private void respondStatus(Publication publication, RequestId correlationId, CacheOperationStatus status,
                               Reusable cacheId, Reusable key, Reusable value) {
        egressWriter.writeCommandResponse(publication, correlationId, status, cacheId, key, value);
    }

    private void respondEntry(Publication publication, GetCacheEntryResult result) {
        egressWriter.writeCommandResponse(publication, result.requestId(), result.getStatus(),
                (Reusable) result.getCacheId(), (Reusable) result.getEntryKey(), (Reusable) result.getEntryValue());
    }

    /**
     * Forward a batch of cache/counter entries to the client. The cluster streams entries in one or more
     * batches (mirroring {@code AllCacheEntriesResult}); this fires once per batch and forwards the
     * batch's items together with the {@code endOfBatch} flag so the client can detect completion.
     */
    private void streamEntries(Publication publication, GetAllCacheEntriesResult result) {
        egressWriter.writeEntries(publication, result.requestId(), result.getStatus(),
                (Reusable) result.getCacheId(), result.getValues(), result.isEndOfBatch(), result.getHash());
    }

    /**
     * Forward cache stats to the client. The cluster delivers all stats in a single grouped
     * {@code AllCacheStatsResult} frame, so this is streamed as one end-of-batch stats frame.
     */
    private void streamStats(Publication publication, String correlationId, CacheStatsResult result) {
        statEntries.reset();
        for (Object o : result.getStats()) {
            final CacheStats stat = (CacheStats) o;
            statEntries.next().set(
                    str(stat.getCacheId()),
                    stat.addedCount, stat.removedCount, stat.clearedCount, stat.size);
        }
        egressWriter.writeStats(publication, correlationId, result.getOperationStatus(), statEntries.view(), true);
    }

    private void streamTimers(Publication publication, String correlationId, AllTimersResult result) {
        timerEntries.reset();
        for (Object o : result.getTimers()) {
            final TimerDetails timer = (TimerDetails) o;
            timerEntries.next().set(
                    timer.timerType.name(),
                    str(timer.getCacheId()),
                    str(timer.getKey()),
                    timer.deadline);
        }
        egressWriter.writeTimers(publication, correlationId, result.getOperationStatus(), timerEntries.view(), result.isEndOfBatch());
    }

    private void respondCounter(Publication publication, RequestId correlationId, CacheOperationStatus status,
                                Reusable cacheId, Reusable key, long counterValue) {
        egressWriter.writeCommandResponse(publication, correlationId, status, cacheId, key, Long.toString(counterValue));
    }

    /**
     * Serve a point read from the local near cache, mirroring the HTTP near cache's read semantics: when the
     * cache is warm and the key is present the local value is returned with {@code SUCCESS}; otherwise the
     * cache is primed (idempotently) and {@code UNKNOWN_KEY} is returned. The read never falls through to the
     * cluster. A hit is served zero-copy from the inbound cacheId/key/correlationId views (nothing allocated);
     * only a miss decodes the cacheId to prime. Runs on the ingress thread, so it uses {@link #ingressWriter}.
     */
    private void nearGetEntry(Publication publication, NearCacheManager<Object> near,
                              GatewaySubscriptionPublisher publisher) {
        final Object value = near.getPointRead(cacheIdView, keyView);
        if (value != NearCacheManager.NEAR_CACHE_MISS) {
            ingressWriter.writeCommandResponse(publication, correlationIdView, CacheOperationStatus.SUCCESS,
                    cacheIdView, keyView, value);
            return;
        }
        publisher.nearCache().primeNearCache(cluster, string(cacheIdView));
        ingressWriter.writeCommandResponse(publication, correlationIdView, CacheOperationStatus.UNKNOWN_KEY,
                cacheIdView, keyView, "");
    }

    /** Decode a var-data view (cacheId/key) to a String, for the cold near-miss/whole-cache paths. Allocates. */
    private static String string(DirectBuffer view) {
        final int length = view.capacity();
        return length == 0 ? "" : view.getStringWithoutLengthUtf8(0, length);
    }

    /**
     * Serve a whole-cache read from the local near cache, mirroring the HTTP near cache's read semantics:
     * when the cache is warm its local snapshot is written as a single end-of-batch entries frame with
     * {@code SUCCESS}; otherwise the cache is primed (idempotently) and an empty {@code UNKNOWN_CACHE} frame
     * is returned. The read never falls through to the cluster. Runs on the ingress thread, so it uses
     * {@link #ingressWriter} and {@link #ingressStreamEntryItems}.
     */
    /**
     * Forward a cache content-hash result to the client as a single hash frame (mirroring the cluster
     * {@code CacheHashResult}). Runs on the egress thread, so it uses the egress writer.
     */
    private void streamHash(Publication publication, GetCacheHashResult result) {
        egressWriter.writeHash(publication, result.requestId(), result.getStatus(), (Reusable) result.getCacheId(), result.getHash());
    }

    /**
     * Serve a cache content-hash request from the local near cache, hashing its snapshot the same way the
     * cluster hashes its cache so the two are comparable. A miss primes the near cache and replies
     * {@code UNKNOWN_CACHE} rather than reading through to the cluster. Runs on the ingress thread, so it
     * uses the ingress writer.
     */
    private void nearGetHash(Publication publication, String correlationId, NearCacheManager<Object> near,
                             GatewaySubscriptionPublisher publisher, String cacheId) {
        if (near.contains(cacheId)) {
            final NearCache<String, Object> local = near.get(cacheId);
            ingressStreamEntryItems.clear();
            local.snapshot().forEach((k, v) -> ingressStreamEntryItems.put(k, v == null ? null : String.valueOf(v)));
            long hash = ContentHashes.hashOf(ingressStreamEntryItems, nearContentHasher);
            ingressWriter.writeHash(publication, correlationId, CacheOperationStatus.SUCCESS, cacheId, hash);
            return;
        }
        publisher.nearCache().primeNearCache(cluster, cacheId);
        ingressWriter.writeHash(publication, correlationId, CacheOperationStatus.UNKNOWN_CACHE, cacheId, 0L);
    }

    private void nearGetEntries(Publication publication, String correlationId, NearCacheManager<Object> near,
                                GatewaySubscriptionPublisher publisher, String cacheId) {
        ingressStreamEntryItems.clear();
        if (near.contains(cacheId)) {
            final NearCache<String, Object> local = near.get(cacheId);
            local.snapshot().forEach((k, v) -> ingressStreamEntryItems.put(k, v == null ? null : String.valueOf(v)));
            // Hash the local copy the same way the cluster hashes its cache, so the two are comparable.
            long hash = ContentHashes.hashOf(ingressStreamEntryItems, nearContentHasher);
            ingressWriter.writeEntries(publication, correlationId, CacheOperationStatus.SUCCESS, cacheId, ingressStreamEntryItems, true, hash);
            return;
        }
        publisher.nearCache().primeNearCache(cluster, cacheId);
        ingressWriter.writeEntries(publication, correlationId, CacheOperationStatus.UNKNOWN_CACHE, cacheId, ingressStreamEntryItems, true, 0L);
    }

    private static String requestId(String correlationId) {
        return (correlationId == null || correlationId.isEmpty()) ? UUID.randomUUID().toString() : correlationId;
    }

    /**
     * One client session's reusable response consumers, built once with the session's stable response
     * {@link Publication}: they echo id/key/value off the cluster result, not a captured request field, so one
     * instance serves every request with no per-request lambda. Created and invoked only on the single agent thread.
     */
    private final class SessionResponder {
        private final Publication publication;
        final String sessionId;

        final Consumer<CreateCacheResult> create;
        final Consumer<AddCacheEntryResult> add;
        final Consumer<PatchValueResult> patch;
        final Consumer<ClearCacheResult> clear;
        final Consumer<DeleteCacheResult> delete;
        final Consumer<RemoveCacheEntryResult> remove;
        final Consumer<CancelItemRemovalResult> cancel;
        final Consumer<IncrementCounterResult> increment;
        final Consumer<DecrementCounterResult> decrement;
        final Consumer<SetCounterResult> set;
        final Consumer<GetCacheEntryResult> getEntry;
        final Consumer<GetAllCacheEntriesResult> getEntries;
        final Consumer<GetCacheHashResult> getHash;

        private SessionResponder(Publication publication, long correlationId) {
            this.publication = publication;
            this.sessionId = Long.toString(correlationId);
            this.create = o -> respondStatus(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId());
            this.clear = o -> respondStatus(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId());
            this.delete = o -> respondStatus(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId());
            this.add = o -> respondStatus(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId(), (Reusable) o.getEntryKey(), (Reusable) null);
            this.patch = o -> respondStatus(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId(), (Reusable) o.getEntryKey(), (Reusable) null);
            this.remove = o -> respondStatus(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId(), (Reusable) o.getKey(), (Reusable) null);
            this.cancel = o -> respondStatus(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId(), (Reusable) o.getKey(), (Reusable) null);
            this.increment = o -> respondCounter(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId(), (Reusable) o.getKey(), o.getCounterValue());
            this.decrement = o -> respondCounter(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId(), (Reusable) o.getKey(), o.getCounterValue());
            this.set = o -> respondCounter(publication, o.requestId(), o.getStatus(), (Reusable) o.getCacheId(), (Reusable) o.getKey(), o.getCounterValue());
            this.getEntry = o -> respondEntry(publication, o);
            this.getEntries = o -> streamEntries(publication, o);
            this.getHash = o -> streamHash(publication, o);
        }
    }
}
