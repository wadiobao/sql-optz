package io.github.wadiobao.sqloptz.spring;

import io.github.wadiobao.sqloptz.api.EvaluationMetrics;
import io.github.wadiobao.sqloptz.api.SqlGuardListener;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.explain.ExplainMetrics;
import io.github.wadiobao.sqloptz.audit.AuditLogListener;
import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.ParserConfig;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import io.github.wadiobao.sqloptz.metrics.MicrometerSqlOptzMetrics;
import io.github.wadiobao.sqloptz.rule.fintech.LedgerAppendOnlyRule;
import io.github.wadiobao.sqloptz.rule.fintech.PiiColumnAccessRule;
import io.github.wadiobao.sqloptz.rule.guard.MultiStatementRule;
import io.github.wadiobao.sqloptz.rule.guard.ReadOnlyGuardRule;
import io.github.wadiobao.sqloptz.rule.guard.WriteWithoutWhereRule;
import io.github.wadiobao.sqloptz.rule.lint.FunctionOnIndexedColumnRule;
import io.github.wadiobao.sqloptz.rule.lint.LargeOffsetRule;
import io.github.wadiobao.sqloptz.rule.lint.LeadingWildcardRule;
import io.github.wadiobao.sqloptz.rule.lint.SelectStarRule;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Boot auto-configuration for {@code sql-optz}.
 *
 * <p>Automatically registers {@link SqlParser}, {@link RuleRegistry} (merging built-in rules with
 * any user-defined {@link SqlRule} beans), {@link ModeResolver}, {@link FindingPublisher},
 * optional Micrometer metrics when a {@link MeterRegistry} bean is present, and a
 * {@link SqlOptzDataSourceBeanPostProcessor} that wraps every {@link DataSource} bean.
 *
 * @since 0.1.0
 */
@AutoConfiguration
@ConditionalOnClass(DataSource.class)
@ConditionalOnProperty(prefix = "sql-optz", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(SqlOptzProperties.class)
public class SqlOptzAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ParserConfig sqlOptzParserConfig() {
        return ParserConfig.defaults();
    }

    @Bean
    @ConditionalOnMissingBean
    public SqlParser sqlOptzSqlParser(ParserConfig parserConfig) {
        return new SqlParser(parserConfig);
    }

    @Bean
    @ConditionalOnMissingBean
    public ModeResolver sqlOptzModeResolver(SqlOptzProperties properties) {
        return new ModeResolver(properties.getDefaultMode(), properties.getRules());
    }

    @Bean
    @ConditionalOnMissingBean
    public FindingPublisher sqlOptzFindingPublisher(
            SqlOptzProperties properties,
            ObjectProvider<SqlGuardListener> listenersProvider) {
        List<SqlGuardListener> listeners = new ArrayList<>(listenersProvider.orderedStream().toList());
        if (properties.getAudit().isEnabled()) {
            listeners.add(new AuditLogListener(properties.getAudit().getMinSeverity()));
        }
        return new FindingPublisher(properties.getMinSeverity(), properties.getLogThrottle(), listeners);
    }

    @Bean
    @ConditionalOnMissingBean
    public RuleRegistry sqlOptzRuleRegistry(
            SqlOptzProperties properties,
            ObjectProvider<SqlRule> customRulesProvider) {
        Map<String, SqlRule> byId = new LinkedHashMap<>();
        register(byId, new MultiStatementRule(properties.isStrictSemicolon()));
        if (properties.isReadOnly()) {
            register(byId, new ReadOnlyGuardRule());
        }
        register(byId, new WriteWithoutWhereRule());
        if (!properties.getFintech().getLedgerTables().isEmpty()) {
            register(byId, new LedgerAppendOnlyRule(properties.getFintech().getLedgerTables()));
        }
        register(byId, new SelectStarRule());
        register(byId, new LeadingWildcardRule());
        register(byId, new LargeOffsetRule(properties.getLint().getLargeOffset()));
        register(byId, new FunctionOnIndexedColumnRule());
        if (properties.getFintech().isPiiEnabled()) {
            List<String> piiCols = properties.getFintech().getPiiColumns();
            var patterns = piiCols.isEmpty() ? PiiColumnAccessRule.DEFAULT_PII_PATTERNS : piiCols;
            register(byId, properties.getFintech().isPiiBlocking()
                    ? PiiColumnAccessRule.strict(patterns)
                    : PiiColumnAccessRule.advisory(patterns));
        }

        // User-provided SqlRule beans are added (and override built-ins with the same ID).
        customRulesProvider.orderedStream().forEach(rule -> byId.put(rule.id(), rule));
        return new RuleRegistry(new ArrayList<>(byId.values()));
    }

    @Bean
    public static SqlOptzDataSourceBeanPostProcessor sqlOptzDataSourceBeanPostProcessor(
            ObjectProvider<SqlOptzProperties> propertiesProvider,
            ObjectProvider<SqlParser> parserProvider,
            ObjectProvider<RuleRegistry> registryProvider,
            ObjectProvider<ModeResolver> modeResolverProvider,
            ObjectProvider<FindingPublisher> publisherProvider,
            ObjectProvider<ExplainMetrics> explainMetricsProvider,
            ObjectProvider<EvaluationMetrics> evaluationMetricsProvider) {
        return new SqlOptzDataSourceBeanPostProcessor(
                propertiesProvider,
                parserProvider,
                registryProvider,
                modeResolverProvider,
                publisherProvider,
                explainMetricsProvider,
                evaluationMetricsProvider);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class MicrometerConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean
        MicrometerSqlOptzMetrics sqlOptzMicrometerMetrics(MeterRegistry registry, SqlParser parser) {
            MicrometerSqlOptzMetrics metrics = new MicrometerSqlOptzMetrics(registry);
            metrics.bindParserCache(parser);
            return metrics;
        }
    }

    private static void register(Map<String, SqlRule> byId, SqlRule rule) {
        byId.put(rule.id(), rule);
    }
}
