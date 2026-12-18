# 05. Observability, Actuator Security, and Container JVM Flags

If a production incident hits and you cannot answer "which endpoint, which dependency, and which pod?" within 60 seconds, your service is not production-ready. At the same time, misconfigured Actuator endpoints and high-cardinality metrics can create security breaches or take down your monitoring stack.

## 1. Lock Down Spring Boot Actuator

Exposing `management.endpoints.web.exposure.include: "*"` on the public application port is a critical security risk. Endpoints like `/actuator/env`, `/actuator/heapdump`, `/actuator/mappings`, and `/actuator/beans` can leak credentials, internal topology, and memory contents.

Harden Actuator in three steps:

1. **Expose only the minimum required endpoints**: `health`, `info`, `prometheus`.
2. **Bind Actuator to an internal-only management port** (for example, `8081`) that is never routed by your public Ingress or API Gateway.
3. **Restrict health details**: Set `show-details: when-authorized` (or `never` on public routes) so database hostnames, disk paths, and internal component names are not leaked.

```yaml
management:
  server:
    port: 8081
  endpoints:
    web:
      exposure:
        include: health,info,prometheus
  endpoint:
    health:
      show-details: when-authorized
      probes:
        enabled: true
```

## 2. Emit Structured JSON Logs With Trace Correlation

Plain-text multiline stack traces break log aggregation in Datadog, Loki, and CloudWatch. In Spring Boot 3.4+, enable structured logging out of the box (or use Logstash Logback Encoder on earlier 3.x versions):

```yaml
logging:
  structured:
    format:
      console: ecs
  level:
    root: INFO
    org.hibernate.SQL: WARN
```

Every log line should include `timestamp`, `level`, `service`, `traceId`, `spanId`, and `logger`. Never log PII, authorization headers, JWTs, API keys, or full request/response payloads at `INFO`.

## 3. Avoid Micrometer and OpenTelemetry Cardinality Explosions

Metrics backends charge and scale by unique time series (metric name x every unique tag value combination).

Never put unbounded values in metric tags:

- **Forbidden as tags**: `userId`, `orderId`, `requestId`, raw URL paths (`/orders/12345`), email addresses, IP addresses.
- **Safe as tags**: templated URI (`/orders/{id}`), HTTP method, status class (`2xx`, `4xx`, `5xx`), region, error type enum.

Bound Micrometer URI tag cardinality explicitly:

```yaml
management:
  metrics:
    enable:
      http.server.requests: true
    distribution:
      percentiles-histogram:
        http.server.requests: true
      slo:
        http.server.requests: 50ms,100ms,250ms,500ms,1s,2s
```

## 4. Set Container-Aware JVM Memory Flags

Inside a Docker/Kubernetes container, JVM memory is **not** just the heap. Total RSS includes:

```text
Container RSS = Heap + Metaspace + Thread Stacks + CodeCache + Direct ByteBuffers + GC overhead
```

If your container memory limit is `1Gi` and you set `-XX:MaxRAMPercentage=85.0`, the Linux OOM killer will terminate the pod with exit code `137` as soon as Metaspace and Netty/Tomcat direct buffers grow.

Recommended baseline for Java 21 containers:

```bash
JAVA_TOOL_OPTIONS="   -XX:MaxRAMPercentage=70.0   -XX:InitialRAMPercentage=50.0   -XX:+UseG1GC   -XX:MaxGCPauseMillis=200   -XX:+ExitOnOutOfMemoryError   -XX:+HeapDumpOnOutOfMemoryError   -XX:HeapDumpPath=/tmp/heapdump.hprof"
```

Why `-XX:+ExitOnOutOfMemoryError` matters: a JVM limping along after an `OutOfMemoryError` can still pass a simple liveness check while failing every business request. Exiting immediately lets Kubernetes replace the broken pod cleanly.

## Pre-Deploy Checklist

- [ ] `management.endpoints.web.exposure.include` never uses `*` (explicitly limited to `health,info,prometheus`).
- [ ] Actuator runs on a separate internal `management.server.port` blocked from public ingress.
- [ ] `management.endpoint.health.show-details` is not `always` on any public-facing port.
- [ ] Logs are structured JSON with `traceId` / `spanId` and zero PII or secrets.
- [ ] Metric tags exclude unbounded IDs (no `userId`, `orderId`, or raw URLs).
- [ ] Container JVM flags cap heap around 65% to 75% of memory limit and include `-XX:+ExitOnOutOfMemoryError`.
