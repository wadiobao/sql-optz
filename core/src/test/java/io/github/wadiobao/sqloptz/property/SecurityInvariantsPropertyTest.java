package io.github.wadiobao.sqloptz.property;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.Outcome;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import io.github.wadiobao.sqloptz.rule.RulePresets;
import io.github.wadiobao.sqloptz.rule.fintech.LedgerAppendOnlyRule;
import io.github.wadiobao.sqloptz.rule.fintech.PiiColumnAccessRule;
import io.github.wadiobao.sqloptz.rule.guard.TableColumnAllowlistRule;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Seeded randomized property-based tests verifying core security invariants across hundreds of
 * generated inputs (zero SQL literal leakage, fail-closed on malformed SQL, normalisation
 * idempotence).
 */
class SecurityInvariantsPropertyTest {

    private static final int TRIALS = 250;
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-";

    @Test
    void blockedOrWarnedStatementsNeverLeakSecretLiteralsAcrossRandomInputs() {
        Random rnd = new Random(0x5AFE50L);
        List<io.github.wadiobao.sqloptz.api.SqlRule> rules = new ArrayList<>(RulePresets.allRecommended());
        rules.add(LedgerAppendOnlyRule.of("ledger_entries"));
        rules.add(PiiColumnAccessRule.advisory());

        RuleEngine engine = new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(rules),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false);

        String[] templates = {
                "DELETE FROM ledger_entries WHERE memo = '%s'",
                "UPDATE users SET bio = '%s' WHERE 1 = 1",
                "SELECT ssn FROM users WHERE email LIKE '%%%s'",
                "SELECT * FROM users WHERE note = '%s' ORDER BY id LIMIT 10 OFFSET 5000",
                "SELECT '%s' FROM ((( BROKEN SQL"
        };

        for (int i = 0; i < TRIALS; i++) {
            String secret = "SECRET_" + randomString(rnd, 12, 24);
            String sql = String.format(templates[i % templates.length], secret);
            Outcome outcome = engine.evaluate(sql);

            if (!outcome.allowed()) {
                assertThat(outcome.violation().getMessage()).doesNotContain(secret);
            }
            assertThat(outcome.findings()).allSatisfy(f -> {
                assertThat(f.message()).doesNotContain(secret);
                if (f.suggestion() != null) {
                    assertThat(f.suggestion()).doesNotContain(secret);
                }
            });
        }
    }

    @Test
    void malformedRandomInputsAlwaysFailClosedWhenGuardEnforces() {
        Random rnd = new Random(0xBAD50L);
        RuleEngine engine = new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(RulePresets.readOnly(true)),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false);

        String[] garbagePrefixes = {"SELEC ", "DROP (( ", "WITH ??? ", "(((", "SELECT 1; ((("};
        for (int i = 0; i < TRIALS; i++) {
            String malformed = garbagePrefixes[i % garbagePrefixes.length] + randomString(rnd, 5, 40);
            Outcome outcome = engine.evaluate(malformed);
            assertThat(outcome.allowed()).as(malformed).isFalse();
            assertThat(outcome.violation().getSQLState()).isIn("SO001", "SO002");
        }
    }

    @Test
    void identifierNormalizationIsIdempotent() {
        Random rnd = new Random(0x1D34L);
        for (int i = 0; i < TRIALS; i++) {
            String a = randomString(rnd, 1, 15);
            String b = randomString(rnd, 1, 15);
            String raw = "\"" + a + "\".\"" + b + "\"";
            String once = TableColumnAllowlistRule.normalizeIdentifier(raw);
            String twice = TableColumnAllowlistRule.normalizeIdentifier(once);
            assertThat(twice).isEqualTo(once);
        }
    }

    private static String randomString(Random rnd, int minLen, int maxLen) {
        int len = minLen + rnd.nextInt(maxLen - minLen + 1);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(ALPHABET.charAt(rnd.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
