package com.bhf.aeroncache.services.patch;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.PatchValueResult;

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
        // Read and write the value as text via the TextValue seam, so the provider works whether the
        // value is backed by a String (ReusableString) or a byte buffer (ReusableBytes).
        var existingText = (TextValue) existingValue;
        return JsonMergePatch.applyMergePatchChecked(existingText.asText(), ((TextValue) patch).asText())
                .map(mergedJson -> {
                    existingText.fromText(mergedJson);
                    return true;
                })
                .orElse(false);
    }

    /**
     * Produce an RFC 7386 JSON merge patch from a pre-existing value to the new value into the out-parameter,
     * signalled by its status:
     * <ul>
     *   <li>{@code SUCCESS} - a non-empty delta, carried as the entry value.</li>
     *   <li>{@code UNKNOWN_KEY} - a first insert, so no delta; the caller should send the whole value as a
     *       baseline so a patch subscriber that joined earlier is not left stale.</li>
     *   <li>{@code ERROR} - no valid patch could be computed (unparseable JSON); send the whole value.</li>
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

        MergePatchResult result =
                JsonMergePatch.computeMergePatch(((TextValue) previousValue).asText(), ((TextValue) newValue).asText());
        switch (result.kind()) {
            case DELTA -> {
                ((TextValue) mergePatchOut.getEntryValue()).fromText(result.delta());
                mergePatchOut.setStatus(CacheOperationStatus.SUCCESS);
            }
            case FAILED -> mergePatchOut.setStatus(CacheOperationStatus.ERROR);
            // UNCHANGED: nothing changed, leave the out-parameter cleared (NONE), no patch update required.
            case UNCHANGED -> { }
        }
    }
}
