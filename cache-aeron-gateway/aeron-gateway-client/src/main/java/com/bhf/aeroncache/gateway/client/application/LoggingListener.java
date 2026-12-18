package com.bhf.aeroncache.gateway.client.application;

import com.bhf.aeroncache.gateway.client.model.GatewayStat;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import lombok.extern.log4j.Log4j2;

import java.util.List;
import java.util.Map;

/**
 * Logs every response, streamed batch and error received from the gateway. Used by {@link Main} to eyeball
 * the gateway end to end while it is running locally.
 */
@Log4j2
final class LoggingListener implements GatewayClientListener {

    @Override
    public void onCommandResponse(String correlationId, OperationStatus status, String cacheId, String key, String value) {
        log.info("Response [{}] status={} cacheId={} key={} value={}", correlationId, status, cacheId, key, value);
    }

    @Override
    public void onEntries(String correlationId, OperationStatus status, String cacheId, Map<String, String> items, boolean endOfBatch, long hash) {
        log.info("Entries [{}] status={} cacheId={} items={} endOfBatch={}", correlationId, status, cacheId, items, endOfBatch);
    }

    @Override
    public void onStats(String correlationId, OperationStatus status, List<GatewayStat> stats, boolean endOfBatch) {
        log.info("Stats [{}] status={} stats={} endOfBatch={}", correlationId, status, stats, endOfBatch);
    }

    @Override
    public void onStreamUpdate(String correlationId, UpdateEventType eventType, String cacheId, String key, String value) {
        log.info("Stream update [{}] type={} cacheId={} key={} value={}", correlationId, eventType, cacheId, key, value);
    }

    @Override
    public void onError(String correlationId, OperationStatus status, String message) {
        log.warn("Error [{}] status={} message={}", correlationId, status, message);
    }
}
