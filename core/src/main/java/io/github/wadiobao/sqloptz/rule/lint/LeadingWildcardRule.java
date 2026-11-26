package io.github.wadiobao.sqloptz.rule.lint;

import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;

/**
 * Advises against {@code LIKE} / {@code ILIKE} predicates with a leading {@code %} wildcard.
 *
 * <p>A leading wildcard prevents PostgreSQL from using a standard B-tree index, forcing a
 * sequential scan unless a trigram ({@code pg_trgm}) or full-text index is used.
 *
 * @since 0.1.0
 */
public final class LeadingWildcardRule implements SqlRule {

    @Override
    public String id() {
        return "LINT_LEADING_WILDCARD";
    }

    @Override
    public RuleCategory category() {
        return RuleCategory.LINT;
    }

    @Override
    public int order() {
        return 110;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        for (StatementInfo statement : context.info().statements()) {
            if (statement.hasLeadingWildcardLike()) {
                return RuleResult.report(
                        Severity.WARN,
                        "LIKE pattern with a leading wildcard cannot use a standard B-tree index",
                        "Avoid a leading '%' in LIKE/ILIKE, or use a trigram (pg_trgm) or full-text index");
            }
        }
        return RuleResult.pass();
    }
}
