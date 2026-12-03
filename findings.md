# Legacy API unification findings

- Legacy /version/upload used global aws.s3 configuration and did not register files in the file center.
- Legacy /version/config wrote tb_version_config, while current client reads releases for a merchant with a default project.
- Current local-demo default is project 1 (test/guiyin); test02 is project 2 using configuration 3. Test publishing in project 2 does not change default-project client reads. Do not change live defaults to make tests pass.
- Preserve legacy positive IDs through a durable mapping; do not interpret stale config IDs as unrelated release IDs.
- Legacy role permissions need explicit OR alternatives plus original project scope, including project/file selection endpoints.
- Existing /api/aws upload/release routes remain compatible aliases. Only current page upload/release calls move to old namespace; storage, directories and billing have no old equivalents.

## test/guiyin root cause and repair

- Original guiyin bucket versioning was unset. ReservedPrefixPolicy recognized neither the original-object nor publication namespace protection in its current bucket policy.
- S3ObjectGateway.open therefore raised UnprovenVersion before opening multipart upload; UploadJournal deliberately recorded ORIGINAL_VERSION_UNPROVEN/MANUAL_REVIEW. It was not a ZIP MIME or SHA-256 computation failure.
- Credential account and verified owner match. Bucket owner enforced object ownership is already active.
- Enabled S3 Versioning at 2026-12-03 20:13:23 Asia/Shanghai, confirmed Enabled. Follow AWS first-enable guidance and postpone object writes until 20:28:24.
- CORS was absent. Added only http://127.0.0.1:5173, methods GET/PUT/HEAD, allowed headers *, exposed ETag/version/checksum headers. Allowed preflight200; unapproved origin403.
- No IAM, bucket access policy, credential, application integrity guard or default-project selection changes were needed.
