package io.github.wadiobao.sqloptz.rewrite;

import io.github.wadiobao.sqloptz.api.metadata.ColumnMetadata;
import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.api.metadata.TableMetadata;
import io.github.wadiobao.sqloptz.api.rewrite.RewriteOptions;
import io.github.wadiobao.sqloptz.api.rewrite.RewriteResult;
import io.github.wadiobao.sqloptz.api.rewrite.SqlRewriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.AbstractJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SelectItem;

/**
 * Provably-safe, fail-safe SQL rewriter supporting:
 * <ul>
 *   <li><b>{@value #REWRITE_SELECT_STAR}:</b> Expands {@code SELECT *} and {@code SELECT alias.*}
 *       into explicit column lists preserving PostgreSQL {@code attnum} column order when all
 *       referenced base tables are known in {@link SchemaMetadata} and no {@code NATURAL} or
 *       {@code USING} join alters column merging.</li>
 *   <li><b>{@value #REWRITE_NOT_IN_TO_NOT_EXISTS}:</b> Rewrites {@code lhs NOT IN (SELECT rhs FROM
 *       sub ...)} into {@code NOT EXISTS (SELECT 1 FROM sub WHERE ... AND sub.rhs = outer.lhs)}
 *       <em>only</em> when both {@code lhs} and {@code rhs} are proven {@code NOT NULL} in
 *       {@link SchemaMetadata}, preserving SQL three-valued {@code NULL} semantics.</li>
 * </ul>
 *
 * <p>Always parses a fresh AST copy and returns the original SQL verbatim whenever safety cannot
 * be proven.
 *
 * @since 0.1.0
 */
public final class SafeSqlRewriter implements SqlRewriter {

    public static final String REWRITE_SELECT_STAR = "SELECT_STAR_EXPANSION";
    public static final String REWRITE_NOT_IN_TO_NOT_EXISTS = "NOT_IN_TO_NOT_EXISTS";

    @Override
    public RewriteResult rewrite(String originalSql, SchemaMetadata schema, RewriteOptions options) {
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(options, "options");
        if (originalSql == null || originalSql.isBlank()) {
            return RewriteResult.unchanged(originalSql, "empty sql");
        }
        if (!options.expandSelectStar() && !options.rewriteNotInToNotExists()) {
            return RewriteResult.unchanged(originalSql, "no rewrites enabled");
        }

        Statement stmt;
        try {
            Statements parsed = CCJSqlParserUtil.parseStatements(originalSql, p -> p
                    .withDialect(AbstractJSqlParser.Dialect.POSTGRESQL)
                    .withBlankLinesAsSeparator(false));
            if (parsed == null || parsed.size() != 1 || parsed.get(0) == null) {
                return RewriteResult.unchanged(originalSql, "only single parsed statements can be rewritten");
            }
            stmt = parsed.get(0);
        } catch (Exception | StackOverflowError e) {
            return RewriteResult.unchanged(originalSql, "statement could not be parsed");
        }

        if (!(stmt instanceof PlainSelect ps)) {
            return RewriteResult.unchanged(originalSql, "only plain SELECT statements are supported");
        }
        if (ps.getWithItemsList() != null && !ps.getWithItemsList().isEmpty()) {
            return RewriteResult.unchanged(originalSql, "CTEs are skipped for conservative safety");
        }
        if (ps.getIntoTables() != null && !ps.getIntoTables().isEmpty()) {
            return RewriteResult.unchanged(originalSql, "SELECT INTO statements are not rewritten");
        }
        if (ps.getGroupBy() != null || ps.getHaving() != null) {
            return RewriteResult.unchanged(originalSql, "GROUP BY / HAVING statements are skipped for safety");
        }

        Map<String, TableBinding> bindings = resolveBaseTables(ps, schema);
        if (bindings == null) {
            return RewriteResult.unchanged(originalSql, "could not unambiguously resolve all FROM/JOIN tables");
        }

        List<String> applied = new ArrayList<>();
        String lastSkipReason = null;

        if (options.expandSelectStar()) {
            String starOutcome = tryExpandSelectStar(ps, bindings);
            if ("APPLIED".equals(starOutcome)) {
                applied.add(REWRITE_SELECT_STAR);
            } else if (starOutcome != null) {
                lastSkipReason = starOutcome;
            }
        }

        if (options.rewriteNotInToNotExists() && ps.getWhere() != null) {
            NotInOutcome notInOutcome = rewriteNotInExpression(ps.getWhere(), bindings, schema);
            if (notInOutcome.rewritten) {
                ps.setWhere(notInOutcome.expression);
                applied.add(REWRITE_NOT_IN_TO_NOT_EXISTS);
            } else if (notInOutcome.skipReason != null) {
                lastSkipReason = notInOutcome.skipReason;
            }
        }

        if (applied.isEmpty()) {
            return RewriteResult.unchanged(originalSql, lastSkipReason != null ? lastSkipReason : "no applicable pattern");
        }
        return RewriteResult.applied(ps.toString(), applied);
    }

    private record TableBinding(String qualifier, Table tableNode, TableMetadata metadata) {
    }

    /**
     * Resolves every FROM and JOIN item strictly to a concrete base {@link Table} present in
     * {@link SchemaMetadata}. Returns {@code null} if any item is a subquery/function, uses
     * {@code NATURAL} or {@code USING}, has missing metadata, or has colliding qualifiers.
     */
    private static Map<String, TableBinding> resolveBaseTables(PlainSelect ps, SchemaMetadata schema) {
        Map<String, TableBinding> bindings = new LinkedHashMap<>();
        FromItem from = ps.getFromItem();
        if (!(from instanceof Table fromTable) || !registerTable(fromTable, schema, bindings)) {
            return null;
        }
        if (ps.getJoins() != null) {
            for (Join join : ps.getJoins()) {
                if (join.isNatural() || (join.getUsingColumns() != null && !join.getUsingColumns().isEmpty())) {
                    return null;
                }
                if (!(join.getFromItem() instanceof Table joinTable)
                        || !registerTable(joinTable, schema, bindings)) {
                    return null;
                }
            }
        }
        return bindings;
    }

    private static boolean registerTable(Table table, SchemaMetadata schema, Map<String, TableBinding> bindings) {
        String fullName = table.getFullyQualifiedName();
        if (fullName == null || fullName.isBlank()) {
            return false;
        }
        Optional<TableMetadata> metaOpt = schema.findTable(fullName);
        if (metaOpt.isEmpty() || metaOpt.get().columnOrder().isEmpty()) {
            return false;
        }
        String qualifier = (table.getAlias() != null && table.getAlias().getName() != null)
                ? stripQuotes(table.getAlias().getName())
                : stripQuotes(table.getName());
        String key = qualifier.toLowerCase(Locale.ROOT);
        if (bindings.containsKey(key)) {
            return false;
        }
        bindings.put(key, new TableBinding(qualifier, table, metaOpt.get()));
        return true;
    }

    /**
     * Returns {@code "APPLIED"} if expanded, {@code null} if no wildcard existed, or a skip reason.
     */
    private static String tryExpandSelectStar(PlainSelect ps, Map<String, TableBinding> bindings) {
        List<SelectItem<?>> items = ps.getSelectItems();
        if (items == null || items.isEmpty()) {
            return null;
        }
        boolean hasWildcard = false;
        for (SelectItem<?> item : items) {
            if (item != null && item.getExpression() instanceof AllColumns) {
                hasWildcard = true;
                break;
            }
        }
        if (!hasWildcard) {
            return null;
        }
        for (TableBinding binding : bindings.values()) {
            for (String colName : binding.metadata.columnOrder()) {
                if (!isSimpleIdentifier(colName)) {
                    return "column name requires quoting and is skipped for safety";
                }
            }
        }

        boolean qualify = bindings.size() > 1;
        List<SelectItem<?>> expanded = new ArrayList<>();
        for (SelectItem<?> item : items) {
            Expression expr = item.getExpression();
            if (expr instanceof AllTableColumns atc) {
                String refName = atc.getTable() != null ? stripQuotes(atc.getTable().getName()) : null;
                if (refName == null) {
                    return "unresolvable table.* qualifier";
                }
                TableBinding binding = bindings.get(refName.toLowerCase(Locale.ROOT));
                if (binding == null) {
                    return "table.* qualifier not found in FROM/JOIN";
                }
                appendColumns(expanded, binding, true);
            } else if (expr instanceof AllColumns) {
                for (TableBinding binding : bindings.values()) {
                    appendColumns(expanded, binding, qualify);
                }
            } else {
                expanded.add(item);
            }
        }
        ps.setSelectItems(expanded);
        return "APPLIED";
    }

    private static void appendColumns(List<SelectItem<?>> out, TableBinding binding, boolean qualify) {
        Table qualifierTable = qualify ? new Table(binding.qualifier) : null;
        for (String colName : binding.metadata.columnOrder()) {
            Column col = qualifierTable != null ? new Column(qualifierTable, colName) : new Column(colName);
            out.add(new SelectItem<>(col));
        }
    }

    private record NotInOutcome(boolean rewritten, Expression expression, String skipReason) {
    }

    private static NotInOutcome rewriteNotInExpression(
            Expression expr,
            Map<String, TableBinding> outerBindings,
            SchemaMetadata schema) {
        if (expr instanceof AndExpression and) {
            NotInOutcome left = rewriteNotInExpression(and.getLeftExpression(), outerBindings, schema);
            NotInOutcome right = rewriteNotInExpression(and.getRightExpression(), outerBindings, schema);
            if (left.rewritten || right.rewritten) {
                and.setLeftExpression(left.expression);
                and.setRightExpression(right.expression);
                return new NotInOutcome(true, and, null);
            }
            String reason = left.skipReason != null ? left.skipReason : right.skipReason;
            return new NotInOutcome(false, expr, reason);
        }
        if (expr instanceof InExpression inExpr && inExpr.isNot()) {
            return tryRewriteSingleNotIn(inExpr, outerBindings, schema);
        }
        return new NotInOutcome(false, expr, null);
    }

    private static NotInOutcome tryRewriteSingleNotIn(
            InExpression inExpr,
            Map<String, TableBinding> outerBindings,
            SchemaMetadata schema) {
        if (!(inExpr.getLeftExpression() instanceof Column lhsCol)) {
            return new NotInOutcome(false, inExpr, "NOT IN left-hand side is not a simple column");
        }
        if (!(inExpr.getRightExpression() instanceof ParenthesedSelect parenthesed)
                || !(parenthesed.getSelect() instanceof PlainSelect subSelect)) {
            return new NotInOutcome(false, inExpr, "NOT IN right-hand side is not a plain SELECT subquery");
        }
        // Refuse if subquery has modifiers that change semantics or cannot be trivially correlated.
        if (subSelect.getGroupBy() != null
                || subSelect.getHaving() != null
                || subSelect.getLimit() != null
                || subSelect.getOffset() != null
                || subSelect.getFetch() != null
                || (subSelect.getJoins() != null && !subSelect.getJoins().isEmpty())
                || subSelect.getSelectItems() == null
                || subSelect.getSelectItems().size() != 1
                || !(subSelect.getSelectItems().get(0).getExpression() instanceof Column rhsCol)) {
            return new NotInOutcome(false, inExpr, "NOT IN subquery shape is not provably rewrite-safe");
        }
        if (!(subSelect.getFromItem() instanceof Table subTable)) {
            return new NotInOutcome(false, inExpr, "NOT IN subquery FROM is not a base table");
        }

        // Resolve outer LHS column metadata
        ColumnResolution lhs = resolveColumn(lhsCol, outerBindings);
        if (lhs == null) {
            return new NotInOutcome(false, inExpr, "NOT IN outer column metadata could not be resolved");
        }
        // Resolve inner RHS column metadata
        Map<String, TableBinding> subBindings = new LinkedHashMap<>();
        if (!registerTable(subTable, schema, subBindings)) {
            return new NotInOutcome(false, inExpr, "NOT IN subquery table metadata missing");
        }
        ColumnResolution rhs = resolveColumn(rhsCol, subBindings);
        if (rhs == null) {
            return new NotInOutcome(false, inExpr, "NOT IN subquery column metadata could not be resolved");
        }

        // CRITICAL: SQL three-valued logic proof. NOT IN and NOT EXISTS are equivalent ONLY when
        // neither the outer column nor the subquery column can be NULL.
        if (lhs.columnMetadata.nullable() || rhs.columnMetadata.nullable()) {
            return new NotInOutcome(false, inExpr, "NOT IN columns are nullable; rewrite would change NULL semantics");
        }

        // Avoid correlation ambiguity if inner and outer share the same qualifier.
        if (lhs.binding.qualifier.equalsIgnoreCase(rhs.binding.qualifier)) {
            return new NotInOutcome(false, inExpr, "inner and outer table qualifiers collide");
        }

        // Build: NOT EXISTS (SELECT 1 FROM sub WHERE [existing_where AND] sub.rhs = outer.lhs)
        Column qualifiedRhs = new Column(new Table(rhs.binding.qualifier), rhs.columnMetadata.name());
        Column qualifiedLhs = new Column(new Table(lhs.binding.qualifier), lhs.columnMetadata.name());
        EqualsTo correlation = new EqualsTo(qualifiedRhs, qualifiedLhs);

        Expression newWhere;
        if (subSelect.getWhere() != null) {
            ParenthesedExpressionList<Expression> wrapped = new ParenthesedExpressionList<>(subSelect.getWhere());
            newWhere = new AndExpression(wrapped, correlation);
        } else {
            newWhere = correlation;
        }

        subSelect.setSelectItems(List.of(new SelectItem<>(new LongValue(1))));
        subSelect.setDistinct(null);
        subSelect.setWhere(newWhere);

        ExistsExpression exists = new ExistsExpression();
        exists.setRightExpression(parenthesed);
        exists.setNot(true);
        return new NotInOutcome(true, exists, null);
    }

    private record ColumnResolution(TableBinding binding, ColumnMetadata columnMetadata) {
    }

    private static ColumnResolution resolveColumn(Column col, Map<String, TableBinding> bindings) {
        if (col.getColumnName() == null || col.getColumnName().isBlank()) {
            return null;
        }
        String normCol = stripQuotes(col.getColumnName()).toLowerCase(Locale.ROOT);
        if (col.getTable() != null && col.getTable().getName() != null && !col.getTable().getName().isBlank()) {
            String qual = stripQuotes(col.getTable().getName()).toLowerCase(Locale.ROOT);
            TableBinding binding = bindings.get(qual);
            if (binding == null) {
                return null;
            }
            ColumnMetadata meta = binding.metadata.columns().get(normCol);
            return meta != null ? new ColumnResolution(binding, meta) : null;
        }
        if (bindings.size() == 1) {
            TableBinding single = bindings.values().iterator().next();
            ColumnMetadata meta = single.metadata.columns().get(normCol);
            return meta != null ? new ColumnResolution(single, meta) : null;
        }
        return null;
    }

    private static boolean isSimpleIdentifier(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        char first = name.charAt(0);
        if (!((first >= 'a' && first <= 'z') || first == '_')) {
            return false;
        }
        for (int i = 1; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static String stripQuotes(String name) {
        String s = name.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        return s;
    }
}
