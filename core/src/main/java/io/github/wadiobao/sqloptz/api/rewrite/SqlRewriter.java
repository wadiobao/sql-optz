package io.github.wadiobao.sqloptz.api.rewrite;

import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;

/**
 * Performs provably-safe, fail-safe SQL rewrites backed by {@link SchemaMetadata}.
 *
 * <p>Implementations must be thread-safe and must never mutate shared AST objects. Whenever
 * semantic equivalence cannot be proven (for example missing metadata, ambiguous aliases, or
 * nullable {@code NOT IN} columns), the original SQL must be returned unchanged.
 *
 * @since 0.1.0
 */
@FunctionalInterface
public interface SqlRewriter {

    /**
     * Attempts to rewrite {@code originalSql} under the given schema and options.
     *
     * @param originalSql input SQL text
     * @param schema      schema metadata used to prove safety; never {@code null}
     * @param options     enabled rewrite rules; never {@code null}
     * @return immutable {@link RewriteResult}; never {@code null}
     */
    RewriteResult rewrite(String originalSql, SchemaMetadata schema, RewriteOptions options);
}
