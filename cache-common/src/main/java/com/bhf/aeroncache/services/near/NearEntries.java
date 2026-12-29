package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.services.integrity.EntryHasher;
import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.InPlaceSort;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * The entries of one near cache read, taken without copying their keys and values. Reused between reads by a single
 * thread; {@link #clear()} it once the read is answered, so that it doesn't hold on to the entries.
 */
public final class NearEntries {

    private static final Comparator<Entry> BY_KEY = (a, b) -> ReusableBytes.TEXT_ORDER.compare(a.key, b.key);

    private final List<Entry> spares = new ArrayList<>();
    private final List<Entry> entries = new ArrayList<>();
    private final BiConsumer<Object, Object> collector = this::add;

    public void copyFrom(NearCache<String, Object> cache) {
        clear();
        cache.forEachHeld(collector);
    }

    public void clear() {
        for (var entry : entries) {
            entry.key = null;
            entry.value = null;
            spares.add(entry);
        }
        entries.clear();
    }

    /** Hash the entries in the order and form that the cluster hashes its own cache, so that the two are comparable. */
    public long hash(StreamingHasher<String> hasher) {
        InPlaceSort.heapSort(entries, BY_KEY);
        final var entryHasher = new EntryHasher(hasher);
        entryHasher.reset();
        for (int i = 0; i < entries.size(); i++) {
            entryHasher.addEntry(key(i), value(i));
        }
        return entryHasher.getHash();
    }

    public int size() {
        return entries.size();
    }

    public ReusableBytes key(int index) {
        return entries.get(index).key;
    }

    public Object value(int index) {
        return entries.get(index).value;
    }

    /** Visit each entry's key and value, in order. */
    public void forEach(BiConsumer<Object, Object> visitor) {
        for (int i = 0; i < entries.size(); i++) {
            visitor.accept(key(i), value(i));
        }
    }

    private void add(Object key, Object value) {
        final var entry = spares.isEmpty() ? new Entry() : spares.remove(spares.size() - 1);
        entry.key = key instanceof ReusableBytes bytes ? bytes : ReusableBytes.build(String.valueOf(key));
        entry.value = value;
        entries.add(entry);
    }

    private static final class Entry {
        private ReusableBytes key;
        private Object value;
    }
}
