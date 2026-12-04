package com.bhf.aeroncache.services.cacheclient;

import com.bhf.aeroncache.codecs.request.RegularStringCacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.RegularStringCountersCacheRequestEncoder;
import com.bhf.aeroncache.codecs.response.ReusableStringCacheResponseDecoder;
import com.bhf.aeroncache.codecs.response.ReusableStringCountersCacheResponseDecoder;
import com.bhf.aeroncache.types.ReusableString;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@DisplayName("MapCacheClientFactory")
class MapCacheClientFactoryTest {

    private final MapCacheClientFactory factory = new MapCacheClientFactory();

    @Test
    @DisplayName("wires the regular request encoders and reusable response decoders")
    void wiresCodecs() {
        assertInstanceOf(RegularStringCacheRequestEncoder.class, factory.getCacheRequestEncoder());
        assertInstanceOf(ReusableStringCacheResponseDecoder.class, factory.getCacheResponseDecoder());
        assertInstanceOf(RegularStringCountersCacheRequestEncoder.class, factory.getCountersRequestEncoder());
        assertInstanceOf(ReusableStringCountersCacheResponseDecoder.class, factory.getCountersResponseDecoder());
    }

    @Test
    @DisplayName("provides the map cache schema details")
    void providesSchemaDetails() {
        assertInstanceOf(MapCacheClientSchemDetailsProvider.class, factory.getSchemaDetails());
    }

    @Test
    @DisplayName("supplies reusable string instances for index, key and value")
    void suppliesReusableStrings() {
        assertInstanceOf(ReusableString.class, factory.getIndexSupplier().get());
        assertInstanceOf(ReusableString.class, factory.getKeySupplier().get());
        assertInstanceOf(ReusableString.class, factory.getValueSupplier().get());
    }
}
