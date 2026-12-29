package com.bhf.aeroncache.models;

/**
 * A reusable long, held as a primitive so that counter arithmetic does not allocate. It is unset, with a {@code null}
 * {@link #value()}, until first written.
 */
public class ReusableLong implements Reusable<Long> {

    private long value;
    private boolean set;

    @Override
    public void clear() {
        set(0);
    }

    @Override
    public void copyFrom(Long source) {
        if (source == null) {
            value = 0;
            set = false;
        } else {
            set(source);
        }
    }

    @Override
    public void copyFrom(Reusable<Long> source) {
        if (source instanceof ReusableLong other) {
            value = other.value;
            set = other.set;
        } else {
            copyFrom(source.value());
        }
    }

    /** Set the value without boxing. */
    public void set(long value) {
        this.value = value;
        this.set = true;
    }

    /** The value without boxing, or zero if unset. */
    public long longValue() {
        return value;
    }

    /** The boxed value, or {@code null} if unset. Prefer {@link #longValue()}, which does not allocate. */
    @Override
    public Long value() {
        return set ? value : null;
    }

    /** Whether there is a number to read with {@link #longValue()}, without boxing it as {@link #value()} does. */
    public boolean isSet() {
        return set;
    }

    public Long getValue() {
        return value();
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof Long other && set && value == other
                || obj instanceof ReusableLong reusable && set == reusable.set && value == reusable.value;
    }

    @Override
    public String toString() {
        return set ? Long.toString(value) : "null";
    }

    @Override
    public int hashCode() {
        return Long.hashCode(value);
    }

    public long increment(long amount) {
        set(value + amount);
        return value;
    }

    public long decrement(long amount) {
        set(value - amount);
        return value;
    }
}
