package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.models.results.CacheOperationStatus;

/**
 * The response to a cache request, handed from the thread that received the cluster's result to the one that answers
 * the request.
 *
 * @param operationStatus decides the HTTP status.
 * @param body            the JSON as a {@code byte[]}, or as a {@code byte[][]} of pieces to be sent one after another,
 *                        or an object to be written as JSON.
 */
public record HttpResponse(CacheOperationStatus operationStatus, Object body) {
}
