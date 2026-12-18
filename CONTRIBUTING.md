# Contributing

Contributions that improve Spring Boot 3 production readiness checks, fix edge cases in the Java 21 config auditor, or clarify real-world failure modes are welcome.

## Guidelines

1. Keep checklist items concrete, verifiable, and grounded in real Spring Boot 3 / Java 21 production behavior.
2. Any new rule added to `ConfigAuditor.java` must include:
   - A clear `CRITICAL` or `WARNING` severity and unique `ruleId`.
   - Deterministic unit tests in `ConfigAuditorTest.java`.
   - Zero compiler warnings under `javac -Xlint:all -Werror`.
3. Run `./run-tests.sh` locally before opening a pull request.
4. Keep documentation direct and readable (avoid hype, filler, and em/en-dashes).
