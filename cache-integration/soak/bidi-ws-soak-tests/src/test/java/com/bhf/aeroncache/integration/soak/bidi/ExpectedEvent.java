package com.bhf.aeroncache.integration.soak.bidi;

import com.bhf.aeroncache.integration.soak.bidi.BidiSoakClient.StreamUpdate;

/**
 * An event the bidi subscription under test is expected to receive, matched type-aware against received
 * {@link StreamUpdate}s. {@code type} is one of the event-type constants on this record; {@code key}/{@code value}
 * are ignored for the cache-wide events (CLEAR_CACHE / DELETE_CACHE) and {@code value} is ignored for REMOVE_ITEM.
 */
record ExpectedEvent(String cacheId, String type, String key, String value) {

    static final String ADD_ITEM = "ADD_ITEM";
    static final String PATCH_ITEM = "PATCH_ITEM";
    static final String REMOVE_ITEM = "REMOVE_ITEM";
    static final String CLEAR_CACHE = "CLEAR_CACHE";
    static final String DELETE_CACHE = "DELETE_CACHE";

    boolean matches(StreamUpdate u) {
        if (!type.equals(u.eventType()) || !cacheId.equals(u.cacheId())) {
            return false;
        }
        return switch (type) {
            case ADD_ITEM, PATCH_ITEM -> key.equals(u.key()) && value.equals(u.value());
            case REMOVE_ITEM -> key.equals(u.key());
            case CLEAR_CACHE, DELETE_CACHE -> true;
            default -> false;
        };
    }

    /** A content signature used for unordered (multiset) comparison of snapshot-hydration replays. */
    String sig() {
        return switch (type) {
            case ADD_ITEM, PATCH_ITEM -> type + "|" + key + "|" + value;
            case REMOVE_ITEM -> type + "|" + key + "|";
            default -> type + "||";
        };
    }

    /** The matching signature of a received update, so an expected event and a received one compare equal. */
    static String sig(StreamUpdate u) {
        return switch (u.eventType()) {
            case ADD_ITEM, PATCH_ITEM -> u.eventType() + "|" + u.key() + "|" + u.value();
            case REMOVE_ITEM -> u.eventType() + "|" + u.key() + "|";
            default -> u.eventType() + "||";
        };
    }

    @Override
    public String toString() {
        return type + "(" + cacheId + "/" + key + "=" + value + ")";
    }
}
