package io.github.wadiobao.sqloptz.rule.guard;

import io.github.wadiobao.sqloptz.api.ColumnRef;
import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Restricts statements to an explicit allow-list of tables and, optionally, per-table columns.
 *
 * <p>This is a fail-closed {@link RuleCategory#GUARD} rule: when running in {@link Mode#ENFORCE},
 * statements referencing any table outside the allow-list, any disallowed column on a restricted
 * table, or a wildcard ({@code SELECT *}) on a restricted table are blocked.
 *
 * <h2>Identifier normalisation</h2>
 * Table and column names are matched case-insensitively after stripping surrounding double quotes
 * on each dot-separated part (for example, {@code "Public"."Users"} matches {@code public.users}).
 * Schema-qualified names must match the configured allow-list entry explicitly so that a query
 * cannot switch schemas (for example {@code pg_catalog.users}) to bypass an unqualified entry.
 *
 * @since 0.1.0
 */
public final class TableColumnAllowlistRule implements SqlRule {

    private static final int MAX_NAME_LENGTH = 40;

    private final Set<String> allowedTables;
    private final Map<String, Set<String>> allowedColumnsByTable;

    private TableColumnAllowlistRule(Set<String> allowedTables, Map<String, Set<String>> allowedColumnsByTable) {
        this.allowedTables = Set.copyOf(allowedTables);
        Map<String, Set<String>> copy = new HashMap<>();
        for (Map.Entry<String, Set<String>> entry : allowedColumnsByTable.entrySet()) {
            copy.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        this.allowedColumnsByTable = Map.copyOf(copy);
    }

    /**
     * Creates a new builder for configuring allowed tables and optional column allow-lists.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Convenience factory allowing the given tables with no column-level restrictions.
     *
     * @param tables allowed table names; never {@code null}
     * @return a configured rule
     */
    public static TableColumnAllowlistRule allowTables(String... tables) {
        Objects.requireNonNull(tables, "tables");
        Builder builder = builder();
        for (String table : tables) {
            builder.allowTable(table);
        }
        return builder.build();
    }

    @Override
    public String id() {
        return "GUARD_TABLE_COLUMN_ALLOWLIST";
    }

    @Override
    public RuleCategory category() {
        return RuleCategory.GUARD;
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        for (StatementInfo statement : context.info().statements()) {
            RuleResult result = checkStatement(statement);
            if (result != RuleResult.PASS) {
                return result;
            }
        }
        return RuleResult.pass();
    }

    private RuleResult checkStatement(StatementInfo statement) {
        Set<String> referencedTables = new HashSet<>();
        for (String rawTable : statement.tables()) {
            String normalized = normalizeIdentifier(rawTable);
            if (!allowedTables.contains(normalized)) {
                return RuleResult.block(
                        "table is not on the allow-list: " + sanitizeForMessage(normalized),
                        "Only access tables configured in the allow-list");
            }
            referencedTables.add(normalized);
        }

        Set<String> restrictedTables = new HashSet<>();
        for (String table : referencedTables) {
            if (allowedColumnsByTable.containsKey(table)) {
                restrictedTables.add(table);
            }
        }
        if (restrictedTables.isEmpty()) {
            return RuleResult.pass();
        }

        if (statement.selectsAllColumns()) {
            return RuleResult.block(
                    "wildcard column selection (*) is not permitted when column allow-listing is active",
                    "Explicitly list only the allowed columns");
        }

        for (ColumnRef ref : statement.columns()) {
            String normalizedColumn = normalizeIdentifier(ref.column());
            if (ref.table() != null) {
                String normalizedTable = normalizeIdentifier(ref.table());
                Set<String> allowedCols = allowedColumnsByTable.get(normalizedTable);
                if (allowedCols != null && !allowedCols.contains(normalizedColumn)) {
                    return RuleResult.block(
                            "column is not on the allow-list for table " + sanitizeForMessage(normalizedTable)
                                    + ": " + sanitizeForMessage(normalizedColumn),
                            "Only reference columns configured in the allow-list for this table");
                }
            } else if (referencedTables.size() == 1) {
                String singleTable = referencedTables.iterator().next();
                Set<String> allowedCols = allowedColumnsByTable.get(singleTable);
                if (allowedCols != null && !allowedCols.contains(normalizedColumn)) {
                    return RuleResult.block(
                            "column is not on the allow-list for table " + sanitizeForMessage(singleTable)
                                    + ": " + sanitizeForMessage(normalizedColumn),
                            "Only reference columns configured in the allow-list for this table");
                }
            } else {
                // Multiple tables are referenced and at least one has a column allow-list.
                // Fail-closed unless every restricted table allows this column, preventing
                // an unqualified reference from bypassing a restricted table's column allow-list.
                for (String restricted : restrictedTables) {
                    Set<String> allowedCols = allowedColumnsByTable.get(restricted);
                    if (!allowedCols.contains(normalizedColumn)) {
                        return RuleResult.block(
                                "unqualified column is not permitted across restricted tables: "
                                        + sanitizeForMessage(normalizedColumn),
                                "Qualify column names with their table name or alias and use only allowed columns");
                    }
                }
            }
        }

        return RuleResult.pass();
    }

    /**
     * Quote-aware identifier normalisation: splits on dots outside double quotes, unescapes
     * SQL doubled quotes ({@code "" -> "}), and lowercases each segment.
     */
    public static String normalizeIdentifier(String identifier) {
        String s = identifier.trim();
        StringBuilder out = new StringBuilder(s.length());
        StringBuilder segment = new StringBuilder();
        boolean inQuote = false;
        boolean firstSegment = true;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuote) {
                if (c == '"') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
                        segment.append('"');
                        i++;
                    } else {
                        inQuote = false;
                    }
                } else {
                    segment.append(c);
                }
            } else if (c == '"') {
                inQuote = true;
            } else if (c == '.') {
                if (!firstSegment) {
                    out.append('.');
                }
                out.append(segment.toString().trim().toLowerCase(Locale.ROOT));
                segment.setLength(0);
                firstSegment = false;
            } else {
                segment.append(c);
            }
        }
        if (!firstSegment) {
            out.append('.');
        }
        out.append(segment.toString().trim().toLowerCase(Locale.ROOT));
        return out.toString();
    }

    private static String sanitizeForMessage(String name) {
        return name.length() > MAX_NAME_LENGTH ? name.substring(0, MAX_NAME_LENGTH) + "..." : name;
    }

    /**
     * Builder for {@link TableColumnAllowlistRule}.
     */
    public static final class Builder {

        private final Set<String> allowedTables = new HashSet<>();
        private final Map<String, Set<String>> allowedColumnsByTable = new HashMap<>();

        private Builder() {
        }

        /**
         * Allows access to the given table with no column-level restriction.
         *
         * @param table table name (optionally schema-qualified); never {@code null} or blank
         * @return this builder
         */
        public Builder allowTable(String table) {
            String normalized = requireValidName(table, "table");
            allowedTables.add(normalized);
            return this;
        }

        /**
         * Allows access to the given table, restricted strictly to the specified columns.
         *
         * @param table   table name (optionally schema-qualified); never {@code null} or blank
         * @param columns allowed column names for this table; never {@code null}
         * @return this builder
         */
        public Builder allowTable(String table, String... columns) {
            Objects.requireNonNull(columns, "columns");
            return allowTable(table, Set.of(columns));
        }

        /**
         * Allows access to the given table, restricted strictly to the specified columns.
         *
         * @param table   table name (optionally schema-qualified); never {@code null} or blank
         * @param columns allowed column names for this table; never {@code null}
         * @return this builder
         */
        public Builder allowTable(String table, Collection<String> columns) {
            String normalizedTable = requireValidName(table, "table");
            Objects.requireNonNull(columns, "columns");
            allowedTables.add(normalizedTable);
            Set<String> normalizedCols = allowedColumnsByTable.computeIfAbsent(normalizedTable, k -> new HashSet<>());
            for (String col : columns) {
                normalizedCols.add(requireValidName(col, "column"));
            }
            return this;
        }

        /**
         * Allows access to all given tables with no column-level restriction.
         *
         * @param tables allowed table names; never {@code null}
         * @return this builder
         */
        public Builder allowTables(Collection<String> tables) {
            Objects.requireNonNull(tables, "tables");
            for (String table : tables) {
                allowTable(table);
            }
            return this;
        }

        /**
         * Builds an immutable {@link TableColumnAllowlistRule}.
         *
         * @return the rule
         */
        public TableColumnAllowlistRule build() {
            return new TableColumnAllowlistRule(allowedTables, allowedColumnsByTable);
        }

        private static String requireValidName(String raw, String label) {
            Objects.requireNonNull(raw, label);
            if (raw.isBlank()) {
                throw new IllegalArgumentException(label + " must not be blank");
            }
            return normalizeIdentifier(raw);
        }
    }
}
