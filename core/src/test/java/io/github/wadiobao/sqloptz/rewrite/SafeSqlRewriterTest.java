package io.github.wadiobao.sqloptz.rewrite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.metadata.ColumnMetadata;
import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.api.metadata.TableMetadata;
import io.github.wadiobao.sqloptz.api.rewrite.RewriteOptions;
import io.github.wadiobao.sqloptz.api.rewrite.RewriteResult;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SafeSqlRewriterTest {

    private final SafeSqlRewriter rewriter = new SafeSqlRewriter();

    private static SchemaMetadata schema() {
        Map<String, ColumnMetadata> userCols = new LinkedHashMap<>();
        userCols.put("id", new ColumnMetadata("id", "bigint", false));
        userCols.put("email", new ColumnMetadata("email", "text", false));
        userCols.put("nickname", new ColumnMetadata("nickname", "text", true));
        TableMetadata users = new TableMetadata(
                "public", "users", userCols, List.of("id", "email", "nickname"), List.of());

        Map<String, ColumnMetadata> orderCols = new LinkedHashMap<>();
        orderCols.put("order_id", new ColumnMetadata("order_id", "bigint", false));
        orderCols.put("user_id", new ColumnMetadata("user_id", "bigint", false));
        orderCols.put("promo_user_id", new ColumnMetadata("promo_user_id", "bigint", true));
        TableMetadata orders = new TableMetadata(
                "public", "orders", orderCols, List.of("order_id", "user_id", "promo_user_id"), List.of());

        return (s, t) -> {
            if ("users".equalsIgnoreCase(t)) {
                return Optional.of(users);
            }
            if ("orders".equalsIgnoreCase(t)) {
                return Optional.of(orders);
            }
            return Optional.empty();
        };
    }

    @Test
    void expandsSelectStarPreservingColumnOrderAndJoinQualifiers() {
        RewriteResult single = rewriter.rewrite(
                "SELECT * FROM users WHERE id = 1", schema(), RewriteOptions.selectStarOnly());
        assertThat(single.rewritten()).isTrue();
        assertThat(single.appliedRewrites()).containsExactly(SafeSqlRewriter.REWRITE_SELECT_STAR);
        assertThat(single.sql()).isEqualToIgnoringCase("SELECT id, email, nickname FROM users WHERE id = 1");

        RewriteResult joined = rewriter.rewrite(
                "SELECT u.*, o.order_id FROM users u JOIN orders o ON o.user_id = u.id",
                schema(), RewriteOptions.selectStarOnly());
        assertThat(joined.rewritten()).isTrue();
        assertThat(joined.sql()).isEqualToIgnoringCase(
                "SELECT u.id, u.email, u.nickname, o.order_id FROM users u JOIN orders o ON o.user_id = u.id");
    }

    @Test
    void refusesSelectStarWhenMetadataMissingOrNaturalJoinUsed() {
        RewriteResult missing = rewriter.rewrite(
                "SELECT * FROM unknown_table", schema(), RewriteOptions.allSafe());
        assertThat(missing.rewritten()).isFalse();
        assertThat(missing.sql()).isEqualTo("SELECT * FROM unknown_table");

        RewriteResult natural = rewriter.rewrite(
                "SELECT * FROM users NATURAL JOIN orders", schema(), RewriteOptions.allSafe());
        assertThat(natural.rewritten()).isFalse();
        assertThat(natural.sql()).isEqualTo("SELECT * FROM users NATURAL JOIN orders");

        RewriteResult into = rewriter.rewrite(
                "SELECT * INTO backup_users FROM users", schema(), RewriteOptions.allSafe());
        assertThat(into.rewritten()).isFalse();

        RewriteResult grouped = rewriter.rewrite(
                "SELECT * FROM users GROUP BY id", schema(), RewriteOptions.allSafe());
        assertThat(grouped.rewritten()).isFalse();
    }

    @Test
    void rewritesNotInToNotExistsOnlyWhenBothColumnsAreNotNull() {
        // Both users.id and orders.user_id are NOT NULL -> provably safe
        RewriteResult safe = rewriter.rewrite(
                "SELECT id FROM users WHERE id NOT IN (SELECT user_id FROM orders)",
                schema(), RewriteOptions.allSafe());
        assertThat(safe.rewritten()).isTrue();
        assertThat(safe.appliedRewrites()).containsExactly(SafeSqlRewriter.REWRITE_NOT_IN_TO_NOT_EXISTS);
        assertThat(safe.sql().toUpperCase()).contains("NOT EXISTS");
        assertThat(safe.sql()).contains("orders.user_id = users.id");

        // orders.promo_user_id is NULLABLE -> MUST refuse rewrite to preserve NULL semantics!
        String nullableSql = "SELECT id FROM users WHERE id NOT IN (SELECT promo_user_id FROM orders)";
        RewriteResult refused = rewriter.rewrite(nullableSql, schema(), RewriteOptions.allSafe());
        assertThat(refused.rewritten()).isFalse();
        assertThat(refused.sql()).isEqualTo(nullableSql);
        assertThat(refused.skippedReason()).containsIgnoringCase("nullable");
    }

    @Test
    void refusesRewriteWhenSubqueryAndOuterQualifiersCollide() {
        String sql = "SELECT id FROM users WHERE id NOT IN (SELECT id FROM users)";
        RewriteResult res = rewriter.rewrite(sql, schema(), RewriteOptions.allSafe());
        assertThat(res.rewritten()).isFalse();
        assertThat(res.sql()).isEqualTo(sql);
    }
}
