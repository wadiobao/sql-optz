package io.github.wadiobao.sqloptz.jdbc.rewrite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.rewrite.RewriteOptions;
import io.github.wadiobao.sqloptz.api.rewrite.RewriteResult;
import io.github.wadiobao.sqloptz.jdbc.metadata.JdbcMetadataExtractor;
import io.github.wadiobao.sqloptz.rewrite.SafeSqlRewriter;
import io.github.wadiobao.sqloptz.testkit.PostgresFixture;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Differential tests executing original SQL and rewritten SQL side-by-side against real
 * PostgreSQL ({@link PostgresFixture}) to prove semantic equivalence (columns, ordering, NULLs).
 */
class DifferentialRewriteIT {

    private final SafeSqlRewriter rewriter = new SafeSqlRewriter();

    @BeforeEach
    void setupData() {
        PostgresFixture.reset();
        PostgresFixture.execute(
                "CREATE TABLE users (id BIGINT NOT NULL PRIMARY KEY, email TEXT NOT NULL, nickname TEXT)",
                "CREATE TABLE orders (order_id BIGINT NOT NULL PRIMARY KEY, user_id BIGINT NOT NULL, ref_user_id BIGINT)",
                "INSERT INTO users VALUES (1, 'a@example.com', 'alice'), (2, 'b@example.com', NULL), (3, 'c@example.com', 'charlie')",
                "INSERT INTO orders VALUES (10, 1, 1), (11, 2, NULL)");
    }

    @Test
    void selectStarAndNotInRewritesProduceIdenticalResultsOnPostgres() throws Exception {
        JdbcMetadataExtractor schema = new JdbcMetadataExtractor(PostgresFixture.dataSource());

        List<String> queries = List.of(
                "SELECT * FROM users ORDER BY id",
                "SELECT u.*, o.order_id FROM users u LEFT JOIN orders o ON o.user_id = u.id ORDER BY u.id, o.order_id",
                "SELECT id, email FROM users WHERE id NOT IN (SELECT user_id FROM orders) ORDER BY id");

        for (String originalSql : queries) {
            RewriteResult result = rewriter.rewrite(originalSql, schema, RewriteOptions.allSafe());
            assertThat(result.rewritten()).as(originalSql).isTrue();

            QuerySnapshot original = runQuery(originalSql);
            QuerySnapshot rewritten = runQuery(result.sql());

            assertThat(rewritten.columnLabels).as("columns for " + originalSql).isEqualTo(original.columnLabels);
            assertThat(rewritten.rows).as("rows for " + originalSql).isEqualTo(original.rows);
        }
    }

    @Test
    void nullableNotInIsNotRewrittenAndPreservesEmptyThreeValuedResult() throws Exception {
        JdbcMetadataExtractor schema = new JdbcMetadataExtractor(PostgresFixture.dataSource());
        // ref_user_id contains NULL, so SQL NOT IN must return 0 rows (NOT EXISTS would wrongly return 2 rows!)
        String sql = "SELECT id FROM users WHERE id NOT IN (SELECT ref_user_id FROM orders) ORDER BY id";

        RewriteResult result = rewriter.rewrite(sql, schema, RewriteOptions.allSafe());
        assertThat(result.rewritten()).isFalse();
        assertThat(runQuery(result.sql()).rows).isEmpty();
    }

    private record QuerySnapshot(List<String> columnLabels, List<List<Object>> rows) {
    }

    private static QuerySnapshot runQuery(String sql) throws Exception {
        try (Connection conn = PostgresFixture.dataSource().getConnection();
                Statement stmt = conn.createStatement();
                ResultSet rs = stmt.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int cols = meta.getColumnCount();
            List<String> labels = new ArrayList<>(cols);
            for (int i = 1; i <= cols; i++) {
                labels.add(meta.getColumnLabel(i));
            }
            List<List<Object>> rows = new ArrayList<>();
            while (rs.next()) {
                List<Object> row = new ArrayList<>(cols);
                for (int i = 1; i <= cols; i++) {
                    row.add(rs.getObject(i));
                }
                rows.add(row);
            }
            return new QuerySnapshot(labels, rows);
        }
    }
}
