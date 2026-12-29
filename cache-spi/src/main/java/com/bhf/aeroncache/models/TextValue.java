package com.bhf.aeroncache.models;

/**
 * A {@link Reusable} whose content has a textual (String) representation, independent of how it is
 * stored internally.
 *
 * <p>This is the seam that lets representation-agnostic consumers - such as the JSON merge-patch
 * provider when a value is not held as bytes - read and write a value as text without knowing whether it
 * is backed by a String or a byte buffer. Implemented by both {@code ReusableString} and
 * {@code ReusableBytes}.</p>
 */
public interface TextValue {

    /**
     * @return the current content decoded to a String. May allocate.
     */
    String asText();

    /**
     * Replace the content from a String.
     *
     * @param text the new content.
     */
    void fromText(String text);

    /**
     * Replace the content with a number's decimal text.
     *
     * @param number the number.
     */
    default void fromLong(long number) {
        fromText(Long.toString(number));
    }
}
