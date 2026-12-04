package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SuppressWarnings({"unchecked"})
class KeyFilteredConsumerTest {

    @Test
    @HappyPath
    @DisplayName("Should report its session id and forward accepted events to the delegate")
    void shouldForwardToDelegate() {
        // Arrange
        var delegate = mock(Consumer.class);
        var sut = new KeyFilteredConsumer("session-1", Set.of("k1"), false, delegate);
        var event = mock(CacheUpdateEvent.class);

        // Act
        sut.accept(event);

        // Assert
        assertEquals("session-1", sut.getId());
        verify(delegate).accept(event);
    }

    @Test
    @DisplayName("A null key set denotes a whole-cache subscription that matches every key and is not keyed")
    void shouldMatchEveryKeyForNullKeySet() {
        // Arrange
        var sut = new KeyFilteredConsumer("s", null, false, mock(Consumer.class));

        // Act / Assert
        assertTrue(sut.matches("anything"));
        assertTrue(sut.matches(null));
        assertFalse(sut.isKeyed());
    }

    @Test
    @DisplayName("An empty key set also denotes a whole-cache subscription that matches every key")
    void shouldMatchEveryKeyForEmptyKeySet() {
        // Arrange
        var sut = new KeyFilteredConsumer("s", Set.of(), false, mock(Consumer.class));

        // Act / Assert
        assertTrue(sut.matches("anything"));
        assertFalse(sut.isKeyed());
    }

    @Test
    @DisplayName("A populated key set is keyed and matches only its own keys")
    void shouldMatchOnlySubscribedKeys() {
        // Arrange
        var sut = new KeyFilteredConsumer("s", Set.of("k1", "k2"), false, mock(Consumer.class));

        // Act / Assert
        assertTrue(sut.isKeyed());
        assertTrue(sut.matches("k1"));
        assertFalse(sut.matches("other"));
        assertFalse(sut.matches(null));
    }

    @Test
    @DisplayName("Should expose whether it generates patch deltas")
    void shouldExposePatchGenerationFlag() {
        // Arrange / Act / Assert
        assertTrue(new KeyFilteredConsumer("s", null, true, mock(Consumer.class)).generatesPatch());
        assertFalse(new KeyFilteredConsumer("s", null, false, mock(Consumer.class)).generatesPatch());
    }
}
