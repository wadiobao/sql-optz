package io.github.wadiobao.sqloptz.jdbc.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlGuardViolationException;
import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import io.github.wadiobao.sqloptz.rule.RulePresets;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class SmartDataSourceProxyTest {

    @Test
    void blocksUnsafeStatementsBeforeReachingDriver() throws Exception {
        AtomicInteger driverExecutions = new AtomicInteger();
        DataSource stubDs = stubDataSource(driverExecutions);

        List<Finding> findings = new ArrayList<>();
        RuleEngine engine = new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(RulePresets.allRecommended()),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false);
        FindingPublisher publisher = new FindingPublisher(Severity.INFO, Duration.ZERO, List.of(findings::add));

        SmartDataSourceProxy proxy = new SmartDataSourceProxy(stubDs, engine, publisher);

        try (Connection conn = proxy.getConnection();
                Statement stmt = conn.createStatement()) {
            assertThatThrownBy(() -> stmt.executeUpdate("DELETE FROM users"))
                    .isInstanceOf(SqlGuardViolationException.class)
                    .satisfies(e -> assertThat(((SqlGuardViolationException) e).getSQLState()).isEqualTo("SO001"));
            assertThat(driverExecutions.get()).isZero();

            // Batch statement is also blocked before addBatch reaches driver
            assertThatThrownBy(() -> stmt.addBatch("UPDATE users SET active = false WHERE 1 = 1"))
                    .isInstanceOf(SqlGuardViolationException.class);
            assertThat(driverExecutions.get()).isZero();

            // Safe statement reaches driver
            stmt.executeUpdate("DELETE FROM users WHERE id = 1");
            assertThat(driverExecutions.get()).isEqualTo(1);
        }
    }

    @Test
    void capturesPreparedStatementParamHintsWithoutLeakingLiterals() throws Exception {
        AtomicInteger driverExecutions = new AtomicInteger();
        DataSource stubDs = stubDataSource(driverExecutions);

        List<Finding> findings = new ArrayList<>();
        RuleEngine engine = new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(RulePresets.basicLints(100)),
                new ModeResolver(Mode.SUGGEST, Map.of()),
                Clock.systemUTC(),
                false);
        FindingPublisher publisher = new FindingPublisher(Severity.INFO, Duration.ZERO, List.of(findings::add));

        SmartDataSourceProxy proxy = new SmartDataSourceProxy(stubDs, engine, publisher);
        String secret = "sensitive_user_token";

        try (Connection conn = proxy.getConnection();
                PreparedStatement ps = conn.prepareStatement(
                        "SELECT id FROM users WHERE email LIKE ? ORDER BY id LIMIT ? OFFSET ?")) {
            ps.setString(1, "%" + secret);
            ps.setInt(2, 20);
            ps.setLong(3, 5000L);
            ps.executeQuery();

            assertThat(driverExecutions.get()).isEqualTo(1);
            assertThat(findings)
                    .extracting(Finding::ruleId)
                    .containsExactlyInAnyOrder("LINT_LEADING_WILDCARD", "LINT_LARGE_OFFSET");
            assertThat(findings).allSatisfy(f -> assertThat(f.message()).doesNotContain(secret));

            // clearParameters resets hints
            findings.clear();
            ps.clearParameters();
            ps.setString(1, "alice%");
            ps.setInt(2, 20);
            ps.setLong(3, 10L);
            ps.executeQuery();
            assertThat(findings).isEmpty();
        }
    }

    @Test
    void interceptsCallableStatements() throws Exception {
        AtomicInteger driverExecutions = new AtomicInteger();
        DataSource stubDs = stubDataSource(driverExecutions);

        RuleEngine readOnlyEngine = new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(RulePresets.readOnly(false)),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false);
        SmartDataSourceProxy proxy = new SmartDataSourceProxy(stubDs, readOnlyEngine);

        try (Connection conn = proxy.getConnection();
                CallableStatement cs = conn.prepareCall("CALL mutate_data()")) {
            assertThatThrownBy(cs::execute).isInstanceOf(SqlGuardViolationException.class);
            assertThat(driverExecutions.get()).isZero();
        }
    }

    @Test
    void supportsStandardJdbcUnwrapAndIsWrapperFor() throws SQLException {
        DataSource stubDs = stubDataSource(new AtomicInteger());
        RuleEngine engine = new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(RulePresets.allRecommended()),
                new ModeResolver(Mode.OBSERVE, Map.of()),
                Clock.systemUTC(),
                false);
        SmartDataSourceProxy proxy = new SmartDataSourceProxy(stubDs, engine);

        assertThat(proxy.isWrapperFor(SmartDataSourceProxy.class)).isTrue();
        assertThat(proxy.unwrap(SmartDataSourceProxy.class)).isSameAs(proxy);
        assertThat(proxy.delegate()).isSameAs(stubDs);
    }

    private static DataSource stubDataSource(AtomicInteger execCounter) {
        ClassLoader cl = SmartDataSourceProxyTest.class.getClassLoader();
        Statement stubStmt = (Statement) Proxy.newProxyInstance(cl, new Class<?>[] {Statement.class}, (p, m, a) -> {
            if (m.getName().startsWith("execute") || "addBatch".equals(m.getName())) {
                execCounter.incrementAndGet();
            }
            return defaultValue(m.getReturnType());
        });
        PreparedStatement stubPs = (PreparedStatement) Proxy.newProxyInstance(
                cl, new Class<?>[] {PreparedStatement.class}, (p, m, a) -> {
                    if (m.getName().startsWith("execute") || "addBatch".equals(m.getName())) {
                        execCounter.incrementAndGet();
                    }
                    return defaultValue(m.getReturnType());
                });
        CallableStatement stubCs = (CallableStatement) Proxy.newProxyInstance(
                cl, new Class<?>[] {CallableStatement.class}, (p, m, a) -> {
                    if (m.getName().startsWith("execute") || "addBatch".equals(m.getName())) {
                        execCounter.incrementAndGet();
                    }
                    return defaultValue(m.getReturnType());
                });
        Connection stubConn = (Connection) Proxy.newProxyInstance(cl, new Class<?>[] {Connection.class}, (p, m, a) -> {
            if ("createStatement".equals(m.getName())) {
                return stubStmt;
            }
            if ("prepareStatement".equals(m.getName())) {
                return stubPs;
            }
            if ("prepareCall".equals(m.getName())) {
                return stubCs;
            }
            return defaultValue(m.getReturnType());
        });
        return (DataSource) Proxy.newProxyInstance(cl, new Class<?>[] {DataSource.class}, (p, m, a) -> {
            if ("getConnection".equals(m.getName())) {
                return stubConn;
            }
            return defaultValue(m.getReturnType());
        });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }
}
