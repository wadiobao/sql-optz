[![CI](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml/badge.svg)](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.wadiobao/sql-optz-spring-boot-starter?label=Maven%20Central)](https://central.sonatype.com/artifact/io.github.wadiobao/sql-optz-spring-boot-starter)
[![Java](https://img.shields.io/badge/Java-17%2B-ED8B00?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15%20%7C%2016%20%7C%2017-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.x-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0)

**English** | [Tiếng Việt](README.vi.md)

# sql-optz

Fail-closed SQL security guard, PostgreSQL performance linter, provably-safe SQL rewriter, and async `EXPLAIN (FORMAT JSON)` analyzer for Java 17+ and Spring Boot 3.

## Modules

| Module | Purpose |
|---|---|
| `core` | PostgreSQL-dialect JSqlParser wrapper with Caffeine summary cache, fail-closed `RuleEngine`, `SchemaMetadata` API, `SafeSqlRewriter`, Fintech rule pack, `AuditLogListener`, Micrometer metrics |
| `jdbc-proxy` | `SmartDataSourceProxy` (`Connection` / `Statement` / `PreparedStatement` / `CallableStatement` / batch), PostgreSQL `JdbcMetadataExtractor`, and `AsyncExplainAnalyzer` |
| `spring-boot-starter` | Zero-code Spring Boot 3 auto-configuration via `SqlOptzDataSourceBeanPostProcessor` and `sql-optz.*` properties |
| `testkit` | Shared Testcontainers PostgreSQL fixture (`PostgresFixture`) for integration & differential tests *(not published)* |
| `benchmarks` | JMH microbenchmarks (`-Pbenchmark`) measuring per-statement overhead *(not published)* |
| `demo` | Standalone Spring Boot 3 + Docker Compose fintech demo application |

## Installation

Available on **Maven Central** (no extra `<repositories>` required):

```xml
<dependency>
  <groupId>io.github.wadiobao</groupId>
  <artifactId>sql-optz-spring-boot-starter</artifactId>
  <version>0.1.0</version>
</dependency>
```

For plain Java / JDBC without Spring Boot, depend on `sql-optz-core` or `sql-optz-jdbc-proxy` directly.

## Quick Start (Spring Boot)

```yaml
sql-optz:
  enabled: true
  default-mode: SUGGEST       # OFF | OBSERVE | SUGGEST | ENFORCE
  dry-run: false
  read-only: false
  strict-semicolon: true
  rules:
    GUARD_MULTI_STATEMENT: ENFORCE
    GUARD_WRITE_WITHOUT_WHERE: ENFORCE
    GUARD_LEDGER_APPEND_ONLY: ENFORCE
  lint:
    large-offset: 1000
  metadata:
    enabled: true
    cache-ttl: 5m
  explain:
    enabled: true              # Planner-only EXPLAIN (FORMAT JSON) — never ANALYZE
    max-concurrency: 2
    sample-rate: 0.1
    max-per-minute: 30
    dedupe-ttl: 10m
    min-rows-threshold: 1000
    statement-timeout: 500ms
  fintech:
    ledger-tables:
      - ledger_entries
    pii-enabled: true
    pii-blocking: false
  audit:
    enabled: true
    min-severity: ERROR
```

Every Spring-managed `DataSource` bean is automatically wrapped with `SmartDataSourceProxy`. Custom `SqlRule` and `SqlGuardListener` beans are picked up automatically, and Micrometer counters bind automatically whenever a `MeterRegistry` bean is present.

## Built-in Rules

| Rule ID | Category | Severity | Summary |
|---|---|---|---|
| `GUARD_MULTI_STATEMENT` | `GUARD` | `ERROR` | Blocks multi-statement SQL (optional strict interior-semicolon mode) |
| `GUARD_READ_ONLY` | `GUARD` | `ERROR` | Blocks DML, DDL, session/tx control, opaque statements, and non-allowlisted functions |
| `GUARD_TABLE_COLUMN_ALLOWLIST` | `GUARD` | `ERROR` | Restricts access to allow-listed tables and per-table columns |
| `GUARD_WRITE_WITHOUT_WHERE` | `GUARD` | `ERROR` | Blocks `UPDATE`/`DELETE` without `WHERE` or with tautologies (`1 = 1`, `true`), including in CTEs |
| `GUARD_LEDGER_APPEND_ONLY` | `GUARD` | `ERROR` | Enforces append-only immutability on financial ledger tables (allows `SELECT`/`INSERT` only) |
| `LINT_SELECT_STAR` | `LINT` | `INFO` | Flags `SELECT *` and `SELECT table.*` (ignores `COUNT(*)`) |
| `LINT_LEADING_WILDCARD` | `LINT` | `WARN` | Flags `LIKE`/`ILIKE` patterns starting with `%` (literal and `PreparedStatement` `?`) |
| `LINT_LARGE_OFFSET` | `LINT` | `WARN` | Flags `OFFSET` above threshold (default `1000`, literal and `PreparedStatement` `?`) |
| `LINT_FUNCTION_ON_INDEXED_COLUMN` | `LINT` | `WARN` | Flags functions wrapping B-tree leading indexed columns (respects PostgreSQL expression indexes) |
| `LINT_PII_COLUMN_ACCESS` | `LINT` / `GUARD` | `WARN` / `ERROR` | Detects PII column access (and `SELECT *` on tables with PII columns via `SchemaMetadata`) |
| `EXPLAIN_SEQ_SCAN` | Async Explain | `WARN` | Flags estimated `Seq Scan` on large tables via `EXPLAIN (FORMAT JSON)` |

See [docs/rules.md](docs/rules.md) and [docs/limitations.md](docs/limitations.md) for details and security boundaries.

## Safe SQL Rewriter

`SafeSqlRewriter` provides opt-in, fail-safe transformations backed by `SchemaMetadata` and verified by PostgreSQL differential tests (`DifferentialRewriteIT`):
- **`SELECT *` expansion**: Expands `*` and `alias.*` preserving exact PostgreSQL `attnum` column order when all base tables are known and no `NATURAL`/`USING` join is present.
- **`NOT IN` -> `NOT EXISTS`**: Rewrites only when **both** outer and subquery columns are proven `NOT NULL` in `SchemaMetadata`; refuses otherwise to preserve SQL three-valued `NULL` semantics.

## Comparison with `datasource-proxy` and `p6spy`

| Capability | `sql-optz` | `datasource-proxy` | `p6spy` |
|---|---|---|---|
| **Primary goal** | Fail-closed SQL security guard + PostgreSQL lint/explain | JDBC execution listener & tracing | Transparent SQL logging & timing |
| **Fail-closed blocking before DB** | Built-in (`SqlGuardViolationException`, `SO001`–`SO003`) | Manual via custom listener | No |
| **PostgreSQL AST & effect analysis** | Built-in (JSqlParser + Caffeine summary cache) | None | None |
| **Schema & expression-index aware lint** | Built-in (`JdbcMetadataExtractor` + `pg_catalog`) | None | None |
| **Fintech rules & JSON audit log** | Built-in (`LedgerAppendOnlyRule`, `PiiColumnAccessRule`, `AuditLogListener`) | None | None |
| **Literal-safe logging & `ParamHints`** | Never logs SQL literals; inspects `?` safely | Logs parameters if configured | Logs parameters |
| **Spring Boot auto-configuration** | Built-in `BeanPostProcessor` starter | Third-party starter | Third-party starter / URL driver |

## Build, Test, Mutation & JMH Benchmarks

Requires Java 17+:

```bash
# Unit & property-based tests (no Docker required)
./mvnw -B test

# Full verification including PostgreSQL Testcontainers & differential tests
./mvnw -B verify

# Mutation testing (PIT) on core rules, engine, and rewriter
./mvnw -B -Pmutation -pl core test-compile org.pitest:pitest-maven:mutationCoverage

# JMH microbenchmarks (parseCacheHit, parseCacheMiss, evaluateFullRulePackCached, proxyPreparedStatementExecute)
./mvnw -B -Pbenchmark -pl benchmarks -am test-compile
```

## Demo Application

```bash
./mvnw -B -DskipTests install
cd demo
docker compose up -d
mvn spring-boot:run
```

Try endpoints: `GET /demo/customers`, `GET /demo/pii`, `GET /demo/non-sargable`, `POST /demo/ledger/append`, `POST /demo/ledger/tamper` (`403` blocked with `SO001` + JSON audit log), and `GET /actuator/metrics/sqloptz.evaluations.total`.

## Roadmap Progress

- [x] **Phase 1**: Multi-module Maven setup, JSqlParser + Caffeine cache, fail-closed `RuleEngine`, Testcontainers + GitHub Actions CI
- [x] **Phase 2**: Read-only guard, multi-statement guard, `UPDATE`/`DELETE` without `WHERE`, table/column allow-list, basic lint rules, bypass test suite & security docs
- [x] **Phase 3**: `SchemaMetadata` + PostgreSQL `JdbcMetadataExtractor`, `LINT_FUNCTION_ON_INDEXED_COLUMN`, `ParamHints`, `SmartDataSourceProxy`, Spring Boot starter & comparison table
- [x] **Phase 4**: Async `EXPLAIN (FORMAT JSON)` analyzer (`Semaphore`, dedupe, sampling, rate-limit, PG 16+ `GENERIC_PLAN`) & Micrometer metrics
- [x] **Phase 5**: `SafeSqlRewriter`, PostgreSQL differential tests, property-based & PIT mutation testing, JMH benchmarks, Fintech rule pack & JSON audit log, bilingual README, Spring Boot demo & JitPack release config
