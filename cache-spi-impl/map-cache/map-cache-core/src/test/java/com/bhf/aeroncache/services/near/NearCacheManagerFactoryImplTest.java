package com.bhf.aeroncache.services.near;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@DisplayName("NearCacheManagerFactoryImpl")
class NearCacheManagerFactoryImplTest {

    @Test
    @DisplayName("creates a concurrent near cache manager")
    void createsConcurrentManager() {
        var factory = new NearCacheManagerFactoryImpl();

        assertInstanceOf(ConcurrentNearCacheManager.class, factory.createNearCacheManager());
    }

    @Test
    @DisplayName("creates a byte-keyed near cache manager")
    void createsBytesKeyedManager() {
        var factory = new NearCacheManagerFactoryImpl();

        assertInstanceOf(BytesKeyedNearCacheManager.class, factory.createBytesKeyedNearCacheManager(false));
    }
}
