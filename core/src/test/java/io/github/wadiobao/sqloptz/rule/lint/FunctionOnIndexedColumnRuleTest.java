package io.github.wadiobao.sqloptz.rule.lint;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.metadata.ColumnMetadata;
import io.github.wadiobao.sqloptz.api.metadata.IndexMetadata;
import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.api.metadata.TableMetadata;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.Outcome;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FunctionOnIndexedColumnRuleTest {

    private static SchemaMetadata sampleSchema() {
        TableMetadata users = new TableMetadata(
                "public",
                "users",
                Map.of(
                        "id", new ColumnMetadata("id", "bigint", false),
                        "email", new ColumnMetadata("email", "text", false),
                        "created_at", new ColumnMetadata("created_at", "timestamp", false),
                        "bio", new ColumnMetadata("bio", "text", true),
                        "tenant_id", new ColumnMetadata("tenant_id", "bigint", false),
                        "status", new ColumnMetadata("status", "text", false)),
                List.of(
                        new IndexMetadata("users_pkey", "btree", List.of("id"), Set.of(), true, true),
                        new IndexMetadata("idx_users_email", "btree", List.of("email"), Set.of(), true, false),
                        new IndexMetadata("idx_users_created_at", "btree", List.of("created_at"), Set.of(), false, false),
                        new IndexMetadata("idx_users_tenant_status", "btree", List.of("tenant_id", "status"), Set.of(), false, false)));

        TableMetadata accounts = new TableMetadata(
                "public",
                "accounts",
                Map.of(
                        "id", new ColumnMetadata("id", "bigint", false),
                        "email", new ColumnMetadata("email", "text", false)),
                List.of(
                        new IndexMetadata("idx_accounts_email", "btree", List.of("email"), Set.of(), false, false),
                        new IndexMetadata("idx_accounts_lower_email", "btree", List.of(), Set.of("lower(email)"), false, false)));

        return (schema, table) -> {
            if ("users".equalsIgnoreCase(table)) {
                return Optional.of(users);
            }
            if ("accounts".equalsIgnoreCase(table)) {
                return Optional.of(accounts);
            }
            return Optional.empty();
        };
    }

    private static RuleEngine engine(SchemaMetadata metadata) {
        return new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(List.of(new FunctionOnIndexedColumnRule())),
                new ModeResolver(Mode.SUGGEST, Map.of()),
                Clock.systemUTC(),
                false,
                metadata);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM users WHERE LOWER(email) = 'alice@example.com'",
            "SELECT u.id FROM users u WHERE UPPER(u.email) = ?",
            "SELECT id FROM users WHERE DATE_TRUNC('day', created_at) = '2026-01-01'",
            "SELECT id FROM users WHERE EXTRACT(YEAR FROM created_at) = 2026",
            "SELECT u.id FROM users u JOIN accounts a ON LOWER(u.email) = a.email",
            "DELETE FROM users WHERE LOWER(email) = ?"
    })
    void warnsWhenFunctionWrapsLeadingIndexedColumn(String sql) {
        Outcome outcome = engine(sampleSchema()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings())
                .as(sql)
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.ruleId()).isEqualTo("LINT_FUNCTION_ON_INDEXED_COLUMN");
                    assertThat(f.severity()).isEqualTo(Severity.WARN);
                    assertThat(f.suggestion()).isNotBlank();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // Plain sargable predicate on indexed column
            "SELECT id FROM users WHERE email = 'alice@example.com'",
            // Function on unindexed column ('bio' has no index)
            "SELECT id FROM users WHERE LOWER(bio) = 'hello'",
            // Function on non-leading column of composite index (tenant_id, status)
            "SELECT id FROM users WHERE UPPER(status) = 'ACTIVE'",
            // Covered by existing functional index lower(email) on accounts
            "SELECT id FROM accounts WHERE LOWER(email) = 'alice@example.com'",
            // Function in SELECT list only (not in WHERE/JOIN ON)
            "SELECT LOWER(email) FROM users WHERE id = 1"
    })
    void doesNotWarnWhenSargableOrUnindexedOrCoveredByExpressionIndex(String sql) {
        Outcome outcome = engine(sampleSchema()).evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings()).as(sql).isEmpty();
    }

    @Test
    void skipsSilentlyWhenNoSchemaMetadataConfigured() {
        Outcome outcome = engine(SchemaMetadata.EMPTY)
                .evaluate("SELECT id FROM users WHERE LOWER(email) = 'a'");
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings()).isEmpty();
    }
}
