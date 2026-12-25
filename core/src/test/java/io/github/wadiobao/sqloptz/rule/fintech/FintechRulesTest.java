package io.github.wadiobao.sqloptz.rule.fintech;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.metadata.ColumnMetadata;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FintechRulesTest {

    private static RuleEngine engine(SchemaMetadata schema, SqlRule... rules) {
        return new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(List.of(rules)),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false,
                schema);
    }

    // ---- LedgerAppendOnlyRule ----

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE ledger_entries SET amount = 0 WHERE id = 1",
            "DELETE FROM ledger_entries WHERE id = 1",
            "TRUNCATE ledger_entries",
            "DROP TABLE ledger_entries",
            "ALTER TABLE ledger_entries ADD COLUMN hack TEXT",
            "SELECT 1 INTO ledger_entries",
            "UPDATE public.ledger_entries SET amount = 99 WHERE id = 2",
            "WITH d AS (DELETE FROM ledger_entries WHERE id = 1 RETURNING *) SELECT * FROM d",
            "WITH u AS (UPDATE journal_entries SET debit = 0 WHERE id = 1 RETURNING *) SELECT * FROM u"
    })
    void blocksMutationsOnAppendOnlyLedgerTables(String sql) {
        RuleEngine engine = engine(SchemaMetadata.EMPTY, LedgerAppendOnlyRule.of("ledger_entries", "journal_entries"));
        Outcome outcome = engine.evaluate(sql);
        assertThat(outcome.allowed()).as(sql).isFalse();
        assertThat(outcome.violation().getRuleId()).isEqualTo("GUARD_LEDGER_APPEND_ONLY");
        assertThat(outcome.violation().getSQLState()).isEqualTo("SO001");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, amount FROM ledger_entries WHERE account_id = 10",
            "INSERT INTO ledger_entries (account_id, amount) VALUES (10, 500)",
            // Reading ledger_entries to populate another table must remain allowed
            "INSERT INTO daily_summary SELECT account_id, sum(amount) FROM ledger_entries GROUP BY account_id",
            "UPDATE orders SET status = 'PAID' WHERE id = 1"
    })
    void allowsReadsAndInsertsOnLedgerTables(String sql) {
        RuleEngine engine = engine(SchemaMetadata.EMPTY, LedgerAppendOnlyRule.of("ledger_entries"));
        assertThat(engine.evaluate(sql).allowed()).as(sql).isTrue();
    }

    // ---- PiiColumnAccessRule ----

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, ssn FROM customers WHERE id = 1",
            "SELECT c.card_number FROM customers c",
            "SELECT id FROM customers WHERE national_id = '123'",
            "SELECT api_secret FROM service_keys",
            "SELECT refresh_token FROM sessions"
    })
    void advisoryModeWarnsOnPiiColumnAccess(String sql) {
        RuleEngine engine = engine(SchemaMetadata.EMPTY, PiiColumnAccessRule.advisory());
        Outcome outcome = engine.evaluate(sql);
        assertThat(outcome.allowed()).isTrue();
        assertThat(outcome.findings())
                .as(sql)
                .hasSize(1)
                .first()
                .satisfies(f -> {
                    assertThat(f.ruleId()).isEqualTo("LINT_PII_COLUMN_ACCESS");
                    assertThat(f.severity()).isEqualTo(Severity.WARN);
                });
    }

    @Test
    void detectsSelectStarExposingPiiViaSchemaMetadataAndSupportsStrictBlocking() {
        TableMetadata customers = new TableMetadata(
                "public",
                "customers",
                Map.of(
                        "id", new ColumnMetadata("id", "bigint", false),
                        "cccd", new ColumnMetadata("cccd", "text", false)),
                List.of("id", "cccd"),
                List.of());
        SchemaMetadata schema = (s, t) -> "customers".equalsIgnoreCase(t) ? Optional.of(customers) : Optional.empty();

        RuleEngine advisory = engine(schema, PiiColumnAccessRule.advisory());
        Outcome warn = advisory.evaluate("SELECT * FROM customers");
        assertThat(warn.allowed()).isTrue();
        assertThat(warn.findings()).extracting(Finding::ruleId).containsExactly("LINT_PII_COLUMN_ACCESS");

        RuleEngine strict = engine(schema, PiiColumnAccessRule.strict(PiiColumnAccessRule.DEFAULT_PII_PATTERNS));
        Outcome blocked = strict.evaluate("SELECT * FROM customers");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.violation().getRuleId()).isEqualTo("GUARD_PII_COLUMN_ACCESS");

        // Non-PII column passes cleanly
        assertThat(strict.evaluate("SELECT id FROM customers WHERE id = 1").allowed()).isTrue();
    }
}
