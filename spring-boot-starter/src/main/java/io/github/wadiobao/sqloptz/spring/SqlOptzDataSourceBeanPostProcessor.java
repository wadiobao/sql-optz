package io.github.wadiobao.sqloptz.spring;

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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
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
    private final List<AsyncExplainAnalyzer> explainAnalyzers = new CopyOnWriteArrayList<>();

    public SqlOptzDataSourceBeanPostProcessor(
            ObjectProvider<SqlOptzProperties> propertiesProvider,
            ObjectProvider<SqlParser> parserProvider,
            ObjectProvider<RuleRegistry> registryProvider,
            ObjectProvider<ModeResolver> modeResolverProvider,
            ObjectProvider<FindingPublisher> publisherProvider,
            ObjectProvider<ExplainMetrics> explainMetricsProvider) {
        this.propertiesProvider = propertiesProvider;
        this.parserProvider = parserProvider;
        this.registryProvider = registryProvider;
        this.modeResolverProvider = modeResolverProvider;
        this.publisherProvider = publisherProvider;
        this.explainMetricsProvider = explainMetricsProvider;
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

        RuleEngine engine = new RuleEngine(
                parser,
                registryProvider.getObject(),
                modeResolverProvider.getObject(),
                Clock.systemUTC(),
                props.isDryRun(),
                metadata);

        AsyncExplainAnalyzer explainAnalyzer = null;
        ExplainConfig explainConfig = props.getExplain().toExplainConfig();
        if (explainConfig.enabled()) {
            ExplainMetrics explainMetrics = explainMetricsProvider.getIfAvailable(() -> ExplainMetrics.NOOP);
            explainAnalyzer = new AsyncExplainAnalyzer(dataSource, parser, publisher, explainConfig, explainMetrics);
            explainAnalyzers.add(explainAnalyzer);
        }

        return new SmartDataSourceProxy(dataSource, engine, publisher, explainAnalyzer);
    }

    @Override
    public void destroy() {
        for (AsyncExplainAnalyzer analyzer : explainAnalyzers) {
            analyzer.close();
        }
        explainAnalyzers.clear();
    }
}
