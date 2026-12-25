[![CI](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml/badge.svg)](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml)

# sql-optz

SQL guard and lint library for Java & PostgreSQL: blocks unsafe statements fail-closed, flags performance anti-patterns (including index-aware and parameterised queries), and integrates transparently into JDBC and Spring Boot applications.

## Modules

| Module | Purpose |
|---|---|
| `core` | PostgreSQL-dialect JSqlParser wrapper with Caffeine summary cache, fail-closed `RuleEngine`, `SchemaMetadata` API, `RulePresets`, and built-in `GUARD` / `LINT` rules |
| `jdbc-proxy` | `SmartDataSourceProxy` (`DataSource` / `Connection` / `Statement` / `PreparedStatement` / `CallableStatement` / batch) and PostgreSQL `JdbcMetadataExtractor` |
| `spring-boot-starter` | Spring Boot 3 auto-configuration via `SqlOptzDataSourceBeanPostProcessor` and `sql-optz.*` properties |
| `testkit` | Shared Testcontainers PostgreSQL fixture for integration tests |

## Quick Start (Spring Boot)

Add `sql-optz-spring-boot-starter` and configure `application.yml`:

```yaml
sql-optz:
  enabled: true
  default-mode: SUGGEST       # OFF | OBSERVE | SUGGEST | ENFORCE
  dry-run: false
  read-only: false
  strict-semicolon: false
  rules:
    GUARD_MULTI_STATEMENT: ENFORCE
    GUARD_WRITE_WITHOUT_WHERE: ENFORCE
  lint:
    large-offset: 1000
  metadata:
    enabled: true
    cache-ttl: 5m
  explain:
    enabled: true              # Async EXPLAIN (FORMAT JSON) only — never ANALYZE
    max-concurrency: 2
    sample-rate: 0.1
    max-per-minute: 30
    dedupe-ttl: 10m
    min-rows-threshold: 1000
    statement-timeout: 500ms
```

Every Spring-managed `DataSource` bean is automatically wrapped with `SmartDataSourceProxy` and paired with a cached `JdbcMetadataExtractor`. Custom `SqlRule` and `SqlGuardListener` beans are picked up automatically.

## Built-in Rules

| Rule ID | Category | Default Severity | Summary |
|---|---|---|---|
| `GUARD_MULTI_STATEMENT` | `GUARD` | `ERROR` | Blocks multi-statement SQL (optional strict semicolon mode) |
| `GUARD_READ_ONLY` | `GUARD` | `ERROR` | Blocks DML, DDL, session/tx control, opaque statements, and non-allowlisted functions |
| `GUARD_TABLE_COLUMN_ALLOWLIST` | `GUARD` | `ERROR` | Restricts access to allow-listed tables and per-table columns |
| `GUARD_WRITE_WITHOUT_WHERE` | `GUARD` | `ERROR` | Blocks `UPDATE`/`DELETE` without `WHERE` or with tautologies (`1 = 1`, `true`), including in CTEs |
| `LINT_SELECT_STAR` | `LINT` | `INFO` | Flags `SELECT *` and `SELECT table.*` (ignores `COUNT(*)`) |
| `LINT_LEADING_WILDCARD` | `LINT` | `WARN` | Flags `LIKE`/`ILIKE` patterns starting with `%` (literal and `PreparedStatement` `?`) |
| `LINT_LARGE_OFFSET` | `LINT` | `WARN` | Flags `OFFSET` above threshold (default `1000`, literal and `PreparedStatement` `?`) |
| `LINT_FUNCTION_ON_INDEXED_COLUMN` | `LINT` | `WARN` | Flags functions wrapping B-tree leading indexed columns (respects PostgreSQL expression indexes) |

See [docs/rules.md](docs/rules.md) for rule details and [docs/limitations.md](docs/limitations.md) for security boundaries.

## Comparison with `datasource-proxy` and `p6spy`

| Capability | `sql-optz` | `datasource-proxy` | `p6spy` |
|---|---|---|---|
| **Primary goal** | Fail-closed SQL security guard + PostgreSQL performance lint | JDBC execution listener / logging & tracing | Transparent SQL logging & timing |
| **Fail-closed blocking before DB** | Yes (`SqlGuardViolationException`, SQLState `SO001`–`SO003`) | Manual via custom listener | No (logging-focused) |
| **PostgreSQL AST & effect analysis** | Built-in (JSqlParser + Caffeine summary cache) | None | None |
| **Schema & expression-index aware lint** | Built-in (`JdbcMetadataExtractor` + `pg_catalog`) | None | None |
| **Literal-safe logging & `ParamHints`** | Never logs SQL literals; inspects `?` safely | Logs bound parameters if configured | Logs bound parameters |
| **Spring Boot auto-configuration** | Built-in `BeanPostProcessor` starter | Via third-party starter | Via third-party starter / JDBC URL driver |

## Build & Test

Requires Java 17+:

```bash
# Unit tests (no Docker required)
./mvnw -B test

# Full verification including PostgreSQL Testcontainers integration tests
./mvnw -B verify
```

## Roadmap Progress

- [x] **Phase 1**: Multi-module Maven setup, JSqlParser + Caffeine cache, fail-closed `RuleEngine`, Testcontainers + GitHub Actions CI
- [x] **Phase 2**: Read-only guard, multi-statement guard, `UPDATE`/`DELETE` without `WHERE`, table/column allow-list, basic lint rules (`SELECT *`, `LIKE '%x'`, large `OFFSET`), bypass test suite & security docs
- [x] **Phase 3**: `SchemaMetadata` + PostgreSQL `JdbcMetadataExtractor`, `LINT_FUNCTION_ON_INDEXED_COLUMN`, `ParamHints`, `SmartDataSourceProxy`, Spring Boot starter & comparison table
- [x] **Phase 4**: Async `EXPLAIN (FORMAT JSON)` analyzer (`Semaphore`, dedupe, sampling, rate-limit, PG 16+ `GENERIC_PLAN`) & Micrometer metrics
- [ ] **Phase 5**: Safe SQL rewrite, differential/property/mutation tests, JMH benchmarks, fintech rule pack, release
