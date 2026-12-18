---
name: Suggest a production check
about: Propose a new Spring Boot 3 pre-deploy checklist item or ConfigAuditor rule
title: "[Check] "
labels: enhancement
---

## Production Failure Mode
What breaks in production when this setting is wrong or missing?

## Spring Boot Property Key(s)
List the exact `application.yml` / `application.properties` keys involved.

## Recommended Safe Baseline
Provide the safe configuration and brief rationale.

## Suggested Severity
- [ ] CRITICAL (should fail CI by default)
- [ ] WARNING (should warn and fail under `--strict`)
