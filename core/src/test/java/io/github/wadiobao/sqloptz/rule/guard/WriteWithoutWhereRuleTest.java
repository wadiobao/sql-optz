package io.github.wadiobao.sqloptz.rule.guard;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.Outcome;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WriteWithoutWhereRuleTest {

    private final RuleEngine engine = new RuleEngine(
            new SqlParser(ParserConfig.defaults()),
            new RuleRegistry(List.of(new WriteWithoutWhereRule())),
            new ModeResolver(Mode.ENFORCE, Map.of()),
            Clock.systemUTC(),
            false);

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE FROM users",
            "UPDATE users SET active = false",
            "DELETE FROM users WHERE 1 = 1",
            "UPDATE users SET active = false WHERE true",
            "DELETE FROM users WHERE ((1 = 1))",
            "DELETE FROM users WHERE 'a' = 'a'",
            "UPDATE users SET active = false WHERE 1 <> 2",
            "DELETE FROM users WHERE id = 5 OR 1 = 1",
            "UPDATE users SET active = false WHERE id = 5 OR true",
            "DELETE FROM users WHERE 1 = 1 AND true",
            // CTE-nested unsafe writes
            "WITH d AS (DELETE FROM users RETURNING *) SELECT * FROM d",
            "WITH u AS (UPDATE users SET active = false RETURNING *) SELECT * FROM u",
            "WITH d AS (DELETE FROM users WHERE 1 = 1 RETURNING *) SELECT * FROM d"
    })
    void unsafeWritesAreBlocked(String sql) {
        Outcome outcome = engine.evaluate(sql);
        assertThat(outcome.allowed()).as(sql).isFalse();
        assertThat(outcome.violation().getRuleId()).isEqualTo("GUARD_WRITE_WITHOUT_WHERE");
        assertThat(outcome.violation().getSQLState()).isEqualTo("SO001");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE FROM users WHERE id = 1",
            "UPDATE users SET active = false WHERE id = ? AND tenant_id = ?",
            "DELETE FROM users WHERE id = 1 AND 1 = 1",
            "WITH d AS (DELETE FROM users WHERE id = 1 RETURNING *) SELECT * FROM d",
            "SELECT * FROM users"
    })
    void selectiveWritesAndReadsAreAllowed(String sql) {
        assertThat(engine.evaluate(sql).allowed()).as(sql).isTrue();
    }
}
