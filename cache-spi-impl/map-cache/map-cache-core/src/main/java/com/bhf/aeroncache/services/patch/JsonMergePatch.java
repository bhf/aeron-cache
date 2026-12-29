package com.bhf.aeroncache.services.patch;

import lombok.extern.log4j.Log4j2;

import java.util.Optional;

/**
 * RFC 7386 JSON merge patch helpers operating on raw JSON strings. Cached values held as bytes are patched
 * without the conversion to strings, by {@link JSONPatchProvider}.
 */
@Log4j2
public final class JsonMergePatch {

    private JsonMergePatch() {
    }

    /**
     * Compute an RFC 7386 JSON merge patch describing the change from {@code previousJson} to
     * {@code newJson}.
     *
     * @param previousJson the value already held locally.
     * @param newJson      the new whole value.
     * @return a {@link MergePatchResult}
     */
    public static MergePatchResult computeMergePatch(String previousJson, String newJson) {
        if (previousJson == null || newJson == null) {
            return MergePatchResult.failed();
        }
        final MergePatchEngine engine = MergePatchEngine.forThisThread();
        engine.load(previousJson, newJson);
        return switch (engine.diff()) {
            case DELTA -> MergePatchResult.delta(engine.resultAsString());
            case UNCHANGED -> MergePatchResult.unchanged();
            case FAILED -> MergePatchResult.failed();
        };
    }

    /**
     * Apply an RFC 7386 JSON merge patch to an existing value.
     *
     * @param existingJson the value currently held locally; {@code null} is treated as no prior value.
     * @param patchJson    the merge patch to apply.
     * @return the merged value as a JSON string, or empty when the merge failed.
     */
    public static Optional<String> applyMergePatchChecked(String existingJson, String patchJson) {
        if (existingJson == null) {
            return Optional.ofNullable(patchJson);
        }
        if (patchJson == null) {
            return Optional.empty();
        }
        final MergePatchEngine engine = MergePatchEngine.forThisThread();
        engine.load(existingJson, patchJson);
        if (!engine.apply()) {
            log.warn("Failed to apply merge patch, the existing value or the patch is not valid JSON");
            return Optional.empty();
        }
        return Optional.of(engine.resultAsString());
    }

    /**
     * Apply an RFC 7386 JSON merge patch to an existing value.
     *
     * @param existingJson the value currently held locally.
     * @param patchJson    the merge patch to apply.
     * @return the merged value, or {@code patchJson} if the merge could not be performed.
     */
    public static String applyMergePatch(String existingJson, String patchJson) {
        return applyMergePatchChecked(existingJson, patchJson).orElse(patchJson);
    }
}
