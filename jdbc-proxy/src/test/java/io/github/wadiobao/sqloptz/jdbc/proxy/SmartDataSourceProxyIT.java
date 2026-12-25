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
import io.github.wadiobao.sqloptz.jdbc.metadata.JdbcMetadataExtractor;
import io.github.wadiobao.sqloptz.rule.RulePresets;
import io.github.wadiobao.sqloptz.testkit.PostgresFixture;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SmartDataSourceProxyIT {

    @BeforeEach
    void resetDb() {
        PostgresFixture.reset();
        PostgresFixture.execute(
                "CREATE TABLE users (id BIGSERIAL PRIMARY KEY, email TEXT NOT NULL, created_at TIMESTAMP NOT NULL)",
                "CREATE INDEX idx_users_email ON users (email)",
                "CREATE INDEX idx_users_created_at ON users (created_at)",
                "INSERT INTO users (email, created_at) VALUES ('alice@example.com', NOW()), ('bob@example.com', NOW())");
    }

    @Test
    void blocksUnsafeDeleteBeforeDatabaseAndDetectsIndexAndParamLintsEndToEnd() throws Exception {
        JdbcMetadataExtractor metadata = new JdbcMetadataExtractor(PostgresFixture.dataSource());
        List<Finding> findings = new ArrayList<>();
        FindingPublisher publisher = new FindingPublisher(Severity.INFO, Duration.ZERO, List.of(findings::add));
        RuleEngine engine = new RuleEngine(
                new SqlParser(ParserConfig.defaults()),
                new RuleRegistry(RulePresets.allRecommended()),
                new ModeResolver(Mode.ENFORCE, Map.of()),
                Clock.systemUTC(),
                false,
                metadata);

        SmartDataSourceProxy proxy = new SmartDataSourceProxy(PostgresFixture.dataSource(), engine, publisher);

        try (Connection conn = proxy.getConnection();
                Statement stmt = conn.createStatement()) {
            // 1. Unsafe DELETE is blocked before touching PostgreSQL
            assertThatThrownBy(() -> stmt.executeUpdate("DELETE FROM users"))
                    .isInstanceOf(SqlGuardViolationException.class);

            // Verify both rows are still intact in PostgreSQL
            try (ResultSet rs = stmt.executeQuery("SELECT count(*) FROM users")) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(2);
            }

            // 2. Function on indexed column triggers LINT_FUNCTION_ON_INDEXED_COLUMN
            findings.clear();
            try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM users WHERE LOWER(email) = ?")) {
                ps.setString(1, "alice@example.com");
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                }
            }
            assertThat(findings).extracting(Finding::ruleId).contains("LINT_FUNCTION_ON_INDEXED_COLUMN");

            // 3. Parameterised leading wildcard + large offset
            findings.clear();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id FROM users WHERE email LIKE ? ORDER BY id LIMIT ? OFFSET ?")) {
                ps.setString(1, "%@example.com");
                ps.setInt(2, 10);
                ps.setLong(3, 2000L);
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isFalse();
                }
            }
            assertThat(findings)
                    .extracting(Finding::ruleId)
                    .contains("LINT_LEADING_WILDCARD", "LINT_LARGE_OFFSET");
        }
    }
}
