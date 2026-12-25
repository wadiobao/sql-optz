package io.github.wadiobao.sqloptz.rule.fintech;

import io.github.wadiobao.sqloptz.api.ColumnRef;
import io.github.wadiobao.sqloptz.api.RuleCategory;
import io.github.wadiobao.sqloptz.api.RuleContext;
import io.github.wadiobao.sqloptz.api.RuleResult;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.api.SqlRule;
import io.github.wadiobao.sqloptz.api.StatementInfo;
import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.api.metadata.TableMetadata;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Detects access to Personally Identifiable Information (PII) or sensitive financial columns.
 *
 * <p>Supports exact column names and simple {@code *} wildcard globs (for example {@code *_secret},
 * {@code card_*}) to avoid ReDoS risks from arbitrary regular expressions. When
 * {@link SchemaMetadata} is available, also flags {@code SELECT *} against any table containing a
 * matching PII column.
 *
 * <p>Defaults to advisory {@link RuleCategory#LINT} ({@link Severity#WARN}); use
 * {@link #strict(Collection)} to enforce blocking as a {@link RuleCategory#GUARD} rule.
 *
 * @since 0.1.0
 */
public final class PiiColumnAccessRule implements SqlRule {

    /** Default sensitive financial / PII column names and wildcard patterns. */
    public static final Set<String> DEFAULT_PII_PATTERNS = Set.of(
            "ssn",
            "national_id",
            "cccd",
            "tax_id",
            "card_number",
            "pan",
            "cvv",
            "bank_account",
            "iban",
            "password_hash",
            "*_secret",
            "*_token");

    private static final int MAX_NAME_LENGTH = 40;

    private final List<String> patterns;
    private final boolean blocking;

    private PiiColumnAccessRule(Collection<String> patterns, boolean blocking) {
        Objects.requireNonNull(patterns, "patterns");
        List<String> cleaned = new ArrayList<>();
        for (String p : patterns) {
            if (p != null && !p.isBlank()) {
                cleaned.add(p.trim().toLowerCase(Locale.ROOT));
            }
        }
        this.patterns = List.copyOf(cleaned);
        this.blocking = blocking;
    }

    /** Creates an advisory {@link RuleCategory#LINT} rule with {@link #DEFAULT_PII_PATTERNS}. */
    public static PiiColumnAccessRule advisory() {
        return new PiiColumnAccessRule(DEFAULT_PII_PATTERNS, false);
    }

    /** Creates an advisory {@link RuleCategory#LINT} rule with custom PII patterns. */
    public static PiiColumnAccessRule advisory(Collection<String> patterns) {
        return new PiiColumnAccessRule(patterns, false);
    }

    /** Creates a blocking {@link RuleCategory#GUARD} rule with custom PII patterns. */
    public static PiiColumnAccessRule strict(Collection<String> patterns) {
        return new PiiColumnAccessRule(patterns, true);
    }

    @Override
    public String id() {
        return blocking ? "GUARD_PII_COLUMN_ACCESS" : "LINT_PII_COLUMN_ACCESS";
    }

    @Override
    public RuleCategory category() {
        return blocking ? RuleCategory.GUARD : RuleCategory.LINT;
    }

    @Override
    public int order() {
        return blocking ? 45 : 140;
    }

    @Override
    public RuleResult detect(RuleContext context) {
        if (patterns.isEmpty()) {
            return RuleResult.pass();
        }
        SchemaMetadata schema = context.schemaMetadata();
        for (StatementInfo statement : context.info().statements()) {
            for (ColumnRef ref : statement.columns()) {
                String col = stripQuotes(ref.column()).toLowerCase(Locale.ROOT);
                if (matchesAny(col)) {
                    return reportOrBlock(
                            "statement accesses sensitive PII column: " + truncate(col),
                            "Remove the PII column from the query, mask it, or use an audited PII-approved path");
                }
            }
            if (statement.selectsAllColumns() && schema != SchemaMetadata.EMPTY) {
                for (String tableName : statement.tables()) {
                    Optional<TableMetadata> metaOpt = schema.findTable(tableName);
                    if (metaOpt.isEmpty()) {
                        continue;
                    }
                    for (String colName : metaOpt.get().columns().keySet()) {
                        if (matchesAny(colName)) {
                            return reportOrBlock(
                                    "SELECT * on table '" + truncate(metaOpt.get().tableName())
                                            + "' exposes sensitive PII column: " + truncate(colName),
                                    "Replace SELECT * with an explicit list of non-PII columns");
                        }
                    }
                }
            }
        }
        return RuleResult.pass();
    }

    private RuleResult reportOrBlock(String message, String suggestion) {
        return blocking
                ? RuleResult.block(message, suggestion)
                : RuleResult.report(Severity.WARN, message, suggestion);
    }

    private boolean matchesAny(String column) {
        for (String pattern : patterns) {
            if (globMatches(pattern, column)) {
                return true;
            }
        }
        return false;
    }

    /** Linear-time wildcard matching supporting {@code *} without regex backtracking (ReDoS-free). */
    static boolean globMatches(String pattern, String text) {
        int p = 0;
        int t = 0;
        int starIdx = -1;
        int matchIdx = 0;
        while (t < text.length()) {
            if (p < pattern.length() && pattern.charAt(p) == text.charAt(t)) {
                p++;
                t++;
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                starIdx = p;
                matchIdx = t;
                p++;
            } else if (starIdx != -1) {
                p = starIdx + 1;
                matchIdx++;
                t = matchIdx;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') {
            p++;
        }
        return p == pattern.length();
    }

    private static String stripQuotes(String raw) {
        String s = raw.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        return s;
    }

    private static String truncate(String s) {
        return s.length() > MAX_NAME_LENGTH ? s.substring(0, MAX_NAME_LENGTH) + "..." : s;
    }
}
