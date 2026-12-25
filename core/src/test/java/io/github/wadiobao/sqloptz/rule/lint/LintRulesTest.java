package io.github.wadiobao.sqloptz.rule.lint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.ParamHints;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.Outcome;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LintRulesTest {

    private static RuleEngine engine(Mode mode, SqlRule... rules) {
        return new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(List.of(rules)),
                new ModeResolver(mode, Map.of()),
                Clock.systemUTC(),
                false);
    }

    // ---- SelectStarRule ----

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM users",
            "SELECT u.* FROM users u",
            "SELECT id, o.* FROM orders o",
            "WITH recent AS (SELECT * FROM orders) SELECT id FROM recent",
            "SELECT id FROM (SELECT * FROM users) sub",
            "SELECT id FROM users UNION ALL SELECT * FROM admins"
    })
    void selectStarIsReported(String sql) {
        Outcome outcome = engine(Mode.SUGGEST, new SelectStarRule()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.ruleId()).isEqualTo("LINT_SELECT_STAR");
                    assertThat(f.severity()).isEqualTo(Severity.INFO);
                    assertThat(f.suggestion()).isNotBlank();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, name FROM users",
            "SELECT count(*) FROM users",
            "SELECT u.id, count(*) FROM users u GROUP BY u.id",
            "SELECT 1"
    })
    void explicitColumnsAndCountStarPassSelectStarRule(String sql) {
        Outcome outcome = engine(Mode.SUGGEST, new SelectStarRule()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings()).as(sql).isEmpty();
    }

    // ---- LeadingWildcardRule ----

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM users WHERE email LIKE '%@example.com'",
            "SELECT id FROM users WHERE name ILIKE '%alice%'",
            "SELECT id FROM users WHERE name NOT LIKE '%test'",
            "SELECT id FROM users WHERE name LIKE '%' || 'abc'",
            "SELECT id FROM users WHERE name LIKE concat('%', 'abc')",
            "WITH f AS (SELECT id FROM users WHERE email LIKE '%foo') SELECT id FROM f"
    })
    void leadingWildcardLikeIsReported(String sql) {
        Outcome outcome = engine(Mode.SUGGEST, new LeadingWildcardRule()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.ruleId()).isEqualTo("LINT_LEADING_WILDCARD");
                    assertThat(f.severity()).isEqualTo(Severity.WARN);
                    assertThat(f.suggestion()).isNotBlank();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM users WHERE email LIKE 'alice%'",
            "SELECT id FROM users WHERE name ILIKE 'bob'",
            "SELECT id FROM users WHERE name LIKE 'pre%' || 'suf'",
            "SELECT id FROM users WHERE name LIKE concat('pre', '%')"
    })
    void nonLeadingWildcardPassesLeadingWildcardRule(String sql) {
        Outcome outcome = engine(Mode.SUGGEST, new LeadingWildcardRule()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings()).as(sql).isEmpty();
    }

    @Test
    void leadingWildcardMessageNeverContainsSqlLiteral() {
        String secret = "secret_customer_email";
        Outcome outcome = engine(Mode.SUGGEST, new LeadingWildcardRule())
                .evaluate("SELECT id FROM users WHERE email LIKE '%" + secret + "'");
        assertThat(outcome.findings()).hasSize(1);
        Finding finding = outcome.findings().get(0);
        assertThat(finding.message()).doesNotContain(secret);
        assertThat(finding.suggestion()).doesNotContain(secret);
    }

    // ---- LargeOffsetRule ----

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM users ORDER BY id LIMIT 20 OFFSET 1001",
            "SELECT id FROM users ORDER BY id OFFSET 5000 ROWS FETCH NEXT 10 ROWS ONLY",
            "SELECT id FROM users UNION ALL SELECT id FROM admins ORDER BY id LIMIT 10 OFFSET 2500",
            "SELECT id FROM (SELECT id FROM users ORDER BY id LIMIT 10 OFFSET 2000) sub"
    })
    void largeOffsetIsReported(String sql) {
        Outcome outcome = engine(Mode.SUGGEST, new LargeOffsetRule()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings())
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.ruleId()).isEqualTo("LINT_LARGE_OFFSET");
                    assertThat(f.severity()).isEqualTo(Severity.WARN);
                    assertThat(f.suggestion()).isNotBlank();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM users ORDER BY id LIMIT 20 OFFSET 0",
            "SELECT id FROM users ORDER BY id LIMIT 20 OFFSET 1000",
            "SELECT id FROM users ORDER BY id LIMIT 20"
    })
    void offsetWithinThresholdPassesLargeOffsetRule(String sql) {
        Outcome outcome = engine(Mode.SUGGEST, new LargeOffsetRule()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings()).as(sql).isEmpty();
    }

    @Test
    void largeOffsetRespectsCustomThresholdAndDoesNotLeakLiteral() {
        RuleEngine engine = engine(Mode.SUGGEST, new LargeOffsetRule(50));

        assertThat(engine.evaluate("SELECT id FROM users LIMIT 10 OFFSET 50").findings()).isEmpty();

        Outcome outcome = engine.evaluate("SELECT id FROM users LIMIT 10 OFFSET 98765");
        assertThat(outcome.findings()).hasSize(1);
        Finding finding = outcome.findings().get(0);
        assertThat(finding.message()).contains("50");
        assertThat(finding.message()).doesNotContain("98765");
    }

    @Test
    void largeOffsetRejectsNegativeThreshold() {
        assertThatThrownBy(() -> new LargeOffsetRule(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- Mode semantics ----

    @Test
    void paramHintsTriggerLeadingWildcardAndLargeOffsetOnPreparedStatements() {
        RuleEngine engine = engine(Mode.SUGGEST, new LeadingWildcardRule(), new LargeOffsetRule(100));
        String sql = "SELECT id FROM users WHERE email LIKE ? ORDER BY id LIMIT ? OFFSET ?";

        // Parameter 1 is leading wildcard, parameter 3 is OFFSET = 500 (> 100)
        ParamHints badHints = new ParamHints(java.util.Set.of(1), Map.of(2, 20L, 3, 500L));
        Outcome flagged = engine.evaluate(sql, badHints);
        assertThat(flagged.allowed()).isTrue();
        assertThat(flagged.findings())
                .extracting(Finding::ruleId)
                .containsExactlyInAnyOrder("LINT_LEADING_WILDCARD", "LINT_LARGE_OFFSET");

        // Safe parameters
        ParamHints safeHints = new ParamHints(java.util.Set.of(), Map.of(2, 20L, 3, 50L));
        assertThat(engine.evaluate(sql, safeHints).findings()).isEmpty();
    }

    @Test
    void lintRulesAreAdvisoryEvenInEnforceModeAndOmitSuggestionsInObserveMode() {
        String sql = "SELECT * FROM users WHERE name LIKE '%foo' ORDER BY id LIMIT 10 OFFSET 5000";
        SqlRule[] allLint = {new SelectStarRule(), new LeadingWildcardRule(), new LargeOffsetRule()};

        Outcome observe = engine(Mode.OBSERVE, allLint).evaluate(sql);
        assertThat(observe.allowed()).isTrue();
        assertThat(observe.findings()).hasSize(3);
        assertThat(observe.findings()).allSatisfy(f -> assertThat(f.suggestion()).isNull());

        Outcome enforce = engine(Mode.ENFORCE, allLint).evaluate(sql);
        assertThat(enforce.allowed()).isTrue();
        assertThat(enforce.findings()).hasSize(3);
        assertThat(enforce.findings()).allSatisfy(f -> assertThat(f.suggestion()).isNotBlank());
    }
}
