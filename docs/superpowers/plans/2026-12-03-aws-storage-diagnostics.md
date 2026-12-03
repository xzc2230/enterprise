# AWS storage diagnostics and permissions guide

Execute the user's requested single test entry, actionable permission failures, and an in-app permissions guide. Retain the previously approved read-only test behavior. Legacy test/cleanup paths remain compatible. Never infer complete IAM authorization from HeadBucket or a generic 403.

- [x] Backend diagnostic regression cases cover bucket denial, STS timeout, version inventory denial, skipped steps, sanitized responses and no S3 writes.
- [x] Added POST /api/aws/storage-configs/{id}/diagnostics. Legacy test responses/status codes and cleanup safeguards pass the existing regression suite.
- [x] One row test button opens structured results; pending probe maintenance is explicit inside the panel and never runs automatically.
- [x] Added /aws/permissions with validated parameters, project pagination, scoped runtime/role/trust/bucket/CORS JSON, optional KMS, ordered console instructions and official AWS sources. No AWS policy mutations performed.
- [x] Backend: 43 storage controller + 9 probe calls + 6 probe boundary + 4 diagnostic tests passed. Frontend storage/policy/UI tests and build passed; local backend redeployed with every previous environment value preserved.
- [x] Real page tests: test02 passed HeadBucket (2686 ms), STS (692 ms), version inventory (278 ms); guiyin also passed. Read-only limitations visible. Guide correctly prefilled test02 account/bucket/region/project prefix; generated all five base JSON tabs and CORS copy succeeded. Failure attribution was verified with automated denial/timeout fixtures, without revoking real permissions.
