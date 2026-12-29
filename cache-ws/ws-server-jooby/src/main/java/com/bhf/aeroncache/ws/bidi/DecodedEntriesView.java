package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.models.Reusable;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * A read-only view of a decoded result's entries as text, for encoding them without copying them into another map.
 * It is valid only while the result is, and its iterator returns the same entry object every time.
 */
final class DecodedEntriesView extends AbstractMap<String, String> {

    private final Map<? extends Reusable<?>, ? extends Reusable<?>> decoded;

    DecodedEntriesView(Map<? extends Reusable<?>, ? extends Reusable<?>> decoded) {
        this.decoded = decoded;
    }

    @Override
    public int size() {
        return decoded.size();
    }

    @Override
    public Set<Entry<String, String>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<String, String>> iterator() {
                return new TextIterator(decoded.entrySet().iterator());
            }

            @Override
            public int size() {
                return decoded.size();
            }
        };
    }

    private static final class TextIterator implements Iterator<Entry<String, String>>, Entry<String, String> {
        private final Iterator<? extends Entry<? extends Reusable<?>, ? extends Reusable<?>>> entries;
        private Entry<? extends Reusable<?>, ? extends Reusable<?>> current;

        private TextIterator(Iterator<? extends Entry<? extends Reusable<?>, ? extends Reusable<?>>> entries) {
            this.entries = entries;
        }

        @Override
        public boolean hasNext() {
            return entries.hasNext();
        }

        @Override
        public Entry<String, String> next() {
            current = entries.next();
            return this;
        }

        @Override
        public String getKey() {
            return String.valueOf(current.getKey().value());
        }

        @Override
        public String getValue() {
            final Reusable<?> value = current.getValue();
            return value == null ? null : String.valueOf(value.value());
        }

        @Override
        public String setValue(String value) {
            throw new UnsupportedOperationException();
        }
    }
}
