# Spring Boot 3 Production Readiness Checklist

A pre-deploy production readiness checklist, hardened YAML baselines, and a zero-dependency Java 21 configuration auditor CLI for Senior and Staff Java/Spring Boot engineers running high-traffic services on Kubernetes.

A green CI pipeline verifies that your code compiles and passes unit tests. It does not catch an oversized HikariCP pool exhausting PostgreSQL `max_connections` across 20 pods, a missing `server.shutdown: graceful` dropping in-flight traffic during rolling updates, `open-in-view: true` pinning database connections during JSON serialization, or `management.endpoints.web.exposure.include: "*"` exposing `/actuator/heapdump` on a public port.

## Pre-Deploy Checklist by Domain

| Domain | Guide | High-Impact Production Traps Covered |
| --- | --- | --- |
| Connection Pools | [01. HikariCP and Database Pools](checklist/01-hikaricp-and-database-pools.md) | Fleet-wide `max_connections` budget, 30s `connection-timeout` pileups, leak detection, `max-lifetime` vs proxy timeouts, I/O inside `@Transactional` |
| Timeouts and Thread Pools | [02. HTTP Timeouts and Tomcat Threads](checklist/02-http-timeouts-and-tomcat-threads.md) | End-to-end timeout budgets, explicit `RestClient`/`WebClient` connect and read timeouts, Tomcat `threads.max` vs `accept-count`, keep-alive alignment |
| Graceful Shutdown and Probes | [03. Graceful Shutdown and K8s Probes](checklist/03-graceful-shutdown-and-k8s-probes.md) | `server.shutdown: graceful`, Kubernetes `preStop` vs endpoint deregistration race, startup/liveness/readiness separation, why DB checks never belong in liveness |
| Database Migrations and JPA | [04. JPA, Hibernate, and Migrations](checklist/04-jpa-hibernate-and-migrations.md) | `open-in-view: false`, `ddl-auto: validate`, zero-downtime expand-and-contract migrations, PostgreSQL `lock_timeout`, JDBC batching, N+1 detection |
| Observability and Security | [05. Observability and Actuator Security](checklist/05-observability-and-actuator-security.md) | Locking down Actuator on an internal port, structured JSON logs with trace IDs, Micrometer cardinality traps, container JVM flags (`-XX:MaxRAMPercentage`) |

## Request Lifecycle and Timeout Budget

Every downstream call must finish strictly inside its caller's timeout budget. When a downstream timeout exceeds the upstream timeout, callers retry while the service keeps burning threads and database connections on abandoned requests.

```mermaid
flowchart LR
    Client["Client / CDN<br/>Timeout: 10s"] --> Gateway["API Gateway / Ingress<br/>Timeout: 8s"]
    Gateway --> Tomcat["Spring Boot (Tomcat)<br/>threads.max: 200 | accept-count: 100<br/>Total Budget: 6s"]
    Tomcat --> HttpClient["Outbound RestClient<br/>connect: 1.5s | read: 3s"]
    Tomcat --> Hikari["HikariCP Pool<br/>size: 15 | conn-timeout: 3s"]
    Hikari --> DB["PostgreSQL<br/>statement_timeout: 4s"]
    Tomcat -. "SIGTERM + preStop 10s" .-> Shutdown["Graceful Drain<br/>timeout-per-shutdown-phase: 30s"]
    K8s["K8s Probes (Port 8081)"] -. "/health/liveness (local only)" .-> Tomcat
    K8s -. "/health/readiness" .-> Tomcat
```

## Hardened vs Risky Reference Configs

Compare the two reference Spring Boot 3.x configurations in `configs/`:

- **[configs/application-prod-good.yml](configs/application-prod-good.yml)**: Hardened baseline with bounded HikariCP sizing, fast connection timeouts, `open-in-view: false`, `ddl-auto: validate`, graceful shutdown, Kubernetes probes, explicit HTTP client timeouts, and Actuator locked down to port `8081`.
- **[configs/application-prod-risky.yml](configs/application-prod-risky.yml)**: Realistic misconfiguration containing 8 critical production bugs (oversized pool, 30s connection timeout, `open-in-view: true`, `ddl-auto: update`, immediate shutdown, missing HTTP client timeouts, wildcard Actuator exposure, and public health details).

## Runnable Java 21 Config Auditor CLI

This repository includes a standalone Java 21 CLI (`tool/`) with zero external dependencies that parses Spring Boot `.yml` and `.properties` files, audits them against 12 production readiness rules, and returns a non-zero exit code when critical risks are found.

### Run the Test Suite and CLI Demos

Requires JDK 21 (`java` and `javac` on your `PATH`):

```bash
./run-tests.sh
```

`./run-tests.sh` compiles the tool and tests with `javac -Xlint:all -Werror`, runs all 15 unit tests, and executes the CLI against both `configs/application-prod-good.yml` (exit `0`) and `configs/application-prod-risky.yml` (exit `1`).

### Audit Your Own Spring Boot Config in CI

```bash
javac -Xlint:all -Werror -d /tmp/sb-audit \
  tool/src/main/java/dev/prodrescue/checklist/ConfigAuditor.java \
  tool/src/main/java/dev/prodrescue/checklist/Cli.java

java -cp /tmp/sb-audit dev.prodrescue.checklist.Cli path/to/application-prod.yml
# Add --strict to fail on warnings as well as critical findings:
java -cp /tmp/sb-audit dev.prodrescue.checklist.Cli --strict path/to/application-prod.yml
```

## Go Deeper

This repository covers a high-signal representative subset of pre-deploy checks and an open-source config auditor. If you want the complete release workflows, fleet-wide reliability playbooks, and full production reference architectures from ProdRescue:

- **[Spring Boot Production Checklist: 47 Checks a Green Pipeline Does Not Run](https://devrimozcay.gumroad.com/l/fmcerf?utm_source=github&utm_medium=readme&utm_campaign=spring-boot-production-checklist)**: The full 47-check pre-deploy system and release verification workflow for Spring Boot teams.
- **[Spring Boot Fleet Reliability Guide: Fix the Same 8 Failures in Every Service, Not Just One](https://devrimozcay.gumroad.com/l/ifopc?utm_source=github&utm_medium=readme&utm_campaign=spring-boot-production-checklist)**: Standardizing pools, timeouts, probes, and resilience patterns across a multi-service Spring Boot fleet.
- **[Production Release Checklist and Rollback Playbook: Ship Without Getting Stuck Behind a Migration](https://devrimozcay.gumroad.com/l/kfccl?utm_source=github&utm_medium=readme&utm_campaign=spring-boot-production-checklist)**: End-to-end release gates, expand-and-contract migration sequencing, and fast rollback playbooks.
- **[Java 21 Spring Boot Microservices Project: A Reference That Is Ready for Production Traffic](https://devrimozcay.gumroad.com/l/ozkziq?utm_source=github&utm_medium=readme&utm_campaign=spring-boot-production-checklist)**: Complete Java 21 and Spring Boot reference architecture built for real production traffic.
- **[Spring Boot Microservices Starter Kit: Skip the First Week of Every New Project](https://devrimozcay.gumroad.com/l/tvlwv?utm_source=github&utm_medium=readme&utm_campaign=spring-boot-production-checklist)**: Production-ready microservice scaffolding with messaging, observability, and deployment defaults wired from day one.
- **[Production Incident Bundle for Backend Engineers: Run Every Outage From a Plan, Not a Guess](https://devrimozcay.gumroad.com/l/epxiu?utm_source=github&utm_medium=readme&utm_campaign=spring-boot-production-checklist)**: The full ProdRescue incident response, triage, RCA, and Spring Boot reliability bundle.

### Related ProdRescue Repositories and Writing

- [ProdRescue/production-engineering-labs](https://github.com/ProdRescue/production-engineering-labs): Runnable outage labs (connection pool exhaustion, retry storms, cache stampedes, memory leaks) with triage playbooks.
- [ProdRescue/distributed-systems-patterns](https://github.com/ProdRescue/distributed-systems-patterns): Tested Java 21 implementations of circuit breakers, idempotency, outbox, and rate limiting.
- Medium: [Devrim Ozcay | Founder, ProdRescue](https://medium.com/@devrimozcay)
- Substack: [The Engineering Insider](https://devrimozcay1.substack.com/)

## License

MIT License. See [LICENSE](LICENSE).
