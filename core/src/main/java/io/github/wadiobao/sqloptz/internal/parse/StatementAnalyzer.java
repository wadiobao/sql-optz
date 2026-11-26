package io.github.wadiobao.sqloptz.internal.parse;

import io.github.wadiobao.sqloptz.api.ColumnRef;
import io.github.wadiobao.sqloptz.api.Effects;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import io.github.wadiobao.sqloptz.api.StatementKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.arithmetic.Concat;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.StatementFeatures;
import net.sf.jsqlparser.statement.StmtFeature;
import net.sf.jsqlparser.statement.UnsupportedStatement;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.drop.Drop;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.Offset;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.statement.truncate.Truncate;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import net.sf.jsqlparser.util.TablesNamesFinder;

final class StatementAnalyzer {

    private final Predicate<String> pure;

    StatementAnalyzer(Set<String> pureFunctions) {
        this.pure = name -> pureFunctions.contains(name.toLowerCase(Locale.ROOT));
    }

    StatementInfo analyze(Statement s) {
        StatementKind kind = kindOf(s);
        boolean hasWhere = false;
        boolean hasLimit = false;

        if (s instanceof PlainSelect ps) {
            hasWhere = ps.getWhere() != null;
            hasLimit = ps.getLimit() != null || ps.getFetch() != null;
        } else if (s instanceof Update u) {
            hasWhere = u.getWhere() != null;
        } else if (s instanceof Delete d) {
            hasWhere = d.getWhere() != null;
        }

        Metrics metrics = inspect(s);
        return new StatementInfo(
                kind,
                metrics.tables,
                metrics.columns,
                hasWhere,
                hasLimit,
                metrics.selectsAllColumns,
                metrics.hasLeadingWildcardLike,
                metrics.maxOffset,
                effectsOf(s));
    }

    /**
     * Asks the parser what the statement may do. If the analysis itself fails, the answer is the
     * most pessimistic one, so a guard blocks rather than lets the statement through.
     */
    private Effects effectsOf(Statement s) {
        try {
            StatementFeatures f = s.getFeatures(pure);
            Set<String> unresolved = f.getUnresolvedReferences() == null
                    ? Set.of() : new HashSet<>(f.getUnresolvedReferences());
            return new Effects(
                    f.may(StmtFeature.READS_DATA),
                    f.returnsResultSet(),
                    f.mayModifyData(),
                    f.may(StmtFeature.MODIFIES_SCHEMA),
                    f.may(StmtFeature.MODIFIES_SESSION),
                    f.may(StmtFeature.MODIFIES_TRANSACTION),
                    f.isOpaque(),
                    unresolved);
        } catch (RuntimeException | StackOverflowError e) {
            return Effects.UNKNOWN;
        }
    }

    private StatementKind kindOf(Statement s) {
        if (s instanceof UnsupportedStatement) {
            return StatementKind.UNKNOWN;
        }
        if (s instanceof Select) {
            return StatementKind.SELECT;
        }
        if (s instanceof Insert) {
            return StatementKind.INSERT;
        }
        if (s instanceof Update) {
            return StatementKind.UPDATE;
        }
        if (s instanceof Delete) {
            return StatementKind.DELETE;
        }
        if (s instanceof Merge) {
            return StatementKind.MERGE;
        }
        if (s instanceof CreateTable || s instanceof Drop || s instanceof Alter || s instanceof Truncate) {
            return StatementKind.DDL;
        }
        return StatementKind.OTHER;
    }

    private Metrics inspect(Statement s) {
        if (s instanceof UnsupportedStatement) {
            return Metrics.EMPTY;
        }
        try {
            StatementMetricsVisitor visitor = new StatementMetricsVisitor();
            Set<String> tables = visitor.getTables(s);
            return visitor.toMetrics(tables);
        } catch (RuntimeException | StackOverflowError e) {
            return Metrics.EMPTY;
        }
    }

    private record Metrics(
            Set<String> tables,
            Set<ColumnRef> columns,
            boolean selectsAllColumns,
            boolean hasLeadingWildcardLike,
            Long maxOffset) {
        static final Metrics EMPTY = new Metrics(Set.of(), Set.of(), false, false, null);
    }

    /**
     * Single-pass AST visitor extending {@link TablesNamesFinder} to collect table names, aliases,
     * column references, wildcard projections, leading-wildcard LIKE patterns, and OFFSET values.
     */
    private static final class StatementMetricsVisitor extends TablesNamesFinder<Void> {

        private final Set<String> cteNames = new HashSet<>();
        private final Map<String, String> aliasToTable = new HashMap<>();
        private final List<RawColumn> rawColumns = new ArrayList<>();
        private boolean selectsAllColumns;
        private boolean hasLeadingWildcardLike;
        private Long maxOffset;

        private record RawColumn(String qualifier, String column) {
        }

        @Override
        public <S> Void visit(WithItem<?> withItem, S context) {
            if (withItem.getAliasName() != null) {
                cteNames.add(normalize(withItem.getAliasName()));
            }
            return super.visit(withItem, context);
        }

        @Override
        public <S> Void visit(Table table, S context) {
            String fullName = table.getFullyQualifiedName();
            if (fullName != null && !fullName.isBlank()) {
                String normalizedName = normalize(fullName);
                if (!cteNames.contains(normalizedName) && table.getAlias() != null
                        && table.getAlias().getName() != null) {
                    aliasToTable.put(normalize(table.getAlias().getName()), fullName);
                }
            }
            return super.visit(table, context);
        }

        @Override
        public <S> Void visit(PlainSelect plainSelect, S context) {
            if (plainSelect.getSelectItems() != null) {
                for (SelectItem<?> item : plainSelect.getSelectItems()) {
                    if (item != null && item.getExpression() instanceof AllColumns) {
                        selectsAllColumns = true;
                    }
                }
            }
            recordOffset(plainSelect.getOffset());
            recordLimitOffset(plainSelect.getLimit());
            return super.visit(plainSelect, context);
        }

        @Override
        public <S> Void visit(SetOperationList setOpList, S context) {
            recordOffset(setOpList.getOffset());
            recordLimitOffset(setOpList.getLimit());
            return super.visit(setOpList, context);
        }

        @Override
        public <S> Void visit(Insert insert, S context) {
            if (insert.getColumns() != null && insert.getTable() != null) {
                String tableName = insert.getTable().getFullyQualifiedName();
                for (Column col : insert.getColumns()) {
                    if (col != null && col.getColumnName() != null) {
                        rawColumns.add(new RawColumn(tableName, col.getColumnName()));
                    }
                }
            }
            return super.visit(insert, context);
        }

        @Override
        public <S> Void visit(Update update, S context) {
            String targetTable = update.getTable() != null ? update.getTable().getFullyQualifiedName() : null;
            if (update.getUpdateSets() != null) {
                for (UpdateSet set : update.getUpdateSets()) {
                    if (set.getColumns() != null) {
                        for (Column col : set.getColumns()) {
                            if (col != null && col.getColumnName() != null) {
                                String qualifier = col.getTable() != null && col.getTable().getFullyQualifiedName() != null
                                        && !col.getTable().getFullyQualifiedName().isBlank()
                                        ? col.getTable().getFullyQualifiedName()
                                        : targetTable;
                                rawColumns.add(new RawColumn(qualifier, col.getColumnName()));
                            }
                        }
                    }
                }
            }
            return super.visit(update, context);
        }

        @Override
        public <S> Void visit(Column column, S context) {
            if (column.getColumnName() != null && !column.getColumnName().isBlank()) {
                String qualifier = column.getTable() != null ? column.getTable().getFullyQualifiedName() : null;
                if (qualifier != null && qualifier.isBlank()) {
                    qualifier = null;
                }
                rawColumns.add(new RawColumn(qualifier, column.getColumnName()));
            }
            return super.visit(column, context);
        }

        @Override
        public <S> Void visit(LikeExpression likeExpression, S context) {
            if (startsWithPercent(likeExpression.getRightExpression())) {
                hasLeadingWildcardLike = true;
            }
            return super.visit(likeExpression, context);
        }

        private void recordOffset(Offset offset) {
            if (offset == null) {
                return;
            }
            recordOffsetExpression(offset.getOffset());
        }

        private void recordLimitOffset(Limit limit) {
            if (limit == null) {
                return;
            }
            recordOffsetExpression(limit.getOffset());
        }

        private void recordOffsetExpression(Expression expr) {
            if (expr instanceof LongValue lv) {
                long value = lv.getValue();
                if (maxOffset == null || value > maxOffset) {
                    maxOffset = value;
                }
            }
        }

        private static boolean startsWithPercent(Expression expr) {
            if (expr == null) {
                return false;
            }
            if (expr instanceof StringValue sv) {
                String val = sv.getValue();
                return val != null && val.startsWith("%");
            }
            if (expr instanceof Concat concat) {
                return startsWithPercent(concat.getLeftExpression());
            }
            if (expr instanceof Function fn
                    && fn.getName() != null
                    && fn.getName().equalsIgnoreCase("concat")
                    && fn.getParameters() != null
                    && !fn.getParameters().isEmpty()) {
                return startsWithPercent(fn.getParameters().get(0));
            }
            return false;
        }

        private Metrics toMetrics(Set<String> tables) {
            Set<ColumnRef> resolved = new HashSet<>();
            for (RawColumn raw : rawColumns) {
                if (raw.qualifier == null) {
                    resolved.add(new ColumnRef(null, raw.column));
                    continue;
                }
                String normQualifier = normalize(raw.qualifier);
                if (cteNames.contains(normQualifier)) {
                    // References a CTE projection rather than a base table column directly.
                    continue;
                }
                String actualTable = aliasToTable.getOrDefault(normQualifier, raw.qualifier);
                resolved.add(new ColumnRef(actualTable, raw.column));
            }
            return new Metrics(tables, resolved, selectsAllColumns, hasLeadingWildcardLike, maxOffset);
        }

        private static String normalize(String identifier) {
            String trimmed = identifier.trim();
            if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                trimmed = trimmed.substring(1, trimmed.length() - 1);
            }
            return trimmed.toLowerCase(Locale.ROOT);
        }
    }
}
