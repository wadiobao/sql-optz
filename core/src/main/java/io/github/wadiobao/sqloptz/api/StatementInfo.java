package io.github.wadiobao.sqloptz.api;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable summary of one parsed SQL statement.
 *
 * <p>Instances are safe to share between threads. They contain no literal values from the
 * original SQL text.
 *
 * @param kind                   the category of the outermost statement; never {@code null}
 * @param tables                 names of all tables the statement refers to; never {@code null}
 * @param modifiedTables         names of tables targeted by non-append mutations ({@code UPDATE},
 *                               {@code DELETE}, {@code TRUNCATE}, {@code MERGE}, {@code DROP},
 *                               {@code ALTER}), including inside {@code WITH} CTEs; excludes
 *                               {@code INSERT} targets; never {@code null}
 * @param columns                column references extracted from the statement; never {@code null}
 * @param functionsOnColumns     function-wrapped column references in {@code WHERE}/{@code JOIN ON}
 * @param hasWhere               {@code true} if a {@code SELECT}, {@code UPDATE} or {@code DELETE}
 *                               has a {@code WHERE} clause
 * @param hasLimit               {@code true} if a plain {@code SELECT} has a row limit clause
 * @param selectsAllColumns      {@code true} if any {@code SELECT} list contains {@code *} / {@code t.*}
 * @param hasLeadingWildcardLike {@code true} if a {@code LIKE}/{@code ILIKE} pattern starts with {@code %}
 * @param likeParamIndexes       1-based JDBC parameter indexes used as {@code LIKE}/{@code ILIKE} patterns
 * @param hasUnsafeWrite         {@code true} if an {@code UPDATE}/{@code DELETE} lacks an effective {@code WHERE}
 * @param maxOffset              largest literal {@code OFFSET} found, or {@code null}
 * @param offsetParamIndexes     1-based JDBC parameter indexes used as {@code OFFSET} values
 * @param effects                what the statement may do, including inside nested parts; never {@code null}
 * @since 0.1.0
 */
public record StatementInfo(
        StatementKind kind,
        Set<String> tables,
        Set<String> modifiedTables,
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

    public StatementInfo {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(effects, "effects");
        tables = Set.copyOf(tables);
        modifiedTables = Set.copyOf(modifiedTables);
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
        this(kind, tables, Set.of(), Set.of(), Set.of(), hasWhere, hasLimit, selectsAllColumns,
                false, Set.of(), false, null, Set.of(), effects);
    }
}
