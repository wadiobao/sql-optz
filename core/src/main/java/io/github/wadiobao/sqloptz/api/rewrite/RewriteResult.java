package io.github.wadiobao.sqloptz.api.rewrite;

import java.util.List;
import java.util.Objects;

/**
 * Immutable outcome of running a {@link SqlRewriter}.
 *
 * <p>When a rewrite cannot be proven semantically equivalent, {@link #rewritten()} is
 * {@code false}, {@link #sql()} equals the original SQL text verbatim, and
 * {@link #skippedReason()} explains why.
 *
 * @param rewritten       {@code true} if at least one safe transformation was applied
 * @param sql             the resulting SQL (or original SQL if unchanged); never {@code null}
 * @param appliedRewrites identifiers of transformations applied; never {@code null}, unmodifiable
 * @param skippedReason   short reason if skipped/unchanged, or {@code null} when rewritten
 * @since 0.1.0
 */
public record RewriteResult(
        boolean rewritten,
        String sql,
        List<String> appliedRewrites,
        String skippedReason) {

    public RewriteResult {
        Objects.requireNonNull(sql, "sql");
        appliedRewrites = List.copyOf(appliedRewrites);
    }

    /** Creates an unchanged (fail-safe) result preserving the original SQL. */
    public static RewriteResult unchanged(String originalSql, String reason) {
        return new RewriteResult(false, originalSql == null ? "" : originalSql, List.of(), reason);
    }

    /** Creates a rewritten result. */
    public static RewriteResult applied(String rewrittenSql, List<String> appliedRewrites) {
        return new RewriteResult(true, rewrittenSql, appliedRewrites, null);
    }
}
