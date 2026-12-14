package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.CacheTestEndpoints;

@BackendTestConfig(httpEnabled = true, wsEnabled = false, sseEnabled = false, useClusteredMode = true, useTestContainersEnvironment = true)
class ClusteredClearCacheTests extends ClearCacheTests<String> {

    ClusteredClearCacheTests() {
        super(new CacheTestEndpoints());
    }

    @Override
    String getKnownValue() {
        return "knownValue";
    }
}
