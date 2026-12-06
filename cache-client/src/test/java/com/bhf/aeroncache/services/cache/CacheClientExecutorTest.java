package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.annotations.HappyPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CacheClientExecutorTest {

    @Test
    @HappyPath
    @DisplayName("Should execute submitted commands in FIFO order when drained")
    void shouldExecuteSubmittedCommandsInOrder() {
        // Arrange
        var executor = new CacheClientExecutor(16);
        var executed = new ArrayList<Integer>();
        executor.submit(() -> executed.add(1));
        executor.submit(() -> executed.add(2));
        executor.submit(() -> executed.add(3));

        // Act
        var drained = executor.drain(10);

        // Assert
        assertEquals(3, drained);
        assertEquals(List.of(1, 2, 3), executed);
        assertEquals(0, executor.size());
    }

    @Test
    @DisplayName("Should execute at most the requested number of commands per drain")
    void shouldBoundWorkPerDrain() {
        // Arrange
        var executor = new CacheClientExecutor(16);
        var executed = new ArrayList<Integer>();
        executor.submit(() -> executed.add(1));
        executor.submit(() -> executed.add(2));
        executor.submit(() -> executed.add(3));

        // Act
        var firstBatch = executor.drain(2);

        // Assert
        assertEquals(2, firstBatch);
        assertEquals(List.of(1, 2), executed);
        assertEquals(1, executor.size());

        // Act - drain the remainder
        var secondBatch = executor.drain(2);

        // Assert
        assertEquals(1, secondBatch);
        assertEquals(List.of(1, 2, 3), executed);
        assertEquals(0, executor.size());
    }
}
