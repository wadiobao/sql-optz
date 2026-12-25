package io.github.wadiobao.sqloptz.rule.lint;

import io.github.wadiobao.sqloptz.api.FunctionOnColumnRef;
import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.api.metadata.TableMetadata;
import java.util.Optional;

/**
 * Advises against wrapping an indexed column in a function inside a {@code WHERE} or
 * {@code JOIN ON} predicate (for example {@code WHERE LOWER(email) = ?} or
 * {@code WHERE DATE_TRUNC('day', created_at) = ?}).
 *
 * <p>Wrapping a column in a function makes the predicate non-sargable and prevents PostgreSQL
 * from using a standard B-tree index leading with that column. If the table already defines a
 * matching PostgreSQL functional/expression index (for example {@code CREATE INDEX ON users
 * (LOWER(email))}), no finding is reported.
 *
 * @since 0.1.0
 */
public final class FunctionOnIndexedColumnRule implements SqlRule {

    @Override
    public String id() {
        return "LINT_FUNCTION_ON_INDEXED_COLUMN";
    }

    @Override
    public RuleCategory category() {
        return RuleCategory.LINT;
    }

    @Override
    public int order() {
        return 130;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        SchemaMetadata metadata = context.schemaMetadata();
        if (metadata == SchemaMetadata.EMPTY) {
            return RuleResult.pass();
        }
        for (StatementInfo statement : context.info().statements()) {
            for (FunctionOnColumnRef ref : statement.functionsOnColumns()) {
                Optional<TableMetadata> tableOpt = resolveTable(metadata, statement, ref);
                if (tableOpt.isEmpty()) {
                    continue;
                }
                TableMetadata table = tableOpt.get();
                if (table.hasExpressionIndex(ref.normalizedExpression())) {
                    // Covered by an existing functional/expression index; no false positive.
                    continue;
                }
                if (table.hasBtreeLeadingIndex(ref.column())) {
                    return RuleResult.report(
                            Severity.WARN,
                            "function '" + ref.functionName() + "' wraps indexed column '" + ref.column()
                                    + "' on table '" + table.tableName() + "', preventing B-tree index usage",
                            "Rewrite as a sargable range predicate, or add an expression index on "
                                    + ref.normalizedExpression());
                }
            }
        }
        return RuleResult.pass();
    }

    private static Optional<TableMetadata> resolveTable(
            SchemaMetadata metadata,
            StatementInfo statement,
            FunctionOnColumnRef ref) {
        if (ref.table() != null) {
            return metadata.findTable(ref.table());
        }
        if (statement.tables().size() == 1) {
            return metadata.findTable(statement.tables().iterator().next());
        }
        // Multiple tables and unqualified column: find a unique table that owns the column.
        TableMetadata match = null;
        for (String tableName : statement.tables()) {
            Optional<TableMetadata> candidate = metadata.findTable(tableName);
            if (candidate.isPresent() && candidate.get().columns().containsKey(ref.column())) {
                if (match != null) {
                    return Optional.empty(); // ambiguous
                }
                match = candidate.get();
            }
        }
        return Optional.ofNullable(match);
    }
}
