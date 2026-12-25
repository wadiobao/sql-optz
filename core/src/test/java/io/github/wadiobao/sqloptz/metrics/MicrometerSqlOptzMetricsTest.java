package io.github.wadiobao.sqloptz.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.explain.ExplainMetrics.Result;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MicrometerSqlOptzMetricsTest {

    @Test
    void recordsEvaluationsFindingsExplainAndParserCacheStats() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerSqlOptzMetrics metrics = new MicrometerSqlOptzMetrics(registry);

        metrics.recordEvaluation(true);
        metrics.recordEvaluation(true);
        metrics.recordEvaluation(false);

        metrics.onFinding(new Finding(
                "LINT_SELECT_STAR", Severity.INFO, Mode.SUGGEST, "abc123",
                "SELECT * returns every column", "List columns", null, Instant.now()));

        metrics.record(Result.SUBMITTED);
        metrics.record(Result.SEQ_SCAN);
        metrics.record(Result.DROPPED_DEDUPE);

        SqlParser parser = new SqlParser(ParserConfig.defaults());
        metrics.bindParserCache(parser);
        parser.parse("SELECT 1");
        parser.parse("SELECT 1"); // cache hit

        assertThat(registry.get("sqloptz.evaluations.total").tag("outcome", "allowed").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("sqloptz.evaluations.total").tag("outcome", "blocked").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("sqloptz.findings.total")
                .tag("rule", "LINT_SELECT_STAR")
                .tag("severity", "INFO")
                .tag("mode", "SUGGEST")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("sqloptz.explain.total").tag("result", "submitted").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("sqloptz.explain.total").tag("result", "seq_scan").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("sqloptz.explain.total").tag("result", "dropped_dedupe").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("sqloptz.parser.cache.hits").functionCounter().count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(registry.get("sqloptz.parser.cache.misses").functionCounter().count())
                .isGreaterThanOrEqualTo(1.0);
    }
}
