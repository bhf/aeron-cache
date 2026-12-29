package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.types.ReusableBytes;

import java.util.ArrayList;
import java.util.List;

/**
 * The timers a decoder hands out, reused frame after frame like {@link DecodedEntries}: they are valid only until the
 * next frame of timers is decoded.
 */
final class DecodedTimers {

    private final List<TimerDetails<ReusableBytes, ReusableBytes>> timers = new ArrayList<>();
    private int used;

    /** Take back every timer handed out. */
    void reset() {
        used = 0;
    }

    /** The next timer, holding whatever it held last time. */
    TimerDetails<ReusableBytes, ReusableBytes> next() {
        if (used == timers.size()) {
            timers.add(new TimerDetails<>(new ReusableBytes(), new ReusableBytes()));
        }
        return timers.get(used++);
    }
}
