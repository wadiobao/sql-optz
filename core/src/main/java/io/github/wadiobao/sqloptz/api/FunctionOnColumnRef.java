package io.github.wadiobao.sqloptz.api;

import java.util.Objects;

/**
 * A function applied to a column inside a {@code WHERE} or {@code JOIN ON} predicate
 * (for example {@code LOWER(email) = ?} or {@code DATE_TRUNC('day', created_at) >= ?}).
 *
 * <p>Contains identifier and function metadata only; never contains literal values from the SQL
 * text (arguments are normalised out when building {@code normalizedExpression} except for the
 * function name and column name).
 *
 * @param table                resolved table name if qualified or alias-resolved, or {@code null}
 * @param column               normalised lowercase column name; never {@code null}
 * @param functionName         normalised lowercase function name; never {@code null}
 * @param normalizedExpression normalised expression signature (for example {@code lower(email)})
 *                             used to match PostgreSQL functional/expression indexes; never {@code null}
 * @since 0.1.0
 */
public record FunctionOnColumnRef(
        String table,
        String column,
        String functionName,
        String normalizedExpression) {

    public FunctionOnColumnRef {
        Objects.requireNonNull(column, "column");
        Objects.requireNonNull(functionName, "functionName");
        Objects.requireNonNull(normalizedExpression, "normalizedExpression");
    }
}
