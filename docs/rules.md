# Built-in Rules

`sql-optz` separates rules into two categories:

- **`GUARD`** — Security rules. In `ENFORCE` mode they block violating statements with `SqlGuardViolationException` (SQLState `SO001`). Unparseable statements or rule errors fail **closed** (`SO002` / `SO003`).
- **`LINT`** — Performance and style rules. Advisory only; they emit findings (`INFO` / `WARN`) and never block execution. Unparseable statements fail **open**.

All rules run in ascending `order()` within their category and never include SQL literal values in messages.

---

## Guard Rules

### `GUARD_MULTI_STATEMENT` (`order = 10`)

Blocks SQL texts containing more than one statement.

- **Default mode**: Uses JSqlParser's PostgreSQL lexer/parser to count statements (`SELECT 'a;b'` and `SELECT 1 /* ; */` are allowed).
- **Strict mode (`new MultiStatementRule(true)`)**: Also blocks any semicolon appearing before the final non-whitespace character, eliminating parser-vs-database disagreement risks.

| Mode | Behaviour |
|---|---|
| `OBSERVE` | Emits `ERROR` finding (no suggestion); statement runs |
| `SUGGEST` | Emits `ERROR` finding with suggestion; statement runs |
| `ENFORCE` | Throws `SqlGuardViolationException` (`SO001`) |

### `GUARD_READ_ONLY` (`order = 20`)

Allows only statements provably limited to reading data. Blocks:

- DML (`INSERT`, `UPDATE`, `DELETE`, `MERGE`, `SELECT ... INTO`, data-modifying CTEs such as `WITH d AS (DELETE ... RETURNING *) SELECT ...`)
- DDL (`CREATE`, `ALTER`, `DROP`, `TRUNCATE`, `GRANT`)
- Session & transaction control (`SET`, `RESET`, `BEGIN`, `COMMIT`, `ROLLBACK`, `LOCK`, `SELECT ... FOR UPDATE`)
- Opaque / unknown-effect statements (`CALL`, `EXECUTE`, `DO`, `EXPLAIN`, unsupported syntax)
- Any function not on the pure-function allow-list (blocks `pg_sleep`, `nextval`, `setval`, `pg_read_file`, `lo_import`, `dblink`, etc. by default)

Custom harmless functions can be added via `ParserConfig.defaults().withPureFunctions(...)`.

| Mode | Behaviour |
|---|---|
| `OBSERVE` / `SUGGEST` | Emits `ERROR` finding; statement runs |
| `ENFORCE` | Throws `SqlGuardViolationException` (`SO001`) |

> Not a substitute for a database role without write privileges. See [limitations.md](limitations.md).

### `GUARD_TABLE_COLUMN_ALLOWLIST` (`order = 30`)

Restricts statements to an explicit allow-list of tables and, optionally, per-table columns.

```java
TableColumnAllowlistRule rule = TableColumnAllowlistRule.builder()
        .allowTable("users", "id", "name")   // table + strict column allow-list
        .allowTable("orders")                 // table allowed, all columns permitted
        .build();
```

Key behaviours:
- Identifiers are matched case-insensitively after stripping surrounding double quotes per dot-separated segment (`"Public"."Users"` matches `public.users`).
- Schema-qualified names must match explicitly so `pg_catalog.users` cannot bypass an unqualified `users` entry.
- Table aliases (`SELECT u.password_hash FROM users u`) and nested subqueries/CTEs are resolved to their underlying table.
- When any referenced table has a column allow-list, wildcard projections (`SELECT *`, `SELECT u.*`) and ambiguous unqualified columns across multiple tables are blocked fail-closed.

| Mode | Behaviour |
|---|---|
| `OBSERVE` / `SUGGEST` | Emits `ERROR` finding; statement runs |
| `ENFORCE` | Throws `SqlGuardViolationException` (`SO001`) |

### `GUARD_WRITE_WITHOUT_WHERE` (`order = 100`)

Blocks `UPDATE` and `DELETE` statements that omit a `WHERE` clause or use a trivially always-true
predicate (`WHERE 1 = 1`, `WHERE true`, `WHERE id = 1 OR 1 = 1`), including writes nested inside
`WITH` CTEs.

| Mode | Behaviour |
|---|---|
| `OBSERVE` / `SUGGEST` | Emits `ERROR` finding; statement runs |
| `ENFORCE` | Throws `SqlGuardViolationException` (`SO001`) |

### `GUARD_LEDGER_APPEND_ONLY` (`order = 40`)

Enforces append-only immutability on configured financial ledger tables (e.g. `ledger_entries`).
Allows `SELECT` and `INSERT`, while blocking `UPDATE`, `DELETE`, `TRUNCATE`, `MERGE`, `DROP`, and
`ALTER` targeting ledger tables—including writes nested inside `WITH` CTEs.

| Mode | Behaviour |
|---|---|
| `OBSERVE` / `SUGGEST` | Emits `ERROR` finding; statement runs |
| `ENFORCE` | Throws `SqlGuardViolationException` (`SO001`) |

---

## Lint Rules

### `LINT_SELECT_STAR` (`order = 100`, `Severity.INFO`)

Flags `SELECT *` and `SELECT table.*` projections (including inside CTEs, subqueries, and `UNION` branches). Aggregate wildcards such as `COUNT(*)` are allowed.

### `LINT_LEADING_WILDCARD` (`order = 110`, `Severity.WARN`)

Flags `LIKE`, `ILIKE`, `NOT LIKE`, and `NOT ILIKE` expressions whose pattern starts with `%` (including `'%' || expr` and `concat('%', expr)`), which prevent PostgreSQL from using a standard B-tree index.

### `LINT_LARGE_OFFSET` (`order = 120`, `Severity.WARN`)

Flags literal or bound-parameter (`OFFSET ?`) clauses exceeding the configured threshold
(default: `1000`, configurable via `new LargeOffsetRule(maxOffset)`), recommending keyset
(cursor-based) pagination instead.

### `LINT_FUNCTION_ON_INDEXED_COLUMN` (`order = 130`, `Severity.WARN`)

Flags functions wrapping a column in `WHERE` or `JOIN ON` predicates (for example
`WHERE LOWER(email) = ?` or `WHERE EXTRACT(YEAR FROM created_at) = 2026`) when that column is
the leading column of a B-tree index on the table. Skips reporting if the table already defines
a matching PostgreSQL functional/expression index. Requires `SchemaMetadata` (automatically
supplied by `JdbcMetadataExtractor` in `jdbc-proxy` and `spring-boot-starter`).

### `LINT_PII_COLUMN_ACCESS` / `GUARD_PII_COLUMN_ACCESS` (`order = 140` / `45`)

Detects access to sensitive PII / financial columns (`ssn`, `national_id`, `cccd`, `tax_id`,
`card_number`, `pan`, `cvv`, `bank_account`, `iban`, `password_hash`, `*_secret`, `*_token`, or
custom wildcard patterns). When `SchemaMetadata` is present, also flags `SELECT *` on any table
containing a PII column. Defaults to advisory `LINT` (`WARN`); can be configured in strict
blocking `GUARD` mode via `PiiColumnAccessRule.strict(...)` or `sql-optz.fintech.pii-blocking=true`.

### `EXPLAIN_SEQ_SCAN` (Async `EXPLAIN (FORMAT JSON)`, `Severity.WARN`)

Emitted asynchronously by `AsyncExplainAnalyzer` when PostgreSQL's planner estimates a `Seq Scan`
with `Plan Rows >= minRowsThreshold` (default `1000`). Uses planner-only `EXPLAIN (FORMAT JSON)`
(and `GENERIC_PLAN` on PostgreSQL 16+), never `EXPLAIN ANALYZE`.
