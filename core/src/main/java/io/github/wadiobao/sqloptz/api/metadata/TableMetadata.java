package io.github.wadiobao.sqloptz.api.metadata;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable metadata for a database table, including its columns (in schema definition order) and
 * indexes.
 *
 * @param schema      normalised lowercase schema name; never {@code null}
 * @param tableName   normalised lowercase table name; never {@code null}
 * @param columns     columns keyed by normalised lowercase column name; never {@code null}, unmodifiable
 * @param columnOrder column names in database definition order ({@code pg_attribute.attnum});
 *                    never {@code null}, unmodifiable
 * @param indexes     indexes defined on this table; never {@code null}, unmodifiable
 * @since 0.1.0
 */
public record TableMetadata(
        String schema,
        String tableName,
        Map<String, ColumnMetadata> columns,
        List<String> columnOrder,
        List<IndexMetadata> indexes) {

    public TableMetadata {
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(tableName, "tableName");
        columns = Map.copyOf(columns);
        columnOrder = List.copyOf(columnOrder);
        indexes = List.copyOf(indexes);
    }

    /**
     * Convenience constructor when explicit column ordering is not supplied (preserves iteration
     * order of {@code columns.keySet()}).
     */
    public TableMetadata(
            String schema,
            String tableName,
            Map<String, ColumnMetadata> columns,
            List<IndexMetadata> indexes) {
        this(schema, tableName, columns, new ArrayList<>(columns.keySet()), indexes);
    }

    /**
     * Tells whether {@code column} is the leading column of at least one B-tree index on this table.
     *
     * @param column column name (case-insensitive)
     * @return {@code true} if a B-tree index leads with {@code column}
     */
    public boolean hasBtreeLeadingIndex(String column) {
        if (column == null) {
            return false;
        }
        String norm = column.toLowerCase(Locale.ROOT);
        for (IndexMetadata index : indexes) {
            if (index.isBtreeLeadingColumn(norm)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tells whether any index on this table covers the given normalised expression.
     *
     * @param normalizedExpression lowercase, whitespace-collapsed expression
     * @return {@code true} if a functional/expression index matches
     */
    public boolean hasExpressionIndex(String normalizedExpression) {
        if (normalizedExpression == null) {
            return false;
        }
        for (IndexMetadata index : indexes) {
            if (index.coversExpression(normalizedExpression)) {
                return true;
            }
        }
        return false;
    }
}
