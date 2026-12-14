package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.CacheTestEndpoints;

@BackendTestConfig(httpEnabled = true, wsEnabled = true, sseEnabled = true, useClusteredMode = false, useTestContainersEnvironment = true)
class EphemeralClearCacheTests extends ClearCacheTests<String> {

    EphemeralClearCacheTests() {
        super(new CacheTestEndpoints());
    }

    @Override
    String getKnownValue() {
        return "knownValue";
    }
}
