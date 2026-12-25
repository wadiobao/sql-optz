package io.github.wadiobao.sqloptz.api;

import java.util.Map;
import java.util.Set;

/**
 * Lightweight, literal-free hints about bound {@link java.sql.PreparedStatement} parameters.
 *
 * <p>This allows lint rules such as {@code LINT_LEADING_WILDCARD} and {@code LINT_LARGE_OFFSET}
 * to inspect parameterised queries ({@code WHERE email LIKE ?}, {@code LIMIT ? OFFSET ?}) without
 * ever retaining sensitive string literals in memory or logs.
 *
 * @param leadingWildcardParamIndexes 1-based JDBC parameter indexes whose bound string value
 *                                    starts with {@code %}; never {@code null}, unmodifiable
 * @param numericParamValues          1-based JDBC parameter indexes bound to integer/long values
 *                                    (used for {@code OFFSET ?}); never {@code null}, unmodifiable
 * @since 0.1.0
 */
public record ParamHints(
        Set<Integer> leadingWildcardParamIndexes,
        Map<Integer, Long> numericParamValues) {

    /** Shared empty instance for statements without bound parameter hints. */
    public static final ParamHints EMPTY = new ParamHints(Set.of(), Map.of());

    public ParamHints {
        leadingWildcardParamIndexes = Set.copyOf(leadingWildcardParamIndexes);
        numericParamValues = Map.copyOf(numericParamValues);
    }

    /**
     * Tells whether the bound string at 1-based {@code paramIndex} started with {@code %}.
     *
     * @param paramIndex 1-based JDBC parameter index
     * @return {@code true} if the parameter is a leading-wildcard pattern
     */
    public boolean isLeadingWildcard(int paramIndex) {
        return leadingWildcardParamIndexes.contains(paramIndex);
    }

    /**
     * Returns the numeric value bound at 1-based {@code paramIndex}, or {@code null} if not numeric.
     *
     * @param paramIndex 1-based JDBC parameter index
     * @return bound numeric value, or {@code null}
     */
    public Long numericValue(int paramIndex) {
        return numericParamValues.get(paramIndex);
    }
}
