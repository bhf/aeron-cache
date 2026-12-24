package com.bhf.aeroncache.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("InPlaceSort")
class InPlaceSortTest {

    @Test
    @DisplayName("sorts an unsorted list into natural order")
    void sortsUnsortedList() {
        // Arrange
        var list = new ArrayList<>(List.of(5, 3, 8, 1, 9, 2, 7, 4, 6, 0));

        // Act
        InPlaceSort.heapSort(list, Comparator.naturalOrder());

        // Assert
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), list);
    }

    @Test
    @DisplayName("leaves an already-sorted list sorted")
    void leavesSortedListSorted() {
        // Arrange
        var list = new ArrayList<>(List.of("a", "b", "c", "d"));

        // Act
        InPlaceSort.heapSort(list, Comparator.naturalOrder());

        // Assert
        assertEquals(List.of("a", "b", "c", "d"), list);
    }

    @Test
    @DisplayName("reverses a descending list")
    void reversesDescendingList() {
        // Arrange
        var list = new ArrayList<>(List.of(4, 3, 2, 1));

        // Act
        InPlaceSort.heapSort(list, Comparator.naturalOrder());

        // Assert
        assertEquals(List.of(1, 2, 3, 4), list);
    }

    @Test
    @DisplayName("honours a custom (reverse) comparator")
    void honoursCustomComparator() {
        // Arrange
        var list = new ArrayList<>(List.of(1, 2, 3, 4, 5));

        // Act
        InPlaceSort.heapSort(list, Comparator.<Integer>naturalOrder().reversed());

        // Assert
        assertEquals(List.of(5, 4, 3, 2, 1), list);
    }

    @Test
    @DisplayName("keeps equal elements present (sorts duplicates)")
    void sortsWithDuplicates() {
        // Arrange
        var list = new ArrayList<>(List.of(3, 1, 2, 3, 1, 2, 3));

        // Act
        InPlaceSort.heapSort(list, Comparator.naturalOrder());

        // Assert
        assertEquals(List.of(1, 1, 2, 2, 3, 3, 3), list);
    }

    @ParameterizedTest
    @DisplayName("handles trivial sizes")
    @ValueSource(ints = {0, 1, 2})
    void handlesTrivialSizes(int size) {
        // Arrange - a small descending list of the given size
        var list = new ArrayList<Integer>();
        for (int i = size; i > 0; i--) {
            list.add(i);
        }

        // Act
        InPlaceSort.heapSort(list, Comparator.naturalOrder());

        // Assert - equals the JDK sort of the same input
        var expected = new ArrayList<>(list);
        expected.sort(Comparator.naturalOrder());
        assertEquals(expected, list);
    }

    @Test
    @DisplayName("matches JDK sort over many random inputs")
    void matchesJdkSortOnRandomInputs() {
        // Arrange
        var random = new Random(42);
        for (int trial = 0; trial < 200; trial++) {
            int size = random.nextInt(64);
            var list = new ArrayList<Integer>(size);
            for (int i = 0; i < size; i++) {
                list.add(random.nextInt(32));
            }
            var expected = new ArrayList<>(list);
            Collections.sort(expected);

            // Act
            InPlaceSort.heapSort(list, Comparator.naturalOrder());

            // Assert
            assertEquals(expected, list, "mismatch on trial " + trial);
        }
    }
}
