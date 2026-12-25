package io.github.wadiobao.sqloptz.demo;

import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Interactive endpoints demonstrating {@code sql-optz} guards, fintech rules, lints, and metrics.
 */
@RestController
@RequestMapping("/demo")
public class DemoController {

    private final JdbcTemplate jdbc;

    public DemoController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Safe query (explicit non-PII columns, sargable WHERE). */
    @GetMapping("/customers")
    public List<Map<String, Object>> listCustomers() {
        return jdbc.queryForList("SELECT id, full_name, email FROM customers ORDER BY id LIMIT 20");
    }

    /** Triggers LINT_PII_COLUMN_ACCESS + LINT_SELECT_STAR (advisory). */
    @GetMapping("/pii")
    public List<Map<String, Object>> exposePii() {
        return jdbc.queryForList("SELECT id, full_name, cccd FROM customers");
    }

    /** Triggers LINT_FUNCTION_ON_INDEXED_COLUMN on indexed email column. */
    @GetMapping("/non-sargable")
    public List<Map<String, Object>> nonSargableLookup() {
        return jdbc.queryForList("SELECT id, full_name FROM customers WHERE LOWER(email) = ?", "a@example.com");
    }

    /** Allowed append-only ledger insert. */
    @PostMapping("/ledger/append")
    public Map<String, Object> appendLedger() {
        jdbc.update(
                "INSERT INTO ledger_entries (account_id, amount_cents, entry_type) VALUES (?, ?, ?)",
                1001L, 10000L, "CREDIT");
        return Map.of("status", "appended");
    }

    /** Blocked by GUARD_LEDGER_APPEND_ONLY (SQLState SO001) + structured JSON audit log. */
    @PostMapping("/ledger/tamper")
    public ResponseEntity<Map<String, Object>> tamperLedger() {
        try {
            jdbc.update("UPDATE ledger_entries SET amount_cents = 0 WHERE id = 1");
            return ResponseEntity.ok(Map.of("status", "unexpectedly-allowed"));
        } catch (Exception e) {
            return ResponseEntity.status(403).body(Map.of(
                    "blocked", true,
                    "error", e.getMessage()));
        }
    }
}
