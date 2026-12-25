package io.github.wadiobao.sqloptz.rule.lint;

import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;

/**
 * Advises against {@code SELECT *} (and {@code SELECT table.*}) wildcard projections.
 *
 * <p>Fetching every column prevents index-only scans, increases network/deserialisation overhead,
 * and breaks callers when table schemas evolve. Aggregate wildcards such as {@code COUNT(*)} are
 * not flagged.
 *
 * @since 0.1.0
 */
public final class SelectStarRule implements SqlRule {

    @Override
    public String id() {
        return "LINT_SELECT_STAR";
    }

    @Override
    public RuleCategory category() {
        return RuleCategory.LINT;
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        for (StatementInfo statement : context.info().statements()) {
            if (statement.selectsAllColumns()) {
                return RuleResult.report(
                        Severity.INFO,
                        "SELECT * returns every column",
                        "List only the columns you need");
            }
        }
        return RuleResult.pass();
    }
}
