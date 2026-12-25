package io.github.wadiobao.sqloptz.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.jdbc.proxy.SmartDataSourceProxy;
import io.github.wadiobao.sqloptz.metrics.MicrometerSqlOptzMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Proxy;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

class SqlOptzAutoConfigurationTest {

    @Test
    void wrapsDataSourceAndRegistersDefaultRules() {
        try (AnnotationConfigApplicationContext ctx = createContext(Map.of(
                "sql-optz.default-mode", "ENFORCE",
                "sql-optz.read-only", "true",
                "sql-optz.metadata.enabled", "false"), SampleDataSourceConfig.class)) {

            DataSource ds = ctx.getBean(DataSource.class);
            assertThat(ds).isInstanceOf(SmartDataSourceProxy.class);

            RuleRegistry registry = ctx.getBean(RuleRegistry.class);
            assertThat(registry.rules())
                    .extracting(SqlRule::id)
                    .contains(
                            "GUARD_MULTI_STATEMENT",
                            "GUARD_READ_ONLY",
                            "GUARD_WRITE_WITHOUT_WHERE",
                            "LINT_SELECT_STAR",
                            "LINT_LEADING_WILDCARD",
                            "LINT_LARGE_OFFSET",
                            "LINT_FUNCTION_ON_INDEXED_COLUMN");

            ModeResolver resolver = ctx.getBean(ModeResolver.class);
            assertThat(resolver.modeOf(registry.rules().get(0))).isEqualTo(Mode.ENFORCE);
        }
    }

    @Test
    void registersCustomUserRuleBeans() {
        try (AnnotationConfigApplicationContext ctx = createContext(
                Map.of("sql-optz.metadata.enabled", "false"),
                SampleDataSourceConfig.class,
                CustomRuleConfig.class)) {

            RuleRegistry registry = ctx.getBean(RuleRegistry.class);
            assertThat(registry.rules()).extracting(SqlRule::id).contains("LINT_CUSTOM_RULE");
        }
    }

    @Test
    void wiresMicrometerMetricsAndExplainWhenMeterRegistryPresent() throws Exception {
        try (AnnotationConfigApplicationContext ctx = createContext(
                Map.of(
                        "sql-optz.metadata.enabled", "false",
                        "sql-optz.explain.enabled", "true"),
                SampleDataSourceConfig.class,
                MetricsConfig.class)) {

            DataSource ds = ctx.getBean(DataSource.class);
            assertThat(ds).isInstanceOf(SmartDataSourceProxy.class);
            assertThat(ctx.getBean(MicrometerSqlOptzMetrics.class)).isNotNull();
            MeterRegistry registry = ctx.getBean(MeterRegistry.class);
            assertThat(registry.find("sqloptz.parser.cache.hits").functionCounter()).isNotNull();

            // Executing a statement through the wrapped DataSource increments evaluation counters
            try (var conn = ds.getConnection(); var stmt = conn.createStatement()) {
                stmt.executeQuery("SELECT 1");
            }
            assertThat(registry.get("sqloptz.evaluations.total").tag("outcome", "allowed").counter().count())
                    .isEqualTo(1.0);
        }
    }

    @Test
    void registersFintechRulesAndAuditListenerFromProperties() {
        try (AnnotationConfigApplicationContext ctx = createContext(
                Map.of(
                        "sql-optz.metadata.enabled", "false",
                        "sql-optz.fintech.ledger-tables[0]", "ledger_entries",
                        "sql-optz.fintech.pii-enabled", "true",
                        "sql-optz.audit.enabled", "true"),
                SampleDataSourceConfig.class)) {

            RuleRegistry registry = ctx.getBean(RuleRegistry.class);
            assertThat(registry.rules())
                    .extracting(SqlRule::id)
                    .contains("GUARD_LEDGER_APPEND_ONLY", "LINT_PII_COLUMN_ACCESS");
        }
    }

    @Test
    void doesNotWrapWhenDisabled() {
        try (AnnotationConfigApplicationContext ctx = createContext(
                Map.of("sql-optz.enabled", "false"),
                SampleDataSourceConfig.class)) {

            DataSource ds = ctx.getBean(DataSource.class);
            assertThat(ds).isNotInstanceOf(SmartDataSourceProxy.class);
        }
    }

    private static AnnotationConfigApplicationContext createContext(Map<String, Object> props, Class<?>... configs) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        // Register user configurations before auto-configuration, matching Spring Boot's order.
        for (Class<?> cfg : configs) {
            ctx.register(cfg);
        }
        ctx.register(SqlOptzAutoConfiguration.class);
        ctx.refresh();
        return ctx;
    }

    @Configuration
    static class SampleDataSourceConfig {
        @Bean
        DataSource dataSource() {
            ClassLoader cl = getClass().getClassLoader();
            java.sql.Statement stubStmt = (java.sql.Statement) Proxy.newProxyInstance(
                    cl, new Class<?>[] {java.sql.Statement.class}, (p, m, a) -> null);
            java.sql.Connection stubConn = (java.sql.Connection) Proxy.newProxyInstance(
                    cl, new Class<?>[] {java.sql.Connection.class}, (p, m, a) -> {
                        if ("createStatement".equals(m.getName())) {
                            return stubStmt;
                        }
                        return null;
                    });
            return (DataSource) Proxy.newProxyInstance(
                    cl,
                    new Class<?>[] {DataSource.class},
                    (p, m, a) -> "getConnection".equals(m.getName()) ? stubConn : null);
        }
    }

    @Configuration
    static class MetricsConfig {
        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Configuration
    static class CustomRuleConfig {
        @Bean
        SqlRule customRule() {
            return new SqlRule() {
                @Override
                public String id() {
                    return "LINT_CUSTOM_RULE";
                }

                @Override
                public RuleCategory category() {
                    return RuleCategory.LINT;
                }

                @Override
                public RuleResult detect(RuleContext context) {
                    return RuleResult.pass();
                }
            };
        }
    }
}
