package io.github.wadiobao.sqloptz.jdbc.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.metadata.TableMetadata;
import io.github.wadiobao.sqloptz.testkit.PostgresFixture;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcMetadataExtractorIT {

    @BeforeEach
    void resetDb() {
        PostgresFixture.reset();
        PostgresFixture.execute(
                "CREATE TABLE users ("
                        + "id BIGSERIAL PRIMARY KEY, "
                        + "email TEXT NOT NULL, "
                        + "tenant_id BIGINT NOT NULL, "
                        + "status TEXT, "
                        + "bio TEXT)",
                "CREATE UNIQUE INDEX idx_users_email ON users (email)",
                "CREATE INDEX idx_users_tenant_status ON users (tenant_id, status)",
                "CREATE INDEX idx_users_lower_email ON users (LOWER(email))");
    }

    @Test
    void extractsColumnsCompositeIndexesAndExpressionIndexes() {
        JdbcMetadataExtractor extractor = new JdbcMetadataExtractor(PostgresFixture.dataSource());

        Optional<TableMetadata> tableOpt = extractor.findTable("users");
        assertThat(tableOpt).isPresent();
        TableMetadata table = tableOpt.get();

        assertThat(table.schema()).isEqualTo("public");
        assertThat(table.columns().keySet()).containsExactlyInAnyOrder("id", "email", "tenant_id", "status", "bio");
        assertThat(table.columns().get("email").nullable()).isFalse();
        assertThat(table.columns().get("bio").nullable()).isTrue();

        assertThat(table.hasBtreeLeadingIndex("id")).isTrue();
        assertThat(table.hasBtreeLeadingIndex("email")).isTrue();
        assertThat(table.hasBtreeLeadingIndex("tenant_id")).isTrue();
        // Second column of composite index (tenant_id, status) is NOT leading
        assertThat(table.hasBtreeLeadingIndex("status")).isFalse();
        assertThat(table.hasBtreeLeadingIndex("bio")).isFalse();

        // Functional / expression index LOWER(email)
        assertThat(table.hasExpressionIndex("lower(email)")).isTrue();
        assertThat(table.hasExpressionIndex("upper(email)")).isFalse();

        // Second lookup hits Caffeine cache
        extractor.findTable("users");
        assertThat(extractor.cacheStats().hitCount()).isGreaterThanOrEqualTo(1);
    }
}
