package io.github.wadiobao.sqloptz.spring;

import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.engine.ModeResolver;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.engine.RuleRegistry;
import io.github.wadiobao.sqloptz.internal.parse.SqlParser;
import io.github.wadiobao.sqloptz.jdbc.metadata.JdbcMetadataExtractor;
import io.github.wadiobao.sqloptz.jdbc.proxy.SmartDataSourceProxy;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Wraps every Spring-managed {@link DataSource} bean with a {@link SmartDataSourceProxy}.
 *
 * <p>Uses {@link ObjectProvider} for lazy resolution to avoid premature bean instantiation during
 * Spring's post-processor registration phase and prevents circular dependencies when attaching a
 * per-{@link DataSource} {@link JdbcMetadataExtractor}.
 *
 * @since 0.1.0
 */
public final class SqlOptzDataSourceBeanPostProcessor implements BeanPostProcessor {

    private final ObjectProvider<SqlOptzProperties> propertiesProvider;
    private final ObjectProvider<SqlParser> parserProvider;
    private final ObjectProvider<RuleRegistry> registryProvider;
    private final ObjectProvider<ModeResolver> modeResolverProvider;
    private final ObjectProvider<FindingPublisher> publisherProvider;

    public SqlOptzDataSourceBeanPostProcessor(
            ObjectProvider<SqlOptzProperties> propertiesProvider,
            ObjectProvider<SqlParser> parserProvider,
            ObjectProvider<RuleRegistry> registryProvider,
            ObjectProvider<ModeResolver> modeResolverProvider,
            ObjectProvider<FindingPublisher> publisherProvider) {
        this.propertiesProvider = propertiesProvider;
        this.parserProvider = parserProvider;
        this.registryProvider = registryProvider;
        this.modeResolverProvider = modeResolverProvider;
        this.publisherProvider = publisherProvider;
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

        SchemaMetadata metadata = props.getMetadata().isEnabled()
                ? new JdbcMetadataExtractor(
                        dataSource,
                        props.getMetadata().getCacheTtl(),
                        props.getMetadata().getMaxCacheSize())
                : SchemaMetadata.EMPTY;

        RuleEngine engine = new RuleEngine(
                parserProvider.getObject(),
                registryProvider.getObject(),
                modeResolverProvider.getObject(),
                Clock.systemUTC(),
                props.isDryRun(),
                metadata);

        return new SmartDataSourceProxy(dataSource, engine, publisherProvider.getIfAvailable());
    }
}
