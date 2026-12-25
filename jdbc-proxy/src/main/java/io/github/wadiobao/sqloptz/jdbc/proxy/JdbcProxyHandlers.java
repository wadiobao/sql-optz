package io.github.wadiobao.sqloptz.jdbc.proxy;

import io.github.wadiobao.sqloptz.api.ParamHints;
import io.github.wadiobao.sqloptz.engine.FindingPublisher;
import io.github.wadiobao.sqloptz.engine.Outcome;
import io.github.wadiobao.sqloptz.engine.RuleEngine;
import io.github.wadiobao.sqloptz.jdbc.explain.AsyncExplainAnalyzer;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Dynamic proxy handlers for {@link Connection}, {@link Statement}, {@link PreparedStatement},
 * and {@link CallableStatement}.
 */
final class JdbcProxyHandlers {

    private static final ClassLoader LOADER = JdbcProxyHandlers.class.getClassLoader();

    private JdbcProxyHandlers() {
    }

    static Connection wrapConnection(
            Connection delegate,
            RuleEngine engine,
            FindingPublisher publisher,
            AsyncExplainAnalyzer explainAnalyzer) {
        return (Connection) Proxy.newProxyInstance(
                LOADER,
                new Class<?>[] {Connection.class},
                new ConnectionHandler(delegate, engine, publisher, explainAnalyzer));
    }

    private static Statement wrapStatement(
            Statement delegate,
            RuleEngine engine,
            FindingPublisher publisher,
            AsyncExplainAnalyzer explainAnalyzer) {
        return (Statement) Proxy.newProxyInstance(
                LOADER,
                new Class<?>[] {Statement.class},
                new StatementHandler(delegate, engine, publisher, explainAnalyzer));
    }

    private static PreparedStatement wrapPreparedStatement(
            PreparedStatement delegate,
            String sql,
            RuleEngine engine,
            FindingPublisher publisher,
            AsyncExplainAnalyzer explainAnalyzer) {
        return (PreparedStatement) Proxy.newProxyInstance(
                LOADER,
                new Class<?>[] {PreparedStatement.class},
                new PreparedStatementHandler(delegate, sql, engine, publisher, explainAnalyzer));
    }

    private static CallableStatement wrapCallableStatement(
            CallableStatement delegate,
            String sql,
            RuleEngine engine,
            FindingPublisher publisher,
            AsyncExplainAnalyzer explainAnalyzer) {
        return (CallableStatement) Proxy.newProxyInstance(
                LOADER,
                new Class<?>[] {CallableStatement.class},
                new PreparedStatementHandler(delegate, sql, engine, publisher, explainAnalyzer));
    }

    private static void evaluateAndEnforce(
            RuleEngine engine,
            FindingPublisher publisher,
            AsyncExplainAnalyzer explainAnalyzer,
            String sql,
            ParamHints hints) throws SQLException {
        Outcome outcome = engine.evaluate(sql, hints);
        if (publisher != null && !outcome.findings().isEmpty()) {
            publisher.publish(outcome.findings());
        }
        if (!outcome.allowed()) {
            throw outcome.violation();
        }
        if (explainAnalyzer != null) {
            explainAnalyzer.submitIfEligible(sql);
        }
    }

    private static Object invokeTarget(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    private static boolean isSqlExecMethod(String name) {
        return "execute".equals(name)
                || "executeQuery".equals(name)
                || "executeUpdate".equals(name)
                || "executeLargeUpdate".equals(name)
                || "addBatch".equals(name);
    }

    private static final class ConnectionHandler implements InvocationHandler {

        private final Connection target;
        private final RuleEngine engine;
        private final FindingPublisher publisher;
        private final AsyncExplainAnalyzer explainAnalyzer;

        ConnectionHandler(
                Connection target,
                RuleEngine engine,
                FindingPublisher publisher,
                AsyncExplainAnalyzer explainAnalyzer) {
            this.target = target;
            this.engine = engine;
            this.publisher = publisher;
            this.explainAnalyzer = explainAnalyzer;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("createStatement".equals(name)) {
                Statement stmt = (Statement) invokeTarget(target, method, args);
                return wrapStatement(stmt, engine, publisher, explainAnalyzer);
            }
            if ("prepareStatement".equals(name) && args != null && args.length >= 1 && args[0] instanceof String sql) {
                PreparedStatement ps = (PreparedStatement) invokeTarget(target, method, args);
                return wrapPreparedStatement(ps, sql, engine, publisher, explainAnalyzer);
            }
            if ("prepareCall".equals(name) && args != null && args.length >= 1 && args[0] instanceof String sql) {
                CallableStatement cs = (CallableStatement) invokeTarget(target, method, args);
                return wrapCallableStatement(cs, sql, engine, publisher, explainAnalyzer);
            }
            return invokeTarget(target, method, args);
        }
    }

    private static final class StatementHandler implements InvocationHandler {

        private final Statement target;
        private final RuleEngine engine;
        private final FindingPublisher publisher;
        private final AsyncExplainAnalyzer explainAnalyzer;

        StatementHandler(
                Statement target,
                RuleEngine engine,
                FindingPublisher publisher,
                AsyncExplainAnalyzer explainAnalyzer) {
            this.target = target;
            this.engine = engine;
            this.publisher = publisher;
            this.explainAnalyzer = explainAnalyzer;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (isSqlExecMethod(method.getName()) && args != null && args.length >= 1 && args[0] instanceof String sql) {
                evaluateAndEnforce(engine, publisher, explainAnalyzer, sql, ParamHints.EMPTY);
            }
            return invokeTarget(target, method, args);
        }
    }

    /**
     * Handles both {@link PreparedStatement} and {@link CallableStatement}, capturing lightweight
     * literal-free {@link ParamHints} on parameter setters and evaluating before execution or batching.
     */
    private static final class PreparedStatementHandler implements InvocationHandler {

        private final PreparedStatement target;
        private final String preparedSql;
        private final RuleEngine engine;
        private final FindingPublisher publisher;
        private final AsyncExplainAnalyzer explainAnalyzer;
        private final Set<Integer> leadingWildcardParams = new HashSet<>();
        private final Map<Integer, Long> numericParams = new HashMap<>();

        PreparedStatementHandler(
                PreparedStatement target,
                String preparedSql,
                RuleEngine engine,
                FindingPublisher publisher,
                AsyncExplainAnalyzer explainAnalyzer) {
            this.target = target;
            this.preparedSql = preparedSql;
            this.engine = engine;
            this.publisher = publisher;
            this.explainAnalyzer = explainAnalyzer;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("clearParameters".equals(name)) {
                leadingWildcardParams.clear();
                numericParams.clear();
                return invokeTarget(target, method, args);
            }

            captureParamHint(name, args);

            if (isSqlExecMethod(name)) {
                if (args != null && args.length >= 1 && args[0] instanceof String adhocSql) {
                    evaluateAndEnforce(engine, publisher, explainAnalyzer, adhocSql, ParamHints.EMPTY);
                } else {
                    ParamHints hints = (leadingWildcardParams.isEmpty() && numericParams.isEmpty())
                            ? ParamHints.EMPTY
                            : new ParamHints(leadingWildcardParams, numericParams);
                    evaluateAndEnforce(engine, publisher, explainAnalyzer, preparedSql, hints);
                }
            }
            return invokeTarget(target, method, args);
        }

        private void captureParamHint(String methodName, Object[] args) {
            if (args == null || args.length < 2 || !(args[0] instanceof Integer index)) {
                return;
            }
            switch (methodName) {
                case "setString", "setNString" -> {
                    numericParams.remove(index);
                    if (args[1] instanceof String s && s.startsWith("%")) {
                        leadingWildcardParams.add(index);
                    } else {
                        leadingWildcardParams.remove(index);
                    }
                }
                case "setInt", "setLong", "setShort", "setByte" -> {
                    leadingWildcardParams.remove(index);
                    if (args[1] instanceof Number n) {
                        numericParams.put(index, n.longValue());
                    }
                }
                case "setObject" -> {
                    if (args[1] instanceof String s) {
                        numericParams.remove(index);
                        if (s.startsWith("%")) {
                            leadingWildcardParams.add(index);
                        } else {
                            leadingWildcardParams.remove(index);
                        }
                    } else if (args[1] instanceof Number n) {
                        leadingWildcardParams.remove(index);
                        numericParams.put(index, n.longValue());
                    } else {
                        leadingWildcardParams.remove(index);
                        numericParams.remove(index);
                    }
                }
                case "setNull" -> {
                    leadingWildcardParams.remove(index);
                    numericParams.remove(index);
                }
                default -> {
                    // Other parameter types do not affect LIKE or OFFSET hints.
                }
            }
        }
    }
}
