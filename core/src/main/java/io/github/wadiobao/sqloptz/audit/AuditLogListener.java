package io.github.wadiobao.sqloptz.audit;

import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlGuardListener;
import java.util.Objects;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Emits single-line structured JSON audit records for security findings and blocked SQL
 * statements, suitable for banking/fintech SIEM ingestion.
 *
 * <p>Guarantees zero SQL literal leakage: only the statement hash ({@link Finding#fingerprint()}),
 * rule ID, severity, mode, timestamp, and safe message are serialised. Dependency-free (no Jackson
 * required).
 *
 * @since 0.1.0
 */
public final class AuditLogListener implements SqlGuardListener {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("io.github.wadiobao.sqloptz.audit");

    private final Severity minSeverity;
    private final Consumer<String> sink;

    /**
     * Creates an audit listener logging findings at or above {@link Severity#ERROR} to SLF4J
     * logger {@code io.github.wadiobao.sqloptz.audit}.
     */
    public AuditLogListener() {
        this(Severity.ERROR, AUDIT_LOG::warn);
    }

    /**
     * Creates an audit listener with a configurable minimum severity.
     *
     * @param minSeverity minimum severity to record; never {@code null}
     */
    public AuditLogListener(Severity minSeverity) {
        this(minSeverity, AUDIT_LOG::warn);
    }

    /**
     * Creates an audit listener writing formatted JSON lines to a custom sink (for SIEM
     * forwarding or deterministic tests).
     *
     * @param minSeverity minimum severity to record; never {@code null}
     * @param sink        target receiving each single-line JSON record; never {@code null}
     */
    public AuditLogListener(Severity minSeverity, Consumer<String> sink) {
        this.minSeverity = Objects.requireNonNull(minSeverity, "minSeverity");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    @Override
    public void onFinding(Finding finding) {
        Objects.requireNonNull(finding, "finding");
        if (!finding.severity().isAtLeast(minSeverity)) {
            return;
        }
        sink.accept(formatJson(finding));
    }

    static String formatJson(Finding f) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"event\":\"SQL_GUARD_AUDIT\"");
        sb.append(",\"timestamp\":\"");
        escapeJson(sb, f.at().toString());
        sb.append("\",\"ruleId\":\"");
        escapeJson(sb, f.ruleId());
        sb.append("\",\"severity\":\"");
        escapeJson(sb, f.severity().name());
        sb.append("\",\"mode\":\"");
        escapeJson(sb, f.mode().name());
        sb.append("\",\"statementId\":\"");
        escapeJson(sb, f.fingerprint());
        sb.append("\",\"message\":\"");
        escapeJson(sb, f.message());
        sb.append("\"}");
        return sb.toString();
    }

    private static void escapeJson(StringBuilder sb, String value) {
        if (value == null) {
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
    }
}
