package com.bhf.aeroncache.models;

/**
 * The request/response correlation id, held as the String it is set from. It was previously backed by a
 * {@link StringBuilder}, which copied the chars in on {@code set} and allocated a fresh String again on every
 * {@link #getRequestId()} (the id is read once per response to key its observer) - pure churn, since the id is set
 * from an immutable String and only ever read back as one. Storing the reference removes that per-response String.
 */
public class RequestId implements Reusable<RequestId> {

    private String requestId = "";

    @Override
    public void clear() {
        requestId = "";
    }

    @Override
    public void copyFrom(RequestId source) {
        this.requestId = source.requestId;
    }

    @Override
    public void copyFrom(Reusable<RequestId> source) {
        this.copyFrom(source.value());
    }

    @Override
    public RequestId value() {
        return this;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId == null ? "" : requestId;
    }
}
