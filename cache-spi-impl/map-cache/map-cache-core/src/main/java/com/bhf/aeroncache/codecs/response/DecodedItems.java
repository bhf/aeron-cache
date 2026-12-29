package com.bhf.aeroncache.codecs.response;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The timers or stats a decoder hands out, reused frame after frame like {@link DecodedEntries}: they are valid only
 * until the next frame of the same kind is decoded.
 */
final class DecodedItems<T> {

    private final Supplier<T> supplier;
    private final List<T> items = new ArrayList<>();
    private int used;

    DecodedItems(Supplier<T> supplier) {
        this.supplier = supplier;
    }

    /** Take back every item handed out. */
    void reset() {
        used = 0;
    }

    /** The next item, holding whatever it held last time. */
    T next() {
        if (used == items.size()) {
            items.add(supplier.get());
        }
        return items.get(used++);
    }
}
