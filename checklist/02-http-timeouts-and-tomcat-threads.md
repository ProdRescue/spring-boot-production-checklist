# 02. HTTP Timeouts and Tomcat Thread Pools

An unconfigured HTTP client is the fastest way to turn a 5-second downstream hiccup into a full fleet outage. Spring Boot does not impose a global outbound read timeout for you, and several HTTP clients default to infinite waits or 30+ second timeouts.

## 1. Design a Strict Timeout Budget

Every layer in the request path must have a shorter timeout than the layer above it. If your API gateway times out at 10 seconds, your service's internal work and downstream calls must finish well inside that window.

```text
Client / CDN (10s)
  -> API Gateway / Ingress (8s)
    -> Spring Boot Service (total budget: 6s)
      -> Downstream Payment API (connect: 1s, read: 2.5s)
      -> Database Query (connection-timeout: 3s, statement_timeout: 2s)
```

When a downstream timeout is longer than the upstream timeout, the caller gives up and retries while your service keeps working on an abandoned request. Multiply that by 3 retries and you trigger a retry storm.

## 2. Configure Explicit Connect and Read Timeouts on Every HTTP Client

Whether you use Spring Framework 6.1+ `RestClient`, `RestTemplate`, or reactive `WebClient`, set explicit timeouts on the underlying HTTP client factory and expose them in `application.yml` so they can be audited and tuned per environment:

```yaml
app:
  http:
    client:
      connect-timeout: 1500ms
      read-timeout: 3000ms
```

Example wiring for `RestClient` using `JdkClientHttpRequestFactory` (Java 21):

```java
HttpClient jdkClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofMillis(1500))
    .build();

JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdkClient);
factory.setReadTimeout(Duration.ofMillis(3000));

RestClient restClient = RestClient.builder()
    .requestFactory(factory)
    .build();
```

Never rely on client defaults:

- **Connect timeout**: 1,000 to 2,000 ms. TCP handshakes inside a VPC take single-digit milliseconds; waiting 30 seconds for a dead host wastes threads.
- **Read / response timeout**: 2,000 to 5,000 ms for synchronous user-facing APIs. Move anything slower to an asynchronous job or queue.
- **Retries**: Only retry idempotent operations, cap retries at 1 or 2, add exponential backoff with jitter, and ensure `(attempts * read_timeout) + backoff < upstream_timeout`.

## 3. Bound Tomcat Threads, Connections, and Accept Queue

Spring Boot's embedded Tomcat defaults are:

- `server.tomcat.threads.max: 200`
- `server.tomcat.max-connections: 8192`
- `server.tomcat.accept-count: 100`

Watch for two traps:

1. **Setting `threads.max` too high** (for example, 500 or 1,000) on a 2-vCPU container causes heavy thread scheduling overhead, larger stack memory usage (roughly 1 MB per platform thread), and thundering herds against HikariCP. Keep `threads.max` reasonable (100 to 250 for classic platform threads) and match it to container CPU and memory limits.
2. **Setting `accept-count` too high** (for example, 1,000+) hides overload by queueing requests in the OS TCP backlog until callers time out anyway. A bounded queue (50 to 100) lets the load balancer detect backpressure and route around a saturated pod.

If you enable Java 21 virtual threads (`spring.threads.virtual.enabled: true`), remember that virtual threads do **not** increase your database connection pool or downstream API capacity. You still need bounded semaphores, rate limiters, and strict HikariCP limits.

## 4. Set Server-Side Connection and Header Limits

Protect embedded Tomcat from slowloris attacks and stalled clients:

```yaml
server:
  tomcat:
    threads:
      max: 200
      min-spare: 20
    accept-count: 100
    max-connections: 4096
    connection-timeout: 5000ms
    keep-alive-timeout: 15000ms
    max-keep-alive-requests: 100
  max-http-request-header-size: 16KB
```

Keep `keep-alive-timeout` slightly longer than your load balancer's idle timeout (for example, AWS ALB default is 60s, so either tune ALB idle timeout or align Tomcat's keep-alive timeout to avoid random `502 Bad Gateway` race conditions).

## Pre-Deploy Checklist

- [ ] Documented end-to-end timeout budget: every downstream timeout is strictly shorter than its caller's timeout.
- [ ] Every `RestClient`, `RestTemplate`, `WebClient`, and gRPC stub has explicit connect and read timeouts.
- [ ] Retries are limited to idempotent calls, use jitter, and fit inside the caller's timeout budget.
- [ ] `server.tomcat.threads.max` and `server.tomcat.accept-count` are bounded for the pod's CPU and memory limits.
- [ ] Tomcat `keep-alive-timeout` is aligned with the ingress/load balancer idle timeout.
