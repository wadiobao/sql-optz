package io.github.wadiobao.sqloptz.jdbc.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.explain.ExplainConfig;
import io.github.wadiobao.sqloptz.api.explain.ExplainMetrics.Result;
import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class AsyncExplainAnalyzerTest {

    @Test
    void rewritesJdbcPlaceholdersIgnoringStringsAndComments() {
        String sql = "SELECT '?' AS q, $$?$$ AS d, $tag$?$tag$ AS t, E'it\\'s ?' AS e, "
                + "id FROM users /* ? */ WHERE data ?? 'k' AND a = ? AND b = ? -- ?\n AND c = 'it''s ?'";
        AsyncExplainAnalyzer.PlaceholderRewrite rewritten = AsyncExplainAnalyzer.rewriteJdbcPlaceholders(sql);

        assertThat(rewritten.parameterCount()).isEqualTo(2);
        assertThat(rewritten.sql()).contains("WHERE data ?? 'k' AND a = $1 AND b = $2");
        assertThat(rewritten.sql()).contains("'?'");
        assertThat(rewritten.sql()).contains("$$?$$");
        assertThat(rewritten.sql()).contains("$tag$?$tag$");
        assertThat(rewritten.sql()).contains("E'it\\'s ?'");
        assertThat(rewritten.sql()).contains("/* ? */");
        assertThat(rewritten.sql()).contains("'it''s ?'");
    }

    @Test
    void deduplicatesRateLimitsAndSkipsNonSelectStatements() {
        List<Result> events = new CopyOnWriteArrayList<>();
        SqlParser parser = new SqlParser(ParserConfig.defaults());
        ExplainConfig config = new ExplainConfig(
                true, 2, 1.0, 2, Duration.ofMinutes(5), 1_000L, Duration.ofMillis(500));
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-25T10:00:00Z"), ZoneOffset.UTC);

        String samplePlan = "[{\"Plan\":{\"Node Type\":\"Index Scan\",\"Relation Name\":\"users\",\"Plan Rows\":1}}]";
        DataSource stubDs = stubExplainDataSource(samplePlan, 16, null);

        try (AsyncExplainAnalyzer analyzer = new AsyncExplainAnalyzer(
                stubDs, parser, null, config, events::add, fixedClock)) {

            // Non-SELECT is never submitted
            assertThat(analyzer.submitIfEligible("DELETE FROM users WHERE id = 1")).isFalse();

            // First submission succeeds; identical SQL is deduped
            assertThat(analyzer.submitIfEligible("SELECT id FROM users WHERE id = 1")).isTrue();
            assertThat(analyzer.submitIfEligible("SELECT id FROM users WHERE id = 1")).isFalse();
            assertThat(events).contains(Result.DROPPED_DEDUPE);

            // Second distinct SQL succeeds (reaches maxPerMinute = 2); third is rate-limited
            assertThat(analyzer.submitIfEligible("SELECT id FROM users WHERE id = 2")).isTrue();
            assertThat(analyzer.submitIfEligible("SELECT id FROM users WHERE id = 3")).isFalse();
            assertThat(events).contains(Result.DROPPED_RATE_LIMIT);
        }
    }

    @Test
    void emitsFindingOnLargeSeqScanAndDropsWhenSemaphoreBusy() throws Exception {
        List<Result> events = new CopyOnWriteArrayList<>();
        List<Finding> findings = new CopyOnWriteArrayList<>();
        CountDownLatch findingLatch = new CountDownLatch(1);
        FindingPublisher publisher = new FindingPublisher(Severity.INFO, Duration.ZERO, List.of(f -> {
            findings.add(f);
            findingLatch.countDown();
        }));

        String seqScanPlan = "[{\"Plan\":{\"Node Type\":\"Seq Scan\",\"Relation Name\":\"orders\",\"Plan Rows\":9500}}]";
        CountDownLatch holdWorker = new CountDownLatch(1);
        DataSource slowDs = stubExplainDataSource(seqScanPlan, 16, holdWorker);

        ExplainConfig config = new ExplainConfig(
                true, 1, 1.0, 100, Duration.ZERO, 1_000L, Duration.ofMillis(500));
        try (AsyncExplainAnalyzer analyzer = new AsyncExplainAnalyzer(
                slowDs, new SqlParser(ParserConfig.defaults()), publisher, config, events::add)) {

            // Occupy the single semaphore permit
            assertThat(analyzer.submitIfEligible("SELECT id FROM orders WHERE status = 'NEW'")).isTrue();
            // Second concurrent submission must be dropped immediately without blocking
            assertThat(analyzer.submitIfEligible("SELECT id FROM orders WHERE status = 'OLD'")).isFalse();
            assertThat(events).contains(Result.DROPPED_BUSY);

            // Release worker and verify EXPLAIN_SEQ_SCAN finding is emitted
            holdWorker.countDown();
            assertThat(findingLatch.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(findings)
                    .hasSize(1)
                    .first()
                    .satisfies(f -> {
                        assertThat(f.ruleId()).isEqualTo(AsyncExplainAnalyzer.RULE_ID);
                        assertThat(f.severity()).isEqualTo(Severity.WARN);
                        assertThat(f.message()).contains("orders");
                    });
        }
    }

    private static DataSource stubExplainDataSource(String planJson, int pgMajorVersion, CountDownLatch gate) {
        ClassLoader cl = AsyncExplainAnalyzerTest.class.getClassLoader();
        DatabaseMetaData meta = (DatabaseMetaData) Proxy.newProxyInstance(
                cl, new Class<?>[] {DatabaseMetaData.class}, (p, m, a) -> {
                    if ("getDatabaseMajorVersion".equals(m.getName())) {
                        return pgMajorVersion;
                    }
                    return null;
                });
        return (DataSource) Proxy.newProxyInstance(cl, new Class<?>[] {DataSource.class}, (p, m, a) -> {
            if (!"getConnection".equals(m.getName())) {
                return null;
            }
            return Proxy.newProxyInstance(cl, new Class<?>[] {Connection.class}, (cp, cm, ca) -> {
                if ("getMetaData".equals(cm.getName())) {
                    return meta;
                }
                if ("createStatement".equals(cm.getName())) {
                    return Proxy.newProxyInstance(cl, new Class<?>[] {Statement.class}, (sp, sm, sa) -> {
                        if ("executeQuery".equals(sm.getName())) {
                            if (gate != null) {
                                gate.await(3, TimeUnit.SECONDS);
                            }
                            final boolean[] hasNext = {true};
                            return Proxy.newProxyInstance(cl, new Class<?>[] {ResultSet.class}, (rp, rm, ra) -> {
                                if ("next".equals(rm.getName())) {
                                    boolean n = hasNext[0];
                                    hasNext[0] = false;
                                    return n;
                                }
                                if ("getString".equals(rm.getName())) {
                                    return planJson;
                                }
                                return null;
                            });
                        }
                        return null;
                    });
                }
                return null;
            });
        });
    }
}
