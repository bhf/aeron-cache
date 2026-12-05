package com.bhf.aeroncache.gateway.application;

import java.util.List;
import java.util.Map;

/** The caches of a whole-cache subscription split by near cache prime state. */
record CachesByPrimeState(List<String> ready, Map<String, NearCachePriming> priming, List<String> cold) {
}
