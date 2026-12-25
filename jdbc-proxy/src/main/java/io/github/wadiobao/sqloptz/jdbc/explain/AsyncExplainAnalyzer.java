package io.github.wadiobao.sqloptz.jdbc.explain;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlStatementInfo;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import io.github.wadiobao.sqloptz.api.StatementKind;
import io.github.wadiobao.sqloptz.api.explain.ExplainConfig;
import io.github.wadiobao.sqloptz.api.explain.ExplainMetrics;
import io.github.wadiobao.sqloptz.api.explain.ExplainMetrics.Result;
import io.github.wadiobao.sqloptz.api.explain.PlanNode;
import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.engine.Fingerprints;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asynchronously runs PostgreSQL {@code EXPLAIN (FORMAT JSON)} (never {@code ANALYZE}) on
 * eligible {@code SELECT} statements to detect full table scans ({@code Seq Scan}) on large tables
 * without blocking application traffic or overloading the database.
 *
 * <h2>Backpressure &amp; safety controls</h2>
 * <ul>
 *   <li><b>Never uses {@code ANALYZE}:</b> Planner-only estimation; never executes writes or takes locks.</li>
 *   <li><b>Deduplication:</b> Suppresses repeated explains of the same SQL fingerprint within {@link ExplainConfig#dedupeTtl()}.</li>
 *   <li><b>Sampling:</b> Samples eligible statements according to {@link ExplainConfig#sampleRate()}.</li>
 *   <li><b>Rate limiting:</b> Caps explains at {@link ExplainConfig#maxPerMinute()} per minute.</li>
 *   <li><b>Bounded concurrency:</b> Guards execution with a {@link Semaphore} using {@code tryAcquire()}.</li>
 *   <li><b>Parameterised queries:</b> On PostgreSQL 16+, uses {@code EXPLAIN (GENERIC_PLAN, FORMAT JSON)}
 *       after rewriting {@code ?} to {@code $1..$n}. On PostgreSQL 14–15, parameterised statements
 *       are skipped safely rather than substituting fabricated literals.</li>
 * </ul>
 *
 * @since 0.1.0
 */
public final class AsyncExplainAnalyzer implements AutoCloseable {

    /** Rule ID reported in findings when a large Sequential Scan is detected. */
    public static final String RULE_ID = "EXPLAIN_SEQ_SCAN";

    private static final Logger LOG = LoggerFactory.getLogger(AsyncExplainAnalyzer.class);

    private final DataSource dataSource;
    private final SqlParser parser;
    private final FindingPublisher publisher;
    private final ExplainConfig config;
    private final ExplainMetrics metrics;
    private final Clock clock;
    private final Cache<String, Boolean> dedupeCache;
    private final Semaphore concurrencyGuard;
    private final ExecutorService executor;
    private final AtomicLong currentMinute = new AtomicLong(-1L);
    private final AtomicInteger countInMinute = new AtomicInteger(0);

    public AsyncExplainAnalyzer(
            DataSource dataSource,
            SqlParser parser,
            FindingPublisher publisher,
            ExplainConfig config,
            ExplainMetrics metrics) {
        this(dataSource, parser, publisher, config, metrics, Clock.systemUTC());
    }

    AsyncExplainAnalyzer(
            DataSource dataSource,
            SqlParser parser,
            FindingPublisher publisher,
            ExplainConfig config,
            ExplainMetrics metrics,
            Clock clock) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.parser = Objects.requireNonNull(parser, "parser");
        this.publisher = publisher;
        this.config = Objects.requireNonNull(config, "config");
        this.metrics = metrics == null ? ExplainMetrics.NOOP : metrics;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.dedupeCache = Caffeine.newBuilder()
                .expireAfterWrite(config.dedupeTtl())
                .maximumSize(10_000)
                .build();
        this.concurrencyGuard = new Semaphore(config.maxConcurrency());
        this.executor = new ThreadPoolExecutor(
                1,
                config.maxConcurrency(),
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(2, config.maxConcurrency() * 2)),
                r -> {
                    Thread t = new Thread(r, "sqloptz-explain");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Submits a SQL statement for asynchronous {@code EXPLAIN (FORMAT JSON)} analysis if it is a
     * plain read-only {@code SELECT} and passes dedupe, sampling, rate-limit, and concurrency gates.
     *
     * <p>Never blocks and never throws.
     *
     * @param sql the SQL text; may be {@code null}
     * @return {@code true} if submitted to the background worker, {@code false} if skipped/dropped
     */
    public boolean submitIfEligible(String sql) {
        if (!config.enabled() || sql == null || sql.isBlank()) {
            return false;
        }
        SqlStatementInfo info = parser.parse(sql);
        if (!isEligibleRead(info)) {
            return false;
        }

        String fingerprint = Fingerprints.hash(sql);
        if (!config.dedupeTtl().isZero() && dedupeCache.asMap().putIfAbsent(fingerprint, Boolean.TRUE) != null) {
            metrics.record(Result.DROPPED_DEDUPE);
            return false;
        }
        if (config.sampleRate() < 1.0 && ThreadLocalRandom.current().nextDouble() >= config.sampleRate()) {
            metrics.record(Result.DROPPED_SAMPLE);
            return false;
        }
        if (!tryConsumeRateLimit()) {
            metrics.record(Result.DROPPED_RATE_LIMIT);
            return false;
        }
        if (!concurrencyGuard.tryAcquire()) {
            metrics.record(Result.DROPPED_BUSY);
            return false;
        }

        try {
            executor.execute(() -> {
                try {
                    runExplain(sql, fingerprint);
                } finally {
                    concurrencyGuard.release();
                }
            });
            metrics.record(Result.SUBMITTED);
            return true;
        } catch (RejectedExecutionException e) {
            concurrencyGuard.release();
            metrics.record(Result.DROPPED_BUSY);
            return false;
        }
    }

    private static boolean isEligibleRead(SqlStatementInfo info) {
        if (!info.parsed() || info.statements().size() != 1) {
            return false;
        }
        StatementInfo stmt = info.statements().get(0);
        return stmt.kind() == StatementKind.SELECT
                && !stmt.effects().mayModifyData()
                && !stmt.effects().mayModifySchema()
                && !stmt.effects().opaque();
    }

    private boolean tryConsumeRateLimit() {
        long minute = clock.millis() / 60_000L;
        long prev = currentMinute.get();
        if (minute != prev && currentMinute.compareAndSet(prev, minute)) {
            countInMinute.set(0);
        }
        return countInMinute.incrementAndGet() <= config.maxPerMinute();
    }

    private void runExplain(String sql, String fingerprint) {
        PlaceholderRewrite rewritten = rewriteJdbcPlaceholders(sql);
        try (Connection conn = dataSource.getConnection()) {
            try {
                conn.setReadOnly(true);
            } catch (SQLException ignored) {
                // Some pools/drivers disallow changing readOnly; EXPLAIN without ANALYZE is still read-only.
            }

            String explainSql;
            if (rewritten.parameterCount > 0) {
                int majorVersion = conn.getMetaData().getDatabaseMajorVersion();
                if (majorVersion < 16) {
                    metrics.record(Result.SKIPPED_PARAMETERIZED);
                    return;
                }
                explainSql = "EXPLAIN (GENERIC_PLAN, FORMAT JSON) " + rewritten.sql;
            } else {
                explainSql = "EXPLAIN (FORMAT JSON) " + sql;
            }

            String json = executeExplain(conn, explainSql);
            Optional<PlanNode> planOpt = ExplainPlanJsonParser.parse(json);
            if (planOpt.isEmpty()) {
                metrics.record(Result.ERROR);
                return;
            }

            List<PlanNode> seqScans = planOpt.get().findLargeSeqScans(config.minRowsThreshold());
            if (seqScans.isEmpty()) {
                metrics.record(Result.OK);
                return;
            }

            metrics.record(Result.SEQ_SCAN);
            if (publisher != null) {
                List<Finding> findings = new ArrayList<>(seqScans.size());
                Instant now = Instant.now(clock);
                for (PlanNode scan : seqScans) {
                    String relation = scan.relationName() != null ? scan.relationName() : "unknown";
                    findings.add(new Finding(
                            RULE_ID,
                            Severity.WARN,
                            Mode.OBSERVE,
                            fingerprint,
                            "EXPLAIN detected Seq Scan on table '" + relation
                                    + "' (estimated rows >= " + config.minRowsThreshold() + ")",
                            "Add an index supporting the WHERE/JOIN predicate or narrow the query",
                            null,
                            now));
                }
                publisher.publish(findings);
            }
        } catch (SQLException | RuntimeException e) {
            metrics.record(Result.ERROR);
            LOG.debug("async EXPLAIN failed for stmt={}: {}", fingerprint, e.getMessage());
        }
    }

    private String executeExplain(Connection conn, String explainSql) throws SQLException {
        int timeoutSeconds = Math.max(1, (int) Math.ceil(config.statementTimeout().toMillis() / 1000.0));
        try (Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(timeoutSeconds);
            try (ResultSet rs = stmt.executeQuery(explainSql)) {
                StringBuilder sb = new StringBuilder();
                while (rs.next()) {
                    sb.append(rs.getString(1));
                }
                return sb.toString();
            }
        }
    }

    record PlaceholderRewrite(String sql, int parameterCount) {
    }

    /**
     * Rewrites unquoted JDBC {@code ?} placeholders outside string literals and comments into
     * PostgreSQL positional parameters ({@code $1}, {@code $2}, ...) for {@code GENERIC_PLAN}.
     */
    static PlaceholderRewrite rewriteJdbcPlaceholders(String sql) {
        StringBuilder out = new StringBuilder(sql.length() + 16);
        int count = 0;
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : '\0';

            if (inLineComment) {
                out.append(c);
                if (c == '\n') {
                    inLineComment = false;
                }
                continue;
            }
            if (inBlockComment) {
                out.append(c);
                if (c == '*' && next == '/') {
                    out.append(next);
                    i++;
                    inBlockComment = false;
                }
                continue;
            }
            if (inSingleQuote) {
                out.append(c);
                if (c == '\'' && next == '\'') {
                    out.append(next);
                    i++;
                } else if (c == '\'') {
                    inSingleQuote = false;
                }
                continue;
            }
            if (inDoubleQuote) {
                out.append(c);
                if (c == '"' && next == '"') {
                    out.append(next);
                    i++;
                } else if (c == '"') {
                    inDoubleQuote = false;
                }
                continue;
            }

            if (c == '-' && next == '-') {
                inLineComment = true;
                out.append(c).append(next);
                i++;
            } else if (c == '/' && next == '*') {
                inBlockComment = true;
                out.append(c).append(next);
                i++;
            } else if (c == '\'') {
                inSingleQuote = true;
                out.append(c);
            } else if (c == '"') {
                inDoubleQuote = true;
                out.append(c);
            } else if (c == '?') {
                count++;
                out.append('$').append(count);
            } else {
                out.append(c);
            }
        }
        return new PlaceholderRewrite(out.toString(), count);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
