# AWS File Center security verification

Status: automated controls passed in the clean backend suite; human security sign-off pending.

| Control | Evidence | Result |
|---|---|---|
| Anonymous AWS administration rejected | Spring Security integration tests and the local readiness probe returned HTTP 401 for `/api/aws/auth/login` with invalid/no credentials | PASS |
| Cross-merchant access denied without enumeration | `AwsProjectIsolationTest` and merchant-scoped controller/service tests | PASS (not-found/forbidden policy according to endpoint contract) |
| Credentials absent from API and durable diagnostics | `AwsStorageConfigControllerTest`, `StorageConfigJsonTest`, `TrustedEndpointHttpTest`, `AwsMigrationRecoveryTest` | PASS |
| File names cannot control Object Keys | multipart/metadata tests derive immutable UUID keys under the project root; display names remain metadata | PASS |
| Expired/tampered download tokens fail | `AwsDownloadTokenServiceTest`, `DownloadSignatureDeadlineTest`, `AwsDownloadControllerTest` | PASS |
| Published references prevent deletion | `AwsFileRecycleTest`, `AwsReleaseServiceTest`, `S3MultipartIntegrationTest` | PASS |
| Local endpoint exception cannot escape its approved origin | `EndpointPolicyTest#localServiceEndpointMayCarryStsOnlyOnItsExactApprovedOrigin` | PASS, 1/1 focused test |
| Production S3 endpoints cannot override STS | Production-profile regression requires regional STS even when an approved public HTTPS S3 endpoint is configured | PASS |
| Login resists BCrypt exhaustion and brute force | Nginx source-IP limit plus Redis IP/username bounds before BCrypt, exponential cooldown, 429 retry guidance, and hashed audit identifiers | PASS (focused + final suite evidence in `07-test-log.md`) |
| Browser boundary is deny-by-default | Loopback-only production HTTP default, external TLS preflight, CSP/frame denial/nosniff headers, exact presigned-upload origins generated at deploy time, and exact-origin CORS (empty by default). Only `style-src` permits inline runtime styles for Vue/Element Plus; inline script remains denied. | PASS (rendered Nginx + browser-policy and key-interaction contracts); external certificate evidence pending |
| Proxy identity cannot collapse or spoof login limits | Explicit trusted TLS-proxy CIDR, socket-peer direct-access gate, real-IP parsing, and validated address used for Nginx limit and application forwarding | PASS; Docker integration limited one client at request 12 while a second client through the same proxy remained independent |
| Production access is auditable and scoped | Default create requires absent user/role; explicit `ReuseExact` is read-only and requires exact bidirectional membership, permissions, merchant scopes and no project scopes | PASS (static/fixture); operator execution pending |

Production credentials were not used. Logs and reports intentionally omit secrets, bearer tokens, and presigned URLs. The detailed operator procedure is `12-production-access-and-ingress-runbook.md`. npm reported 16 dependency audit findings; triage/upgrades require a separately reviewed dependency change and remain open release-risk items.
