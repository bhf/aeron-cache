package com.bhf.aeroncache.integration.streaming;

import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.ws.bidi.messages.WsOp;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

/**
 * Shared end-to-end coverage of the command-over-socket half of the bidirectional websocket protocol:
 * commands are issued over the {@code /api/ws/v1/bidi} connection and correlated responses are asserted.
 * This is the part the HTTP-mutation abstract suites cannot cover (they mutate over HTTP). Mirrors the
 * scenario matrix of the gateway's {@code GatewayClientLoopbackTest} over the websocket transport.
 *
 * <p>Concrete subclasses supply the backend flavour via {@code @BackendTestConfig} (clustered vs
 * ephemeral) and a {@link #cacheIdPrefix()} that namespaces cache ids so the two runs never collide.</p>
 *
 * <p>Tagged {@code readYourWrites}: this suite issues synchronous commands and reads the result back over
 * the socket. With the near cache enabled a read is served from the local copy (a miss primes it and
 * returns {@code UNKNOWN_*} rather than reading through), so these read-your-writes assertions do not hold
 * against a near-mode deployment. Runs that target a near backend (the K8s near workflow) exclude this tag,
 * matching how the plain HTTP read-your-writes suite is skipped there; the near read path is covered by the
 * near-aware suites instead.</p>
 */
@Tag("readYourWrites")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
public abstract class AbstractBidiCommandTests {

    private static final long TIMEOUT_SECONDS = 60;

    private BidiWsHelper helper;

    /**
     * A prefix that namespaces the cache ids used by this suite, so clustered and ephemeral variants
     * (which may share a backend lifecycle) do not collide.
     *
     * @return the cache id prefix.
     */
    protected abstract String cacheIdPrefix();

    @BeforeEach
    void setUp(BackendTestResource backend) {
        helper = new BidiWsHelper().connect(backend);
    }

    @AfterEach
    void tearDown() {
        if (helper != null) {
            helper.close();
        }
    }

    @Test
    @DisplayName("Should create a cache, add an entry and read it back over the BIDI socket")
    protected void shouldRoundTripEntryOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-roundtrip";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var getId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        var createResponse = awaitCommandResponse(createId);
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "k1", "v1", 0, 0);
        var addResponse = awaitCommandResponse(addId);
        helper.command(WsOp.GET_CACHE_ENTRY, getId, cacheId, "k1", null, 0, 0);
        var getResponse = awaitCommandResponse(getId);

        // Assert
        assertThat(createResponse.get("status").asText(), is("SUCCESS"));
        assertThat(addResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("key").asText(), is("k1"));
        assertThat(getResponse.get("value").asText(), is("v1"));
    }

    @Test
    @DisplayName("Should stream all entries in an end-of-batch frame for getEntries")
    protected void shouldStreamEntriesOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-entries";
        helper.command(WsOp.CREATE_CACHE, helper.newCorrelationId(), cacheId, null, null, 0, 0);
        var addA = helper.newCorrelationId();
        helper.command(WsOp.ADD_CACHE_ENTRY, addA, cacheId, "a", "1", 0, 0);
        awaitCommandResponse(addA);
        var addB = helper.newCorrelationId();
        helper.command(WsOp.ADD_CACHE_ENTRY, addB, cacheId, "b", "2", 0, 0);
        awaitCommandResponse(addB);
        var entriesId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.GET_CACHE_ENTRIES, entriesId, cacheId, null, null, 0, 0);

        // Assert
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(entriesId, "entries")
                        .filter(f -> f.get("endOfBatch").asBoolean())
                        .isPresent());
    }

    @Test
    @DisplayName("Should return the cache id and content hash for getCacheHash")
    protected void shouldReturnCacheHashOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-hash";
        var createId = helper.newCorrelationId();
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        var addId = helper.newCorrelationId();
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "k1", "v1", 0, 0);
        awaitCommandResponse(addId);
        var hashId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.GET_CACHE_HASH, hashId, cacheId, null, null, 0, 0);
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(hashId, "hash").isPresent());
        var hashFrame = helper.firstFrame(hashId, "hash").orElseThrow();

        // Assert
        assertThat(hashFrame.get("status").asText(), is("SUCCESS"));
        assertThat(hashFrame.get("cacheId").asText(), is(cacheId));
        assertThat(hashFrame.get("hash"), is(notNullValue()));
    }

    @Test
    @DisplayName("Should return the counter cache id and content hash for getCounterHash")
    protected void shouldReturnCounterCacheHashOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-hash";
        var createId = helper.newCorrelationId();
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        var addId = helper.newCorrelationId();
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "hits", null, 0, 5);
        awaitCommandResponse(addId);
        var hashId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.GET_COUNTER_HASH, hashId, cacheId, null, null, 0, 0);
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(hashId, "hash").isPresent());
        var hashFrame = helper.firstFrame(hashId, "hash").orElseThrow();

        // Assert
        assertThat(hashFrame.get("status").asText(), is("SUCCESS"));
        assertThat(hashFrame.get("cacheId").asText(), is(cacheId));
        assertThat(hashFrame.get("hash"), is(notNullValue()));
    }

    @Test
    @DisplayName("Should return cache stats in an end-of-batch frame for getStats")
    protected void shouldReturnStatsOverSocket() {
        // Arrange
        var statsId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.GET_CACHE_STATS, statsId, null, null, null, 0, 0);

        // Assert
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(statsId, "stats")
                        .filter(f -> f.get("endOfBatch").asBoolean())
                        .isPresent());
    }

    @Test
    @DisplayName("Should list a pending cache timer with its type and target in an end-of-batch frame for getTimers")
    protected void shouldReturnTimersOverSocket() {
        // Arrange - a cache entry with a ttl so a removal timer is pending
        var cacheId = cacheIdPrefix() + "-timers";
        helper.command(WsOp.CREATE_CACHE, helper.newCorrelationId(), cacheId, null, null, 0, 0);
        var addId = helper.newCorrelationId();
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "tk", "tv", 60000, 0);
        awaitCommandResponse(addId);

        var timersId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.GET_TIMERS, timersId, null, null, null, 0, 0);

        // Assert - the scheduled removal is listed, tagged as a CACHE timer for our cache/key
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(timersId, "timers")
                        .filter(f -> f.get("endOfBatch").asBoolean())
                        .filter(f -> hasTimer(f, cacheId, "tk"))
                        .isPresent());
    }

    private static boolean hasTimer(JsonNode frame, String cacheId, String key) {
        for (JsonNode timer : frame.get("timers")) {
            if (cacheId.equals(timer.path("cacheId").asText())
                    && key.equals(timer.path("key").asText())
                    && "CACHE".equals(timer.path("timerType").asText())
                    && timer.path("deadline").asLong() > 0) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("Should increment a counter over the BIDI socket")
    protected void shouldIncrementCounterOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var incId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        var createResponse = awaitCommandResponse(createId);
        // Counters must be initialised before they can be incremented (see the increment streaming suite).
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "hits", null, 0, 0);
        var addResponse = awaitCommandResponse(addId);
        helper.command(WsOp.INCREMENT_COUNTER_ENTRY, incId, cacheId, "hits", null, 0, 3);
        var incResponse = awaitCommandResponse(incId);

        // Assert
        assertThat(createResponse.get("status").asText(), is("SUCCESS"));
        assertThat(addResponse.get("status").asText(), is("SUCCESS"));
        assertThat(incResponse.get("status").asText(), is("SUCCESS"));
        assertThat(incResponse.get("value"), notNullValue());
    }

    @Test
    @DisplayName("Should return an error frame for a malformed frame")
    protected void shouldReturnErrorForMalformedFrame() {
        // Arrange
        var malformedFrame = "{ this is not valid json";

        // Act
        helper.send(malformedFrame);

        // Assert
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.frames().stream().anyMatch(f -> "error".equals(f.path("type").asText(null))));
    }

    @Test
    @DisplayName("Should patch an entry, deep-merging the value, over the BIDI socket")
    protected void shouldPatchEntryOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-patch";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var patchId = helper.newCorrelationId();
        var getId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "k1", "{\"a\":1,\"b\":2}", 0, 0);
        awaitCommandResponse(addId);
        helper.command(WsOp.PATCH_CACHE_ENTRY, patchId, cacheId, "k1", "{\"b\":3,\"c\":4}", 0, 0);
        var patchResponse = awaitCommandResponse(patchId);
        helper.command(WsOp.GET_CACHE_ENTRY, getId, cacheId, "k1", null, 0, 0);
        var getResponse = awaitCommandResponse(getId);

        // Assert: the patch merged into (not replaced) the stored value.
        assertThat(patchResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("value").asText(), is("{\"a\":1,\"b\":3,\"c\":4}"));
    }

    @Test
    @DisplayName("Should remove an entry over the BIDI socket so it reads back as UNKNOWN_KEY")
    protected void shouldRemoveEntryOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-remove";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var removeId = helper.newCorrelationId();
        var getId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "k1", "v1", 0, 0);
        awaitCommandResponse(addId);
        helper.command(WsOp.REMOVE_CACHE_ENTRY, removeId, cacheId, "k1", null, 0, 0);
        var removeResponse = awaitCommandResponse(removeId);
        helper.command(WsOp.GET_CACHE_ENTRY, getId, cacheId, "k1", null, 0, 0);
        var getResponse = awaitCommandResponse(getId);

        // Assert
        assertThat(removeResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("status").asText(), is("UNKNOWN_KEY"));
    }

    @Test
    @DisplayName("Should clear a cache over the BIDI socket, leaving no entries")
    protected void shouldClearCacheOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-clear";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var clearId = helper.newCorrelationId();
        var entriesId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "k1", "v1", 0, 0);
        awaitCommandResponse(addId);
        helper.command(WsOp.CLEAR_CACHE, clearId, cacheId, null, null, 0, 0);
        var clearResponse = awaitCommandResponse(clearId);
        helper.command(WsOp.GET_CACHE_ENTRIES, entriesId, cacheId, null, null, 0, 0);
        var entriesFrame = awaitEndOfBatchEntries(entriesId);

        // Assert
        assertThat(clearResponse.get("status").asText(), is("SUCCESS"));
        assertThat(entriesFrame.get("items").isEmpty(), is(true));
    }

    @Test
    @DisplayName("Should delete a cache over the BIDI socket")
    protected void shouldDeleteCacheOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-delete";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var deleteId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "k1", "v1", 0, 0);
        awaitCommandResponse(addId);
        helper.command(WsOp.DELETE_CACHE, deleteId, cacheId, null, null, 0, 0);
        var deleteResponse = awaitCommandResponse(deleteId);

        // Assert
        assertThat(deleteResponse.get("status").asText(), is("SUCCESS"));
    }

    @Test
    @DisplayName("Should schedule a TTL removal and cancel it over the BIDI socket, keeping the entry")
    protected void shouldCancelScheduledRemovalOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-cancel-removal";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var cancelId = helper.newCorrelationId();
        var getId = helper.newCorrelationId();

        // Act: add with a (long) scheduled removal, then cancel the pending timer.
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "k1", "v1", 60_000, 0);
        awaitCommandResponse(addId);
        helper.command(WsOp.CANCEL_CACHE_ITEM_REMOVAL, cancelId, cacheId, "k1", null, 0, 0);
        var cancelResponse = awaitCommandResponse(cancelId);
        helper.command(WsOp.GET_CACHE_ENTRY, getId, cacheId, "k1", null, 0, 0);
        var getResponse = awaitCommandResponse(getId);

        // Assert: the cancel succeeded (a removal was pending) and the entry survives.
        assertThat(cancelResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("value").asText(), is("v1"));
    }

    @Test
    @DisplayName("Should read a counter entry back over the BIDI socket")
    protected void shouldGetCounterEntryOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-get";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var getId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "hits", null, 0, 7);
        awaitCommandResponse(addId);
        helper.command(WsOp.GET_COUNTER_ENTRY, getId, cacheId, "hits", null, 0, 0);
        var getResponse = awaitCommandResponse(getId);

        // Assert
        assertThat(getResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("value").asText(), is("7"));
    }

    @Test
    @DisplayName("Should decrement a counter over the BIDI socket")
    protected void shouldDecrementCounterOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-dec";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var decId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "gauge", null, 0, 10);
        awaitCommandResponse(addId);
        helper.command(WsOp.DECREMENT_COUNTER_ENTRY, decId, cacheId, "gauge", null, 0, 4);
        var decResponse = awaitCommandResponse(decId);

        // Assert
        assertThat(decResponse.get("status").asText(), is("SUCCESS"));
        assertThat(decResponse.get("value").asText(), is("6"));
    }

    @Test
    @DisplayName("Should set a counter to an absolute value over the BIDI socket")
    protected void shouldSetCounterOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-set";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var setId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "gauge", null, 0, 1);
        awaitCommandResponse(addId);
        helper.command(WsOp.SET_COUNTER_ENTRY, setId, cacheId, "gauge", null, 0, 42);
        var setResponse = awaitCommandResponse(setId);

        // Assert
        assertThat(setResponse.get("status").asText(), is("SUCCESS"));
        assertThat(setResponse.get("value").asText(), is("42"));
    }

    @Test
    @DisplayName("Should stream all counter entries in an end-of-batch frame over the BIDI socket")
    protected void shouldStreamCounterEntriesOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-entries";
        var createId = helper.newCorrelationId();
        var addA = helper.newCorrelationId();
        var addB = helper.newCorrelationId();
        var entriesId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addA, cacheId, "a", null, 0, 1);
        awaitCommandResponse(addA);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addB, cacheId, "b", null, 0, 2);
        awaitCommandResponse(addB);
        helper.command(WsOp.GET_COUNTER_ENTRIES, entriesId, cacheId, null, null, 0, 0);
        var entriesFrame = awaitEndOfBatchEntries(entriesId);

        // Assert
        assertThat(entriesFrame.get("items").get("a").asText(), is("1"));
        assertThat(entriesFrame.get("items").get("b").asText(), is("2"));
    }

    @Test
    @DisplayName("Should return counter cache stats in an end-of-batch frame over the BIDI socket")
    protected void shouldReturnCounterStatsOverSocket() {
        // Arrange
        var statsId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.GET_COUNTER_STATS, statsId, null, null, null, 0, 0);

        // Assert
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(statsId, "stats")
                        .filter(f -> f.get("endOfBatch").asBoolean())
                        .isPresent());
    }

    @Test
    @DisplayName("Should remove a counter entry over the BIDI socket so it reads back as UNKNOWN_KEY")
    protected void shouldRemoveCounterEntryOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-remove";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var removeId = helper.newCorrelationId();
        var getId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "hits", null, 0, 7);
        awaitCommandResponse(addId);
        helper.command(WsOp.REMOVE_COUNTER_ENTRY, removeId, cacheId, "hits", null, 0, 0);
        var removeResponse = awaitCommandResponse(removeId);
        helper.command(WsOp.GET_COUNTER_ENTRY, getId, cacheId, "hits", null, 0, 0);
        var getResponse = awaitCommandResponse(getId);

        // Assert
        assertThat(removeResponse.get("status").asText(), is("SUCCESS"));
        assertThat(getResponse.get("status").asText(), is("UNKNOWN_KEY"));
    }

    @Test
    @DisplayName("Should clear a counter cache over the BIDI socket, leaving no entries")
    protected void shouldClearCounterCacheOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-clear";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var clearId = helper.newCorrelationId();
        var entriesId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "hits", null, 0, 3);
        awaitCommandResponse(addId);
        helper.command(WsOp.CLEAR_COUNTER_CACHE, clearId, cacheId, null, null, 0, 0);
        var clearResponse = awaitCommandResponse(clearId);
        helper.command(WsOp.GET_COUNTER_ENTRIES, entriesId, cacheId, null, null, 0, 0);
        var entriesFrame = awaitEndOfBatchEntries(entriesId);

        // Assert
        assertThat(clearResponse.get("status").asText(), is("SUCCESS"));
        assertThat(entriesFrame.get("items").isEmpty(), is(true));
    }

    @Test
    @DisplayName("Should delete a counter cache over the BIDI socket")
    protected void shouldDeleteCounterCacheOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-delete";
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var deleteId = helper.newCorrelationId();

        // Act
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "hits", null, 0, 3);
        awaitCommandResponse(addId);
        helper.command(WsOp.DELETE_COUNTER_CACHE, deleteId, cacheId, null, null, 0, 0);
        var deleteResponse = awaitCommandResponse(deleteId);

        // Assert
        assertThat(deleteResponse.get("status").asText(), is("SUCCESS"));
    }

    @Test
    @DisplayName("Should apply a mixed batch of cache and counter operations across bulk response batches")
    protected void shouldApplyMixedBulkOperationsOverSocket() {
        // Arrange: a single bulk frame mixing regular-cache and counter operations, each with its own
        // requestId (echoed on the matching response entry; results also come back in request order).
        var regCache = cacheIdPrefix() + "-bulk-reg";
        var cntCache = cacheIdPrefix() + "-bulk-cnt";
        var bulkId = helper.newCorrelationId();

        var operations = java.util.List.of(
                helper.bulkOp("CREATE_CACHE", "op-create", regCache, null, null, 0, 0),
                helper.bulkOp("ADD_ITEM", "op-add", regCache, "k1", "v1", 0, 0),
                helper.bulkOp("GET_ITEM", "op-get", regCache, "k1", null, 0, 0),
                helper.bulkOp("CREATE_COUNTER_CACHE", "op-create-cnt", cntCache, null, null, 0, 0),
                helper.bulkOp("ADD_COUNTER", "op-add-cnt", cntCache, "hits", null, 0, 5),
                helper.bulkOp("INCREMENT_COUNTER", "op-inc-cnt", cntCache, "hits", null, 0, 3),
                helper.bulkOp("GET_COUNTER", "op-get-cnt", cntCache, "hits", null, 0, 0));

        // Act
        helper.bulk(bulkId, operations);

        // Assert: the response may be streamed across one or more batches, with only the final batch flagged
        // end-of-batch. Await the end-of-batch frame, then accumulate the per-operation results across every
        // batch (in receive order) to reconstruct the full response - one result per operation, all successful.
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> bulkResponseBatches(bulkId).stream().anyMatch(f -> f.path("endOfBatch").asBoolean()));
        var opResponses = new java.util.ArrayList<JsonNode>();
        for (var batch : bulkResponseBatches(bulkId)) {
            batch.get("operationResponses").forEach(opResponses::add);
        }

        assertThat(opResponses.size(), is(operations.size()));
        for (var opResponse : opResponses) {
            assertThat("bulk op " + opResponse.path("requestId").asText() + " did not succeed",
                    opResponse.get("status").asText(), is("SUCCESS"));
        }
        // Per-operation requestIds are echoed in order.
        assertThat(opResponses.get(0).get("requestId").asText(), is("op-create"));
        assertThat(opResponses.get(6).get("requestId").asText(), is("op-get-cnt"));
        // The regular GET_ITEM read the value written earlier in the same batch...
        assertThat(opResponses.get(2).get("value").asText(), is("v1"));
        // ...and the bulk GET_COUNTER reflects the batch's add (5) then increment (+3), the numeric
        // counter value marshalled back as a string-encoded number.
        assertThat(opResponses.get(6).get("value").asText(), is("8"));
    }

    @Test
    @DisplayName("Should stream each counter change exactly once to a subscriber on the requesting gateway")
    protected void shouldStreamEachCounterChangeOnceOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-once";
        subscribeToNewCounterCache(cacheId);
        var incId = helper.newCorrelationId();
        var decId = helper.newCorrelationId();
        var setId = helper.newCorrelationId();

        // Act: the marker is streamed last, so once it arrives any duplicate has arrived too.
        helper.command(WsOp.INCREMENT_COUNTER_ENTRY, incId, cacheId, "hits", null, 0, 5);
        awaitCommandResponse(incId);
        helper.command(WsOp.DECREMENT_COUNTER_ENTRY, decId, cacheId, "hits", null, 0, 2);
        awaitCommandResponse(decId);
        helper.command(WsOp.SET_COUNTER_ENTRY, setId, cacheId, "hits", null, 0, 42);
        awaitCommandResponse(setId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, helper.newCorrelationId(), cacheId, "marker", null, 0, 1);
        awaitStreamedKey(cacheId, "marker");

        // Assert: one response per command, and one update per change.
        for (var correlationId : java.util.List.of(incId, decId, setId)) {
            var responses = helper.framesFor(correlationId).stream()
                    .filter(f -> "commandResponse".equals(f.path("type").asText(null)))
                    .count();
            assertThat(responses, is(1L));
        }
        assertThat(streamedValues(cacheId, "hits"), is(java.util.List.of("5", "3", "42")));
    }

    @Test
    @DisplayName("Should report a failed counter change to the requester without streaming it to subscribers")
    protected void shouldNotStreamFailedCounterChangesOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-counter-failed";
        subscribeToNewCounterCache(cacheId);
        var incId = helper.newCorrelationId();
        var decId = helper.newCorrelationId();
        var setId = helper.newCorrelationId();

        // Act: the marker is streamed last, so once it arrives any failed change has arrived too.
        helper.command(WsOp.INCREMENT_COUNTER_ENTRY, incId, cacheId, "missing", null, 0, 5);
        helper.command(WsOp.DECREMENT_COUNTER_ENTRY, decId, cacheId, "missing", null, 0, 2);
        helper.command(WsOp.SET_COUNTER_ENTRY, setId, cacheId, "missing", null, 0, 42);
        helper.command(WsOp.ADD_COUNTER_ENTRY, helper.newCorrelationId(), cacheId, "marker", null, 0, 1);
        awaitStreamedKey(cacheId, "marker");

        // Assert
        for (var correlationId : java.util.List.of(incId, decId, setId)) {
            assertThat(awaitCommandResponse(correlationId).get("status").asText(), is("UNKNOWN_KEY"));
        }
        assertThat(streamedValues(cacheId, "missing"), is(java.util.List.of()));
    }

    @Test
    @DisplayName("Should report a failed add, remove, clear or delete to the requester without streaming it to subscribers")
    protected void shouldNotStreamFailedAddRemoveClearOrDeleteOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-failed-ops";
        var createId = helper.newCorrelationId();
        var subscribeId = helper.newCorrelationId();
        var removeId = helper.newCorrelationId();
        var deleteId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var clearId = helper.newCorrelationId();
        var secondDeleteId = helper.newCorrelationId();
        helper.command(WsOp.CREATE_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.subscribe(subscribeId, cacheId, false, false);
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(subscribeId, "subscribed").isPresent());

        // Act: only the first delete succeeds. The marker is streamed last, so any failure has arrived by then.
        helper.command(WsOp.REMOVE_CACHE_ENTRY, removeId, cacheId, "missing", null, 0, 0);
        helper.command(WsOp.DELETE_CACHE, deleteId, cacheId, null, null, 0, 0);
        helper.command(WsOp.ADD_CACHE_ENTRY, addId, cacheId, "failed", "1", 0, 0);
        helper.command(WsOp.CLEAR_CACHE, clearId, cacheId, null, null, 0, 0);
        helper.command(WsOp.DELETE_CACHE, secondDeleteId, cacheId, null, null, 0, 0);
        helper.command(WsOp.CREATE_CACHE, helper.newCorrelationId(), cacheId, null, null, 0, 0);
        helper.command(WsOp.ADD_CACHE_ENTRY, helper.newCorrelationId(), cacheId, "marker", "1", 0, 0);
        awaitStreamedKey(cacheId, "marker");

        // Assert
        assertThat(awaitCommandResponse(removeId).get("status").asText(), is("UNKNOWN_KEY"));
        assertThat(awaitCommandResponse(deleteId).get("status").asText(), is("SUCCESS"));
        assertThat(awaitCommandResponse(addId).get("status").asText(), is("UNKNOWN_CACHE"));
        assertThat(awaitCommandResponse(clearId).get("status").asText(), is("UNKNOWN_CACHE"));
        assertThat(awaitCommandResponse(secondDeleteId).get("status").asText(), is("UNKNOWN_CACHE"));
        var streamedTypes = helper.frames().stream()
                .filter(f -> "streamUpdate".equals(f.path("type").asText(null))
                        && cacheId.equals(f.path("cacheId").asText(null)))
                .map(f -> f.path("eventType").asText())
                .toList();
        assertThat(streamedTypes, is(java.util.List.of("DELETE_CACHE", "ADD_ITEM")));
    }

    @Test
    @DisplayName("Should stream each bulk counter change exactly once to subscribers")
    protected void shouldStreamBulkCounterChangesOnceOverSocket() {
        // Arrange
        var cacheId = cacheIdPrefix() + "-bulk-counter-once";
        subscribeToNewCounterCache(cacheId);

        // Act: the marker is streamed last, so once it arrives any duplicate has arrived too.
        helper.bulk(helper.newCorrelationId(), java.util.List.of(
                helper.bulkOp("INCREMENT_COUNTER", "op-inc", cacheId, "hits", null, 0, 5),
                helper.bulkOp("DECREMENT_COUNTER", "op-dec", cacheId, "hits", null, 0, 2),
                helper.bulkOp("SET_COUNTER", "op-set", cacheId, "hits", null, 0, 42),
                helper.bulkOp("ADD_COUNTER", "op-marker", cacheId, "marker", null, 0, 1)));
        awaitStreamedKey(cacheId, "marker");

        // Assert
        assertThat(streamedValues(cacheId, "hits"), is(java.util.List.of("5", "3", "42")));
    }

    /** Create a counter cache holding a zero "hits" counter, then subscribe to it without a snapshot. */
    private void subscribeToNewCounterCache(String cacheId) {
        var createId = helper.newCorrelationId();
        var addId = helper.newCorrelationId();
        var subscribeId = helper.newCorrelationId();
        helper.command(WsOp.CREATE_COUNTER_CACHE, createId, cacheId, null, null, 0, 0);
        awaitCommandResponse(createId);
        helper.command(WsOp.ADD_COUNTER_ENTRY, addId, cacheId, "hits", null, 0, 0);
        awaitCommandResponse(addId);
        helper.subscribe(subscribeId, cacheId, true, false);
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(subscribeId, "subscribed").isPresent());
    }

    private void awaitStreamedKey(String cacheId, String key) {
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS).until(() -> !streamedValues(cacheId, key).isEmpty());
    }

    /** The values streamed so far for one key, in arrival order. */
    private java.util.List<String> streamedValues(String cacheId, String key) {
        return helper.frames().stream()
                .filter(f -> "streamUpdate".equals(f.path("type").asText(null))
                        && cacheId.equals(f.path("cacheId").asText(null))
                        && key.equals(f.path("key").asText(null)))
                .map(f -> f.path("value").asText())
                .toList();
    }

    /**
     * The bulk-response batch frames received so far for the given correlation id, in receive order. A bulk
     * response is streamed as one or more batches (only the last flagged {@code endOfBatch}); callers
     * accumulate their {@code operationResponses} to reconstruct the full response.
     */
    private java.util.List<JsonNode> bulkResponseBatches(String correlationId) {
        var batches = new java.util.ArrayList<JsonNode>();
        for (var frame : helper.framesFor(correlationId)) {
            if ("bulkResponse".equals(frame.path("type").asText(null))) {
                batches.add(frame);
            }
        }
        return batches;
    }

    private JsonNode awaitCommandResponse(String correlationId) {
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(correlationId, "commandResponse").isPresent());
        var response = helper.firstFrame(correlationId, "commandResponse").orElseThrow();
        assertThat(response, notNullValue());
        return response;
    }

    private JsonNode awaitEndOfBatchEntries(String correlationId) {
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .until(() -> helper.firstFrame(correlationId, "entries")
                        .filter(f -> f.get("endOfBatch").asBoolean())
                        .isPresent());
        return helper.firstFrame(correlationId, "entries").orElseThrow();
    }
}
