package io.github.wadiobao.sqloptz.api.explain;

import java.time.Duration;
import java.util.Objects;

/**
 * Configuration for asynchronous {@code EXPLAIN (FORMAT JSON)} analysis.
 *
 * <p>All bounds exist to guarantee that explain analysis never adds load to PostgreSQL or blocks
 * application queries. {@code EXPLAIN ANALYZE} is never used.
 *
 * @param enabled          master switch for async explain analysis
 * @param maxConcurrency   maximum number of concurrent {@code EXPLAIN} queries permitted
 * @param sampleRate       probability in {@code [0.0, 1.0]} that an eligible query is sampled
 * @param maxPerMinute     maximum number of {@code EXPLAIN} queries allowed per rolling minute
 * @param dedupeTtl        how long a statement fingerprint is suppressed after being explained
 * @param minRowsThreshold minimum estimated {@code Plan Rows} required before flagging a
 *                         {@code Seq Scan} (avoids noise on small lookup tables)
 * @param statementTimeout maximum time a single {@code EXPLAIN} command may run on PostgreSQL
 * @since 0.1.0
 */
public record ExplainConfig(
        boolean enabled,
        int maxConcurrency,
        double sampleRate,
        int maxPerMinute,
        Duration dedupeTtl,
        long minRowsThreshold,
        Duration statementTimeout) {

    public ExplainConfig {
        if (maxConcurrency < 1) {
            throw new IllegalArgumentException("maxConcurrency must be >= 1");
        }
        if (Double.isNaN(sampleRate) || sampleRate < 0.0 || sampleRate > 1.0) {
            throw new IllegalArgumentException("sampleRate must be in [0.0, 1.0]");
        }
        if (maxPerMinute < 1) {
            throw new IllegalArgumentException("maxPerMinute must be >= 1");
        }
        Objects.requireNonNull(dedupeTtl, "dedupeTtl");
        if (dedupeTtl.isNegative()) {
            throw new IllegalArgumentException("dedupeTtl must not be negative");
        }
        if (minRowsThreshold < 0) {
            throw new IllegalArgumentException("minRowsThreshold must be >= 0");
        }
        Objects.requireNonNull(statementTimeout, "statementTimeout");
        if (statementTimeout.isNegative() || statementTimeout.isZero()) {
            throw new IllegalArgumentException("statementTimeout must be > 0");
        }
    }

    /**
     * Returns conservative defaults suitable for production workloads (disabled until opted in).
     */
    public static ExplainConfig defaults() {
        return new ExplainConfig(
                false,
                2,
                0.10,
                30,
                Duration.ofMinutes(10),
                1_000L,
                Duration.ofMillis(500));
    }
}
