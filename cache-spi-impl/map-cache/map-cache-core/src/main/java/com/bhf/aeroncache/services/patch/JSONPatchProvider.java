package com.bhf.aeroncache.services.patch;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.PatchValueResult;
import com.bhf.aeroncache.types.ReusableBytes;
import lombok.extern.log4j.Log4j2;

@Log4j2
public class JSONPatchProvider<I extends Reusable, K extends Reusable, V extends Reusable> implements ValuePatchProvider<I,K,V>{

    /**
     * Apply a JSON merge patch to an existing value. The patch is applied in-place, modifying the existing value.
     *
     * @param patch
     * @param existingValue
     * @param <V>
     * @return {@code true} if the patch was applied, {@code false} if a valid merge could not be computed (the
     *         existing value is then left untouched).
     */
    @Override
    public <V extends Reusable> boolean applyPatch(V patch, V existingValue){
        final MergePatchEngine engine = MergePatchEngine.forThisThread();
        load(engine, existingValue, patch);
        if (!engine.apply()) {
            log.warn("Failed to apply merge patch, the existing value or the patch is not valid JSON");
            return false;
        }
        store(engine, existingValue);
        return true;
    }

    /**
     * Produce an RFC 7386 JSON merge patch from a pre-existing value to the new value into the out-parameter,
     * signalled by its status:
     * <ul>
     *   <li>{@code SUCCESS} - a non-empty delta, carried as the entry value.</li>
     *   <li>{@code UNKNOWN_KEY} - a first insert, so no delta; the caller should send the whole value as a
     *       baseline so a patch subscriber that joined earlier is not left stale.</li>
     *   <li>{@code ERROR} - no valid patch could be computed (unparseable JSON, or a field set to
     *       null, which a patch cannot express); send the whole value.</li>
     *   <li>{@code NONE} - the values were equal; send nothing.</li>
     * </ul>
     */
    @Override
    public void produceMergePatch(K key, V previousValue, V newValue, PatchValueResult<I, K, V> mergePatchOut) {
        mergePatchOut.clear();
        if (previousValue == null) {
            mergePatchOut.getEntryKey().copyFrom(key);
            mergePatchOut.setStatus(CacheOperationStatus.UNKNOWN_KEY);
            return;
        }
        mergePatchOut.getEntryKey().copyFrom(key);

        final MergePatchEngine engine = MergePatchEngine.forThisThread();
        load(engine, previousValue, newValue);
        switch (engine.diff()) {
            case DELTA -> {
                store(engine, mergePatchOut.getEntryValue());
                mergePatchOut.setStatus(CacheOperationStatus.SUCCESS);
            }
            case FAILED -> mergePatchOut.setStatus(CacheOperationStatus.ERROR);
            // UNCHANGED: nothing changed, leave the out-parameter cleared (NONE), no patch update required.
            case UNCHANGED -> { }
        }
    }

    /** Values held as bytes are read directly. Any other kind goes through its text, which allocates. */
    private static void load(MergePatchEngine engine, Reusable first, Reusable second) {
        if (first instanceof ReusableBytes firstBytes && second instanceof ReusableBytes secondBytes) {
            engine.load(firstBytes, secondBytes);
        } else {
            engine.load(((TextValue) first).asText(), ((TextValue) second).asText());
        }
    }

    private static void store(MergePatchEngine engine, Reusable target) {
        if (target instanceof ReusableBytes bytes) {
            bytes.copyFrom(engine.result());
        } else {
            ((TextValue) target).fromText(engine.resultAsString());
        }
    }
}
