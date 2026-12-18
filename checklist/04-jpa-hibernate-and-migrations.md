# 04. JPA, Hibernate, and Zero-Downtime Migrations

Spring Boot's default JPA configuration is optimized for tutorials, not for high-throughput production services. Two settings alone (`open-in-view` and `ddl-auto`) account for a large share of Spring Boot database incidents.

## 1. Turn Off Open Session in View (`open-in-view: false`)

Spring Boot sets `spring.jpa.open-in-view: true` by default and prints only a single startup warning. When enabled, Hibernate keeps the database connection (or persistence context) bound to the HTTP request thread until the entire controller response and JSON serialization finish.

What goes wrong in production:

- Lazy-loaded associations trigger hidden SQL queries during Jackson JSON serialization (outside any transaction).
- A slow client reading a large JSON response or an external call in a controller keeps a HikariCP connection pinned for the whole request lifecycle.
- N+1 query bugs stay hidden during local testing and explode under real data volumes.

Always disable it explicitly:

```yaml
spring:
  jpa:
    open-in-view: false
```

When `LazyInitializationException` appears in tests, fix it properly with explicit `JOIN FETCH` queries, `@EntityGraph`, or DTO projections inside the service/repository layer.

## 2. Lock Down `ddl-auto` to `validate` (or `none`)

Never run `spring.jpa.hibernate.ddl-auto: update`, `create`, or `create-drop` in production:

- `create` and `create-drop` wipe production tables.
- `update` alters tables unpredictably, cannot drop columns safely, acquires heavy table locks during startup, and races across multiple replicas booting simultaneously.

Use Flyway or Liquibase for versioned schema migrations, and set Hibernate to validate only:

```yaml
spring:
  jpa:
    hibernate:
      ddl-auto: validate
  flyway:
    enabled: true
    validate-on-migrate: true
```

## 3. Use Expand-and-Contract for Zero-Downtime Migrations

During a rolling deployment, **version N and version N+1 run against the same database at the same time**. Any migration that renames a column, drops a column, or adds a `NOT NULL` column without a default will break the running pods immediately.

Follow the three-deploy expand-and-contract pattern:

1. **Deploy 1 (Expand)**: Add the new nullable column (or new table) and indexes `CONCURRENTLY` (PostgreSQL). Application code writes to both old and new columns while reading from the old column.
2. **Backfill**: Run a throttled batch job to backfill historical rows in small chunks (for example, 1,000 rows per transaction with short pauses to avoid replication lag and WAL bloat).
3. **Deploy 2 (Switch)**: Switch reads to the new column, add `NOT NULL` constraint using `NOT VALID` + `VALIDATE CONSTRAINT` (PostgreSQL) so no full table lock blocks traffic.
4. **Deploy 3 (Contract)**: Stop writing to the old column, then drop the old column in a final cleanup migration.

Always set a PostgreSQL `lock_timeout` (for example, `3s`) in migration scripts so an `ALTER TABLE` waiting on a long-running query does not queue every subsequent `SELECT` behind it and stall the entire application.

## 4. Prevent N+1 Queries and Enable JDBC Batching

- **Detect N+1 early**: Enable Hibernate statistics in integration tests (`spring.jpa.properties.hibernate.generate_statistics: true`) or assert SQL query counts per endpoint in CI.
- **Batch writes**: Configure JDBC batching for bulk inserts/updates (note: `GenerationType.IDENTITY` disables Hibernate insert batching; use `GenerationType.SEQUENCE` with `allocationSize = 50`):

```yaml
spring:
  jpa:
    properties:
      hibernate:
        jdbc:
          batch_size: 50
        order_inserts: true
        order_updates: true
        default_batch_fetch_size: 32
```

- **Never enable `spring.jpa.show-sql: true` in production**: It prints unformatted SQL directly to `stdout`, bypassing your structured logger and hurting throughput.

## Pre-Deploy Checklist

- [ ] `spring.jpa.open-in-view: false` is explicitly set.
- [ ] `spring.jpa.hibernate.ddl-auto` is `validate` or `none` (never `update`, `create`, or `create-drop`).
- [ ] `spring.jpa.show-sql: false` in production.
- [ ] Schema changes are managed by Flyway or Liquibase and follow expand-and-contract.
- [ ] PostgreSQL migrations use `CREATE INDEX CONCURRENTLY` and set a short `lock_timeout`.
- [ ] Hot endpoints have query-count assertions or `JOIN FETCH` / DTO projections to prevent N+1 queries.
