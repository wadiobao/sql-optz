package io.github.wadiobao.sqloptz.rule.guard;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import io.github.wadiobao.sqloptz.api.StatementKind;

/**
 * Blocks {@code UPDATE} and {@code DELETE} statements that have no {@code WHERE} clause or use a
 * trivially always-true predicate (such as {@code WHERE 1 = 1} or {@code WHERE true}), including
 * writes nested inside {@code WITH} CTEs.
 *
 * <p>This is a guard rule: when running in {@link Mode#ENFORCE}, statements that cannot be
 * analysed are blocked too.
 *
 * @since 0.1.0
 */
public final class WriteWithoutWhereRule implements SqlRule {

    @Override
    public String id() {
        return "GUARD_WRITE_WITHOUT_WHERE";
    }

    @Override
    public RuleCategory category() {
        return RuleCategory.GUARD;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        for (StatementInfo s : context.info().statements()) {
            boolean write = s.kind() == StatementKind.UPDATE || s.kind() == StatementKind.DELETE;
            if (s.hasUnsafeWrite() || (write && !s.hasWhere())) {
                return RuleResult.block(
                        "UPDATE or DELETE without an effective WHERE clause would affect every row",
                        "Add a selective WHERE clause, or run the statement outside the guarded connection");
            }
        }
        return RuleResult.pass();
    }
}
