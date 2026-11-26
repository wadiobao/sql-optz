package io.github.wadiobao.sqloptz.rule;

import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.rule.guard.MultiStatementRule;
import io.github.wadiobao.sqloptz.rule.guard.ReadOnlyGuardRule;
import io.github.wadiobao.sqloptz.rule.guard.WriteWithoutWhereRule;
import io.github.wadiobao.sqloptz.rule.lint.FunctionOnIndexedColumnRule;
import io.github.wadiobao.sqloptz.rule.lint.LargeOffsetRule;
import io.github.wadiobao.sqloptz.rule.lint.LeadingWildcardRule;
import io.github.wadiobao.sqloptz.rule.lint.SelectStarRule;
import java.util.List;

/**
 * Ready-to-use rule bundles for common deployment profiles.
 *
 * @since 0.1.0
 */
public final class RulePresets {

    private RulePresets() {
    }

    /**
     * Guard rules for strictly read-only connections (analytics, reporting, read replicas).
     *
     * @param strictSemicolon if {@code true}, reject any interior semicolon
     * @return immutable list of read-only guard rules
     */
    public static List<SqlRule> readOnly(boolean strictSemicolon) {
        return List.of(
                new MultiStatementRule(strictSemicolon),
                new ReadOnlyGuardRule());
    }

    /**
     * Standard guard rules for read-write application connections.
     *
     * @param strictSemicolon if {@code true}, reject any interior semicolon
     * @return immutable list of standard guard rules
     */
    public static List<SqlRule> standardGuards(boolean strictSemicolon) {
        return List.of(
                new MultiStatementRule(strictSemicolon),
                new WriteWithoutWhereRule());
    }

    /**
     * Built-in advisory lint rules with the default {@code OFFSET} threshold.
     *
     * @return immutable list of lint rules
     */
    public static List<SqlRule> basicLints() {
        return basicLints(LargeOffsetRule.DEFAULT_MAX_OFFSET);
    }

    /**
     * Built-in advisory lint rules with a custom {@code OFFSET} threshold.
     *
     * @param maxOffset maximum allowed offset before warning
     * @return immutable list of lint rules
     */
    public static List<SqlRule> basicLints(long maxOffset) {
        return List.of(
                new SelectStarRule(),
                new LeadingWildcardRule(),
                new LargeOffsetRule(maxOffset),
                new FunctionOnIndexedColumnRule());
    }

    /**
     * Standard read-write guards combined with all built-in lint rules.
     *
     * @return immutable list of recommended rules
     */
    public static List<SqlRule> allRecommended() {
        return List.of(
                new MultiStatementRule(false),
                new WriteWithoutWhereRule(),
                new SelectStarRule(),
                new LeadingWildcardRule(),
                new LargeOffsetRule(),
                new FunctionOnIndexedColumnRule());
    }
}
