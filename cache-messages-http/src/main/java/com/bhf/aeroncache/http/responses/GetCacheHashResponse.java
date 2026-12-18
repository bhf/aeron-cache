package com.bhf.aeroncache.http.responses;

import com.bhf.aeroncache.models.results.CacheOperationStatus;

/**
 * The response from getting the content hash of a cache (or counter cache).
 *
 * @param cacheId         The cache ID.
 * @param operationStatus The status of the operation.
 * @param hash            The content hash of the cache, computed in canonical (sorted-key) order.
 */
public record GetCacheHashResponse(String cacheId, CacheOperationStatus operationStatus, long hash) {
}
