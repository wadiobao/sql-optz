package io.github.wadiobao.sqloptz.api.explain;

/**
 * Lightweight callback for recording asynchronous {@code EXPLAIN} outcomes without coupling
 * {@code jdbc-proxy} directly to a specific metrics library.
 *
 * @since 0.1.0
 */
@FunctionalInterface
public interface ExplainMetrics {

    /** Shared no-op implementation. */
    ExplainMetrics NOOP = result -> {
    };

    /** Outcome of an async explain submission or execution. */
    enum Result {
        SUBMITTED,
        DROPPED_DEDUPE,
        DROPPED_SAMPLE,
        DROPPED_RATE_LIMIT,
        DROPPED_BUSY,
        SKIPPED_PARAMETERIZED,
        SEQ_SCAN,
        OK,
        ERROR
    }

    /**
     * Records a single explain lifecycle event.
     *
     * @param result event outcome; never {@code null}
     */
    void record(Result result);
}
