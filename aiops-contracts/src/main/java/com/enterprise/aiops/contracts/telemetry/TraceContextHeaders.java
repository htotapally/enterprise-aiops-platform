// TraceContextHeaders.java
package com.enterprise.aiops.contracts.telemetry;

public final class TraceContextHeaders {
    public static final String TRACEPARENT = "traceparent";
    public static final String TRACESTATE = "tracestate";
    public static final String BAGGAGE = "baggage";
    public static final String LANGFUSE_TRACE_ID = "X-Langfuse-Trace-Id";

    private TraceContextHeaders() {}
}
