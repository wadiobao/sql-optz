package io.github.wadiobao.sqloptz.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.Finding;
import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.Severity;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuditLogListenerTest {

    @Test
    void emitsEscapedSingleLineJsonAndFiltersBySeverity() {
        List<String> lines = new ArrayList<>();
        AuditLogListener listener = new AuditLogListener(Severity.ERROR, lines::add);

        // Below threshold -> ignored
        listener.onFinding(new Finding(
                "LINT_SELECT_STAR", Severity.INFO, Mode.SUGGEST, "abc123",
                "SELECT * returns every column", null, null, Instant.parse("2026-12-25T10:00:00Z")));
        assertThat(lines).isEmpty();

        // At threshold -> emitted as single-line escaped JSON
        listener.onFinding(new Finding(
                "GUARD_LEDGER_APPEND_ONLY", Severity.ERROR, Mode.ENFORCE, "def456",
                "blocked \"ledger\"\nline2", null, null, Instant.parse("2026-12-25T10:00:01Z")));
        assertThat(lines).hasSize(1);
        String json = lines.get(0);
        assertThat(json).doesNotContain("\n");
        assertThat(json).contains("\"event\":\"SQL_GUARD_AUDIT\"");
        assertThat(json).contains("\"ruleId\":\"GUARD_LEDGER_APPEND_ONLY\"");
        assertThat(json).contains("\"statementId\":\"def456\"");
        assertThat(json).contains("blocked \\\"ledger\\\"\\nline2");
    }
}
