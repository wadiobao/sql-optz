[![CI](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml/badge.svg)](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml)

# sql-optz

SQL guard and lint library for Java & PostgreSQL: blocks unsafe statements fail-closed, flags performance anti-patterns, and integrates cleanly into JDBC / Spring Boot applications.

## Modules

| Module | Purpose |
|---|---|
| `core` | PostgreSQL-dialect JSqlParser wrapper with Caffeine AST cache, fail-closed `RuleEngine`, and built-in `GUARD` / `LINT` rules |
| `jdbc-proxy` | JDBC `DataSource` / `Connection` / `Statement` proxy and metadata extractor *(Phase 3 — in progress)* |
| `spring-boot-starter` | Spring Boot auto-configuration via `BeanPostProcessor` *(Phase 3 — planned)* |
| `testkit` | Shared Testcontainers PostgreSQL fixture for integration tests |

## Quick Start (`core`)

```java
SqlParser parser = new SqlParser(ParserConfig.defaults());
RuleRegistry registry = new RuleRegistry(List.of(
        new MultiStatementRule(false),
        new ReadOnlyGuardRule(),
        new WriteWithoutWhereRule(),
        TableColumnAllowlistRule.builder()
                .allowTable("users", "id", "name")
                .allowTable("orders")
                .build(),
        new SelectStarRule(),
        new LeadingWildcardRule(),
        new LargeOffsetRule(1000)
));

RuleEngine engine = new RuleEngine(
        parser,
        registry,
        new ModeResolver(Mode.ENFORCE, Map.of()),
        Clock.systemUTC(),
        false
);

Outcome outcome = engine.evaluate("SELECT id, name FROM users WHERE id = 1");
if (!outcome.allowed()) {
    throw outcome.violation(); // SqlGuardViolationException (SQLState SO001/SO002/SO003)
}
```

## Built-in Rules

| Rule ID | Category | Default Severity | Summary |
|---|---|---|---|
| `GUARD_MULTI_STATEMENT` | `GUARD` | `ERROR` | Blocks multi-statement SQL (optional strict semicolon mode) |
| `GUARD_READ_ONLY` | `GUARD` | `ERROR` | Blocks DML, DDL, session/tx control, opaque statements, and non-allowlisted functions |
| `GUARD_TABLE_COLUMN_ALLOWLIST` | `GUARD` | `ERROR` | Restricts access to allow-listed tables and per-table columns |
| `GUARD_WRITE_WITHOUT_WHERE` | `GUARD` | `ERROR` | Blocks `UPDATE`/`DELETE` without `WHERE` |
| `LINT_SELECT_STAR` | `LINT` | `INFO` | Flags `SELECT *` and `SELECT table.*` (ignores `COUNT(*)`) |
| `LINT_LEADING_WILDCARD` | `LINT` | `WARN` | Flags `LIKE`/`ILIKE` patterns starting with `%` |
| `LINT_LARGE_OFFSET` | `LINT` | `WARN` | Flags literal `OFFSET` above threshold (default `1000`) |

See [docs/rules.md](docs/rules.md) for rule details and [docs/limitations.md](docs/limitations.md) for security boundaries.

## Build & Test

Requires Java 17+:

```bash
./mvnw -B -pl core test
```

## Roadmap Progress

- [x] **Phase 1**: Multi-module Maven setup, JSqlParser + Caffeine AST cache, fail-closed `RuleEngine`, Testcontainers + GitHub Actions CI
- [x] **Phase 2**: Read-only guard, multi-statement guard, `UPDATE`/`DELETE` without `WHERE`, table/column allow-list, basic lint rules (`SELECT *`, `LIKE '%x'`, large `OFFSET`), bypass test suite & security docs
- [ ] **Phase 3**: JDBC `MetadataExtractor`, index-aware rules, `SmartDataSourceProxy`, Spring Boot starter
- [ ] **Phase 4**: Async `EXPLAIN (FORMAT JSON)` analyzer & Micrometer metrics
- [ ] **Phase 5**: Safe SQL rewrite, differential/property/mutation tests, JMH benchmarks, fintech rule pack, release
