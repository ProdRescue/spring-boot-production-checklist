package dev.prodrescue.checklist;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Audits Spring Boot application.yml / application.properties files for
 * high-impact production readiness risks before deployment.
 */
public final class ConfigAuditor {

    public enum Severity {
        CRITICAL,
        WARNING
    }

    public record Finding(
        Severity severity,
        String ruleId,
        String key,
        String currentValue,
        String message,
        String remediation
    ) {
        public Finding {
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(currentValue, "currentValue");
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(remediation, "remediation");
        }
    }

    public record AuditReport(
        String sourceName,
        Map<String, String> parsedProperties,
        List<Finding> findings
    ) {
        public long criticalCount() {
            return findings.stream().filter(f -> f.severity() == Severity.CRITICAL).count();
        }

        public long warningCount() {
            return findings.stream().filter(f -> f.severity() == Severity.WARNING).count();
        }

        public boolean hasCritical() {
            return criticalCount() > 0;
        }
    }

    private record IndentFrame(int indent, String key) {}

    public AuditReport auditFile(Path filePath) throws IOException {
        Objects.requireNonNull(filePath, "filePath");
        String content = Files.readString(filePath, StandardCharsets.UTF_8);
        String name = filePath.getFileName() != null ? filePath.getFileName().toString() : filePath.toString();
        boolean isProperties = name.toLowerCase(Locale.ROOT).endsWith(".properties");
        return auditContent(name, content, isProperties);
    }

    public AuditReport auditContent(String sourceName, String content, boolean isProperties) {
        Map<String, String> props = isProperties ? parseProperties(content) : parseYaml(content);
        List<Finding> findings = evaluateRules(props);
        return new AuditReport(sourceName, Collections.unmodifiableMap(props), Collections.unmodifiableList(findings));
    }

    /**
     * Parses flat key=value or key: value properties text.
     */
    public static Map<String, String> parseProperties(String content) {
        Map<String, String> result = new LinkedHashMap<>();
        String[] lines = content.split("\\R");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int eqIdx = line.indexOf('=');
            int colonIdx = line.indexOf(':');
            int sepIdx;
            if (eqIdx >= 0 && colonIdx >= 0) {
                sepIdx = Math.min(eqIdx, colonIdx);
            } else if (eqIdx >= 0) {
                sepIdx = eqIdx;
            } else {
                sepIdx = colonIdx;
            }
            if (sepIdx <= 0) {
                continue;
            }
            String key = line.substring(0, sepIdx).trim();
            String value = stripInlineCommentAndQuotes(line.substring(sepIdx + 1).trim());
            result.put(key, value);
        }
        return result;
    }

    /**
     * Parses Spring Boot indented YAML into flattened dot-notation keys.
     * Supports nested maps, inline values, quoted strings, comments, and simple YAML lists.
     */
    public static Map<String, String> parseYaml(String content) {
        Map<String, String> result = new LinkedHashMap<>();
        Deque<IndentFrame> stack = new ArrayDeque<>();
        String[] lines = content.split("\\R");

        for (String rawLine : lines) {
            if (rawLine.trim().isEmpty() || rawLine.trim().startsWith("#")) {
                continue;
            }
            if (rawLine.trim().equals("---") || rawLine.trim().equals("...")) {
                stack.clear();
                continue;
            }

            int indent = countLeadingSpaces(rawLine);
            String trimmed = rawLine.trim();

            if (trimmed.startsWith("- ")) {
                while (!stack.isEmpty() && stack.peek().indent() >= indent) {
                    stack.pop();
                }
                if (!stack.isEmpty()) {
                    String fullKey = buildFullKey(stack);
                    String item = stripInlineCommentAndQuotes(trimmed.substring(2).trim());
                    result.merge(fullKey, item, (existing, next) -> existing + "," + next);
                }
                continue;
            }

            int colonIdx = findKeyValueColon(trimmed);
            if (colonIdx <= 0) {
                continue;
            }

            String key = stripQuotes(trimmed.substring(0, colonIdx).trim());
            String valuePart = trimmed.substring(colonIdx + 1).trim();

            while (!stack.isEmpty() && stack.peek().indent() >= indent) {
                stack.pop();
            }

            if (valuePart.isEmpty() || valuePart.startsWith("#")) {
                stack.push(new IndentFrame(indent, key));
            } else {
                String fullKey = stack.isEmpty() ? key : buildFullKey(stack) + "." + key;
                String cleaned = stripInlineCommentAndQuotes(valuePart);
                if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
                    cleaned = normalizeInlineList(cleaned);
                }
                result.put(fullKey, cleaned);
            }
        }
        return result;
    }

    private static List<Finding> evaluateRules(Map<String, String> props) {
        List<Finding> findings = new ArrayList<>();

        checkOpenInView(props, findings);
        checkDdlAuto(props, findings);
        checkShowSql(props, findings);
        checkGracefulShutdown(props, findings);
        checkHikariPoolSize(props, findings);
        checkHikariConnectionTimeout(props, findings);
        checkHikariLeakDetection(props, findings);
        checkActuatorExposure(props, findings);
        checkActuatorHealthDetails(props, findings);
        checkKubernetesProbes(props, findings);
        checkHttpClientTimeouts(props, findings);
        checkTomcatBounds(props, findings);

        return findings;
    }

    private static void checkOpenInView(Map<String, String> props, List<Finding> findings) {
        String key = "spring.jpa.open-in-view";
        String val = props.get(key);
        if (val == null || !"false".equalsIgnoreCase(val)) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "JPA_OPEN_IN_VIEW",
                key,
                val == null ? "<missing (defaults to true)>" : val,
                "Open Session in View keeps DB connections pinned during JSON serialization and hides N+1 queries.",
                "Set spring.jpa.open-in-view: false and use explicit JOIN FETCH or DTO projections."
            ));
        }
    }

    private static void checkDdlAuto(Map<String, String> props, List<Finding> findings) {
        String key = "spring.jpa.hibernate.ddl-auto";
        String val = props.get(key);
        if (val == null) {
            findings.add(new Finding(
                Severity.WARNING,
                "JPA_DDL_AUTO_MISSING",
                key,
                "<missing>",
                "Hibernate ddl-auto is not explicitly locked down.",
                "Set spring.jpa.hibernate.ddl-auto: validate (or none) and manage schema changes via Flyway or Liquibase."
            ));
            return;
        }
        String normalized = val.toLowerCase(Locale.ROOT);
        if ("update".equals(normalized) || "create".equals(normalized) || "create-drop".equals(normalized)) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "JPA_DDL_AUTO_UNSAFE",
                key,
                val,
                "Dangerous Hibernate ddl-auto mode can lock tables or drop production data on startup.",
                "Set spring.jpa.hibernate.ddl-auto: validate and use versioned Flyway or Liquibase migrations."
            ));
        }
    }

    private static void checkShowSql(Map<String, String> props, List<Finding> findings) {
        String key = "spring.jpa.show-sql";
        String val = props.get(key);
        if ("true".equalsIgnoreCase(val)) {
            findings.add(new Finding(
                Severity.WARNING,
                "JPA_SHOW_SQL_ENABLED",
                key,
                val,
                "spring.jpa.show-sql prints raw SQL directly to stdout, bypassing structured logging and hurting throughput.",
                "Set spring.jpa.show-sql: false in production."
            ));
        }
    }

    private static void checkGracefulShutdown(Map<String, String> props, List<Finding> findings) {
        String key = "server.shutdown";
        String val = props.get(key);
        if (val == null || !"graceful".equalsIgnoreCase(val)) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "GRACEFUL_SHUTDOWN_DISABLED",
                key,
                val == null ? "<missing (defaults to immediate)>" : val,
                "Immediate shutdown drops in-flight HTTP requests on SIGTERM during rolling deployments.",
                "Set server.shutdown: graceful and spring.lifecycle.timeout-per-shutdown-phase: 30s."
            ));
        }
    }

    private static void checkHikariPoolSize(Map<String, String> props, List<Finding> findings) {
        String key = "spring.datasource.hikari.maximum-pool-size";
        String val = props.get(key);
        if (val == null) {
            findings.add(new Finding(
                Severity.WARNING,
                "HIKARI_POOL_SIZE_MISSING",
                key,
                "<missing (defaults to 10)>",
                "HikariCP maximum-pool-size is not explicitly budgeted against DB max_connections and replica count.",
                "Set spring.datasource.hikari.maximum-pool-size explicitly (typically 10 to 20 per pod)."
            ));
            return;
        }
        Long parsed = parsePositiveLong(val);
        if (parsed == null) {
            findings.add(new Finding(
                Severity.WARNING,
                "HIKARI_POOL_SIZE_INVALID",
                key,
                val,
                "Could not parse HikariCP maximum-pool-size as a positive integer.",
                "Set spring.datasource.hikari.maximum-pool-size to an explicit integer (e.g. 15)."
            ));
            return;
        }
        if (parsed > 50) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "HIKARI_POOL_TOO_LARGE",
                key,
                val,
                "Oversized HikariCP pool (" + parsed + ") risks exhausting DB max_connections across replicas.",
                "Size per pod using floor((db_max_connections - reserved) / max_replicas), typically 10 to 20."
            ));
        } else if (parsed > 30) {
            findings.add(new Finding(
                Severity.WARNING,
                "HIKARI_POOL_LARGE",
                key,
                val,
                "HikariCP pool size (" + parsed + ") is high for a single microservice pod.",
                "Verify total connections across HPA max replicas stay well below DB max_connections."
            ));
        }
    }

    private static void checkHikariConnectionTimeout(Map<String, String> props, List<Finding> findings) {
        String key = "spring.datasource.hikari.connection-timeout";
        String val = props.get(key);
        if (val == null) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "HIKARI_CONNECTION_TIMEOUT_MISSING",
                key,
                "<missing (defaults to 30000ms)>",
                "Default 30s HikariCP connection-timeout causes Tomcat worker thread pileups during brief DB stalls.",
                "Set spring.datasource.hikari.connection-timeout to 2000 to 5000 (ms)."
            ));
            return;
        }
        Long ms = parseDurationMillis(val);
        if (ms == null || ms > 10_000L) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "HIKARI_CONNECTION_TIMEOUT_HIGH",
                key,
                val,
                "HikariCP connection-timeout exceeds 10s, allowing blocked threads to exhaust the server pool.",
                "Lower spring.datasource.hikari.connection-timeout to 2000 to 5000 (ms)."
            ));
        }
    }

    private static void checkHikariLeakDetection(Map<String, String> props, List<Finding> findings) {
        String key = "spring.datasource.hikari.leak-detection-threshold";
        String val = props.get(key);
        Long ms = val == null ? null : parseDurationMillis(val);
        if (val == null || ms == null || ms <= 0L) {
            findings.add(new Finding(
                Severity.WARNING,
                "HIKARI_LEAK_DETECTION_DISABLED",
                key,
                val == null ? "<missing (defaults to 0)>" : val,
                "HikariCP leak detection is disabled, making slow connection leaks hard to diagnose before pool exhaustion.",
                "Set spring.datasource.hikari.leak-detection-threshold slightly above p99 transaction time (e.g. 10000)."
            ));
        }
    }

    private static void checkActuatorExposure(Map<String, String> props, List<Finding> findings) {
        String key = "management.endpoints.web.exposure.include";
        String val = props.get(key);
        if (val == null) {
            return;
        }
        String[] tokens = val.split(",");
        for (String token : tokens) {
            if ("*".equals(token.trim())) {
                findings.add(new Finding(
                    Severity.CRITICAL,
                    "ACTUATOR_WILDCARD_EXPOSURE",
                    key,
                    val,
                    "Wildcard Actuator exposure leaks /actuator/env, /heapdump, /beans, and /mappings.",
                    "Restrict management.endpoints.web.exposure.include to health,info,prometheus on an internal management port."
                ));
                return;
            }
        }
    }

    private static void checkActuatorHealthDetails(Map<String, String> props, List<Finding> findings) {
        String key = "management.endpoint.health.show-details";
        String val = props.get(key);
        if ("always".equalsIgnoreCase(val)) {
            boolean hasSeparateMgmtPort = props.containsKey("management.server.port")
                && !Objects.equals(props.get("management.server.port"), props.get("server.port"));
            Severity sev = hasSeparateMgmtPort ? Severity.WARNING : Severity.CRITICAL;
            findings.add(new Finding(
                sev,
                "ACTUATOR_HEALTH_DETAILS_PUBLIC",
                key,
                val,
                "Exposing full health details reveals internal DB hostnames, disk paths, and dependency topology.",
                "Set management.endpoint.health.show-details: when-authorized and bind Actuator to an internal management.server.port."
            ));
        }
    }

    private static void checkKubernetesProbes(Map<String, String> props, List<Finding> findings) {
        String key = "management.endpoint.health.probes.enabled";
        String val = props.get(key);
        if (!"true".equalsIgnoreCase(val)) {
            findings.add(new Finding(
                Severity.WARNING,
                "K8S_PROBES_DISABLED",
                key,
                val == null ? "<missing>" : val,
                "Dedicated /actuator/health/liveness and /readiness probe endpoints are not explicitly enabled.",
                "Set management.endpoint.health.probes.enabled: true and keep DB checks out of liveness."
            ));
        }
    }

    private static void checkHttpClientTimeouts(Map<String, String> props, List<Finding> findings) {
        String connectKey = findFirstMatchingKey(props, List.of(
            "app.http.client.connect-timeout",
            "spring.http.client.connect-timeout",
            "http.client.connect-timeout"
        ));
        String readKey = findFirstMatchingKey(props, List.of(
            "app.http.client.read-timeout",
            "spring.http.client.read-timeout",
            "http.client.read-timeout"
        ));

        if (connectKey == null || readKey == null) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "HTTP_CLIENT_TIMEOUTS_MISSING",
                "app.http.client.{connect-timeout,read-timeout}",
                "<missing>",
                "Explicit outbound HTTP client connect-timeout and read-timeout are missing; stalled downstreams can hang threads indefinitely.",
                "Configure explicit connect-timeout (e.g. 1500ms) and read-timeout (e.g. 3000ms) strictly below upstream caller timeouts."
            ));
            return;
        }

        Long readMs = parseDurationMillis(props.get(readKey));
        if (readMs == null || readMs > 10_000L) {
            findings.add(new Finding(
                Severity.CRITICAL,
                "HTTP_CLIENT_READ_TIMEOUT_HIGH",
                readKey,
                props.get(readKey),
                "Outbound HTTP read-timeout exceeds 10s, increasing cascading failure risk under downstream latency spikes.",
                "Keep synchronous outbound read-timeout between 2000ms and 5000ms."
            ));
        }
    }

    private static void checkTomcatBounds(Map<String, String> props, List<Finding> findings) {
        String threadsKey = "server.tomcat.threads.max";
        String threadsVal = props.get(threadsKey);
        if (threadsVal != null) {
            Long maxThreads = parsePositiveLong(threadsVal);
            if (maxThreads != null && maxThreads > 400) {
                findings.add(new Finding(
                    Severity.WARNING,
                    "TOMCAT_THREADS_EXCESSIVE",
                    threadsKey,
                    threadsVal,
                    "High Tomcat platform thread count (" + maxThreads + ") increases memory usage and context switching in containers.",
                    "Keep server.tomcat.threads.max between 100 and 250 unless load tests prove otherwise."
                ));
            }
        }

        String acceptKey = "server.tomcat.accept-count";
        String acceptVal = props.get(acceptKey);
        if (acceptVal != null) {
            Long acceptCount = parsePositiveLong(acceptVal);
            if (acceptCount != null && acceptCount > 200) {
                findings.add(new Finding(
                    Severity.WARNING,
                    "TOMCAT_ACCEPT_COUNT_HIGH",
                    acceptKey,
                    acceptVal,
                    "Large Tomcat accept-count (" + acceptCount + ") hides overload by queueing requests until callers time out.",
                    "Keep server.tomcat.accept-count bounded (50 to 100) so load balancers shed traffic fast."
                ));
            }
        }
    }

    private static String findFirstMatchingKey(Map<String, String> props, List<String> candidates) {
        for (String candidate : candidates) {
            if (props.containsKey(candidate) && !props.get(candidate).isBlank()) {
                return candidate;
            }
        }
        return null;
    }

    static Long parseDurationMillis(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        try {
            if (s.endsWith("ms")) {
                return Long.parseLong(s.substring(0, s.length() - 2).trim());
            }
            if (s.endsWith("s")) {
                return Long.parseLong(s.substring(0, s.length() - 1).trim()) * 1000L;
            }
            if (s.endsWith("m")) {
                return Long.parseLong(s.substring(0, s.length() - 1).trim()) * 60_000L;
            }
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long parsePositiveLong(String raw) {
        try {
            long value = Long.parseLong(raw.trim());
            return value > 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int countLeadingSpaces(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') {
            count++;
        }
        return count;
    }

    private static int findKeyValueColon(String line) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == ':' && !inSingle && !inDouble) {
                if (i == line.length() - 1 || Character.isWhitespace(line.charAt(i + 1))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String buildFullKey(Deque<IndentFrame> stack) {
        List<String> parts = new ArrayList<>(stack.size());
        for (IndentFrame frame : stack) {
            parts.add(frame.key());
        }
        Collections.reverse(parts);
        return String.join(".", parts);
    }

    private static String stripInlineCommentAndQuotes(String raw) {
        boolean inSingle = false;
        boolean inDouble = false;
        int end = raw.length();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '#' && !inSingle && !inDouble && (i == 0 || Character.isWhitespace(raw.charAt(i - 1)))) {
                end = i;
                break;
            }
        }
        return stripQuotes(raw.substring(0, end).trim());
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return s.substring(1, s.length() - 1);
            }
        }
        return s;
    }

    private static String normalizeInlineList(String bracketed) {
        String inner = bracketed.substring(1, bracketed.length() - 1).trim();
        if (inner.isEmpty()) {
            return "";
        }
        String[] parts = inner.split(",");
        List<String> cleaned = new ArrayList<>(parts.length);
        for (String part : parts) {
            cleaned.add(stripQuotes(part.trim()));
        }
        return String.join(",", cleaned);
    }
}
