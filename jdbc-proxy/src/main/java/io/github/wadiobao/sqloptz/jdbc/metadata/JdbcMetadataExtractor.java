package io.github.wadiobao.sqloptz.jdbc.metadata;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import io.github.wadiobao.sqloptz.api.metadata.ColumnMetadata;
import io.github.wadiobao.sqloptz.api.metadata.IndexMetadata;
import io.github.wadiobao.sqloptz.api.metadata.SchemaMetadata;
import io.github.wadiobao.sqloptz.api.metadata.TableMetadata;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Extracts PostgreSQL table, column, and index metadata (including expression/functional indexes)
 * via JDBC catalog queries and caches results with Caffeine.
 *
 * <p>When a table name is unqualified, lookup respects the connection's PostgreSQL
 * {@code search_path} via {@code current_schemas(false)} instead of hardcoding {@code public}.
 *
 * <p>Errors while reading metadata are logged and swallowed (returning {@link Optional#empty()})
 * so advisory lint rules fail open and never disrupt application traffic.
 *
 * @since 0.1.0
 */
public final class JdbcMetadataExtractor implements SchemaMetadata {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcMetadataExtractor.class);

    /** Default cache TTL for schema metadata. */
    public static final Duration DEFAULT_CACHE_TTL = Duration.ofMinutes(5);

    /** Default maximum number of cached table entries. */
    public static final long DEFAULT_MAX_CACHE_SIZE = 1_000L;

    private static final Pattern PG_TYPE_CAST = Pattern.compile("::[a-z0-9_ ]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private static final String SQL_FIND_TABLE_IN_SCHEMA = """
            SELECT c.oid, n.nspname, c.relname
            FROM pg_catalog.pg_class c
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ? AND c.relname = ?
              AND c.relkind IN ('r', 'p', 'v', 'm', 'f')
            LIMIT 1
            """;

    private static final String SQL_COLUMNS = """
            SELECT a.attname,
                   pg_catalog.format_type(a.atttypid, a.atttypmod) AS data_type,
                   NOT a.attnotnull AS is_nullable
            FROM pg_catalog.pg_attribute a
            WHERE a.attrelid = ?
              AND a.attnum > 0
              AND NOT a.attisdropped
            ORDER BY a.attnum
            """;

    private static final String SQL_INDEXES = """
            SELECT ic.relname AS index_name,
                   am.amname AS access_method,
                   i.indisunique,
                   i.indisprimary,
                   k.pos,
                   k.attnum,
                   pg_catalog.pg_get_indexdef(i.indexrelid, k.pos::int, true) AS key_def
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class ic ON ic.oid = i.indexrelid
            JOIN pg_catalog.pg_am am ON am.oid = ic.relam
            CROSS JOIN LATERAL unnest(i.indkey::smallint[]) WITH ORDINALITY AS k(attnum, pos)
            WHERE i.indrelid = ?
              AND i.indisvalid
              AND k.pos <= i.indnkeyatts
            ORDER BY ic.relname, k.pos
            """;

    private final DataSource dataSource;
    private final Cache<String, Optional<TableMetadata>> cache;

    /**
     * Creates an extractor using {@link #DEFAULT_CACHE_TTL} and {@link #DEFAULT_MAX_CACHE_SIZE}.
     *
     * @param dataSource underlying PostgreSQL data source (not wrapped by proxy); never {@code null}
     */
    public JdbcMetadataExtractor(DataSource dataSource) {
        this(dataSource, DEFAULT_CACHE_TTL, DEFAULT_MAX_CACHE_SIZE);
    }

    /**
     * Creates an extractor with custom cache settings.
     *
     * @param dataSource   underlying PostgreSQL data source; never {@code null}
     * @param cacheTtl     duration before cached table metadata expires; never {@code null}
     * @param maxCacheSize maximum number of tables to cache; must be {@code > 0}
     */
    public JdbcMetadataExtractor(DataSource dataSource, Duration cacheTtl, long maxCacheSize) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(cacheTtl, "cacheTtl");
        if (maxCacheSize <= 0) {
            throw new IllegalArgumentException("maxCacheSize must be > 0");
        }
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(maxCacheSize)
                .recordStats()
                .build();
    }

    @Override
    public Optional<TableMetadata> findTable(String schema, String table) {
        if (table == null || table.isBlank()) {
            return Optional.empty();
        }
        String normSchema = (schema == null || schema.isBlank()) ? "" : schema.trim().toLowerCase(Locale.ROOT);
        String normTable = table.trim().toLowerCase(Locale.ROOT);
        String cacheKey = normSchema + ":" + normTable;
        return cache.get(cacheKey, k -> loadTable(normSchema.isEmpty() ? null : normSchema, normTable));
    }

    /** Clears all cached table metadata entries. */
    public void invalidateAll() {
        cache.invalidateAll();
    }

    /** Returns Caffeine cache statistics for observability. */
    public CacheStats cacheStats() {
        return cache.stats();
    }

    private Optional<TableMetadata> loadTable(String schema, String table) {
        try (Connection conn = dataSource.getConnection()) {
            TableOid target = resolveTableOid(conn, schema, table);
            if (target == null) {
                return Optional.empty();
            }
            Map<String, ColumnMetadata> columns = loadColumns(conn, target.oid);
            List<String> columnOrder = new ArrayList<>(columns.keySet());
            List<IndexMetadata> indexes = loadIndexes(conn, target.oid);
            return Optional.of(new TableMetadata(target.schema, target.tableName, columns, columnOrder, indexes));
        } catch (SQLException | RuntimeException e) {
            LOG.warn("failed to extract metadata for table {}.{}: {}", schema, table, e.getMessage());
            return Optional.empty();
        }
    }

    private record TableOid(long oid, String schema, String tableName) {
    }

    private TableOid resolveTableOid(Connection conn, String explicitSchema, String table) throws SQLException {
        if (explicitSchema != null) {
            return queryTableInSchema(conn, explicitSchema, table);
        }
        List<String> schemas = currentSchemas(conn);
        for (String candidateSchema : schemas) {
            TableOid found = queryTableInSchema(conn, candidateSchema, table);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private List<String> currentSchemas(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_catalog.current_schemas(false)");
                ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                Array arr = rs.getArray(1);
                if (arr != null) {
                    Object raw = arr.getArray();
                    if (raw instanceof String[] names) {
                        List<String> result = new ArrayList<>(names.length);
                        for (String name : names) {
                            if (name != null) {
                                result.add(name);
                            }
                        }
                        if (!result.isEmpty()) {
                            return result;
                        }
                    }
                }
            }
        }
        return List.of("public");
    }

    private TableOid queryTableInSchema(Connection conn, String schema, String table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(SQL_FIND_TABLE_IN_SCHEMA)) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new TableOid(rs.getLong(1), rs.getString(2), rs.getString(3));
                }
            }
        }
        return null;
    }

    private Map<String, ColumnMetadata> loadColumns(Connection conn, long tableOid) throws SQLException {
        Map<String, ColumnMetadata> columns = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(SQL_COLUMNS)) {
            ps.setLong(1, tableOid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1).toLowerCase(Locale.ROOT);
                    String type = rs.getString(2);
                    boolean nullable = rs.getBoolean(3);
                    columns.put(name, new ColumnMetadata(name, type, nullable));
                }
            }
        }
        return columns;
    }

    private List<IndexMetadata> loadIndexes(Connection conn, long tableOid) throws SQLException {
        Map<String, IndexBuilder> builders = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(SQL_INDEXES)) {
            ps.setLong(1, tableOid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String idxName = rs.getString(1);
                    String am = rs.getString(2);
                    boolean unique = rs.getBoolean(3);
                    boolean primary = rs.getBoolean(4);
                    short attnum = rs.getShort(6);
                    String keyDef = rs.getString(7);

                    IndexBuilder builder = builders.computeIfAbsent(
                            idxName, n -> new IndexBuilder(n, am, unique, primary));
                    if (attnum > 0 && keyDef != null) {
                        builder.columns.add(stripQuotes(keyDef).toLowerCase(Locale.ROOT));
                    } else if (attnum == 0 && keyDef != null) {
                        builder.expressions.add(normalizeExpression(keyDef));
                    }
                }
            }
        }
        List<IndexMetadata> result = new ArrayList<>(builders.size());
        for (IndexBuilder b : builders.values()) {
            result.add(new IndexMetadata(b.name, b.accessMethod, b.columns, b.expressions, b.unique, b.primary));
        }
        return result;
    }

    /**
     * Normalises a PostgreSQL index expression definition (for example {@code lower((email)::text)})
     * into a canonical signature ({@code lower(email)}) matching {@code FunctionOnColumnRef}.
     */
    static String normalizeExpression(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        s = PG_TYPE_CAST.matcher(s).replaceAll("");
        // Strip outer parentheses wrapping the whole expression
        while (s.startsWith("(") && s.endsWith(")") && isWrappedByOuterParens(s)) {
            s = s.substring(1, s.length() - 1).trim();
        }
        // Collapse redundant single-identifier parens like lower((email)) -> lower(email)
        s = s.replaceAll("\\(\\(([a-z0-9_]+)\\)\\)", "($1)");
        s = WHITESPACE.matcher(s).replaceAll(" ");
        return s;
    }

    private static boolean isWrappedByOuterParens(String s) {
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && i < s.length() - 1) {
                    return false;
                }
            }
        }
        return depth == 0;
    }

    private static String stripQuotes(String s) {
        String trimmed = s.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static final class IndexBuilder {
        final String name;
        final String accessMethod;
        final boolean unique;
        final boolean primary;
        final List<String> columns = new ArrayList<>();
        final Set<String> expressions = new HashSet<>();

        IndexBuilder(String name, String accessMethod, boolean unique, boolean primary) {
            this.name = name;
            this.accessMethod = accessMethod;
            this.unique = unique;
            this.primary = primary;
        }
    }
}
