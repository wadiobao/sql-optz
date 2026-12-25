[![CI](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml/badge.svg)](https://github.com/wadiobao/sql-optz/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.wadiobao/sql-optz-spring-boot-starter?label=Maven%20Central)](https://central.sonatype.com/artifact/io.github.wadiobao/sql-optz-spring-boot-starter)
[![Java](https://img.shields.io/badge/Java-17%2B-ED8B00?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15%20%7C%2016%20%7C%2017-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.x-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0)

[English](README.md) | **Tiếng Việt**

# sql-optz

Thư viện bảo vệ SQL theo nguyên tắc **fail-closed**, kiểm tra anti-pattern hiệu năng PostgreSQL, rewrite SQL có chứng minh an toàn và phân tích `EXPLAIN (FORMAT JSON)` bất đồng bộ cho Java 17+ và Spring Boot 3.

## Kiến trúc các Module

| Module | Vai trò |
|---|---|
| `core` | Parser JSqlParser dialect PostgreSQL + Caffeine summary cache, `RuleEngine` fail-closed, `SchemaMetadata` API, `SafeSqlRewriter`, bộ rule Fintech, `AuditLogListener`, Micrometer metrics |
| `jdbc-proxy` | `SmartDataSourceProxy` (`Connection` / `Statement` / `PreparedStatement` / `CallableStatement` / batch), `JdbcMetadataExtractor` (`pg_catalog`), và `AsyncExplainAnalyzer` |
| `spring-boot-starter` | Tự động cấu hình Spring Boot 3 qua `SqlOptzDataSourceBeanPostProcessor` và thuộc tính `sql-optz.*` |
| `testkit` | `PostgresFixture` dùng chung với Testcontainers cho integration & differential tests *(không phát hành)* |
| `benchmarks` | Module JMH microbenchmarks (`-Pbenchmark`) đo overhead từng câu lệnh *(không phát hành)* |
| `demo` | Ứng dụng demo Spring Boot 3 + Docker Compose mô phỏng bài toán fintech/banking |

## Cài đặt

Đã phát hành trên **Maven Central** (chỉ cần thêm `<dependency>`, không cần khai báo `<repositories>`):

```xml
<dependency>
  <groupId>io.github.wadiobao</groupId>
  <artifactId>sql-optz-spring-boot-starter</artifactId>
  <version>0.1.0</version>
</dependency>
```

Nếu dùng Java/JDBC thuần không qua Spring Boot, thay `artifactId` thành `sql-optz-core` hoặc `sql-optz-jdbc-proxy`.

## Cấu hình nhanh (Spring Boot)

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
    enabled: true              # Chỉ chạy EXPLAIN (FORMAT JSON) — tuyệt đối không dùng ANALYZE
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

## Bộ Rule tích hợp

| Rule ID | Nhóm | Mức độ | Mô tả |
|---|---|---|---|
| `GUARD_MULTI_STATEMENT` | `GUARD` | `ERROR` | Chặn multi-statement (hỗ trợ chế độ nghiêm ngặt cấm `;` bên trong) |
| `GUARD_READ_ONLY` | `GUARD` | `ERROR` | Chặn DML, DDL, đổi phiên/giao dịch, câu lệnh opaque và hàm ngoài allowlist |
| `GUARD_TABLE_COLUMN_ALLOWLIST` | `GUARD` | `ERROR` | Chỉ cho phép truy cập bảng và cột được khai báo |
| `GUARD_WRITE_WITHOUT_WHERE` | `GUARD` | `ERROR` | Chặn `UPDATE`/`DELETE` thiếu `WHERE` hoặc dùng tautology (`1 = 1`, `true`), kể cả trong CTE |
| `GUARD_LEDGER_APPEND_ONLY` | `GUARD` | `ERROR` | Bảo vệ tính bất biến append-only cho bảng sổ cái tài chính (chỉ cho `SELECT`/`INSERT`) |
| `LINT_SELECT_STAR` | `LINT` | `INFO` | Cảnh báo `SELECT *` / `SELECT t.*` (bỏ qua `COUNT(*)`) |
| `LINT_LEADING_WILDCARD` | `LINT` | `WARN` | Cảnh báo `LIKE`/`ILIKE` bắt đầu bằng `%` (cả literal lẫn tham số `?`) |
| `LINT_LARGE_OFFSET` | `LINT` | `WARN` | Cảnh báo `OFFSET` vượt ngưỡng (mặc định `1000`, cả literal lẫn `?`) |
| `LINT_FUNCTION_ON_INDEXED_COLUMN` | `LINT` | `WARN` | Cảnh báo hàm bọc cột dẫn đầu của B-tree index (tôn trọng functional/expression index của PostgreSQL) |
| `LINT_PII_COLUMN_ACCESS` | `LINT` / `GUARD` | `WARN` / `ERROR` | Cảnh báo hoặc chặn truy cập cột PII (kể cả qua `SELECT *` khi có `SchemaMetadata`) |
| `EXPLAIN_SEQ_SCAN` | Async Explain | `WARN` | Cảnh báo `Seq Scan` trên bảng lớn từ `EXPLAIN (FORMAT JSON)` bất đồng bộ |

Xem thêm [docs/rules.md](docs/rules.md) và [docs/limitations.md](docs/limitations.md) về ranh giới bảo mật (lớp phòng thủ chính luôn là vai trò DB quyền tối thiểu chỉ có `SELECT` và `setReadOnly(true)`).

## Rewrite SQL an toàn (`SafeSqlRewriter`)

- **Mở rộng `SELECT *`**: Tự động mở rộng `*` và `alias.*` theo đúng thứ tự `attnum` của PostgreSQL khi biết đầy đủ `SchemaMetadata` và không có `NATURAL`/`USING` join.
- **Chuyển `NOT IN` -> `NOT EXISTS`**: Chỉ thực hiện khi chứng minh được **cả hai cột** đều `NOT NULL` trong `SchemaMetadata`; từ chối ngay nếu có cột nullable để bảo toàn ngữ nghĩa 3-valued logic của `NULL`.
- Được kiểm chứng tương đương ngữ nghĩa 100% trên PostgreSQL thật qua `DifferentialRewriteIT`.

## So sánh với `datasource-proxy` và `p6spy`

| Tiêu chí | `sql-optz` | `datasource-proxy` | `p6spy` |
|---|---|---|---|
| **Mục tiêu chính** | Guard bảo mật fail-closed + lint/explain cho PostgreSQL | Listener / tracing thực thi JDBC | Ghi log & đo thời gian SQL |
| **Chặn fail-closed trước DB** | Tích hợp sẵn (`SqlGuardViolationException`, `SO001`–`SO003`) | Phải tự viết listener | Không |
| **Phân tích AST & hiệu ứng PostgreSQL** | Tích hợp sẵn (JSqlParser + Caffeine summary cache) | Không | Không |
| **Lint nhận biết schema & expression index** | Tích hợp sẵn (`JdbcMetadataExtractor` + `pg_catalog`) | Không | Không |
| **Rule Fintech & JSON Audit Log** | Tích hợp sẵn (`LedgerAppendOnlyRule`, `PiiColumnAccessRule`, `AuditLogListener`) | Không | Không |
| **An toàn literal & `ParamHints`** | Không bao giờ log literal SQL; kiểm tra `?` an toàn | Log tham số nếu bật | Log tham số |
| **Spring Boot Starter** | Auto-config qua `BeanPostProcessor` | Qua starter bên thứ ba | Qua starter bên thứ ba / URL driver |

## Build, Kiểm thử, Mutation & Benchmark

Yêu cầu Java 17+:

```bash
# Unit test & property-based test (không cần Docker)
./mvnw -B test

# Kiểm thử đầy đủ với Testcontainers PostgreSQL & DifferentialRewriteIT
./mvnw -B verify

# Mutation testing (PIT)
./mvnw -B -Pmutation -pl core test-compile org.pitest:pitest-maven:mutationCoverage

# JMH benchmark
./mvnw -B -Pbenchmark -pl benchmarks -am test-compile
```

## Chạy Demo App (Spring Boot + Docker Compose)

```bash
./mvnw -B -DskipTests install
cd demo
docker compose up -d
mvn spring-boot:run
```

Các endpoint minh họa: `GET /demo/customers`, `GET /demo/pii`, `GET /demo/non-sargable`, `POST /demo/ledger/append`, `POST /demo/ledger/tamper` (bị chặn `403` với `SO001` + ghi JSON audit log), và `GET /actuator/metrics/sqloptz.evaluations.total`.
