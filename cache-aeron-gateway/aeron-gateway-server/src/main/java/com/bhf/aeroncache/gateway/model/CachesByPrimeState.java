package com.bhf.aeroncache.gateway.model;



import com.bhf.aeroncache.gateway.services.near.NearCachePriming;

import java.util.List;
import java.util.Map;

/** The caches of a whole-cache subscription split by near cache prime state. */
public record CachesByPrimeState(List<String> ready, Map<String, NearCachePriming> priming, List<String> cold) {
}
