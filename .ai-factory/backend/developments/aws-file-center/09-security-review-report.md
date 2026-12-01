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

Production credentials were not used. Logs and reports intentionally omit secrets, bearer tokens, and presigned URLs. npm reported 16 dependency audit findings; triage/upgrades require a separately reviewed dependency change and remain open release-risk items.
