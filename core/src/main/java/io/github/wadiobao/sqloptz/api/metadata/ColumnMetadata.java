package io.github.wadiobao.sqloptz.api.metadata;

import java.util.Objects;

/**
 * Immutable metadata for a single table column.
 *
 * @param name     normalised lowercase column name; never {@code null}
 * @param dataType database type name (for example {@code integer}, {@code text}); never {@code null}
 * @param nullable {@code true} if the column accepts {@code NULL}
 * @since 0.1.0
 */
public record ColumnMetadata(String name, String dataType, boolean nullable) {

    public ColumnMetadata {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(dataType, "dataType");
    }
}
