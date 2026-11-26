package io.github.wadiobao.sqloptz.rule.lint;

import io.github.wadiobao.sqloptz.api.ParamHints;
import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;

/**
 * Advises against deep pagination using a large {@code OFFSET}, supporting both literal offsets
 * and bound {@link java.sql.PreparedStatement} parameters via {@link ParamHints}.
 *
 * <p>PostgreSQL must still scan and discard all skipped rows before returning the requested page,
 * causing latency and I/O to grow linearly with the offset value.
 *
 * @since 0.1.0
 */
public final class LargeOffsetRule implements SqlRule {

    /** Default maximum {@code OFFSET} allowed before reporting a warning. */
    public static final long DEFAULT_MAX_OFFSET = 1000L;

    private final long maxOffset;

    /**
     * Creates a rule with the {@link #DEFAULT_MAX_OFFSET} threshold ({@value #DEFAULT_MAX_OFFSET}).
     */
    public LargeOffsetRule() {
        this(DEFAULT_MAX_OFFSET);
    }

    /**
     * Creates a rule that reports whenever an {@code OFFSET} exceeds {@code maxOffset}.
     *
     * @param maxOffset maximum allowed offset; must be {@code >= 0}
     * @throws IllegalArgumentException if {@code maxOffset < 0}
     */
    public LargeOffsetRule(long maxOffset) {
        if (maxOffset < 0) {
            throw new IllegalArgumentException("maxOffset must be >= 0");
        }
        this.maxOffset = maxOffset;
    }

    /**
     * Returns the configured offset threshold.
     *
     * @return the maximum offset allowed without a finding
     */
    public long maxOffset() {
        return maxOffset;
    }

    @Override
    public String id() {
        return "LINT_LARGE_OFFSET";
    }

    @Override
    public RuleCategory category() {
        return RuleCategory.LINT;
    }

    @Override
    public int order() {
        return 120;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        ParamHints hints = context.paramHints();
        for (StatementInfo statement : context.info().statements()) {
            boolean exceeded = statement.maxOffset() != null && statement.maxOffset() > maxOffset;
            if (!exceeded && !statement.offsetParamIndexes().isEmpty()) {
                for (Integer idx : statement.offsetParamIndexes()) {
                    Long bound = hints.numericValue(idx);
                    if (bound != null && bound > maxOffset) {
                        exceeded = true;
                        break;
                    }
                }
            }
            if (exceeded) {
                return RuleResult.report(
                        Severity.WARN,
                        "OFFSET exceeds the recommended threshold of " + maxOffset + " rows",
                        "Use keyset (cursor-based) pagination instead of a large OFFSET");
            }
        }
        return RuleResult.pass();
    }
}
