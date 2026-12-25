package io.github.wadiobao.sqloptz.api;

/**
 * Lightweight callback for recording statement evaluation outcomes ({@code allowed} vs
 * {@code blocked}) without coupling {@link io.github.wadiobao.sqloptz.engine.RuleEngine} to a
 * specific metrics library.
 *
 * @since 0.1.0
 */
@FunctionalInterface
public interface EvaluationMetrics {

    /** Shared no-op implementation. */
    EvaluationMetrics NOOP = allowed -> {
    };

    /**
     * Records whether an evaluated statement was allowed or blocked.
     *
     * @param allowed {@code true} if allowed, {@code false} if blocked
     */
    void recordEvaluation(boolean allowed);
}
