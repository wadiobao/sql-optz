package io.github.wadiobao.sqloptz.rule.fintech;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import io.github.wadiobao.sqloptz.rule.guard.TableColumnAllowlistRule;
import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Enforces append-only immutability on financial ledger tables.
 *
 * <p>Permits {@code SELECT} and {@code INSERT} on configured ledger tables (and permits reading
 * ledger tables inside {@code INSERT INTO summary SELECT ... FROM ledger_entries}), while
 * blocking any {@code UPDATE}, {@code DELETE}, {@code TRUNCATE}, {@code MERGE}, {@code DROP},
 * {@code ALTER}, {@code CREATE TABLE}, {@code SELECT ... INTO}, or opaque statement targeting a
 * ledger table—including writes nested inside {@code WITH} CTEs.
 *
 * <p>This is a fail-closed {@link RuleCategory#GUARD} rule; in {@link Mode#ENFORCE}, unparseable
 * statements are blocked as well.
 *
 * @since 0.1.0
 */
public final class LedgerAppendOnlyRule implements SqlRule {

    private static final int MAX_NAME_LENGTH = 40;

    private final Set<String> ledgerTables;

    /**
     * Creates a rule protecting the specified append-only ledger table names.
     *
     * @param ledgerTables table names (optionally schema-qualified); never {@code null}
     */
    public LedgerAppendOnlyRule(Collection<String> ledgerTables) {
        Objects.requireNonNull(ledgerTables, "ledgerTables");
        Set<String> normalized = new HashSet<>();
        for (String table : ledgerTables) {
            if (table != null && !table.isBlank()) {
                normalized.add(TableColumnAllowlistRule.normalizeIdentifier(table));
            }
        }
        this.ledgerTables = Set.copyOf(normalized);
    }

    /** Convenience factory accepting varargs table names. */
    public static LedgerAppendOnlyRule of(String... ledgerTables) {
        Objects.requireNonNull(ledgerTables, "ledgerTables");
        return new LedgerAppendOnlyRule(Set.of(ledgerTables));
    }

    @Override
    public String id() {
        return "GUARD_LEDGER_APPEND_ONLY";
    }

    @Override
    public RuleCategory category() {
        return RuleCategory.GUARD;
    }

    @Override
    public int order() {
        return 40;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        if (ledgerTables.isEmpty()) {
            return RuleResult.pass();
        }
        for (StatementInfo statement : context.info().statements()) {
            for (String target : statement.modifiedTables()) {
                if (matchesLedger(target)) {
                    return blockLedger(target);
                }
            }
            if (statement.effects().opaque()) {
                for (String table : statement.tables()) {
                    if (matchesLedger(table)) {
                        return blockLedger(table);
                    }
                }
            }
        }
        return RuleResult.pass();
    }

    private boolean matchesLedger(String rawTable) {
        String normalized = TableColumnAllowlistRule.normalizeIdentifier(rawTable);
        return ledgerTables.contains(normalized) || ledgerTables.contains(stripSchema(normalized));
    }

    private static RuleResult blockLedger(String rawTable) {
        String normalized = TableColumnAllowlistRule.normalizeIdentifier(rawTable);
        String safeName = normalized.length() > MAX_NAME_LENGTH
                ? normalized.substring(0, MAX_NAME_LENGTH) + "..."
                : normalized;
        return RuleResult.block(
                "append-only ledger table cannot be modified or deleted: " + safeName,
                "Post a compensating reversal entry via INSERT instead of mutating ledger history");
    }

    private static String stripSchema(String normalized) {
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 && dot < normalized.length() - 1 ? normalized.substring(dot + 1) : normalized;
    }
}
