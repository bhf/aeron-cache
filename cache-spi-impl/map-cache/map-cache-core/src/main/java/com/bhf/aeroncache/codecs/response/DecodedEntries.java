package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.types.ReusableBytes;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The keys and values a decoder hands out for one kind of result, reused frame after frame. A result's entries are
 * therefore valid only until the next frame of that kind is decoded; copy anything to be kept.
 */
final class DecodedEntries<V extends Reusable<?>> {

    private final Supplier<V> valueSupplier;
    private final List<ReusableBytes> keys = new ArrayList<>();
    private final List<V> values = new ArrayList<>();
    private int used;

    DecodedEntries(Supplier<V> valueSupplier) {
        this.valueSupplier = valueSupplier;
    }

    /** Take back every entry handed out. The map holding them must be emptied first, as its keys are about to change. */
    void reset() {
        used = 0;
    }

    /** Move on to the next entry, to be filled through {@link #key()} and {@link #value()}. */
    void next() {
        if (used == keys.size()) {
            keys.add(new ReusableBytes());
            values.add(valueSupplier.get());
        }
        used++;
    }

    ReusableBytes key() {
        return keys.get(used - 1);
    }

    V value() {
        return values.get(used - 1);
    }
}
