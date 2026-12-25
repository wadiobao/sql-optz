package io.github.wadiobao.sqloptz.api;

import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import java.util.Objects;

/**
 * Read-only view of a statement handed to a {@link SqlRule}.
 *
 * <p>The view is only built for statements that were parsed completely, so a rule can rely on
 * {@link SqlStatementInfo#parsed()} being {@code true}. Statements that could not be analysed
 * never reach a rule; the engine handles them (see {@link RuleCategory}).
 *
 * @param info           what is known about the statements in the text; never {@code null}
 * @param statementId    short identifier of the text, safe to log; it is a hash, not the SQL
 * @param schemaMetadata optional read-only database schema metadata; defaults to
 *                       {@link SchemaMetadata#EMPTY}, never {@code null}
 * @param paramHints     optional literal-free hints about bound {@code PreparedStatement}
 *                       parameters; defaults to {@link ParamHints#EMPTY}, never {@code null}
 * @since 0.1.0
 */
public record RuleContext(
        SqlStatementInfo info,
        String statementId,
        SchemaMetadata schemaMetadata,
        ParamHints paramHints) {

    public RuleContext {
        Objects.requireNonNull(info, "info");
        Objects.requireNonNull(statementId, "statementId");
        Objects.requireNonNull(schemaMetadata, "schemaMetadata");
        Objects.requireNonNull(paramHints, "paramHints");
    }

    /**
     * Convenience constructor when schema metadata and parameter hints are not available.
     */
    public RuleContext(SqlStatementInfo info, String statementId) {
        this(info, statementId, SchemaMetadata.EMPTY, ParamHints.EMPTY);
    }
}
