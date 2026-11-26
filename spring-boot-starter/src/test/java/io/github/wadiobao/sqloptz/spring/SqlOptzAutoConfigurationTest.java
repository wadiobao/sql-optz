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
        ctx.register(SqlOptzAutoConfiguration.class);
        for (Class<?> cfg : configs) {
            ctx.register(cfg);
        }
        ctx.refresh();
        return ctx;
    }

    @Configuration
    static class SampleDataSourceConfig {
        @Bean
        DataSource dataSource() {
            return (DataSource) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {DataSource.class},
                    (p, m, a) -> null);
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
