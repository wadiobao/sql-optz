package io.github.wadiobao.sqloptz.internal.parse;

import io.github.wadiobao.sqloptz.api.ColumnRef;
import io.github.wadiobao.sqloptz.api.Effects;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import io.github.wadiobao.sqloptz.api.StatementKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.arithmetic.Concat;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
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
        if (kind == StatementKind.UNKNOWN) {
            return new StatementInfo(
                    StatementKind.UNKNOWN, Set.of(), Set.of(), false, false, false, false, false, null,
                    Effects.UNKNOWN);
        }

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
        if (metrics == null) {
            // Fail-closed: if AST inspection failed, mark statement as UNKNOWN so enforcing
            // GUARD rules block rather than letting an uninspected statement through.
            return new StatementInfo(
                    StatementKind.UNKNOWN, Set.of(), Set.of(), false, false, false, false, false, null,
                    Effects.UNKNOWN);
        }

        return new StatementInfo(
                kind,
                metrics.tables,
                metrics.columns,
                hasWhere,
                hasLimit,
                metrics.selectsAllColumns,
                metrics.hasLeadingWildcardLike,
                metrics.hasUnsafeWrite,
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
        try {
            StatementMetricsVisitor visitor = new StatementMetricsVisitor();
            Set<String> tables = visitor.getTables(s);
            return visitor.toMetrics(tables);
        } catch (RuntimeException | StackOverflowError e) {
            return null;
        }
    }

    private record Metrics(
            Set<String> tables,
            Set<ColumnRef> columns,
            boolean selectsAllColumns,
            boolean hasLeadingWildcardLike,
            boolean hasUnsafeWrite,
            Long maxOffset) {
    }

    /**
     * Single-pass AST visitor extending {@link TablesNamesFinder} with lexical alias scoping to
     * collect table names, column references, wildcard projections, leading-wildcard LIKE
     * patterns, unsafe writes (missing/tautological WHERE, including in CTEs), and OFFSET values.
     */
    private static final class StatementMetricsVisitor extends TablesNamesFinder<Void> {

        private final Set<String> cteNames = new HashSet<>();
        private final Deque<Scope> scopes = new ArrayDeque<>();
        private final Set<ColumnRef> resolvedColumns = new HashSet<>();
        private boolean selectsAllColumns;
        private boolean hasLeadingWildcardLike;
        private boolean hasUnsafeWrite;
        private Long maxOffset;

        private StatementMetricsVisitor() {
            scopes.push(new Scope());
        }

        private record RawColumn(String qualifier, String column) {
        }

        private static final class Scope {
            final Map<String, String> aliasToTable = new HashMap<>();
            final List<RawColumn> rawColumns = new ArrayList<>();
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
                    scopes.peek().aliasToTable.put(normalize(table.getAlias().getName()), fullName);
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

            scopes.push(new Scope());
            try {
                return super.visit(plainSelect, context);
            } finally {
                resolveAndPopScope();
            }
        }

        @Override
        public <S> Void visit(SetOperationList setOpList, S context) {
            recordOffset(setOpList.getOffset());
            recordLimitOffset(setOpList.getLimit());
            return super.visit(setOpList, context);
        }

        @Override
        public <S> Void visit(Insert insert, S context) {
            scopes.push(new Scope());
            try {
                if (insert.getColumns() != null && insert.getTable() != null) {
                    String tableName = insert.getTable().getFullyQualifiedName();
                    for (Column col : insert.getColumns()) {
                        if (col != null && col.getColumnName() != null) {
                            scopes.peek().rawColumns.add(new RawColumn(tableName, col.getColumnName()));
                        }
                    }
                }
                return super.visit(insert, context);
            } finally {
                resolveAndPopScope();
            }
        }

        @Override
        public <S> Void visit(Update update, S context) {
            if (update.getWhere() == null || isAlwaysTrue(update.getWhere())) {
                hasUnsafeWrite = true;
            }
            scopes.push(new Scope());
            try {
                String targetTable = update.getTable() != null ? update.getTable().getFullyQualifiedName() : null;
                if (update.getUpdateSets() != null) {
                    for (UpdateSet set : update.getUpdateSets()) {
                        if (set.getColumns() != null) {
                            for (Column col : set.getColumns()) {
                                if (col != null && col.getColumnName() != null) {
                                    String qualifier = col.getTable() != null
                                            && col.getTable().getFullyQualifiedName() != null
                                            && !col.getTable().getFullyQualifiedName().isBlank()
                                            ? col.getTable().getFullyQualifiedName()
                                            : targetTable;
                                    scopes.peek().rawColumns.add(new RawColumn(qualifier, col.getColumnName()));
                                }
                            }
                        }
                    }
                }
                return super.visit(update, context);
            } finally {
                resolveAndPopScope();
            }
        }

        @Override
        public <S> Void visit(Delete delete, S context) {
            if (delete.getWhere() == null || isAlwaysTrue(delete.getWhere())) {
                hasUnsafeWrite = true;
            }
            scopes.push(new Scope());
            try {
                return super.visit(delete, context);
            } finally {
                resolveAndPopScope();
            }
        }

        @Override
        public <S> Void visit(Column column, S context) {
            if (column.getColumnName() != null && !column.getColumnName().isBlank()) {
                String qualifier = column.getTable() != null ? column.getTable().getFullyQualifiedName() : null;
                if (qualifier != null && qualifier.isBlank()) {
                    qualifier = null;
                }
                scopes.peek().rawColumns.add(new RawColumn(qualifier, column.getColumnName()));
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

        private void resolveAndPopScope() {
            Scope closed = scopes.pop();
            Scope parent = scopes.peek();
            for (RawColumn raw : closed.rawColumns) {
                if (raw.qualifier == null) {
                    resolvedColumns.add(new ColumnRef(null, raw.column));
                    continue;
                }
                String normQualifier = normalize(raw.qualifier);
                if (cteNames.contains(normQualifier)) {
                    continue;
                }
                String mapped = lookupAlias(closed, normQualifier);
                if (mapped != null) {
                    resolvedColumns.add(new ColumnRef(mapped, raw.column));
                } else if (parent != null) {
                    // Defer to enclosing scope (handles correlated subqueries in SELECT list
                    // visited before the outer FROM clause).
                    parent.rawColumns.add(raw);
                } else {
                    resolvedColumns.add(new ColumnRef(raw.qualifier, raw.column));
                }
            }
        }

        private String lookupAlias(Scope closed, String normQualifier) {
            String direct = closed.aliasToTable.get(normQualifier);
            if (direct != null) {
                return direct;
            }
            for (Scope outer : scopes) {
                String found = outer.aliasToTable.get(normQualifier);
                if (found != null) {
                    return found;
                }
            }
            return null;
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

        /**
         * Detects constant always-true WHERE predicates such as {@code 1 = 1}, {@code true},
         * {@code 1 <> 2}, or {@code cond OR 1 = 1}.
         */
        private static boolean isAlwaysTrue(Expression expr) {
            if (expr == null) {
                return false;
            }
            if (expr instanceof ParenthesedExpressionList<?> pel && pel.size() == 1) {
                return isAlwaysTrue(pel.get(0));
            }
            if (expr instanceof Column col && col.getTable() == null
                    && "true".equalsIgnoreCase(col.getColumnName())) {
                return true;
            }
            if (expr instanceof OrExpression or) {
                return isAlwaysTrue(or.getLeftExpression()) || isAlwaysTrue(or.getRightExpression());
            }
            if (expr instanceof AndExpression and) {
                return isAlwaysTrue(and.getLeftExpression()) && isAlwaysTrue(and.getRightExpression());
            }
            if (expr instanceof EqualsTo eq) {
                Object left = literalValue(eq.getLeftExpression());
                Object right = literalValue(eq.getRightExpression());
                return left != null && Objects.equals(left, right);
            }
            if (expr instanceof NotEqualsTo neq) {
                Object left = literalValue(neq.getLeftExpression());
                Object right = literalValue(neq.getRightExpression());
                return left != null && right != null && !Objects.equals(left, right);
            }
            return "true".equalsIgnoreCase(expr.toString().trim());
        }

        private static Object literalValue(Expression expr) {
            if (expr instanceof ParenthesedExpressionList<?> pel && pel.size() == 1) {
                return literalValue(pel.get(0));
            }
            if (expr instanceof LongValue lv) {
                return lv.getValue();
            }
            if (expr instanceof DoubleValue dv) {
                return dv.getValue();
            }
            if (expr instanceof StringValue sv) {
                return sv.getValue();
            }
            return null;
        }

        private Metrics toMetrics(Set<String> tables) {
            while (!scopes.isEmpty()) {
                resolveAndPopScope();
            }
            return new Metrics(
                    tables,
                    resolvedColumns,
                    selectsAllColumns,
                    hasLeadingWildcardLike,
                    hasUnsafeWrite,
                    maxOffset);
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
