package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Subscription and streaming-update behaviour: live updates on subscribe, snapshot hydration, patch
 * streaming in both merged and patch-delta modes, per-key filtering, subscribe acks and unsubscribe.
 * Shared by every gateway backend via {@link AbstractGatewayEndToEndTest}.
 */
interface GatewaySubscriptionTests extends GatewayEndToEndTestSupport {

    @Test
    @DisplayName("Should report a failed add, remove, clear or delete to the requester without streaming it to subscribers")
    default void shouldNotStreamFailedAddRemoveClearOrDelete() {
        // Arrange
        var cacheId = uniqueCache("sub-failed-ops");
        var createCorr = correlationId();
        var subCorr = correlationId();
        var removeCorr = correlationId();
        var deleteCorr = correlationId();
        var addCorr = correlationId();
        var clearCorr = correlationId();
        var secondDeleteCorr = correlationId();
        var recreateCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().subscribe(subCorr, List.of(cacheId), false, false);
        awaitSubscribeAck(subCorr);

        // Act: only the first delete succeeds. The marker is streamed last, so any failure has arrived by then.
        client().removeEntry(removeCorr, cacheId, "missing");
        client().deleteCache(deleteCorr, cacheId);
        client().addEntry(addCorr, cacheId, "failed", "1", TTL_NONE);
        client().clearCache(clearCorr, cacheId);
        client().deleteCache(secondDeleteCorr, cacheId);
        client().createCache(recreateCorr, cacheId);
        client().addEntry(correlationId(), cacheId, "marker", "1", TTL_NONE);
        await().atMost(30, SECONDS).until(() -> streamed(UpdateEventType.ADD_ITEM, cacheId, "marker"));

        // Assert
        assertEquals(OperationStatus.SUCCESS, listener().commandResponses.get(deleteCorr).status());
        assertEquals(OperationStatus.UNKNOWN_KEY, listener().commandResponses.get(removeCorr).status());
        assertEquals(OperationStatus.UNKNOWN_CACHE, listener().commandResponses.get(addCorr).status());
        assertEquals(OperationStatus.UNKNOWN_CACHE, listener().commandResponses.get(clearCorr).status());
        assertEquals(OperationStatus.UNKNOWN_CACHE, listener().commandResponses.get(secondDeleteCorr).status());
        assertEquals(List.of(UpdateEventType.DELETE_CACHE, UpdateEventType.ADD_ITEM),
                listener().streamUpdates.stream()
                        .filter(update -> cacheId.equals(update.cacheId()))
                        .map(RecordingListener.StreamUpdate::eventType)
                        .toList());
    }

    @Test
    @DisplayName("Should push a streaming update to a subscribed client when an entry is added")
    default void shouldPushStreamingUpdateOnSubscribe() {
        // Arrange
        var cacheId = uniqueCache("sub");
        var createCorr = correlationId();
        var subCorr = correlationId();
        var addCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        client().subscribe(subCorr, List.of(cacheId), false, false);

        // Act
        client().addEntry(addCorr, cacheId, "streamKey", "streamValue", TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Assert
        await().atMost(30, SECONDS).until(() -> listener().streamUpdates.stream()
                .anyMatch(u -> u.eventType() == UpdateEventType.ADD_ITEM
                        && u.cacheId().equals(cacheId)
                        && u.key().equals("streamKey")));
    }

    @Test
    @DisplayName("Should hydrate a new subscriber with a snapshot of the cache's existing entries")
    default void shouldHydrateSubscriberWithExistingEntriesOnSubscribe() {
        // Arrange: populate the cache *before* anyone subscribes.
        var cacheId = uniqueCache("hydrate");
        var createCorr = correlationId();
        var addCorr1 = correlationId();
        var addCorr2 = correlationId();
        var subCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addEntry(addCorr1, cacheId, "k1", "v1", TTL_NONE);
        awaitCommandSuccess(addCorr1);
        client().addEntry(addCorr2, cacheId, "k2", "v2", TTL_NONE);
        awaitCommandSuccess(addCorr2);

        // Act: subscribe with sendSnapshot=true. The pre-existing entries are replayed to this
        // subscriber as individual ADD_ITEM stream updates (initial hydration).
        client().subscribe(subCorr, List.of(cacheId), true, false);

        // Assert: both existing entries are hydrated to the subscriber.
        await().atMost(30, SECONDS).until(() -> hydrated(cacheId, "k1", "v1"));
        await().atMost(30, SECONDS).until(() -> hydrated(cacheId, "k2", "v2"));
    }

    @Test
    @DisplayName("Should patch an entry, deep-merging the value and streaming the merged value to subscribers")
    default void shouldPatchEntryAndReceiveStreamingUpdate() {
        // Arrange
        var cacheId = uniqueCache("patch");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var subCorr = correlationId();
        var patchCorr = correlationId();
        var getCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        client().addEntry(addCorr, cacheId, "patchKey", "{\"a\":1,\"b\":2}", TTL_NONE);
        awaitCommandSuccess(addCorr);

        client().subscribe(subCorr, List.of(cacheId), false, false);

        // Act
        client().patchEntry(patchCorr, cacheId, "patchKey", "{\"b\":3,\"c\":4}");
        awaitCommandSuccess(patchCorr);

        // Assert: a subscribed client receives the merged value as an ADD_ITEM stream update.
        await().atMost(30, SECONDS).until(() -> listener().streamUpdates.stream()
                .anyMatch(u -> u.eventType() == UpdateEventType.ADD_ITEM
                        && u.cacheId().equals(cacheId)
                        && u.key().equals("patchKey")
                        && u.value().equals("{\"a\":1,\"b\":3,\"c\":4}")));

        // Assert: the stored value was merged, not replaced.
        client().getEntries(getCorr, cacheId);
        await().atMost(30, SECONDS).until(() -> listener().entriesComplete.containsKey(getCorr));
        assertEquals(OperationStatus.SUCCESS, listener().entriesStatus.get(getCorr));
        assertEquals(Map.of("patchKey", "{\"a\":1,\"b\":3,\"c\":4}"), listener().entriesAccumulated.get(getCorr));
    }

    @Test
    @DisplayName("Should receive a PATCH_ITEM stream update when subscribed in patch mode")
    default void shouldReceivePatchItemEventWhenSubscribedInPatchMode() {
        // Arrange
        var cacheId = uniqueCache("patch-sub");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var subCorr = correlationId();
        var patchCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        client().addEntry(addCorr, cacheId, "patchKey", "{\"a\":1,\"b\":2}", TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Subscribe to the whole cache in patch mode (null key = whole cache).
        client().subscribe(subCorr, List.of(cacheId), Collections.singletonList(null), true, false, false);

        // Act
        client().patchEntry(patchCorr, cacheId, "patchKey", "{\"b\":3,\"c\":4}");
        awaitCommandSuccess(patchCorr);

        // Assert: a patch-mode subscriber receives a PATCH_ITEM event carrying the patch delta.
        await().atMost(30, SECONDS).until(() -> listener().streamUpdates.stream()
                .anyMatch(u -> u.eventType() == UpdateEventType.PATCH_ITEM
                        && u.cacheId().equals(cacheId)
                        && u.key().equals("patchKey")
                        && u.value().equals("{\"b\":3,\"c\":4}")));
    }

    @Test
    @DisplayName("Should only stream updates for the specific key a client subscribed to")
    default void shouldOnlyStreamUpdatesForSubscribedKey() {
        // Arrange
        var cacheId = uniqueCache("key-sub");
        var createCorr = correlationId();
        var subCorr = correlationId();
        var addOtherCorr = correlationId();
        var addSubscribedCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        // Subscribe to a single key ("k1") within the cache.
        client().subscribe(subCorr, List.of(cacheId), List.of("k1"), false, false, false);

        // Act: add the non-subscribed key first, then the subscribed key. Because the cluster
        // processes and streams these in order, seeing "k1" guarantees "k2" would already have
        // arrived if it were ever going to.
        client().addEntry(addOtherCorr, cacheId, "k2", "otherValue", TTL_NONE);
        awaitCommandSuccess(addOtherCorr);
        client().addEntry(addSubscribedCorr, cacheId, "k1", "subscribedValue", TTL_NONE);
        awaitCommandSuccess(addSubscribedCorr);

        // Assert: the subscribed key is streamed...
        await().atMost(30, SECONDS).until(() -> listener().streamUpdates.stream()
                .anyMatch(u -> u.eventType() == UpdateEventType.ADD_ITEM
                        && u.cacheId().equals(cacheId)
                        && u.key().equals("k1")));

        // ...while the non-subscribed key is never streamed to this client.
        assertTrue(listener().streamUpdates.stream()
                        .noneMatch(u -> u.cacheId().equals(cacheId) && u.key().equals("k2")),
                "expected no stream update for the unsubscribed key k2");
    }

    @Test
    @DisplayName("Should acknowledge a subscription with the caches it now covers")
    default void shouldAcknowledgeSubscription() {
        // Arrange
        var cacheId = uniqueCache("sub-ack");
        var createCorr = correlationId();
        var subCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        // Act
        client().subscribe(subCorr, List.of(cacheId), false, false);
        awaitSubscribeAck(subCorr);

        // Assert
        assertEquals(List.of(cacheId), listener().subscribeAcks.get(subCorr).cacheIds());
    }

    @Test
    @DisplayName("Should stop delivering streaming updates after an unsubscribe")
    default void shouldStopStreamingAfterUnsubscribe() {
        // Arrange
        var cacheId = uniqueCache("unsub");
        var createCorr = correlationId();
        var subCorr = correlationId();
        var addLiveCorr = correlationId();
        var unsubCorr = correlationId();
        var addAfterCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        client().subscribe(subCorr, List.of(cacheId), false, false);
        awaitSubscribeAck(subCorr);

        // Confirm the subscription is genuinely live before unsubscribing.
        client().addEntry(addLiveCorr, cacheId, "live", "1", TTL_NONE);
        awaitCommandSuccess(addLiveCorr);
        await().atMost(30, SECONDS).until(() -> streamed(UpdateEventType.ADD_ITEM, cacheId, "live"));

        // Act: unsubscribe, then mutate again. The unsubscribe frame is processed by the gateway ingress
        // (which removes the session's subscription locally) before the following add is even forwarded to
        // the backend, so the add's update can never be dispatched to this now-unsubscribed session.
        client().unsubscribe(unsubCorr, cacheId, false);
        client().addEntry(addAfterCorr, cacheId, "afterUnsub", "2", TTL_NONE);
        awaitCommandSuccess(addAfterCorr);

        // Assert: the mutation applied (it is present in the cache)...
        assertTrue(fetchEntries(cacheId).containsKey("afterUnsub"));
        // ...but no streaming update for it ever reached this client.
        assertTrue(listener().streamUpdates.stream()
                        .noneMatch(u -> u.cacheId().equals(cacheId) && "afterUnsub".equals(u.key())),
                "expected no stream update after unsubscribe");
    }
}
