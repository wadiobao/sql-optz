package io.github.wadiobao.sqloptz.jdbc.proxy;

import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.jdbc.explain.AsyncExplainAnalyzer;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Objects;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * JDBC {@link DataSource} wrapper that intercepts every {@link Connection}, {@link java.sql.Statement},
 * {@link java.sql.PreparedStatement}, {@link java.sql.CallableStatement}, and batch execution
 * through a {@link RuleEngine}.
 *
 * <p>Statements blocked by an enforcing {@link io.github.wadiobao.sqloptz.api.RuleCategory#GUARD}
 * rule throw {@link io.github.wadiobao.sqloptz.api.SqlGuardViolationException} (a subclass of
 * {@link SQLException}) <em>before</em> reaching the database driver.
 *
 * @since 0.1.0
 */
public final class SmartDataSourceProxy implements DataSource {

    private final DataSource delegate;
    private final RuleEngine engine;
    private final FindingPublisher publisher;
    private final AsyncExplainAnalyzer explainAnalyzer;

    /**
     * Creates a proxy without a {@link FindingPublisher} (blocking still throws exceptions).
     *
     * @param delegate underlying data source; never {@code null}
     * @param engine   rule engine used to evaluate SQL statements; never {@code null}
     */
    public SmartDataSourceProxy(DataSource delegate, RuleEngine engine) {
        this(delegate, engine, null, null);
    }

    /**
     * Creates a proxy with a {@link FindingPublisher} to deliver findings to logs and listeners.
     *
     * @param delegate  underlying data source; never {@code null}
     * @param engine    rule engine used to evaluate SQL statements; never {@code null}
     * @param publisher optional finding publisher; may be {@code null}
     */
    public SmartDataSourceProxy(DataSource delegate, RuleEngine engine, FindingPublisher publisher) {
        this(delegate, engine, publisher, null);
    }

    /**
     * Creates a proxy with optional {@link FindingPublisher} and {@link AsyncExplainAnalyzer}.
     *
     * @param delegate        underlying data source; never {@code null}
     * @param engine          rule engine used to evaluate SQL statements; never {@code null}
     * @param publisher       optional finding publisher; may be {@code null}
     * @param explainAnalyzer optional async EXPLAIN analyzer; may be {@code null}
     */
    public SmartDataSourceProxy(
            DataSource delegate,
            RuleEngine engine,
            FindingPublisher publisher,
            AsyncExplainAnalyzer explainAnalyzer) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.engine = Objects.requireNonNull(engine, "engine");
        this.publisher = publisher;
        this.explainAnalyzer = explainAnalyzer;
    }

    /**
     * Returns the underlying unwrapped {@link DataSource}.
     *
     * @return the delegate data source
     */
    public DataSource delegate() {
        return delegate;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return JdbcProxyHandlers.wrapConnection(delegate.getConnection(), engine, publisher, explainAnalyzer);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return JdbcProxyHandlers.wrapConnection(
                delegate.getConnection(username, password), engine, publisher, explainAnalyzer);
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        return delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }
}
