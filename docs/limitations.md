# Limitations & Security Boundaries

`sql-optz` is a **defence-in-depth** layer operating on SQL text before execution. It is **not** a replacement for database-level access control.

> **Primary defence:** Any read-only connection **must** authenticate with a PostgreSQL role that only has `SELECT` privileges on approved tables/views and enforce `Connection.setReadOnly(true)` (and/or `default_transaction_read_only = on` on the role).

## Known Risks and Mitigations

| Risk | Description | Mitigation |
|---|---|---|
| **Parser vs. PostgreSQL disagreement** | The parser splits statements differently from PostgreSQL (dangerous case: parser sees 1 statement, DB executes 2) | PostgreSQL dialect enabled, blank-line separator disabled, optional strict semicolon mode in `GUARD_MULTI_STATEMENT`, and least-privilege DB role |
| **`search_path` function hijacking** | Unqualified function names (e.g. `upper`) resolve via PostgreSQL `search_path`. If an attacker can create functions in an earlier schema, the allow-list can be bypassed | Read-only DB role must not have `CREATE` privilege on any schema; pin `search_path` on the role |
| **Side effects hidden in views or functions** | `SELECT * FROM v` may invoke a mutating function inside the view definition | Grant `SELECT` only on audited views and revoke `EXECUTE` on mutating functions |
| **Resource exhaustion via allowed functions** | Pure functions such as `generate_series(1, 1000000000)` can exhaust CPU/memory | Enforce `statement_timeout` on the DB role and JDBC query timeout |
| **Sensitive column exfiltration via valid `SELECT`** | `GUARD_READ_ONLY` permits all reads | Enable `GUARD_TABLE_COLUMN_ALLOWLIST` and restrict DB column/table grants |
| **CTE column alias ambiguity** | Static analysis without full schema metadata cannot always distinguish a CTE-aliased column from an unqualified base column | Qualify CTE projections (`cte.col`) or rely on fail-closed behaviour when column allow-lists are active |
| **JSqlParser behaviour changes across upgrades** | `getFeatures()` classification may change between parser releases | CI runs `GuardRulesTest` and `TableColumnAllowlistRuleTest` on every change |
| **False positives on valid SQL** | Custom pure functions or niche PostgreSQL syntax may be blocked | Roll out in `OBSERVE` / `dryRun` first; register safe functions via `ParserConfig.withPureFunctions(...)` |
