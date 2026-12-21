package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.types.ReusableBytes;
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

    @Test
    @DisplayName("the bytes toggle wires reusable-bytes suppliers and still builds working managers")
    void bytesToggleWiresBytesStack() {
        // Arrange - select the buffer-backed representation for one factory instance
        String previous = System.getProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY);
        System.setProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY, "bytes");
        try {
            // Act
            var bytesFactory = new DefaultCacheManagerFactory();

            // Assert - suppliers, codecs and managers all resolve against the bytes stack
            assertInstanceOf(ReusableBytes.class, bytesFactory.getIndexSupplier().get());
            assertInstanceOf(ReusableBytes.class, bytesFactory.getKeySupplier().get());
            assertInstanceOf(ReusableBytes.class, bytesFactory.getValueSupplier().get());
            assertInstanceOf(MapCacheManager.class, bytesFactory.getCacheManager());
            assertInstanceOf(MapCountersCacheManager.class, bytesFactory.getCountersCacheManager());
            assertNotNull(bytesFactory.getCacheResponseEncoder());
            assertNotNull(bytesFactory.getCacheRequestDecoder());
            assertNotNull(bytesFactory.getCountersRequestDecoder());
            assertNotNull(bytesFactory.getCountersResponseEncoder());
        } finally {
            if (previous == null) {
                System.clearProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY);
            } else {
                System.setProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY, previous);
            }
        }
    }
}
