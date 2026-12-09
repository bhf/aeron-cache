package com.bhf.aeroncache.integration.http;

import com.bhf.aeroncache.integration.config.BackendTestConfig;

@BackendTestConfig(httpEnabled = true, wsEnabled = true, sseEnabled = true, useClusteredMode = true, useTestContainersEnvironment = true)
class ClusteredGatewayInfoTests extends GatewayInfoTests {

    ClusteredGatewayInfoTests() {
        super(true);
    }
}
