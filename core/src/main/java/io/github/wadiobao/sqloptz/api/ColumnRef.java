package io.github.wadiobao.sqloptz.api;

import java.util.Objects;

/**
 * A column reference extracted from a parsed SQL statement.
 *
 * <p>Instances are immutable and contain identifier names only, never literal values from the SQL
 * text.
 *
 * @param table  the resolved table name if the column was qualified (or resolved through a table
 *               alias), or {@code null} if unqualified
 * @param column the column name; never {@code null}
 * @since 0.1.0
 */
public record ColumnRef(String table, String column) {

    /**
     * Creates a column reference.
     *
     * @throws NullPointerException if {@code column} is {@code null}
     */
    public ColumnRef {
        Objects.requireNonNull(column, "column");
    }
}
