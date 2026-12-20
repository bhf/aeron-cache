package com.bhf.aeroncache.profiling.util;

import com.bhf.aeroncache.utils.ClusterUtils;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.CloseHelper;

/**
 * A single media driver, external to the gateway process, that every component on this box attaches to via a
 * shared {@code AERON_DIR} ({@code LAUNCH_EMBEDDED=false}). It is hosted in the (unprofiled) orchestrator JVM,
 * so none of Aeron's conductor/sender/receiver work lands in the gateway's profile, while the backend and the
 * gateway still exercise the real Aeron transport. {@code SHARED} threading keeps its footprint small on a
 * constrained CI runner.
 */
public final class ExternalMediaDriver implements AutoCloseable {

    private final MediaDriver mediaDriver;

    private ExternalMediaDriver(MediaDriver mediaDriver) {
        this.mediaDriver = mediaDriver;
    }

    /** Launch the shared driver at {@code aeronDir}, deleting any stale directory first. */
    public static ExternalMediaDriver launch(String aeronDir) {
        var context = ClusterUtils.applyConfiguredTermLength(new MediaDriver.Context()
                .aeronDirectoryName(aeronDir)
                .threadingMode(ThreadingMode.SHARED)
                .dirDeleteOnStart(true)
                .dirDeleteOnShutdown(true));
        return new ExternalMediaDriver(MediaDriver.launchEmbedded(context));
    }

    public String aeronDir() {
        return mediaDriver.aeronDirectoryName();
    }

    @Override
    public void close() {
        CloseHelper.quietClose(mediaDriver);
    }
}
