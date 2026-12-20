package com.bhf.aeroncache.pool;

import com.bhf.aeroncache.models.Reusable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Supplier;

/**
 * A {@link ReusableObjectPool} for single threaded use only; no synchronisation is performed.
 *
 * <p>The pool is pre-populated with {@code initialSize} instances and creates more on demand via the supplied
 * factory. With {@code recycleNewObjects} true, every released instance is returned to the pool, which may
 * grow beyond its initial size; with false, a released instance is kept only while the pool holds fewer than
 * {@code initialSize}, and extras created under load are left for garbage collection.
 *
 * @param <T> The concrete {@link Reusable} type held by this pool.
 */
public class DequeReusableObjectPool<T extends Reusable> implements ReusableObjectPool<T> {

    private final Supplier<? extends T> factory;
    private final Deque<T> pool;
    private final int initialSize;
    private final boolean recycleNewObjects;

    /**
     * Create a new pool.
     *
     * @param factory           Factory used to create new instances, both to pre-populate the pool
     *                          and to satisfy acquisitions when the pool is empty.
     * @param initialSize       The number of instances to pre-create; must not be negative.
     * @param recycleNewObjects Whether instances created on demand (while the pool is empty) should
     *                          be added back to the pool when released, growing it beyond
     *                          {@code initialSize}.
     */
    public DequeReusableObjectPool(final Supplier<? extends T> factory,
                                   final int initialSize,
                                   final boolean recycleNewObjects) {
        if (factory == null) {
            throw new IllegalArgumentException("factory must not be null");
        }
        if (initialSize < 0) {
            throw new IllegalArgumentException("initialSize must not be negative");
        }
        this.factory = factory;
        this.initialSize = initialSize;
        this.recycleNewObjects = recycleNewObjects;
        this.pool = new ArrayDeque<>(Math.max(initialSize, 1));
        for (int i = 0; i < initialSize; i++) {
            pool.addLast(factory.get());
        }
    }

    @Override
    public T acquire() {
        final T instance = pool.pollLast();
        if (instance == null) {
            return factory.get();
        }
        return instance;
    }

    @Override
    public void release(final T instance) {
        if (instance == null) {
            return;
        }
        instance.clear();
        if (recycleNewObjects || pool.size() < initialSize) {
            pool.addLast(instance);
        }
    }

    @Override
    public int available() {
        return pool.size();
    }
}
