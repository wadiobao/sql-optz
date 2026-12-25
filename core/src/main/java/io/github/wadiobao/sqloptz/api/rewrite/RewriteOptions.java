package io.github.wadiobao.sqloptz.api.rewrite;

/**
 * Controls which provably-safe SQL rewrites are permitted by a {@link SqlRewriter}.
 *
 * @param expandSelectStar       expand {@code SELECT *} and {@code SELECT alias.*} using ordered
 *                               table metadata when unambiguous
 * @param rewriteNotInToNotExists rewrite {@code x NOT IN (SELECT y FROM ...)} to
 *                               {@code NOT EXISTS (...)} only when both {@code x} and {@code y}
 *                               are proven {@code NOT NULL} in {@link io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata}
 * @since 0.1.0
 */
public record RewriteOptions(boolean expandSelectStar, boolean rewriteNotInToNotExists) {

    /** Enables all provably-safe rewrites. */
    public static RewriteOptions allSafe() {
        return new RewriteOptions(true, true);
    }

    /** Enables only {@code SELECT *} expansion. */
    public static RewriteOptions selectStarOnly() {
        return new RewriteOptions(true, false);
    }
}
