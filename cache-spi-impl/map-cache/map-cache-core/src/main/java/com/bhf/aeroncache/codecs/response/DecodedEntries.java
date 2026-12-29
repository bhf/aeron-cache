package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.types.ReusableBytes;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * The entries a decoder hands out for one kind of result, reused frame after frame. They are therefore valid only until
 * the next frame of that kind is decoded; copy anything to be kept.
 * <p>
 * It is a map so that results look the same however they were decoded, but it is backed by a list: entries are iterated
 * in the order they were decoded, a lookup by key scans them, and only the decoder can add to it. The cluster sends each
 * key once per frame, so keys are not checked for duplicates.
 */
final class DecodedEntries<V extends Reusable<?>> extends AbstractMap<ReusableBytes, V> {

    private final Supplier<V> valueSupplier;
    private final List<Map.Entry<ReusableBytes, V>> pool = new ArrayList<>();
    private final Set<Map.Entry<ReusableBytes, V>> entrySet = new EntrySet();
    private int used;

    DecodedEntries(Supplier<V> valueSupplier) {
        this.valueSupplier = valueSupplier;
    }

    /** Take back every entry handed out. */
    @Override
    public void clear() {
        used = 0;
    }

    /** Add an entry, still holding whatever it held last time, for the caller to fill in. */
    Map.Entry<ReusableBytes, V> next() {
        if (used == pool.size()) {
            pool.add(new SimpleImmutableEntry<>(new ReusableBytes(), valueSupplier.get()));
        }
        return pool.get(used++);
    }

    @Override
    public int size() {
        return used;
    }

    @Override
    public Set<Map.Entry<ReusableBytes, V>> entrySet() {
        return entrySet;
    }

    @Override
    public void forEach(BiConsumer<? super ReusableBytes, ? super V> action) {
        for (int i = 0; i < used; i++) {
            var entry = pool.get(i);
            action.accept(entry.getKey(), entry.getValue());
        }
    }

    private final class EntrySet extends AbstractSet<Map.Entry<ReusableBytes, V>> {

        @Override
        public int size() {
            return used;
        }

        @Override
        public Iterator<Map.Entry<ReusableBytes, V>> iterator() {
            return new Iterator<>() {
                private int next;

                @Override
                public boolean hasNext() {
                    return next < used;
                }

                @Override
                public Map.Entry<ReusableBytes, V> next() {
                    if (next >= used) {
                        throw new NoSuchElementException();
                    }
                    return pool.get(next++);
                }
            };
        }
    }
}
