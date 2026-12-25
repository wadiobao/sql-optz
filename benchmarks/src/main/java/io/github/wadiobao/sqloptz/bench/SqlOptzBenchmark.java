package io.github.wadiobao.sqloptz.bench;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.SqlStatementInfo;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.Outcome;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import io.github.wadiobao.sqloptz.jdbc.proxy.SmartDataSourceProxy;
import io.github.wadiobao.sqloptz.rule.RulePresets;
import io.github.wadiobao.sqloptz.rule.fintech.LedgerAppendOnlyRule;
import io.github.wadiobao.sqloptz.rule.fintech.PiiColumnAccessRule;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * JMH microbenchmarks measuring per-statement overhead of {@code sql-optz}.
 */
@BenchmarkMode(org.openjdk.jmh.annotations.Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class SqlOptzBenchmark {

    private static final String SAMPLE_SQL =
            "SELECT u.id, u.email, o.total FROM users u JOIN orders o ON o.user_id = u.id "
                    + "WHERE u.id = ? AND o.status = ? ORDER BY o.created_at DESC LIMIT 20 OFFSET 0";

    private SqlParser cachedParser;
    private RuleEngine engine;
    private SmartDataSourceProxy proxy;
    private long missCounter;

    @Setup
    public void setup() {
        cachedParser = new SqlParser(ParserConfig.defaults());
        cachedParser.parse(SAMPLE_SQL); // warm cache

        List<SqlRule> rules = new ArrayList<>(RulePresets.allRecommended());
        rules.add(LedgerAppendOnlyRule.of("ledger_entries"));
        rules.add(PiiColumnAccessRule.advisory());

        engine = new RuleEngine(
                cachedParser,
                new RuleRegistry(rules),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false);

        proxy = new SmartDataSourceProxy(stubDataSource(), engine);
    }

    @Benchmark
    public SqlStatementInfo parseCacheHit() {
        return cachedParser.parse(SAMPLE_SQL);
    }

    @Benchmark
    public SqlStatementInfo parseCacheMiss() {
        SqlParser fresh = new SqlParser(new ParserConfig(
                100_000, Duration.ofSeconds(2), 1, Duration.ofSeconds(1)));
        return fresh.parse("SELECT id, name FROM users WHERE id = " + (++missCounter));
    }

    @Benchmark
    public Outcome evaluateFullRulePackCached() {
        return engine.evaluate(SAMPLE_SQL);
    }

    @Benchmark
    public boolean proxyPreparedStatementExecute() throws Exception {
        try (Connection conn = proxy.getConnection();
                PreparedStatement ps = conn.prepareStatement(SAMPLE_SQL)) {
            ps.setLong(1, 42L);
            ps.setString(2, "PAID");
            return ps.execute();
        }
    }

    private static DataSource stubDataSource() {
        ClassLoader cl = SqlOptzBenchmark.class.getClassLoader();
        PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                cl, new Class<?>[] {PreparedStatement.class},
                (p, m, a) -> m.getReturnType() == boolean.class ? Boolean.TRUE : null);
        Connection conn = (Connection) Proxy.newProxyInstance(
                cl, new Class<?>[] {Connection.class},
                (p, m, a) -> "prepareStatement".equals(m.getName()) ? ps : null);
        return (DataSource) Proxy.newProxyInstance(
                cl, new Class<?>[] {DataSource.class},
                (p, m, a) -> "getConnection".equals(m.getName()) ? conn : null);
    }
}
