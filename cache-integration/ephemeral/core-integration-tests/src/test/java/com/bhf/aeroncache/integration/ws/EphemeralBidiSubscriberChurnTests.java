package com.bhf.aeroncache.integration.ws;

import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.SSECacheTestEndpoints;
import com.bhf.aeroncache.integration.streaming.AbstractSubscriberChurnTests;
import com.bhf.aeroncache.integration.streaming.BidiWsHelper;
import com.bhf.aeroncache.integration.streaming.SSEStreamingHelper;
import org.awaitility.Awaitility;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** BIDI-endpoint variant of {@link EphemeralWSSubscriberChurnTests}. */
@BackendTestConfig(httpEnabled = true, wsEnabled = true, sseEnabled = true, useClusteredMode = false, useTestContainersEnvironment = true)
class EphemeralBidiSubscriberChurnTests extends AbstractSubscriberChurnTests {

    public EphemeralBidiSubscriberChurnTests() {
        super(new SSEStreamingHelper(new SSECacheTestEndpoints()));
    }

    @Override
    protected Runnable connectSubscriber(BackendTestResource backend, List<String> cacheIds) {
        var client = new BidiWsHelper().connect(backend);
        for (var cacheId : cacheIds) {
            var correlationId = client.newCorrelationId();
            client.subscribe(correlationId, cacheId, false, false);
            Awaitility.await().atMost(30, TimeUnit.SECONDS)
                    .until(() -> client.firstFrame(correlationId, SubscriptionAck.SUBSCRIBED).isPresent());
        }
        return client::close;
    }

    @Override
    protected String metricsBaseUri(BackendTestResource backend) {
        return backend.getBaseWsUri().replaceFirst("^ws", "http");
    }

    @Override
    protected int metricsPort(BackendTestResource backend) {
        return backend.getWsPort();
    }
}
