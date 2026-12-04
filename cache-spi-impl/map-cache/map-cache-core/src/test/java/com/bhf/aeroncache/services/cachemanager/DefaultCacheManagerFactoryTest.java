package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.types.ReusableString;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Exercises {@link DefaultCacheManagerFactory} and, through it, the {@link MapCacheManagerFactory}
 * accessors it inherits.
 */
@DisplayName("DefaultCacheManagerFactory")
class DefaultCacheManagerFactoryTest {

    private final DefaultCacheManagerFactory factory = new DefaultCacheManagerFactory();

    @Test
    @DisplayName("constructs with the default map-cache codecs, hashers and reusable-string suppliers")
    void constructsWithDefaults() {
        assertInstanceOf(MapCacheManagerFactory.class, factory);
        assertInstanceOf(ReusableString.class, factory.getIndexSupplier().get());
        assertInstanceOf(ReusableString.class, factory.getKeySupplier().get());
        assertInstanceOf(ReusableString.class, factory.getValueSupplier().get());
    }

    @Test
    @DisplayName("builds a map cache manager and a counters cache manager")
    void buildsCacheManagers() {
        assertInstanceOf(MapCacheManager.class, factory.getCacheManager());
        assertInstanceOf(MapCountersCacheManager.class, factory.getCountersCacheManager());
    }

    @Test
    @DisplayName("exposes the wired codecs, timers codec, schema provider and key comparator")
    void exposesWiredCollaborators() {
        assertNotNull(factory.getCacheResponseEncoder());
        assertNotNull(factory.getCacheRequestDecoder());
        assertNotNull(factory.getCacheTimersCodec());
        assertNotNull(factory.getSchemaDetailsProvider());
        assertNotNull(factory.getKeyComparator());
        assertNotNull(factory.getCountersRequestDecoder());
        assertNotNull(factory.getCountersResponseEncoder());
    }
}
