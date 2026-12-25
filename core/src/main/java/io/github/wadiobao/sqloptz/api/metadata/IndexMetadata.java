package io.github.wadiobao.sqloptz.api.metadata;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable metadata for a single database index.
 *
 * <p>{@link #columns()} preserves the exact index key column order so rules can evaluate B-tree
 * leftmost-prefix eligibility. {@link #expressions()} holds normalised functional index
 * expressions (for example {@code lower(email)}) so rules do not raise false positives when an
 * expression index already covers a predicate.
 *
 * @param name        index name; never {@code null}
 * @param accessMethod index access method (for example {@code btree}, {@code gin}, {@code hash});
 *                    never {@code null}
 * @param columns     ordered key column names (normalised lowercase); never {@code null}, unmodifiable
 * @param expressions normalised functional index expressions (lowercase, whitespace-collapsed);
 *                    never {@code null}, unmodifiable
 * @param unique      {@code true} if the index enforces uniqueness
 * @param primaryKey  {@code true} if the index backs the primary key
 * @since 0.1.0
 */
public record IndexMetadata(
        String name,
        String accessMethod,
        List<String> columns,
        Set<String> expressions,
        boolean unique,
        boolean primaryKey) {

    public IndexMetadata {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(accessMethod, "accessMethod");
        accessMethod = accessMethod.toLowerCase(Locale.ROOT);
        columns = List.copyOf(columns);
        expressions = Set.copyOf(expressions);
    }

    /**
     * Tells whether this index is a B-tree index whose leading key column matches {@code column}.
     *
     * @param normalizedColumn lowercase column name; never {@code null}
     * @return {@code true} if {@code column} is the leftmost column of a B-tree index
     */
    public boolean isBtreeLeadingColumn(String normalizedColumn) {
        return "btree".equals(accessMethod)
                && !columns.isEmpty()
                && columns.get(0).equals(normalizedColumn);
    }

    /**
     * Tells whether this index covers the given normalised expression (for example {@code lower(email)}).
     *
     * @param normalizedExpression lowercase, whitespace-collapsed expression; never {@code null}
     * @return {@code true} if the index defines this expression
     */
    public boolean coversExpression(String normalizedExpression) {
        return expressions.contains(normalizedExpression);
    }
}
