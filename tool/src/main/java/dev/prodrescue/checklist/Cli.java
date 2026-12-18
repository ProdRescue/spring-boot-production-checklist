package dev.prodrescue.checklist;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line entry point for auditing Spring Boot production config files.
 * Returns exit code 0 when clean, 1 when critical findings exist (or warnings in --strict mode),
 * and 2 on usage or I/O errors.
 */
public final class Cli {

    private Cli() {}

    public static void main(String[] args) {
        int code = run(args, System.out, System.err);
        System.exit(code);
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        boolean strict = false;
        List<Path> files = new ArrayList<>();

        for (String arg : args) {
            if ("--strict".equals(arg)) {
                strict = true;
            } else if ("--help".equals(arg) || "-h".equals(arg)) {
                printUsage(out);
                return 0;
            } else if (arg.startsWith("-")) {
                err.println("Unknown option: " + arg);
                printUsage(err);
                return 2;
            } else {
                files.add(Path.of(arg));
            }
        }

        if (files.isEmpty()) {
            printUsage(err);
            return 2;
        }

        ConfigAuditor auditor = new ConfigAuditor();
        boolean failed = false;

        for (Path file : files) {
            try {
                ConfigAuditor.AuditReport report = auditor.auditFile(file);
                printReport(report, out);
                if (report.hasCritical() || (strict && report.warningCount() > 0)) {
                    failed = true;
                }
            } catch (IOException e) {
                err.println("ERROR reading " + file + ": " + e.getMessage());
                return 2;
            }
        }

        return failed ? 1 : 0;
    }

    private static void printReport(ConfigAuditor.AuditReport report, PrintStream out) {
        out.println("============================================================");
        out.println("Spring Boot Production Config Audit: " + report.sourceName());
        out.println("Parsed keys: " + report.parsedProperties().size()
            + " | Critical: " + report.criticalCount()
            + " | Warnings: " + report.warningCount());
        out.println("============================================================");

        if (report.findings().isEmpty()) {
            out.println("PASS: No production configuration risks detected.");
            out.println();
            return;
        }

        for (ConfigAuditor.Finding finding : report.findings()) {
            out.printf("[%s] %s (%s = %s)%n",
                finding.severity(),
                finding.ruleId(),
                finding.key(),
                finding.currentValue());
            out.println("  Why: " + finding.message());
            out.println("  Fix: " + finding.remediation());
        }
        out.println();
    }

    private static void printUsage(PrintStream stream) {
        stream.println("Usage: java dev.prodrescue.checklist.Cli [--strict] <config-file> [more-files...]");
        stream.println("Options:");
        stream.println("  --strict   Exit with code 1 on warnings as well as critical findings.");
        stream.println("  -h, --help Show this help message.");
    }
}
