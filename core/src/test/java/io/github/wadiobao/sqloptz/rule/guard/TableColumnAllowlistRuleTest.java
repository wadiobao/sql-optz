package io.github.wadiobao.sqloptz.rule.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wadiobao.sqloptz.api.Mode;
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

class TableColumnAllowlistRuleTest {

    private static RuleEngine engine(SqlRule rule) {
        return new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(List.of(rule)),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false);
    }

    @Test
    void allowsOnlyConfiguredTables() {
        RuleEngine engine = engine(TableColumnAllowlistRule.allowTables("users", "orders"));

        assertThat(engine.evaluate("SELECT id FROM users").allowed()).isTrue();
        assertThat(engine.evaluate("SELECT u.id, o.total FROM \"USERS\" u JOIN orders o ON o.user_id = u.id").allowed())
                .isTrue();
        assertThat(engine.evaluate("SELECT 1").allowed()).isTrue();

        Outcome blocked = engine.evaluate("SELECT * FROM audit_logs");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.violation().getRuleId()).isEqualTo("GUARD_TABLE_COLUMN_ALLOWLIST");
    }

    @Test
    void schemaQualifiedTableMustMatchExplicitly() {
        RuleEngine engine = engine(TableColumnAllowlistRule.allowTables("users", "public.orders"));

        assertThat(engine.evaluate("SELECT id FROM users").allowed()).isTrue();
        assertThat(engine.evaluate("SELECT id FROM public.orders").allowed()).isTrue();
        assertThat(engine.evaluate("SELECT id FROM \"PUBLIC\".\"ORDERS\"").allowed()).isTrue();

        // Prevents schema switching (e.g. pg_catalog.users) from bypassing an unqualified allowlist entry.
        assertThat(engine.evaluate("SELECT id FROM pg_catalog.users").allowed()).isFalse();
        assertThat(engine.evaluate("SELECT id FROM secret.users").allowed()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, name FROM users WHERE id = 1",
            "SELECT u.id, u.name FROM users u WHERE u.id = 42",
            "SELECT \"ID\", \"Name\" FROM \"Users\"",
            "WITH active AS (SELECT id, name FROM users WHERE id > 0) SELECT active.id, active.name FROM active",
            "SELECT u.id, o.total FROM users u JOIN orders o ON o.user_id = u.id",
            "UPDATE users SET name = 'bob' WHERE id = 1",
            "INSERT INTO users (id, name) VALUES (1, 'alice')"
    })
    void allowedColumnsArePermitted(String sql) {
        TableColumnAllowlistRule rule = TableColumnAllowlistRule.builder()
                .allowTable("users", "id", "name")
                .allowTable("orders")
                .build();
        RuleEngine engine = engine(rule);

        assertThat(engine.evaluate(sql).allowed()).as(sql).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT password_hash FROM users",
            "SELECT u.id, u.password_hash FROM users u",
            "SELECT id FROM users WHERE password_hash = 'secret'",
            "SELECT * FROM users",
            "SELECT u.* FROM users u",
            "WITH cte AS (SELECT * FROM users) SELECT cte.id FROM cte",
            // Unqualified column in a multi-table query when users is restricted (fail-closed).
            "SELECT password_hash FROM users u JOIN orders o ON o.user_id = u.id",
            // Disallowed column in subquery or CTE.
            "WITH c AS (SELECT id, ssn FROM users) SELECT c.id FROM c",
            "SELECT o.id FROM orders o WHERE o.user_id IN (SELECT ssn FROM users)",
            // Disallowed column in write statements.
            "UPDATE users SET password_hash = 'x' WHERE id = 1",
            "INSERT INTO users (id, password_hash) VALUES (1, 'x')"
    })
    void disallowedColumnsAndWildcardsAreBlocked(String sql) {
        TableColumnAllowlistRule rule = TableColumnAllowlistRule.builder()
                .allowTable("users", "id", "name")
                .allowTable("orders")
                .build();
        RuleEngine engine = engine(rule);

        Outcome outcome = engine.evaluate(sql);
        assertThat(outcome.allowed()).as(sql).isFalse();
        assertThat(outcome.violation().getRuleId()).isEqualTo("GUARD_TABLE_COLUMN_ALLOWLIST");
    }

    @Test
    void scopedAliasesDoNotCollideAcrossUnionOrCorrelatedSubqueries() {
        TableColumnAllowlistRule rule = TableColumnAllowlistRule.builder()
                .allowTable("users", "id", "name")
                .allowTable("orders", "id", "user_id")
                .build();
        RuleEngine engine = engine(rule);

        // Same alias 't' in both UNION branches pointing to different tables.
        assertThat(engine.evaluate(
                "SELECT t.id FROM users t UNION SELECT t.id FROM orders t").allowed()).isTrue();
        // 'name' is allowed on users but NOT on orders; sibling alias 't' must not bleed across branches.
        assertThat(engine.evaluate(
                "SELECT t.name FROM users t UNION SELECT t.name FROM orders t").allowed()).isFalse();
        // Correlated subquery referencing outer alias 'u'.
        assertThat(engine.evaluate(
                "SELECT u.id FROM users u WHERE EXISTS (SELECT 1 FROM orders o WHERE o.user_id = u.id)").allowed())
                .isTrue();
        assertThat(engine.evaluate(
                "SELECT u.id FROM users u WHERE EXISTS (SELECT 1 FROM orders o WHERE o.user_id = u.password_hash)")
                .allowed()).isFalse();
    }

    @Test
    void doesNotLeakLiteralValuesInViolationMessage() {
        TableColumnAllowlistRule rule = TableColumnAllowlistRule.builder()
                .allowTable("users", "id", "name")
                .build();
        RuleEngine engine = engine(rule);

        String secret = "super_secret_token_999";
        Outcome outcome = engine.evaluate("SELECT id FROM users WHERE password_hash = '" + secret + "'");
        assertThat(outcome.allowed()).isFalse();
        assertThat(outcome.violation().getMessage()).doesNotContain(secret);
        assertThat(outcome.findings()).allSatisfy(f -> assertThat(f.message()).doesNotContain(secret));
    }

    @Test
    void normalizesEscapedQuotesAndDotsInsideQuotedIdentifiers() {
        assertThat(TableColumnAllowlistRule.normalizeIdentifier("\"public\".\"my.table\""))
                .isEqualTo("public.my.table");
        assertThat(TableColumnAllowlistRule.normalizeIdentifier("\"user\"\"data\""))
                .isEqualTo("user\"data");
    }

    @Test
    void rejectsBlankNamesInBuilder() {
        assertThatThrownBy(() -> TableColumnAllowlistRule.builder().allowTable("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TableColumnAllowlistRule.builder().allowTable("users", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
