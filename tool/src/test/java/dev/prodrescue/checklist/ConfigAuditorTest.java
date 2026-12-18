package dev.prodrescue.checklist;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Deterministic, zero-dependency unit test suite for ConfigAuditor and Cli.
 */
public final class ConfigAuditorTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        run("goodReferenceConfigHasZeroFindings", ConfigAuditorTest::goodReferenceConfigHasZeroFindings);
        run("riskyReferenceConfigFlagsAllCriticalBugs", ConfigAuditorTest::riskyReferenceConfigFlagsAllCriticalBugs);
        run("openInViewMissingIsCritical", ConfigAuditorTest::openInViewMissingIsCritical);
        run("openInViewTrueIsCritical", ConfigAuditorTest::openInViewTrueIsCritical);
        run("ddlAutoUnsafeModesAreCritical", ConfigAuditorTest::ddlAutoUnsafeModesAreCritical);
        run("gracefulShutdownMissingIsCritical", ConfigAuditorTest::gracefulShutdownMissingIsCritical);
        run("hikariPoolSizeThresholds", ConfigAuditorTest::hikariPoolSizeThresholds);
        run("hikariConnectionTimeoutThresholds", ConfigAuditorTest::hikariConnectionTimeoutThresholds);
        run("actuatorWildcardExposureVariants", ConfigAuditorTest::actuatorWildcardExposureVariants);
        run("actuatorHealthDetailsSeparatePortDowngradesToWarning", ConfigAuditorTest::actuatorHealthDetailsSeparatePortDowngradesToWarning);
        run("httpClientTimeoutsMissingAndExcessive", ConfigAuditorTest::httpClientTimeoutsMissingAndExcessive);
        run("tomcatBoundsWarnings", ConfigAuditorTest::tomcatBoundsWarnings);
        run("propertiesFormatParsing", ConfigAuditorTest::propertiesFormatParsing);
        run("yamlCommentsQuotesAndLists", ConfigAuditorTest::yamlCommentsQuotesAndLists);
        run("cliExitCodesOnGoodAndRiskyConfigs", ConfigAuditorTest::cliExitCodesOnGoodAndRiskyConfigs);

        System.out.printf("%nTest summary: %d passed, %d failed%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    @FunctionalInterface
    private interface TestCase {
        void run() throws Exception;
    }

    private static void run(String name, TestCase test) {
        try {
            test.run();
            passed++;
            System.out.println("  [PASS] " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("  [FAIL] " + name + ": " + t.getMessage());
        }
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static Set<String> ruleIds(ConfigAuditor.AuditReport report) {
        return report.findings().stream()
            .map(ConfigAuditor.Finding::ruleId)
            .collect(Collectors.toSet());
    }

    private static void goodReferenceConfigHasZeroFindings() throws IOException {
        ConfigAuditor auditor = new ConfigAuditor();
        ConfigAuditor.AuditReport report = auditor.auditFile(Path.of("configs/application-prod-good.yml"));
        assertEquals(0L, report.criticalCount(), "Expected 0 critical findings on good config");
        assertEquals(0L, report.warningCount(), "Expected 0 warnings on good config");
    }

    private static void riskyReferenceConfigFlagsAllCriticalBugs() throws IOException {
        ConfigAuditor auditor = new ConfigAuditor();
        ConfigAuditor.AuditReport report = auditor.auditFile(Path.of("configs/application-prod-risky.yml"));
        Set<String> rules = ruleIds(report);
        List<String> expectedCritical = List.of(
            "JPA_OPEN_IN_VIEW",
            "JPA_DDL_AUTO_UNSAFE",
            "GRACEFUL_SHUTDOWN_DISABLED",
            "HIKARI_POOL_TOO_LARGE",
            "HIKARI_CONNECTION_TIMEOUT_HIGH",
            "ACTUATOR_WILDCARD_EXPOSURE",
            "ACTUATOR_HEALTH_DETAILS_PUBLIC",
            "HTTP_CLIENT_TIMEOUTS_MISSING"
        );
        for (String rule : expectedCritical) {
            assertTrue(rules.contains(rule), "Missing expected rule on risky config: " + rule);
        }
        assertTrue(report.criticalCount() >= 8, "Expected at least 8 critical findings");
        assertTrue(rules.contains("HIKARI_LEAK_DETECTION_DISABLED"), "Expected leak detection warning");
        assertTrue(rules.contains("TOMCAT_THREADS_EXCESSIVE"), "Expected Tomcat thread warning");
        assertTrue(rules.contains("TOMCAT_ACCEPT_COUNT_HIGH"), "Expected Tomcat accept-count warning");
    }

    private static void openInViewMissingIsCritical() {
        ConfigAuditor auditor = new ConfigAuditor();
        ConfigAuditor.AuditReport report = auditor.auditContent("test.yml", "server:\n  shutdown: graceful\n", false);
        assertTrue(ruleIds(report).contains("JPA_OPEN_IN_VIEW"), "Missing open-in-view must trigger JPA_OPEN_IN_VIEW");
    }

    private static void openInViewTrueIsCritical() {
        ConfigAuditor auditor = new ConfigAuditor();
        ConfigAuditor.AuditReport report = auditor.auditContent("test.yml", "spring:\n  jpa:\n    open-in-view: true\n", false);
        assertTrue(ruleIds(report).contains("JPA_OPEN_IN_VIEW"), "open-in-view: true must trigger JPA_OPEN_IN_VIEW");
    }

    private static void ddlAutoUnsafeModesAreCritical() {
        ConfigAuditor auditor = new ConfigAuditor();
        for (String mode : List.of("update", "create", "create-drop")) {
            String yml = "spring:\n  jpa:\n    hibernate:\n      ddl-auto: " + mode + "\n";
            ConfigAuditor.AuditReport report = auditor.auditContent("test.yml", yml, false);
            assertTrue(ruleIds(report).contains("JPA_DDL_AUTO_UNSAFE"), "Mode " + mode + " must trigger JPA_DDL_AUTO_UNSAFE");
        }
        String safeYml = "spring:\n  jpa:\n    hibernate:\n      ddl-auto: validate\n";
        ConfigAuditor.AuditReport safeReport = auditor.auditContent("test.yml", safeYml, false);
        assertTrue(!ruleIds(safeReport).contains("JPA_DDL_AUTO_UNSAFE"), "validate mode must not trigger unsafe rule");
    }

    private static void gracefulShutdownMissingIsCritical() {
        ConfigAuditor auditor = new ConfigAuditor();
        ConfigAuditor.AuditReport report = auditor.auditContent("test.yml", "server:\n  port: 8080\n", false);
        assertTrue(ruleIds(report).contains("GRACEFUL_SHUTDOWN_DISABLED"), "Missing server.shutdown must be flagged");
    }

    private static void hikariPoolSizeThresholds() {
        ConfigAuditor auditor = new ConfigAuditor();
        String huge = "spring:\n  datasource:\n    hikari:\n      maximum-pool-size: 80\n";
        String medium = "spring:\n  datasource:\n    hikari:\n      maximum-pool-size: 40\n";
        String ok = "spring:\n  datasource:\n    hikari:\n      maximum-pool-size: 15\n";

        assertTrue(ruleIds(auditor.auditContent("a.yml", huge, false)).contains("HIKARI_POOL_TOO_LARGE"), "80 must be critical");
        assertTrue(ruleIds(auditor.auditContent("b.yml", medium, false)).contains("HIKARI_POOL_LARGE"), "40 must be warning");
        Set<String> okRules = ruleIds(auditor.auditContent("c.yml", ok, false));
        assertTrue(!okRules.contains("HIKARI_POOL_TOO_LARGE") && !okRules.contains("HIKARI_POOL_LARGE"), "15 must pass");
    }

    private static void hikariConnectionTimeoutThresholds() {
        ConfigAuditor auditor = new ConfigAuditor();
        String missing = "spring:\n  datasource:\n    hikari:\n      maximum-pool-size: 12\n";
        String slow = "spring:\n  datasource:\n    hikari:\n      connection-timeout: 25s\n";
        String fast = "spring:\n  datasource:\n    hikari:\n      connection-timeout: 3000\n";

        assertTrue(ruleIds(auditor.auditContent("a.yml", missing, false)).contains("HIKARI_CONNECTION_TIMEOUT_MISSING"), "Missing timeout must be critical");
        assertTrue(ruleIds(auditor.auditContent("b.yml", slow, false)).contains("HIKARI_CONNECTION_TIMEOUT_HIGH"), "25s timeout must be critical");
        Set<String> fastRules = ruleIds(auditor.auditContent("c.yml", fast, false));
        assertTrue(!fastRules.contains("HIKARI_CONNECTION_TIMEOUT_HIGH") && !fastRules.contains("HIKARI_CONNECTION_TIMEOUT_MISSING"), "3000ms must pass");
    }

    private static void actuatorWildcardExposureVariants() {
        ConfigAuditor auditor = new ConfigAuditor();
        String inline = "management:\n  endpoints:\n    web:\n      exposure:\n        include: [health, '*']\n";
        String yamlList = "management:\n  endpoints:\n    web:\n      exposure:\n        include:\n          - health\n          - \"*\"\n";
        String safe = "management:\n  endpoints:\n    web:\n      exposure:\n        include: health,info,prometheus\n";

        assertTrue(ruleIds(auditor.auditContent("a.yml", inline, false)).contains("ACTUATOR_WILDCARD_EXPOSURE"), "Inline wildcard list must be flagged");
        assertTrue(ruleIds(auditor.auditContent("b.yml", yamlList, false)).contains("ACTUATOR_WILDCARD_EXPOSURE"), "YAML list wildcard must be flagged");
        assertTrue(!ruleIds(auditor.auditContent("c.yml", safe, false)).contains("ACTUATOR_WILDCARD_EXPOSURE"), "Explicit endpoints must pass");
    }

    private static void actuatorHealthDetailsSeparatePortDowngradesToWarning() {
        ConfigAuditor auditor = new ConfigAuditor();
        String separatePort = """
            server:
              port: 8080
            management:
              server:
                port: 8081
              endpoint:
                health:
                  show-details: always
            """;
        ConfigAuditor.AuditReport report = auditor.auditContent("mgmt.yml", separatePort, false);
        ConfigAuditor.Finding finding = report.findings().stream()
            .filter(f -> "ACTUATOR_HEALTH_DETAILS_PUBLIC".equals(f.ruleId()))
            .findFirst()
            .orElseThrow();
        assertEquals(ConfigAuditor.Severity.WARNING, finding.severity(), "Separate management port should downgrade show-details: always to WARNING");
    }

    private static void httpClientTimeoutsMissingAndExcessive() {
        ConfigAuditor auditor = new ConfigAuditor();
        String slowRead = """
            app:
              http:
                client:
                  connect-timeout: 1500ms
                  read-timeout: 30s
            """;
        assertTrue(ruleIds(auditor.auditContent("slow.yml", slowRead, false)).contains("HTTP_CLIENT_READ_TIMEOUT_HIGH"), "30s read timeout must be flagged");
    }

    private static void tomcatBoundsWarnings() {
        ConfigAuditor auditor = new ConfigAuditor();
        String yml = """
            server:
              tomcat:
                threads:
                  max: 600
                accept-count: 500
            """;
        Set<String> rules = ruleIds(auditor.auditContent("tomcat.yml", yml, false));
        assertTrue(rules.contains("TOMCAT_THREADS_EXCESSIVE"), "600 threads must warn");
        assertTrue(rules.contains("TOMCAT_ACCEPT_COUNT_HIGH"), "500 accept-count must warn");
    }

    private static void propertiesFormatParsing() {
        ConfigAuditor auditor = new ConfigAuditor();
        String props = """
            # Good properties baseline
            spring.jpa.open-in-view=false
            spring.jpa.hibernate.ddl-auto=validate
            server.shutdown=graceful
            spring.datasource.hikari.maximum-pool-size=12
            spring.datasource.hikari.connection-timeout=3000
            spring.datasource.hikari.leak-detection-threshold=10000
            management.endpoints.web.exposure.include=health,prometheus
            management.endpoint.health.probes.enabled=true
            app.http.client.connect-timeout=1500ms
            app.http.client.read-timeout=3000ms
            """;
        ConfigAuditor.AuditReport report = auditor.auditContent("application-prod.properties", props, true);
        assertEquals(0L, report.criticalCount(), "Valid .properties file should have 0 critical findings");
        assertEquals(0L, report.warningCount(), "Valid .properties file should have 0 warnings");
    }

    private static void yamlCommentsQuotesAndLists() {
        String yml = """
            # Top comment
            spring:
              jpa:
                open-in-view: "false" # inline comment
                hibernate:
                  ddl-auto: 'validate'
            management:
              endpoints:
                web:
                  exposure:
                    include:
                      - health # health endpoint
                      - prometheus
            """;
        Map<String, String> parsed = ConfigAuditor.parseYaml(yml);
        assertEquals("false", parsed.get("spring.jpa.open-in-view"), "Should strip double quotes and inline comment");
        assertEquals("validate", parsed.get("spring.jpa.hibernate.ddl-auto"), "Should strip single quotes");
        assertEquals("health,prometheus", parsed.get("management.endpoints.web.exposure.include"), "Should join YAML list items");
    }

    private static void cliExitCodesOnGoodAndRiskyConfigs() {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

        int goodCode = Cli.run(new String[]{"configs/application-prod-good.yml"}, out, err);
        assertEquals(0, goodCode, "CLI must exit 0 on good config");

        int riskyCode = Cli.run(new String[]{"configs/application-prod-risky.yml"}, out, err);
        assertEquals(1, riskyCode, "CLI must exit 1 on risky config");
    }
}
