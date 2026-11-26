package io.github.wadiobao.sqloptz.api;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable summary of one parsed SQL statement.
 *
 * <p>Instances are safe to share between threads. They contain no literal values from the
 * original SQL text.
 *
 * <p>The flags {@link #hasWhere()}, {@link #hasLimit()}, {@link #selectsAllColumns()},
 * {@link #hasLeadingWildcardLike()}, {@link #hasUnsafeWrite()} and {@link #maxOffset()} are
 * computed for the statement kinds they make sense for, and are {@code false} / {@code null} for
 * all others.
 *
 * @param kind                   the category of the outermost statement; never {@code null}
 * @param tables                 names of the tables the statement refers to, as reported by the
 *                               parser (best effort, not normalised); never {@code null};
 *                               unmodifiable
 * @param columns                column references extracted from the statement (best effort,
 *                               excluding CTE-qualified columns); never {@code null}; unmodifiable
 * @param functionsOnColumns     function-wrapped column references appearing in {@code WHERE} or
 *                               {@code JOIN ON} predicates; never {@code null}; unmodifiable
 * @param hasWhere               {@code true} if a {@code SELECT}, {@code UPDATE} or {@code DELETE}
 *                               has a {@code WHERE} clause
 * @param hasLimit               {@code true} if a plain {@code SELECT} has a row limit clause
 * @param selectsAllColumns      {@code true} if any {@code SELECT} list in the statement contains
 *                               a wildcard such as {@code *} or {@code t.*}
 * @param hasLeadingWildcardLike {@code true} if the statement contains a {@code LIKE}/{@code ILIKE}
 *                               expression whose pattern starts with {@code %}
 * @param likeParamIndexes       1-based JDBC parameter indexes ({@code ?}) used as the pattern of
 *                               a {@code LIKE}/{@code ILIKE} expression; never {@code null}
 * @param hasUnsafeWrite         {@code true} if any {@code UPDATE} or {@code DELETE} in the
 *                               statement (including inside a {@code WITH} CTE) has no
 *                               {@code WHERE} clause or uses an always-true predicate such as
 *                               {@code WHERE 1 = 1} or {@code WHERE true}
 * @param maxOffset              the largest numeric literal {@code OFFSET} found in the statement,
 *                               or {@code null} if none was found
 * @param offsetParamIndexes     1-based JDBC parameter indexes ({@code ?}) used as an
 *                               {@code OFFSET} value; never {@code null}
 * @param effects                what the statement may do, including inside nested parts such as a
 *                               {@code WITH} clause; never {@code null}
 * @since 0.1.0
 */
public record StatementInfo(
        StatementKind kind,
        Set<String> tables,
        Set<ColumnRef> columns,
        Set<FunctionOnColumnRef> functionsOnColumns,
        boolean hasWhere,
        boolean hasLimit,
        boolean selectsAllColumns,
        boolean hasLeadingWildcardLike,
        Set<Integer> likeParamIndexes,
        boolean hasUnsafeWrite,
        Long maxOffset,
        Set<Integer> offsetParamIndexes,
        Effects effects) {

    /**
     * Creates a summary, making defensive copies of all collection fields.
     */
    public StatementInfo {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(effects, "effects");
        tables = Set.copyOf(tables);
        columns = Set.copyOf(columns);
        functionsOnColumns = Set.copyOf(functionsOnColumns);
        likeParamIndexes = Set.copyOf(likeParamIndexes);
        offsetParamIndexes = Set.copyOf(offsetParamIndexes);
    }

    /**
     * Convenience constructor when column references and lint metrics are not populated.
     */
    public StatementInfo(
            StatementKind kind,
            Set<String> tables,
            boolean hasWhere,
            boolean hasLimit,
            boolean selectsAllColumns,
            Effects effects) {
        this(kind, tables, Set.of(), Set.of(), hasWhere, hasLimit, selectsAllColumns,
                false, Set.of(), false, null, Set.of(), effects);
    }
}
