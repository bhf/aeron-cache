package com.bhf.aeroncache.http.responses;

import com.bhf.aeroncache.models.results.CacheOperationStatus;

import java.util.List;

/**
 * The response from getting the entire content of a cache.
 * @param cacheId The cache ID.
 * @param operationStatus The status of the operation.
 * @param items The items in the cache.
 * @param hash The content hash of the cache the items belong to, computed in canonical (sorted-key) order.
 */
public record GetCacheResponse(String cacheId, CacheOperationStatus operationStatus, List<CacheItem> items, long hash) {
}
