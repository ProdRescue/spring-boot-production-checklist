# 01. HikariCP and Database Connection Pools

A Spring Boot service rarely runs out of CPU before it runs out of database connections. HikariCP ships with sensible defaults for local development (`maximum-pool-size: 10`, `connection-timeout: 30000`), but those defaults hide two production failure modes: connection starvation across replicas and 30-second thread pileups during brief database stalls.

## 1. Size the Pool Against the Database, Not Against Wishful Thinking

Most teams crank `maximum-pool-size` up to 50 or 100 when latency climbs. That usually makes the outage worse. Every active connection consumes database memory, lock table entries, and context-switching overhead.

Use the fleet-wide connection budget first:

```text
per_instance_pool_size = floor((db_max_connections - reserved_connections) / max_replica_count)
```

Example for a PostgreSQL primary with `max_connections = 300`:

- Reserve 40 connections for migrations, monitoring, admin sessions, and read/write overhead.
- Remaining application budget: 260 connections.
- If HPA can scale your service to 20 replicas (plus 4 extra pods during a rolling deploy surge = 24 pods): `floor(260 / 24) = 10` connections per pod.
- If another microservice shares the same database, divide the budget across all services that connect to it.

For CPU-bound OLTP workloads on SSD storage, a single pod rarely benefits from more than 10 to 20 connections. If 15 connections cannot keep up, you have slow queries, missing indexes, or long transactions holding connections open across network calls.

## 2. Lower `connection-timeout` to Fail Fast

The default `connection-timeout` is 30,000 ms (30 seconds). When the pool is saturated, Tomcat worker threads sit blocked inside `HikariPool.getConnection()` for 30 seconds each. Within seconds, all 200 Tomcat threads are stuck waiting on HikariCP, health checks time out, and Kubernetes restarts the pod.

Set `connection-timeout` to **2,000 to 5,000 ms** (strictly lower than your upstream HTTP timeout):

```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 12
      minimum-idle: 12
      connection-timeout: 3000
```

Setting `minimum-idle` equal to `maximum-pool-size` gives you a fixed-size pool, which avoids connection-creation spikes during sudden traffic bursts.

## 3. Enable `leak-detection-threshold` in Staging and Production

A connection leak happens when code borrows a connection and never returns it, or holds a transaction open while calling a slow external API. By default, `leak-detection-threshold` is `0` (disabled).

Set it slightly above your p99 transaction duration (for example, `10000` ms):

```yaml
spring:
  datasource:
    hikari:
      leak-detection-threshold: 10000
```

HikariCP logs a full stack trace showing the exact method that borrowed the connection. It does not forcibly close the connection; it gives you the evidence to fix the leak before it pages you at 3 AM.

## 4. Align `max-lifetime` With Database and Proxy Idle Timeouts

Cloud databases (RDS Proxy, Cloud SQL, PgBouncer, Aurora) and NAT gateways drop idle TCP connections silently. If HikariCP's `max-lifetime` (default 30 minutes) is longer than the database or proxy timeout, requests hit broken sockets and fail with `Connection is closed` or `Communications link failure`.

- Set `max-lifetime` to at least **30 to 60 seconds shorter** than any database, proxy, or firewall idle timeout (for example, `1200000` ms = 20 minutes if the DB timeout is 30 minutes).
- Set `keepalive-time` (for example, `300000` ms = 5 minutes) so idle connections are validated before a request needs them.

## 5. Enforce Transaction Timeouts and Keep I/O Out of `@Transactional`

Never call external HTTP APIs, message brokers, or S3 inside a `@Transactional` method. A slow third-party API holds a database connection open for the entire network round trip.

Set both a default Spring transaction timeout and a PostgreSQL/MySQL statement timeout:

```yaml
spring:
  transaction:
    default-timeout: 5s
```

For PostgreSQL, append `options=-c%20statement_timeout=4000` to the JDBC URL (or configure it per role) so runaway queries are killed by the database engine even if the JVM stalls.

## Pre-Deploy Checklist

- [ ] Calculated `(db_max_connections - reserved) / (max_hpa_replicas + rolling_surge)` across all services sharing the database.
- [ ] `spring.datasource.hikari.maximum-pool-size` is sized to the budget (typically 10 to 20 per pod).
- [ ] `spring.datasource.hikari.connection-timeout` is 2,000 to 5,000 ms (never left at 30,000 ms).
- [ ] `spring.datasource.hikari.leak-detection-threshold` is enabled (for example, 10,000 ms).
- [ ] `spring.datasource.hikari.max-lifetime` is shorter than DB/proxy/firewall idle timeouts.
- [ ] `spring.transaction.default-timeout` and DB `statement_timeout` are configured.
- [ ] Zero outbound HTTP or RPC calls happen inside `@Transactional` blocks.
