# 03. Graceful Shutdown and Kubernetes Probes

Most "zero-downtime" Spring Boot deployments drop requests during rolling updates. The cause is almost always a race condition between Kubernetes removing the pod IP from Service endpoints and Spring Boot closing its HTTP port.

## 1. Enable Graceful Shutdown in Spring Boot

By default, `server.shutdown` is `immediate`. When Kubernetes sends `SIGTERM`, Tomcat stops accepting connections and kills in-flight requests right away, returning `502` or `503` to users.

Always enable graceful shutdown and set a drain timeout:

```yaml
server:
  shutdown: graceful

spring:
  lifecycle:
    timeout-per-shutdown-phase: 30s
```

When `SIGTERM` arrives, Spring Boot stops accepting new requests and waits up to 30 seconds for active requests to finish before closing the application context and HikariCP pool.

## 2. Close the Endpoint Deregistration Race With `preStop`

Sending `SIGTERM` and removing the pod from kube-proxy / Ingress endpoints happen **asynchronously in parallel**. For 2 to 10 seconds after `SIGTERM`, the load balancer can still forward new requests to a pod that already stopped listening.

Add a `preStop` sleep hook in your Kubernetes Deployment and ensure `terminationGracePeriodSeconds` is longer than `preStop + timeout-per-shutdown-phase`:

```yaml
spec:
  terminationGracePeriodSeconds: 50
  containers:
    - name: order-service
      lifecycle:
        preStop:
          exec:
            command: ["sh", "-c", "sleep 10"]
```

Timeline during a rolling deploy:

1. `t = 0s`: Pod enters `Terminating`; Kubernetes starts removing the pod IP from endpoints AND runs `preStop` (`sleep 10`).
2. `t = 0s..10s`: Any in-flight traffic still routed by stale load balancers is handled normally.
3. `t = 10s`: `preStop` finishes; Kubernetes sends `SIGTERM`; Spring Boot enters graceful shutdown for up to 30s.
4. `t = 10s..40s`: Remaining requests drain cleanly, HikariCP closes connections, JVM exits with code 0.
5. `t = 50s`: `SIGKILL` safety net (never reached during normal shutdown).

## 3. Separate Liveness, Readiness, and Startup Probes

Enable Spring Boot's built-in Kubernetes probe endpoints:

```yaml
management:
  endpoint:
    health:
      probes:
        enabled: true
  health:
    livenessstate:
      enabled: true
    readinessstate:
      enabled: true
```

Spring Boot exposes two distinct endpoints:

- **Liveness**: `/actuator/health/liveness` checks only `livenessState` (is the JVM process alive and not deadlocked?).
- **Readiness**: `/actuator/health/readiness` checks `readinessState` (is the app ready to receive traffic?).

Use a **startupProbe** for slow-starting JVM services so Kubernetes does not kill the pod during Spring context initialization before liveness takes over:

```yaml
startupProbe:
  httpGet:
    path: /actuator/health/liveness
    port: 8081
  failureThreshold: 30
  periodSeconds: 2
livenessProbe:
  httpGet:
    path: /actuator/health/liveness
    port: 8081
  periodSeconds: 10
  timeoutSeconds: 3
  failureThreshold: 3
readinessProbe:
  httpGet:
    path: /actuator/health/readiness
    port: 8081
  periodSeconds: 5
  timeoutSeconds: 3
  failureThreshold: 2
```

## 4. Never Put Database or External API Checks in Liveness Probes

This is one of the most destructive production mistakes in Kubernetes:

- If your database has a 15-second failover and your **liveness** probe checks the database, Kubernetes restarts **every pod in your fleet simultaneously**.
- When the database recovers 15 seconds later, all pods are in `CrashLoopBackOff` or cold-starting at once, slamming the database with connection storms and JIT warmup latency.

Keep liveness strictly local to the process. Even in readiness probes, think carefully before adding downstream HTTP dependencies: if an optional dependency slows down, marking all pods unready takes your entire service offline instead of degrading gracefully.

## Pre-Deploy Checklist

- [ ] `server.shutdown: graceful` is explicitly configured.
- [ ] `spring.lifecycle.timeout-per-shutdown-phase` is set (typically 20s to 30s).
- [ ] Kubernetes `preStop` hook sleeps 5 to 15 seconds before `SIGTERM`.
- [ ] `terminationGracePeriodSeconds` > `preStop_sleep + timeout-per-shutdown-phase + 10s`.
- [ ] `management.endpoint.health.probes.enabled: true` is set.
- [ ] Liveness probe uses `/actuator/health/liveness` and NEVER checks external databases or APIs.
- [ ] Startup probe protects JVM/Spring cold start from premature liveness kills.
