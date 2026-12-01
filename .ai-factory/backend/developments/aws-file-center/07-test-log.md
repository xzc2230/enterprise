# AWS File Center verification log

Execution host: Windows, Asia/Shanghai, 2026-12-01. Baseline: `660fea0`.

## Automated suites

| Command | Result |
|---|---|
| `cd backend; $env:JAVA_HOME='C:\Program Files\Java\jdk-21'; mvn clean test` | Final security-review rerun PASS: 399 tests, 0 failures, 0 errors, 0 skipped; 19:12; finished 20:51:04 +08. |
| `cd backend; mvn -DskipTests package` | Final PASS; executable `target/version-platform-1.0.0.jar`; 14.845 s; finished 20:51:34 +08. |
| `cd frontend; npm ci` | PASS; 184 packages installed. npm reported 16 dependency audit findings (4 moderate, 10 high, 2 critical); no automatic dependency mutation was performed. |
| `cd frontend; npm run test -- --run` | Final PASS: 10 files, 71 tests, 0 failures; 24.63 s. |
| `cd frontend; npm run build` | PASS: 1,744 modules; 26.80 s. Warning only: one 1,240.44 kB chunk exceeds 500 kB. |
| `docker compose config --quiet` | PASS. |
| production Compose config with required placeholder environment | PASS. |
| PowerShell AST parse of `backend/scripts/aws-file-center-smoke-test.ps1` | PASS. |
| PowerShell AST parse of smoke, production-access provisioning, and ingress preflight scripts | PASS. Provisioning `-WhatIf`, loopback ingress preflight, and production Compose config also PASS. |

## Failures investigated and fixed

The first frontend run passed 62/71. Eight uploader tests timed out because jsdom's Blob lacks the browser `arrayBuffer()` method, and one file-manager test toggled a watched dialog open/closed within the same Vue tick. After the test-environment polyfill and `nextTick`, two focused failures remained: a cancel test raced initiation, and paused unload could register a new waiter after releasing the old waiters. Both races were fixed. Focused uploader run: 9/9 PASS; final full run: 71/71 PASS.

Compose rehearsal found and fixed four configuration defects: fixed host ports, competing MySQL init SQL versus Flyway ownership, LocalStack STS not enabled/routed through the approved local endpoint, and missing S3 bucket versioning. The smoke script also provisions the local merchant and retries the designed 180-second capability-cleanup window.

The real local smoke run passed login, merchant scope, storage creation/probe, Flyway initialization, nested project folders, capability cleanup/retry, signed multipart PUT (HTTP 200), and multipart completion. It then stopped at the provider checksum gate: LocalStack 3.8.1 does not implement the S3 Batch Operations/S3Control checksum job used by the production integrity design, so the backend correctly changed the file from `UPLOADING` to `FAILED` with `UPLOAD_DEPENDENCY_REJECTED`. The remaining release/download/billing/recycle steps require real AWS (or an emulator that implements S3 Batch) and are pending. No checksum bypass was added.

The security-review rerun added production STS endpoint classification, default-deny CORS, login IP/user bounds and cooldown, private-by-default ingress/security headers, audited access provisioning, and parameterized real-AWS smoke behavior. Focused configuration/unit verification passed 7/7 and the real Docker login rate-limit integration passed. The first fresh full run found one test-order interaction: an earlier intentional `admin` password failure correctly left a cooldown, so a later audit test received 429 rather than 401. That audit test now uses an isolated unknown username; its focused rerun passed, followed by the final fresh 399/399 run above.

Final ingress/access review (21:16–21:28 +08): JDK 21 focused `VersionRedisCutoverTest` passed 3/3 and the modified `DownloadProxyAddressTest` passed 2/2 with Testcontainers. Its first sandboxed invocation could not access the Docker named pipe; the identical approved Docker-enabled rerun passed, so this was an execution-permission failure rather than a product failure. PowerShell AST, valid AWS-origin/CIDR preflight, wildcard rejection, unapproved-custom-origin rejection, and both Create/ReuseExact `-WhatIf` paths passed. Production Compose config passed with all required placeholders. Official `nginx:1.27-alpine` rendered the full template and `nginx -t` passed. A live Docker integration through one trusted proxy produced `502` for the first client's first 11 upstream attempts and `429` on its 12th, while a second forwarded client still received `502`; the browser route returned the exact reviewed S3 origin in `connect-src`. An isolated MySQL 8 fixture proved default Create and exact Reuse both commit, an injected legacy permission makes the next exact reuse fail, and no third audit row is written; an initial attempt raced Docker's host-port readiness and the retry explicitly waited for a successful host SQL query. No Java production code changed after the recorded fresh 399/399 suite.

Final CSP compatibility review (21:31–21:34 +08): the red browser-policy contract first failed against `style-src 'self'`, then passed 1/1 after adding `'unsafe-inline'` to the style directive only. A rendered live Nginx response proved the production header has `style-src 'self' 'unsafe-inline'`, retains `script-src 'self'` without inline script, and retains the exact S3 `connect-src`. Focused FileManager and MultipartUploader suites passed 19/19, covering the three-column layout, Element Plus dialogs and upload progress interactions. The first sandboxed Vitest invocation could not spawn esbuild (`EPERM`); the identical approved rerun passed.

## Migration fixtures

The clean backend suite included 35 migration/compatibility tests: BindingUpgrade 1, LegacyMeterCutoff 6, MigrationMembership 4, MigrationRecovery 9, SchemaMigration 10, VersionApiCompatibility 5; all passed. A production-like database-copy rehearsal with real row counts, unmatched URLs, duration, and restore timing was not available on this host and remains a release gate.

## Performance

No documented production profile or load generator was supplied on this host. The 10,000 QPS for 60 seconds / error <0.1% / P99 <100 ms gate was not executed and must not be inferred from unit or local smoke tests.
