package io.github.wadiobao.sqloptz.spring;

import io.github.wadiobao.sqloptz.api.EvaluationMetrics;
import io.github.wadiobao.sqloptz.api.explain.ExplainConfig;
import io.github.wadiobao.sqloptz.api.explain.ExplainMetrics;
import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import io.github.wadiobao.sqloptz.jdbc.explain.AsyncExplainAnalyzer;
import io.github.wadiobao.sqloptz.jdbc.metadata.JdbcMetadataExtractor;
import io.github.wadiobao.sqloptz.jdbc.proxy.SmartDataSourceProxy;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Wraps every Spring-managed {@link DataSource} bean with a {@link SmartDataSourceProxy},
 * attaching a per-{@link DataSource} {@link JdbcMetadataExtractor} and optional
 * {@link AsyncExplainAnalyzer}.
 *
 * <p>Uses {@link ObjectProvider} for lazy resolution to avoid premature bean instantiation and
 * circular dependencies during Spring's post-processor registration phase.
 *
 * @since 0.1.0
 */
public final class SqlOptzDataSourceBeanPostProcessor implements BeanPostProcessor, DisposableBean {

    private final ObjectProvider<SqlOptzProperties> propertiesProvider;
    private final ObjectProvider<SqlParser> parserProvider;
    private final ObjectProvider<RuleRegistry> registryProvider;
    private final ObjectProvider<ModeResolver> modeResolverProvider;
    private final ObjectProvider<FindingPublisher> publisherProvider;
    private final ObjectProvider<ExplainMetrics> explainMetricsProvider;
    private final ObjectProvider<EvaluationMetrics> evaluationMetricsProvider;
    private final Map<String, AsyncExplainAnalyzer> explainAnalyzersByBean = new ConcurrentHashMap<>();

    public SqlOptzDataSourceBeanPostProcessor(
            ObjectProvider<SqlOptzProperties> propertiesProvider,
            ObjectProvider<SqlParser> parserProvider,
            ObjectProvider<RuleRegistry> registryProvider,
            ObjectProvider<ModeResolver> modeResolverProvider,
            ObjectProvider<FindingPublisher> publisherProvider,
            ObjectProvider<ExplainMetrics> explainMetricsProvider,
            ObjectProvider<EvaluationMetrics> evaluationMetricsProvider) {
        this.propertiesProvider = propertiesProvider;
        this.parserProvider = parserProvider;
        this.registryProvider = registryProvider;
        this.modeResolverProvider = modeResolverProvider;
        this.publisherProvider = publisherProvider;
        this.explainMetricsProvider = explainMetricsProvider;
        this.evaluationMetricsProvider = evaluationMetricsProvider;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (!(bean instanceof DataSource dataSource) || bean instanceof SmartDataSourceProxy) {
            return bean;
        }
        SqlOptzProperties props = propertiesProvider.getObject();
        if (!props.isEnabled()) {
            return bean;
        }

        SqlParser parser = parserProvider.getObject();
        FindingPublisher publisher = publisherProvider.getIfAvailable();

        SchemaMetadata metadata = props.getMetadata().isEnabled()
                ? new JdbcMetadataExtractor(
                        dataSource,
                        props.getMetadata().getCacheTtl(),
                        props.getMetadata().getMaxCacheSize())
                : SchemaMetadata.EMPTY;

        EvaluationMetrics evaluationMetrics = evaluationMetricsProvider.getIfAvailable(() -> EvaluationMetrics.NOOP);

        RuleEngine engine = new RuleEngine(
                parser,
                registryProvider.getObject(),
                modeResolverProvider.getObject(),
                Clock.systemUTC(),
                props.isDryRun(),
                metadata,
                evaluationMetrics);

        AsyncExplainAnalyzer explainAnalyzer = null;
        ExplainConfig explainConfig = props.getExplain().toExplainConfig();
        if (explainConfig.enabled()) {
            ExplainMetrics explainMetrics = explainMetricsProvider.getIfAvailable(() -> ExplainMetrics.NOOP);
            explainAnalyzer = new AsyncExplainAnalyzer(dataSource, parser, publisher, explainConfig, explainMetrics);
            AsyncExplainAnalyzer previous = explainAnalyzersByBean.put(beanName, explainAnalyzer);
            if (previous != null) {
                previous.close();
            }
        }

        return new SmartDataSourceProxy(dataSource, engine, publisher, explainAnalyzer);
    }

    @Override
    public void destroy() {
        for (AsyncExplainAnalyzer analyzer : explainAnalyzersByBean.values()) {
            analyzer.close();
        }
        explainAnalyzersByBean.clear();
    }
}
