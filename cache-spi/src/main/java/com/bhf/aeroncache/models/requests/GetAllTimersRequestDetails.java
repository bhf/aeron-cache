package com.bhf.aeroncache.models.requests;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

/**
 * Decoded version of a request to get all pending TTL removal timers across
 * caches and counter caches.
 */
@Getter
@Setter
@RequiredArgsConstructor
@Flyweight
public class GetAllTimersRequestDetails implements Reusable<GetAllTimersRequestDetails> {

    final RequestId requestId = new RequestId();

    public RequestId requestId() {
        return requestId;
    }

    public String getRequestId(){
        return requestId.getRequestId();
    }

    public void setRequestId(String requestId) {
        this.requestId.setRequestId(requestId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void clear() {
        this.requestId.clear();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void copyFrom(GetAllTimersRequestDetails source) {
        this.requestId.copyFrom(source.requestId);
    }

    @Override
    public void copyFrom(Reusable<GetAllTimersRequestDetails> source) {
        this.copyFrom(source.value());
    }

    @Override
    public GetAllTimersRequestDetails value() {
        return this;
    }
}
