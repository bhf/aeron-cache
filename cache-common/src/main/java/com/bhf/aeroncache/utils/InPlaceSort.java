package com.bhf.aeroncache.utils;

import java.util.Comparator;
import java.util.List;

/**
 * Allocation-free, in-place sorting for a {@link List} that is accessed by index.
 *
 * <p>{@link List#sort}/{@link java.util.Arrays#sort} on object elements run TimSort, which lazily
 * allocates a temporary merge array whenever the input is not already a single ascending run. On a
 * hot, allocation-sensitive path that is reused across calls (for example sorting cache keys on every
 * snapshot, where the keys arrive in unsorted hash-bucket order) that temporary array is allocated
 * every time. This helper sorts with an in-place heapsort instead, which performs no allocation at
 * all, at the cost of being unstable and having worse cache behaviour than TimSort. Use it only where
 * the elements are distinct (so stability is irrelevant) and avoiding allocation matters more than the
 * constant factor.</p>
 */
public final class InPlaceSort {

    private InPlaceSort() {
    }

    /**
     * Sort {@code list} into ascending {@code comparator} order in place, without allocating. The list
     * must support random access and in-place {@link List#set}; an {@link java.util.ArrayList} does.
     *
     * @param list       the list to sort in place.
     * @param comparator the ordering to sort by.
     * @param <T>        the element type.
     */
    public static <T> void heapSort(List<T> list, Comparator<? super T> comparator) {
        final int n = list.size();
        // Build a max-heap over the whole list.
        for (int root = (n >> 1) - 1; root >= 0; root--) {
            siftDown(list, comparator, root, n);
        }
        // Repeatedly move the current maximum (index 0) to the end and restore the heap over the prefix.
        for (int end = n - 1; end > 0; end--) {
            swap(list, 0, end);
            siftDown(list, comparator, 0, end);
        }
    }

    private static <T> void siftDown(List<T> list, Comparator<? super T> comparator, int root, int size) {
        while (true) {
            int child = (root << 1) + 1;
            if (child >= size) {
                return;
            }
            int right = child + 1;
            if (right < size && comparator.compare(list.get(child), list.get(right)) < 0) {
                child = right;
            }
            if (comparator.compare(list.get(root), list.get(child)) >= 0) {
                return;
            }
            swap(list, root, child);
            root = child;
        }
    }

    private static <T> void swap(List<T> list, int i, int j) {
        T tmp = list.get(i);
        list.set(i, list.get(j));
        list.set(j, tmp);
    }
}
