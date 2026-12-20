package com.bhf.aeroncache.profiling.backend;

/** Resolves the {@code -Pprofile.backend} axis to a {@link Backend}. */
public final class Backends {

    private Backends() {
    }

    public static Backend create(String name, String functionalityKey) {
        return switch (name.toLowerCase()) {
            case "clustered" -> new ClusteredBackend(functionalityKey);
            case "ephemeral" -> new EphemeralBackend();
            default -> throw new IllegalArgumentException(
                    "Unknown profile.backend '" + name + "' (expected 'clustered' or 'ephemeral')");
        };
    }
}
